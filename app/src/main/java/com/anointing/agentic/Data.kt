package com.anointing.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * An agent: one AI service. Each agent holds many accounts, and each account
 * keeps its own WebView profile, so logins stay separate.
 * [hosts] are the only places the prompt box is allowed to type into.
 */
enum class Service(val label: String, val url: String, val color: Int, val hosts: List<String>, val google: Boolean = false) {
    MUSE("Muse", "https://muse.ai/", 0xFF3B82F6.toInt(), listOf("muse.ai")),
    CHATGPT("ChatGPT", "https://chatgpt.com/", 0xFF10B981.toInt(), listOf("chatgpt.com")),
    CLAUDE("Claude", "https://claude.ai/", 0xFFF08A5D.toInt(), listOf("claude.ai")),
    GEMINI("Gemini", "https://gemini.google.com/app", 0xFF8B7CFF.toInt(), listOf("gemini.google.com"), true),
    FLOW("Flow", "https://labs.google/fx/tools/flow", 0xFFF472B6.toInt(), listOf("labs.google"), true);

    fun owns(host: String?) = host != null && hosts.any { host == it || host.endsWith(".$it") }
}

/**
 * One login for an agent. [id] is also the WebView profile name: it must never
 * change for an existing account, or that account's login is lost.
 * [inGrid] is the old field, kept in storage for downgrade safety; the live
 * state is the agent's active account plus its recipient flag in [Store].
 */
data class Account(val id: String, val name: String, val service: Service, val inGrid: Boolean)
data class SavedPrompt(val id: String, val text: String)

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("agentic", Context.MODE_PRIVATE)

    val accounts: MutableList<Account> = mutableListOf()
    val prompts: MutableList<SavedPrompt> = mutableListOf()

    /** Active account id per agent. */
    private val activeIds = mutableMapOf<Service, String>()
    /** Agents chosen to receive the shared prompt. */
    private val recipients = mutableSetOf<Service>()

    init {
        readAccounts()
        readPrompts()
        if (!prefs.contains("accounts")) {
            // First run, same seed as before. Gemini and Flow start as empty agents.
            listOf(Service.MUSE, Service.CHATGPT, Service.CLAUDE).forEach { service ->
                val account = Account(UUID.randomUUID().toString(), service.label + " 1", service, true)
                accounts.add(account)
                activeIds[service] = account.id
                recipients.add(service)
            }
            save()
        }
        if (prefs.contains("agents")) readAgents() else migrateAgents()
        // Repair any stale pointers without touching account ids.
        Service.values().forEach { service ->
            val mine = accountsOf(service)
            if (mine.none { it.id == activeIds[service] }) {
                val first = mine.firstOrNull()
                if (first == null) activeIds.remove(service) else activeIds[service] = first.id
            }
            if (mine.isEmpty()) recipients.remove(service)
        }
        save()
    }

    private fun readAccounts() {
        val array = JSONArray(prefs.getString("accounts", "[]"))
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val service = runCatching { Service.valueOf(item.getString("service")) }.getOrNull() ?: continue
            val id = item.optString("id")
            if (id.isBlank() || accounts.any { it.id == id }) continue
            accounts.add(Account(id, item.optString("name", service.label), service, item.optBoolean("inGrid")))
        }
    }

    private fun readPrompts() {
        val array = JSONArray(prefs.getString("prompts", "[]"))
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            prompts.add(SavedPrompt(item.optString("id", UUID.randomUUID().toString()), item.optString("text")))
        }
    }

    private fun readAgents() {
        val root = JSONObject(prefs.getString("agents", "{}"))
        Service.values().forEach { service ->
            val item = root.optJSONObject(service.name) ?: return@forEach
            item.optString("active").takeIf { it.isNotBlank() }?.let { activeIds[service] = it }
            if (item.optBoolean("recipient")) recipients.add(service)
        }
    }

    /** Old data had only accounts with inGrid flags. Ids and names are untouched. */
    private fun migrateAgents() {
        Service.values().forEach { service ->
            val mine = accountsOf(service)
            val active = mine.firstOrNull { it.inGrid } ?: mine.firstOrNull()
            if (active != null) activeIds[service] = active.id
            if (mine.any { it.inGrid }) recipients.add(service)
        }
    }

    fun accountsOf(service: Service) = accounts.filter { it.service == service }

    fun activeAccount(service: Service): Account? =
        accounts.firstOrNull { it.id == activeIds[service] } ?: accountsOf(service).firstOrNull()

    fun isRecipient(service: Service) = service in recipients

    /** The agent whose bar is open in the accordion, remembered between visits. */
    var openService: Service?
        get() = runCatching { Service.valueOf(prefs.getString("openService", "") ?: "") }.getOrNull()
        set(value) { prefs.edit().putString("openService", value?.name ?: "").apply() }

    fun setActive(account: Account) {
        activeIds[account.service] = account.id
        save()
    }

    fun setRecipient(service: Service, on: Boolean) {
        if (on && accountsOf(service).isNotEmpty()) recipients.add(service) else recipients.remove(service)
        save()
    }

    fun add(name: String, service: Service, makeActive: Boolean = true): Account {
        val account = Account(UUID.randomUUID().toString(), name, service, false)
        accounts.add(account)
        if (makeActive || activeIds[service] == null) activeIds[service] = account.id
        recipients.add(service)
        save()
        return account
    }

    fun update(account: Account) {
        val i = accounts.indexOfFirst { it.id == account.id }
        if (i >= 0) accounts[i] = account
        save()
    }

    /** Removes the account record only; the caller wipes its profile. */
    fun remove(account: Account) {
        accounts.removeAll { it.id == account.id }
        if (activeIds[account.service] == account.id) {
            val next = accountsOf(account.service).firstOrNull()
            if (next == null) {
                activeIds.remove(account.service)
                recipients.remove(account.service)
            } else {
                activeIds[account.service] = next.id
            }
        }
        save()
    }

    fun nextAccountName(service: Service): String {
        var number = accountsOf(service).size + 1
        while (accountsOf(service).any { it.name == "${service.label} $number" }) number++
        return "${service.label} $number"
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
            // inGrid mirrors active+recipient so an older build still shows sensibly.
            val inGrid = it.id == activeIds[it.service] && it.service in recipients
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("service", it.service.name).put("inGrid", inGrid))
        }
        val p = JSONArray()
        prompts.forEach { p.put(JSONObject().put("id", it.id).put("text", it.text)) }
        val agents = JSONObject()
        Service.values().forEach { service ->
            agents.put(
                service.name,
                JSONObject()
                    .put("active", activeIds[service] ?: "")
                    .put("recipient", service in recipients)
            )
        }
        prefs.edit()
            .putString("accounts", a.toString())
            .putString("prompts", p.toString())
            .putString("agents", agents.toString())
            .apply()
    }
}
