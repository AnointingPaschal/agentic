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
data class Account(
    val id: String, val name: String, val service: Service, val inGrid: Boolean,
    /** Shared Google sign-in profile id, or "" for this account's own profile. */
    val profileId: String = "",
)

/** A saved Google sign-in: one WebView profile signed in once, served to any grid account. */
data class GoogleIdentity(val id: String, val label: String)
data class SavedPrompt(val id: String, val text: String)

/** An agent's brain: who it is and how it should work. Shared by all its accounts. */
data class Brain(val name: String, val role: String, val instructions: String)

enum class MemoryKind { PROMPT, REPLY }

/** One remembered prompt (filled from Agentic) or reply the user chose to save. */
data class MemoryEntry(
    val id: String,
    val kind: MemoryKind,
    val text: String,
    val createdAt: Long,
    val accountName: String,
)

const val DEFAULT_GOOGLE_WEB_CLIENT_ID =
    "223532457704-doq6fruogamtjp19g1ssgh0t3cgi53rl.apps.googleusercontent.com"

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("agentic", Context.MODE_PRIVATE)

    val accounts: MutableList<Account> = mutableListOf()
    val prompts: MutableList<SavedPrompt> = mutableListOf()
    val googleIdentities: MutableList<GoogleIdentity> = mutableListOf()

    /** Active account id per agent. */
    private val activeIds = mutableMapOf<Service, String>()
    /** Agents chosen to receive the shared prompt. */
    private val recipients = mutableSetOf<Service>()
    private val recipientAccountIds = mutableSetOf<String>()
    private val brains = mutableMapOf<Service, Brain>()
    private val memories = mutableMapOf<Service, MutableList<MemoryEntry>>()

    init {
        readAccounts()
        readPrompts()
        readGoogleIdentities()
        readBrains()
        readMemories()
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
        if (prefs.contains("recipientAccounts")) {
            recipientAccountIds.addAll(prefs.getStringSet("recipientAccounts", emptySet()) ?: emptySet())
            recipientAccountIds.retainAll(accounts.map { it.id }.toSet())
        } else {
            // Migrate agent-level recipients to their active accounts.
            recipients.forEach { service -> activeAccount(service)?.let { recipientAccountIds.add(it.id) } }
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
            accounts.add(Account(id, item.optString("name", service.label), service, item.optBoolean("inGrid"), item.optString("profileId")))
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

    fun isRecipientAccount(account: Account) = account.id in recipientAccountIds

    fun recipientAccounts(): List<Account> = accounts.filter { it.id in recipientAccountIds }

    fun setRecipientAccount(account: Account, on: Boolean) {
        if (on) {
            recipientAccountIds.add(account.id)
            recipients.add(account.service)
        } else {
            recipientAccountIds.remove(account.id)
            if (accountsOf(account.service).none { it.id in recipientAccountIds }) {
                recipients.remove(account.service)
            }
        }
        save()
    }

    /** The focused agent (full-screen pane), or null for the grid. */
    /** Worker mode: false = fill only (user taps send in each chat),
     *  true = fill + send after the user taps the shared prompt button. */
    /** "direct" (your connection) or "proxy" (Oracle US exit). */
    /** Hide the site's own chat textbox (our prompt box replaces it). */
    fun hideSiteBox(service: Service): Boolean =
        prefs.getBoolean("hideSiteBox_" + service.name, false)

    fun setHideSiteBox(service: Service, hide: Boolean) {
        prefs.edit().putBoolean("hideSiteBox_" + service.name, hide).apply()
    }

    /** Google OAuth Web client ID (server client) for Sign in with Google. */
    var googleProfileEmail: String
        get() = prefs.getString("googleProfileEmail", "") ?: ""
        set(value) { prefs.edit().putString("googleProfileEmail", value).apply() }
    var googleProfileName: String
        get() = prefs.getString("googleProfileName", "") ?: ""
        set(value) { prefs.edit().putString("googleProfileName", value).apply() }

    var backendToken: String
        get() = prefs.getString("backendToken", "") ?: ""
        set(value) { prefs.edit().putString("backendToken", value).apply() }

    var googleWebClientId: String
        get() = prefs.getString("googleWebClientId", "")?.takeIf { it.isNotBlank() } ?: DEFAULT_GOOGLE_WEB_CLIENT_ID
        set(value) { prefs.edit().putString("googleWebClientId", value.trim()).apply() }

    /** Entire app always runs on proxy: every agent, active or not. */
    var proxyMode: String
        get() = "proxy"
        set(value) { prefs.edit().putString("proxyMode", "proxy").apply() }

    var workerSend: Boolean
        get() = prefs.getBoolean("workerSend", false)
        set(value) { prefs.edit().putBoolean("workerSend", value).apply() }

    /** Grid columns: 1 large vertical pane, or 2 side by side. */
    var gridColumns: Int
        get() = prefs.getInt("gridColumns", 2).coerceIn(1, 2)
        set(value) { prefs.edit().putInt("gridColumns", value.coerceIn(1, 2)).apply() }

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
        recipientAccountIds.add(account.id)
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
        recipientAccountIds.remove(account.id)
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

    private fun readGoogleIdentities() {
        val array = JSONArray(prefs.getString("googleIdentities", "[]"))
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isNotBlank()) googleIdentities.add(GoogleIdentity(id, item.optString("label", "Google account")))
        }
    }

    fun addGoogleIdentity(label: String): GoogleIdentity {
        val identity = GoogleIdentity("google-" + UUID.randomUUID().toString(), label)
        googleIdentities.add(identity)
        save()
        return identity
    }

    fun googleIdentity(id: String): GoogleIdentity? = googleIdentities.firstOrNull { it.id == id }

    fun nextAccountName(service: Service): String {
        var number = accountsOf(service).size + 1
        while (accountsOf(service).any { it.name == "${service.label} $number" }) number++
        return "${service.label} $number"
    }

    fun addPrompt(text: String) {
        prompts.add(0, SavedPrompt(UUID.randomUUID().toString(), text))
        save()
    }

    // ---------- Brain and memory (on this phone, separate per agent) ----------

    private fun readBrains() {
        val root = JSONObject(prefs.getString("brains", "{}"))
        Service.values().forEach { service ->
            val item = root.optJSONObject(service.name) ?: return@forEach
            brains[service] = Brain(
                item.optString("name", service.label),
                item.optString("role"),
                item.optString("instructions"),
            )
        }
    }

    private fun readMemories() {
        val root = JSONObject(prefs.getString("memories", "{}"))
        Service.values().forEach { service ->
            val array = root.optJSONArray(service.name) ?: return@forEach
            val list = mutableListOf<MemoryEntry>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val kind = runCatching { MemoryKind.valueOf(item.optString("kind")) }.getOrNull() ?: continue
                list.add(
                    MemoryEntry(
                        item.optString("id", UUID.randomUUID().toString()),
                        kind,
                        item.optString("text"),
                        item.optLong("at"),
                        item.optString("account"),
                    )
                )
            }
            memories[service] = list
        }
    }

    fun brain(service: Service): Brain = brains[service] ?: Brain(service.label, "", "")

    fun saveBrain(service: Service, brain: Brain) {
        brains[service] = brain
        save()
    }

    /** Newest first. */
    fun memory(service: Service): List<MemoryEntry> = memories[service]?.toList() ?: emptyList()

    fun addMemory(service: Service, kind: MemoryKind, text: String, accountName: String) {
        val clean = text.trim().take(20000)
        if (clean.isBlank()) return
        val list = memories.getOrPut(service) { mutableListOf() }
        // Filling the same prompt again should not pile up duplicates.
        if (list.firstOrNull()?.let { it.kind == kind && it.text == clean } == true) return
        list.add(0, MemoryEntry(UUID.randomUUID().toString(), kind, clean, System.currentTimeMillis(), accountName))
        while (list.size > 500) list.removeAt(list.lastIndex)
        save()
    }

    fun updateMemory(service: Service, entry: MemoryEntry) {
        val list = memories[service] ?: return
        val i = list.indexOfFirst { it.id == entry.id }
        if (i >= 0) list[i] = entry.copy(text = entry.text.trim().take(20000))
        save()
    }

    fun deleteMemory(service: Service, id: String) {
        memories[service]?.removeAll { it.id == id }
        save()
    }

    fun clearMemory(service: Service) {
        memories.remove(service)
        save()
    }

    fun hasBrainOrMemory(service: Service): Boolean {
        val brain = brain(service)
        return brain.role.isNotBlank() || brain.instructions.isNotBlank() || memory(service).isNotEmpty()
    }

    private fun shorten(text: String, limit: Int): String {
        val flat = text.trim()
        return if (flat.length <= limit) flat else flat.take(limit).trimEnd() + "…"
    }

    /**
     * The "Continue here" text: brain instructions, a short summary of memory
     * (the most recent prompts and saved replies, shortened), and where we
     * stopped. It is filled into the chat for the user to review and send.
     */
    fun continueText(service: Service): String {
        val brain = brain(service)
        val entries = memory(service)
        val prompts = entries.filter { it.kind == MemoryKind.PROMPT }.take(5)
        val replies = entries.filter { it.kind == MemoryKind.REPLY }.take(3)
        val latest = entries.firstOrNull()
        val out = StringBuilder()
        out.append("Continue as ").append(brain.name.ifBlank { service.label }).append(".")
        if (brain.role.isNotBlank()) out.append("\nRole: ").append(brain.role.trim())
        if (brain.instructions.isNotBlank()) {
            out.append("\n\nInstructions:\n").append(shorten(brain.instructions, 2000))
        }
        if (prompts.isNotEmpty() || replies.isNotEmpty()) {
            out.append("\n\nShort summary of what we have done so far:")
            prompts.reversed().forEach { out.append("\n- I asked: ").append(shorten(it.text, 280)) }
            replies.reversed().forEach { out.append("\n- You replied: ").append(shorten(it.text, 280)) }
        }
        if (latest != null) {
            out.append("\n\nWhere we stopped: ")
            out.append(if (latest.kind == MemoryKind.PROMPT) "my last prompt was: " else "your last saved reply was: ")
            out.append(shorten(latest.text, 500))
        }
        out.append("\n\nPlease continue from there.")
        return out.toString().take(6000)
    }

    /** Full brain + memory as plain text, for export/share. */
    fun exportText(service: Service): String {
        val brain = brain(service)
        val out = StringBuilder()
        out.append(service.label).append(" brain and memory\n")
        out.append("Name: ").append(brain.name).append("\n")
        if (brain.role.isNotBlank()) out.append("Role: ").append(brain.role).append("\n")
        if (brain.instructions.isNotBlank()) out.append("\nInstructions:\n").append(brain.instructions).append("\n")
        out.append("\nMemory (oldest first):\n")
        val entries = memory(service).reversed()
        if (entries.isEmpty()) out.append("(nothing saved yet)\n")
        entries.forEach { entry ->
            val whenText = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.UK)
                .format(java.util.Date(entry.createdAt))
            out.append("\n[").append(whenText).append("] ")
                .append(if (entry.kind == MemoryKind.PROMPT) "Prompt" else "Saved reply")
            if (entry.accountName.isNotBlank()) out.append(" (").append(entry.accountName).append(")")
            out.append("\n").append(entry.text).append("\n")
        }
        return out.toString()
    }

    /**
     * Brain packet: the first Worker job to an account (or after the brain
     * changes) carries instructions + memory summary + the prompt, so every
     * account of the agent stays consistent. Later jobs send the prompt only.
     */
    private fun brainPacketHash(service: Service): Int {
        val brain = brain(service)
        val latest = memory(service).firstOrNull()
        return listOf(brain.name, brain.role, brain.instructions, latest?.id ?: "", memory(service).size.toString())
            .joinToString("|").hashCode()
    }

    fun needsBrainPacket(account: Account): Boolean =
        hasBrainOrMemory(account.service) &&
            prefs.getInt("brainPacket_" + account.id, 0) != brainPacketHash(account.service)

    fun markBrainPacket(account: Account) {
        prefs.edit().putInt("brainPacket_" + account.id, brainPacketHash(account.service)).apply()
    }

    fun brainPacketText(account: Account, prompt: String): String =
        if (needsBrainPacket(account)) continueText(account.service) + "\n\nNew task:\n" + prompt
        else prompt

    /** Profiles of deleted accounts that still need wiping. */
    var pendingWipe: Set<String>
        get() = prefs.getStringSet("wipe", emptySet())!!.toSet()
        set(value) { prefs.edit().putStringSet("wipe", value).apply() }

    fun save() {
        val a = JSONArray()
        accounts.forEach {
            // inGrid mirrors active+recipient so an older build still shows sensibly.
            val inGrid = it.id in recipientAccountIds
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("service", it.service.name).put("inGrid", inGrid).put("profileId", it.profileId))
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
        val brainJson = JSONObject()
        brains.forEach { (service, brain) ->
            brainJson.put(
                service.name,
                JSONObject().put("name", brain.name).put("role", brain.role).put("instructions", brain.instructions)
            )
        }
        val memoryJson = JSONObject()
        memories.forEach { (service, list) ->
            val array = JSONArray()
            list.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("kind", entry.kind.name)
                        .put("text", entry.text)
                        .put("at", entry.createdAt)
                        .put("account", entry.accountName)
                )
            }
            memoryJson.put(service.name, array)
        }
        val g = JSONArray()
        googleIdentities.forEach { g.put(JSONObject().put("id", it.id).put("label", it.label)) }
        prefs.edit()
            .putString("accounts", a.toString())
            .putString("googleIdentities", g.toString())
            .putString("prompts", p.toString())
            .putString("agents", agents.toString())
            .putStringSet("recipientAccounts", recipientAccountIds.toSet())
            .putString("brains", brainJson.toString())
            .putString("memories", memoryJson.toString())
            .apply()
    }
}
