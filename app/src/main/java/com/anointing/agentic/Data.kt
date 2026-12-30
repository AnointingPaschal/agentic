package com.anointing.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A chat site. [hosts] are the only places the prompt box is allowed to type into. */
enum class Service(val label: String, val url: String, val color: Int, val hosts: List<String>, val google: Boolean = false) {
    MUSE("Muse", "https://muse.ai/", 0xFF3B82F6.toInt(), listOf("muse.ai")),
    CHATGPT("ChatGPT", "https://chatgpt.com/", 0xFF10B981.toInt(), listOf("chatgpt.com")),
    CLAUDE("Claude", "https://claude.ai/", 0xFFF08A5D.toInt(), listOf("claude.ai")),
    GEMINI("Gemini", "https://gemini.google.com/app", 0xFF8B7CFF.toInt(), listOf("gemini.google.com"), true),
    FLOW("Flow", "https://labs.google/fx/tools/flow", 0xFFF472B6.toInt(), listOf("labs.google"), true);

    fun owns(host: String?) = host != null && hosts.any { host == it || host.endsWith(".$it") }
}

data class Account(val id: String, val name: String, val service: Service, val inGrid: Boolean)
data class SavedPrompt(val id: String, val text: String)

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("agentic", Context.MODE_PRIVATE)

    val accounts: MutableList<Account> = read("accounts") {
        Account(it.getString("id"), it.getString("name"), Service.valueOf(it.getString("service")), it.getBoolean("inGrid"))
    }
    val prompts: MutableList<SavedPrompt> = read("prompts") { SavedPrompt(it.getString("id"), it.getString("text")) }

    init {
        if (!prefs.contains("accounts")) {
            listOf(Service.MUSE, Service.CHATGPT, Service.CLAUDE).forEach { add(it.label + " 1", it, true) }
        }
    }

    private fun <T> read(key: String, map: (JSONObject) -> T): MutableList<T> {
        val array = JSONArray(prefs.getString(key, "[]"))
        return MutableList(array.length()) { map(array.getJSONObject(it)) }
    }

    fun add(name: String, service: Service, inGrid: Boolean) {
        accounts.add(Account(UUID.randomUUID().toString(), name, service, inGrid))
        save()
    }

    fun update(account: Account) {
        val i = accounts.indexOfFirst { it.id == account.id }
        if (i >= 0) accounts[i] = account
        save()
    }

    fun addPrompt(text: String) {
        prompts.add(0, SavedPrompt(UUID.randomUUID().toString(), text))
        save()
    }

    /** Profiles of deleted accounts that still need wiping. */
    var pendingWipe: Set<String>
        get() = prefs.getStringSet("wipe", emptySet())!!.toSet()
        set(value) { prefs.edit().putStringSet("wipe", value).apply() }

    fun save() {
        val a = JSONArray()
        accounts.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("service", it.service.name).put("inGrid", it.inGrid))
        }
        val p = JSONArray()
        prompts.forEach { p.put(JSONObject().put("id", it.id).put("text", it.text)) }
        prefs.edit().putString("accounts", a.toString()).putString("prompts", p.toString()).apply()
    }
}
