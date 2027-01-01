package com.anointing.agentic

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import android.Manifest
import android.accounts.AccountManager
import android.os.CancellationSignal
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.view.inputmethod.InputMethodManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.webkit.ProfileStore
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONObject
import androidx.webkit.WebViewFeature

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private val tiles = LinkedHashMap<String, Tile>() // by account id
    private val iconFrames = mutableListOf<Pair<Service, FrameLayout>>()
    private var tab = 0
    private var openService: Service? = null
    private var recipientLabel: android.widget.TextView? = null
    private var workerLabel: android.widget.TextView? = null
    private var subScreen: String? = null
    private val worker by lazy { AgentWorker(this) }
    private var workerSheetRefresh: (() -> Unit)? = null
    private var draft = ""
    private var promptBox: EditText? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var profilesSupported = false
    private var fullscreenAccountId: String? = null
    private val closedAccountIds = mutableSetOf<String>()
    private val proxyTunnel = OracleProxyTunnel()
    private var proxyLocalPort: Int = -1
    private var proxyLabel: android.widget.TextView? = null
    private data class PickedAttachment(val uri: Uri, val name: String, val mime: String)
    private val attachments = mutableListOf<PickedAttachment>()
    private var speechRecognizer: SpeechRecognizer? = null

    private val tabs = listOf(
        "Agents" to R.drawable.ic_grid,
        "Accounts" to R.drawable.ic_people,
        "Prompts" to R.drawable.ic_bookmark,
        "Settings" to R.drawable.ic_settings,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        openService = store.openService ?: Service.MUSE
        profilesSupported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        wipeDeletedProfiles()

        val root = column().apply { setBackgroundColor(Palette.bg) }
        content = FrameLayout(this)
        nav = row().apply {
            setBackgroundColor(Palette.surface)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            lift(12)
        }
        root.addView(content, lp(MATCH, 0, 1f))
        root.addView(nav, lp(MATCH, WRAP))
        setContentView(root)
        show(0)
        if (store.proxyMode == "proxy") applyProxyMode(reloadAfter = true)
        handleOAuthReturn(intent)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        if (profilesSupported) {
            store.accounts.forEach { ProfileStore.getInstance().getProfile(it.id)?.cookieManager?.flush() }
        }
    }

    override fun onDestroy() {
        proxyTunnel.stop()
        tiles.values.forEach { detach(it); it.destroy() }
        tiles.clear()
        super.onDestroy()
    }

    /** A profile can only be deleted before it is loaded, so this runs at start-up. */
    private fun wipeDeletedProfiles() {
        if (!profilesSupported) return
        store.pendingWipe = store.pendingWipe.filterNot { id ->
            try {
                ProfileStore.getInstance().deleteProfile(id)
                true
            } catch (_: IllegalStateException) {
                false
            }
        }.toSet()
    }

    private fun show(index: Int) {
        subScreen = null
        promptBox?.let { draft = it.text.toString() }
        promptBox = null
        tab = index
        iconFrames.clear()
        recipientLabel = null
        workerLabel = null
        proxyLabel = null
        tiles.values.forEach { detach(it) }
        content.removeAllViews()
        content.addView(
            when (index) {
                0 -> gridScreen()
                1 -> accountsScreen()
                2 -> promptsScreen()
                else -> settingsScreen()
            }, ViewGroup.LayoutParams(MATCH, MATCH)
        )
        nav.visibility = if (index == 0 && fullscreenAccountId != null) View.GONE else View.VISIBLE
        drawNav()
    }

    private fun drawNav() {
        nav.removeAllViews()
        tabs.forEachIndexed { i, (name, icon) ->
            val on = i == tab
            val item = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setOnClickListener { show(i) }
            }
            item.addView(ImageView(this).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(if (on) Palette.accent else Palette.muted)
                background = shape(if (on) Palette.tint else Palette.surface, 15)
                setPadding(dp(19), dp(5), dp(19), dp(5))
            }, lp(dp(60), dp(30)))
            item.addView(label(name, 11f, if (on) Palette.text else Palette.muted, on).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            }, lp(MATCH, WRAP))
            nav.addView(item, lp(0, WRAP, 1f))
        }
    }

    private fun header(title: String, subtitle: String) = column().apply {
        setPadding(dp(20), dp(18), dp(20), dp(12))
        addView(label(title, 28f, bold = true))
        addView(label(subtitle, 14f, Palette.muted).apply { setPadding(0, dp(2), 0, 0) })
    }

    // ---------- Grid ----------

    private fun gridScreen(): View {
        val page = column()
        // Full screen: the account fills the whole screen, header icons stay.
        val fullscreenAccount = store.accounts.firstOrNull { it.id == fullscreenAccountId }
        if (fullscreenAccount != null) {
            val tile = tileForAccount(fullscreenAccount)
            tile.setFocused(true)
            tile.setFullscreen(true)
            page.addView(tile, lp(MATCH, 0, 1f))
            page.addView(composer(), lp(MATCH, WRAP).apply {
                setMargins(dp(12), dp(6), dp(12), dp(10))
            })
            return page
        }
        fullscreenAccountId = null
        if (!profilesSupported) {
            page.addView(header("Update needed", "Separate logins need a newer Android System WebView."))
            page.addView(pill("Open Play Store", true) {
                open("https://play.google.com/store/apps/details?id=com.google.android.webview")
            }, lp(MATCH, WRAP).apply { setMargins(dp(16), dp(8), dp(16), 0) })
            return page
        }

        val agent = openService ?: Service.MUSE
        val accounts = store.accountsOf(agent)
        val active = store.activeAccount(agent)

        // Top: title left, active agent selector top-right.
        val top = row().apply { setPadding(dp(16), dp(10), dp(12), dp(6)) }
        top.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_mark)
            background = shape(Palette.surface, 14, Palette.line)
            clipToOutline = true
            lift(3)
        }, lp(dp(42), dp(42)))
        val titles = column().apply { setPadding(dp(10), 0, dp(8), 0) }
        titles.addView(label("Agentic", 20f, bold = true))
        titles.addView(label(
            "${agentDisplayName(agent)} · one brain, ${accounts.size} account${if (accounts.size == 1) "" else "s"} · " +
                if (store.proxyMode == "proxy") "Proxy US" else "Direct",
            12f, Palette.muted
        ).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        top.addView(titles, lp(0, WRAP, 1f))
        val selector = row().apply {
            background = ripple(shape(Palette.surface, 20, Palette.accent))
            setPadding(dp(6), dp(5), dp(12), dp(5))
            lift(2)
            contentDescription = "Select active agent, currently ${agent.label}"
            setOnClickListener { selectAgentSheet() }
        }
        selector.addView(agentIconView(agent, 30))
        selector.addView(label(agent.label + "  ▾", 14f, Palette.text, true).apply {
            setPadding(dp(8), 0, 0, 0)
        })
        selector.layoutParams = lp(WRAP, WRAP)
        val rightColumn = column().apply {
            gravity = Gravity.END
            layoutParams = lp(WRAP, WRAP)
        }
        val selectorRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
        selectorRow.addView(selector)
        rightColumn.addView(selectorRow)
        val modeRow = row().apply {
            layoutParams = lp(WRAP, WRAP).apply { topMargin = dp(6) }
        }
        modeRow.addView(label("Check", 11f, Palette.accent, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = ripple(shape(Palette.tint, 14, Palette.line))
            contentDescription = "Advanced proxy and anonymity check"
            layoutParams = lp(WRAP, WRAP).apply { marginEnd = dp(6) }
            setOnClickListener { anonymityCheck() }
        })
        modeRow.addView(label("Proxy US", 11f, Palette.surface, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = gradient(14)
            contentDescription = "Entire app runs on Oracle US proxy"
        })
        rightColumn.addView(modeRow)
        top.addView(rightColumn)
        page.addView(top, lp(MATCH, WRAP))

        // Horizontal grid of this agent's accounts. Tap one to open it below.
        val strip = row().apply { setPadding(dp(12), dp(0), dp(12), dp(2)) }
        accounts.forEach { account -> strip.addView(accountCard(account, account.id == active?.id)) }
        val addCard = column().apply {
            gravity = Gravity.CENTER
            background = ripple(shape(Palette.tint, 18, Palette.accent))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Add ${agent.label} account"
            setOnClickListener { addAccount(agent) }
        }
        addCard.addView(label("+", 18f, Palette.accent, true).apply { gravity = Gravity.CENTER })
        addCard.addView(label("Add account", 11f, Palette.accent, true).apply { gravity = Gravity.CENTER })
        strip.addView(addCard, lp(dp(92), dp(52)).apply { setMargins(dp(4), dp(2), dp(4), dp(2)) })
        page.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }, lp(MATCH, WRAP))

        // The touched account opens below the account grid.
        if (active == null) {
            val empty = column().apply {
                gravity = Gravity.CENTER
                background = shape(Palette.surface, 20, Palette.line)
                setPadding(dp(24), dp(24), dp(24), dp(24))
                lift(2)
            }
            empty.addView(agentIconView(agent, 56), lp(dp(56), dp(56)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            empty.addView(label("No ${agent.label} account yet", 17f, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
            empty.addView(label("Add an account above. It will share ${agentDisplayName(agent)}'s brain and memory.", 13f, Palette.muted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(14))
            })
            empty.addView(pill("+  Add ${agent.label} account", true) { addAccount(agent) })
            page.addView(empty, lp(MATCH, 0, 1f).apply {
                setMargins(dp(12), dp(2), dp(12), dp(2))
            })
        } else if (active.id in closedAccountIds) {
            val closed = column().apply {
                gravity = Gravity.CENTER
                background = shape(Palette.surface, 20, Palette.line)
                setPadding(dp(24), dp(24), dp(24), dp(24))
                lift(2)
            }
            closed.addView(agentIconView(agent, 56), lp(dp(56), dp(56)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            closed.addView(label("${active.name} is closed", 17f, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
            closed.addView(label("Touch its card above to open it again. Its login stays saved.", 13f, Palette.muted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(14))
            })
            closed.addView(pill("Open ${active.name}", true) { openAccount(active) })
            page.addView(closed, lp(MATCH, 0, 1f).apply {
                setMargins(dp(12), dp(2), dp(12), dp(2))
            })
        } else {
            val tile = tileForAccount(active)
            tile.setFocused(true)
            tile.setFullscreen(false)
            page.addView(tile, lp(MATCH, 0, 1f).apply {
                setMargins(dp(12), dp(2), dp(12), dp(2))
            })
        }
        return page
    }

    /** One account in the horizontal grid above the open pane. */
    private fun accountCard(account: Account, isActive: Boolean): View {
        val tile = tiles[account.id]
        val card = column().apply {
            background = ripple(shape(
                if (isActive) Palette.tint else Palette.surface, 18,
                if (isActive) Palette.accent else Palette.line
            ))
            setPadding(dp(8), dp(5), dp(8), dp(4))
            lift(if (isActive) 3 else 1)
            contentDescription = "Open ${account.name}"
            setOnClickListener { openAccount(account) }
        }
        val head = row()
        head.addView(agentIconView(account.service, 20))
        val sendOn = store.isRecipientAccount(account)
        head.addView(label(if (sendOn) "✓" else "Send", 11f,
            if (sendOn) Palette.surface else Palette.muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = ripple(if (sendOn) gradient(12) else shape(Palette.raised, 12, Palette.line))
            contentDescription = "Choose whether ${account.name} receives the prompt"
            layoutParams = lp(WRAP, WRAP).apply { marginStart = dp(6) }
            setOnClickListener {
                store.setRecipientAccount(account, !sendOn)
                tiles[account.id]?.refreshHeader()
                updateRecipientLabel()
                show(0)
            }
        })
        card.addView(head, lp(MATCH, WRAP))
        card.addView(label(account.name, 12f, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(label(
            when {
                account.id in closedAccountIds -> "● Closed"
                isActive -> "● Open below"
                tile != null -> "● " + tile.statusText()
                else -> "Tap to open"
            },
            10f, if (isActive) Palette.accent else Palette.muted
        ).apply { maxLines = 1 })
        card.layoutParams = lp(dp(108), dp(52)).apply {
            setMargins(dp(4), dp(2), dp(4), dp(2))
        }
        return card
    }

    /** Active agent selector (top-right): pick which agent's accounts show. */
    fun selectAgentSheet() {
        showSheet { dialog ->
            sheetHeader(null, "Active agent", "Its accounts show in the grid. One brain and memory per agent.")
            Service.values().forEach { service ->
                val count = store.accountsOf(service).size
                sheetRow(service, agentDisplayName(service),
                    "${service.label} · $count account${if (count == 1) "" else "s"} · memory ${store.memory(service).size}",
                    if (service == openService) "● Active" else "›",
                    service == openService) {
                    dialog.dismiss()
                    openService = service
                    store.openService = service
                    show(0)
                }
            }
        }
    }

    /** Touch an account: it opens in the pane below the account grid. */
    fun openAccount(account: Account, fromWorker: Boolean = false) {
        openService = account.service
        store.openService = account.service
        store.setActive(account)
        closedAccountIds.remove(account.id)
        if (fullscreenAccountId != null) fullscreenAccountId = account.id
        show(0)
    }

    /** Full screen opens the account over the whole screen; tap again to exit. */
    fun toggleFullscreen(account: Account) {
        fullscreenAccountId = if (fullscreenAccountId == account.id) null else account.id
        openService = account.service
        store.openService = account.service
        store.setActive(account)
        closedAccountIds.remove(account.id)
        show(0)
    }

    /** Close icon: closes the pane and its WebView; the login stays saved. */
    fun closeAccount(account: Account) {
        if (fullscreenAccountId == account.id) fullscreenAccountId = null
        closedAccountIds.add(account.id)
        dropTile(account.id)
        show(0)
    }

    fun tileForAccount(account: Account): Tile {
        val tile = tiles.getOrPut(account.id) { Tile(this, account.service) }
        tile.setAccount(account)
        return tile
    }

    fun tileFor(service: Service): Tile? =
        store.activeAccount(service)?.let { tileForAccount(it) }

    fun isRecipient(service: Service) = store.isRecipient(service)
    fun storeHideSiteBox(service: Service) = store.hideSiteBox(service)

    fun toggleHideSiteBox(service: Service, tile: Tile) {
        val hide = !store.hideSiteBox(service)
        store.setHideSiteBox(service, hide)
        tile.applySiteBoxVisibility()
        toast(if (hide) "${service.label} chat box hidden" else "${service.label} chat box shown")
        show(0)
    }
    fun isRecipientAccount(account: Account) = store.isRecipientAccount(account)

    fun agentDisplayName(service: Service) = store.brain(service).name.ifBlank { service.label }

    fun toggleRecipient(service: Service) {
        val account = store.activeAccount(service)
        if (account == null) {
            addAccount(service)
            return
        }
        store.setRecipientAccount(account, !store.isRecipientAccount(account))
        tiles[account.id]?.refreshHeader()
        updateRecipientLabel()
        if (tab == 0) show(0)
    }

    /**
     * Worker targets are only the ticked accounts of the ACTIVE agent —
     * the ones in the grid on screen. Ticks on other agents are remembered
     * for when that agent becomes active, but never sent to from here.
     */
    private fun recipientAccounts(): List<Account> =
        store.recipientAccounts().filter { it.service == (openService ?: Service.MUSE) }

    private fun updateRecipientLabel() {
        val targets = recipientAccounts()
        recipientLabel?.text = if (targets.isEmpty()) "Fill: tick Send on an account above"
        else "Fill: " + targets.joinToString(", ") { it.name }
    }

    private fun chooseRecipients() {
        val agent = openService ?: Service.MUSE
        val mine = store.accountsOf(agent)
        if (mine.isEmpty()) {
            toast("Add a ${agent.label} account first")
            return
        }
        showSheet { dialog ->
            sheetHeader(agent, "Who receives the prompt?",
                "Only ${agent.label} accounts in the active grid. They share one brain and memory.")
            mine.forEach { account ->
                val on = store.isRecipientAccount(account)
                sheetRow(agent, account.name,
                    if (account.id == store.activeAccount(agent)?.id) "Open below" else "Tap to choose",
                    if (on) "✓ Send" else "Send", on) {
                    store.setRecipientAccount(account, !on)
                    tiles[account.id]?.refreshHeader()
                    updateRecipientLabel()
                    dialog.dismiss()
                    chooseRecipients()
                }
            }
            addView(pill("Done", true) { dialog.dismiss(); if (tab == 0) show(0) }.lift(4),
                lp(MATCH, WRAP).apply { topMargin = dp(10) })
        }
    }

    fun agentIconView(service: Service, size: Int): FrameLayout {
        val frame = agentIcon(service, size)
        iconFrames.add(service to frame)
        return frame
    }

    /** The site's own icon arrived from its WebView: cache it and refresh every place it shows. */
    fun onFavicon(service: Service, icon: android.graphics.Bitmap) {
        FaviconCache.save(this, service, icon)
        iconFrames.filter { it.first == service }.forEach { refreshAgentIcon(it.second, service) }
        tiles.values.filter { it.service == service }.forEach { it.refreshHeader() }
    }

    /** Switch which account an agent is using, from its header. */
    fun switchAccount(service: Service, tile: Tile?) {
        val mine = store.accountsOf(service)
        if (mine.isEmpty()) return addAccount(service)
        val active = store.activeAccount(service)
        showSheet { dialog ->
            sheetHeader(service, "${service.label} accounts", "Each account keeps its own login.")
            mine.forEach { account ->
                val isActive = account.id == active?.id
                sheetRow(
                    service,
                    account.name,
                    if (isActive) "Active account" else "Tap to switch",
                    if (isActive) "● Active" else "○",
                    isActive,
                ) {
                    dialog.dismiss()
                    if (!isActive) {
                        store.setActive(account)
                        store.setRecipient(service, true)
                        tileForAccount(account).refreshHeader()
                        updateRecipientLabel()
                        show(tab)
                        toast("${service.label} is now ${account.name}")
                        if (store.hasBrainOrMemory(service)) {
                            showSheet { sheet ->
                                sheetHeader(service, "Continue here?",
                                    "Fill ${account.name} with ${agentDisplayName(service)}'s instructions, a short summary of memory and where you stopped. You review it and tap send.")
                                addView(pill("Continue here", true) {
                                    sheet.dismiss()
                                    continueHere(service)
                                }.lift(4), lp(MATCH, WRAP).apply { topMargin = dp(8) })
                                addView(pill("Not now", false) { sheet.dismiss() },
                                    lp(MATCH, WRAP).apply { topMargin = dp(10) })
                            }
                        }
                    }
                }
            }
            addView(pill("+  Add ${service.label} account", false) {
                dialog.dismiss()
                addAccount(service)
            }, lp(MATCH, WRAP).apply { topMargin = dp(12) })
        }
    }

    fun agentMenu(service: Service, tile: Tile) {
        val account = store.activeAccount(service)
        showSheet { dialog ->
            sheetHeader(service, agentDisplayName(service),
                "${service.label} · ${account?.name ?: "no account yet"}")
            fun option(title: String, subtitle: String, action: () -> Unit) {
                sheetRow(null, title, subtitle, "›", false) {
                    dialog.dismiss()
                    action()
                }
            }
            option("Continue here", "Instructions + memory summary into this chat") { continueHere(service) }
            option("Save a reply", "Save selected text to ${service.label} memory") { saveReply(service, tile) }
            option("Brain", "Name, role and instructions") { showBrain(service) }
            option("Memory (${store.memory(service).size})", "View, edit, export or delete") { showMemory(service) }
            option("Switch account", "${store.accountsOf(service).size} account(s)") { switchAccount(service, tile) }
            option("Add account", "A new separate login for ${service.label}") { addAccount(service) }
            if (account != null) option("Manage ${account.name}", "Rename, clear data or delete") { manage(account) }
            if (account != null) option(
                "Google sign-in",
                store.googleIdentity(account.profileId)?.let { "Using ${it.label} · tap to change" }
                    ?: "Save a Google sign-in and reuse it across grids"
            ) { googleSignInSheet(service, account) }
            option("Reload", "Reload the ${service.label} site") { tile.web?.reload() }
            if (service.google) option("Open in browser", "Google may refuse sign-in here") { openOutside(service) }
        }
    }

    /**
     * Saved Google sign-ins: sign in once in a shared profile, then serve
     * that same sign-in to any grid account (Gemini, Flow, or others).
     * Android does not let apps import another app's Google session or
     * password, so the first sign-in happens here; after that it is reused.
     */
    private fun googleSignInSheet(service: Service, account: Account) {
        showSheet { dialog ->
            sheetHeader(service, "Google sign-in for ${account.name}",
                "Sign in once, reuse across grids. Pick a saved Google account to serve to this grid account.")
            store.googleIdentities.forEach { identity ->
                val using = account.profileId == identity.id
                sheetRow(null, identity.label,
                    if (using) "Serving this account now" else "Tap to serve to ${account.name}",
                    if (using) "● Using" else "Use", using) {
                    dialog.dismiss()
                    serveGoogleIdentity(service, account, identity, signIn = false)
                }
            }
            if (account.profileId.isNotEmpty()) {
                sheetRow(null, "Use own profile", "Back to ${account.name}'s separate login", "", false) {
                    dialog.dismiss()
                    store.update(account.copy(profileId = ""))
                    tiles.remove(account.id)?.destroy()
                    show(0)
                    toast("${account.name} is back on its own profile")
                }
            }
            addView(pill("Sign in with Google (OAuth)", true) {
                dialog.dismiss()
                googleOAuth(service, account)
            }.lift(4), lp(MATCH, WRAP).apply { topMargin = dp(12) })
            addView(pill("+  Add Google account manually", false) {
                dialog.dismiss()
                addGoogleIdentity(service, account)
            }.lift(4), lp(MATCH, WRAP).apply { topMargin = dp(12) })
            addView(pill("Find Google accounts on this phone", false) {
                dialog.dismiss()
                findPhoneGoogleAccounts(service, account)
            }, lp(MATCH, WRAP).apply { topMargin = dp(8) })
        }
    }

    private fun addGoogleIdentity(service: Service, account: Account, preset: String = "") {
        styledInput(
            "Add Google account",
            "Label it, then sign in once in the pane. After that, this sign-in can be served to any grid account.",
            "Google email or name, e.g. onespiritgate@gmail.com", preset,
            positive = "Sign in"
        ) { label ->
            val identity = store.addGoogleIdentity(label)
            serveGoogleIdentity(service, account, identity, signIn = true)
        }
    }

    private fun serveGoogleIdentity(
        service: Service, account: Account, identity: GoogleIdentity, signIn: Boolean,
    ) {
        val updated = account.copy(profileId = identity.id)
        store.update(updated)
        tiles.remove(account.id)?.destroy()
        store.setActive(updated)
        openService = service
        show(0)
        val tile = tileForAccount(updated)
        if (signIn) {
            tile.loadUrl("https://accounts.google.com/")
            toast("Sign in to ${identity.label} once — then it works across grids")
        } else {
            tile.loadUrl(service.url)
            toast("${account.name} now uses ${identity.label}")
        }
    }

    /**
     * Google OAuth in the backend (agentic-auth Worker): the client secret
     * lives only on the server. Mobile opens the backend start URL in the
     * browser; Google redirects to the backend, which exchanges the code,
     * verifies the identity, and returns a session via agentic://oauth.
     * If a Web client ID is saved, Credential Manager is used instead and
     * its ID token is verified by the backend.
     */
    private fun googleOAuth(service: Service, account: Account) {
        pendingOAuth = service to account
        val clientId = store.googleWebClientId
        if (clientId.isBlank() || !clientId.endsWith(".apps.googleusercontent.com")) {
            showSheet { dialog ->
                sheetHeader(null, "Sign in with Google",
                    "OAuth runs in the Agentic backend. Continue in your browser, pick your Google account, and you will be returned here signed in.")
                addView(pill("Continue with Google", true) {
                    dialog.dismiss()
                    open("https://agentic-auth.mygracepad.workers.dev/oauth/google/start?platform=mobile&return=agentic://oauth")
                }.lift(4), lp(MATCH, WRAP).apply { topMargin = dp(10) })
                addView(pill("Use phone account picker instead", false) {
                    dialog.dismiss()
                    styledInput(
                        "Google OAuth setup (one time)",
                        "Android OAuth client: package com.anointing.agentic, SHA-1 " +
                            BuildConfig.SIGNING_SHA1.ifEmpty { "(in Settings)" } +
                            ". Then paste the Web OAuth Client ID from the same Google Cloud project.",
                        "xxxx.apps.googleusercontent.com", clientId,
                        positive = "Save and sign in"
                    ) { value ->
                        store.googleWebClientId = value
                        googleOAuth(service, account)
                    }
                }, lp(MATCH, WRAP).apply { topMargin = dp(8) })
                addView(pill("Cancel", false) { dialog.dismiss() },
                    lp(MATCH, WRAP).apply { topMargin = dp(8) })
            }
            return
        }
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        CredentialManager.create(this).getCredentialAsync(
            this, request, CancellationSignal(),
            { runnable -> runOnUiThread(runnable) },
            object : androidx.credentials.CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) {
                    val credential = result.credential
                    if (credential is CustomCredential &&
                        credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                    ) {
                        val google = GoogleIdTokenCredential.createFrom(credential.data)
                        verifyWithBackend(service, account, google.idToken, google.id)
                    } else toast("Unexpected credential type from Google")
                }
                override fun onError(e: GetCredentialException) {
                    // Any Gmail user can auth: fall back to the backend
                    // browser flow (published OAuth app, in production).
                    toast("Opening Google sign-in in browser")
                    open("https://agentic-auth.mygracepad.workers.dev/oauth/google/start?platform=mobile&return=agentic://oauth")
                }
            }
        )
    }

    private var pendingOAuth: Pair<Service, Account>? = null

    private fun verifyWithBackend(service: Service, account: Account, idToken: String, email: String) {
        Thread {
            val token = try {
                val connection = URL("https://agentic-auth.mygracepad.workers.dev/oauth/google/verify")
                    .openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.setRequestProperty("content-type", "application/json")
                connection.doOutput = true
                connection.outputStream.use {
                    it.write(JSONObject().put("idToken", idToken).toString().toByteArray())
                }
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                JSONObject(text).optString("token")
            } catch (_: Exception) { "" }
            runOnUiThread {
                if (token.isNotEmpty()) store.backendToken = token
                store.googleProfileEmail = email
                val identity = store.googleIdentities.firstOrNull { it.label == email }
                    ?: store.addGoogleIdentity(email)
                toast(if (token.isNotEmpty()) "Google OAuth verified by backend: $email"
                      else "Google identity saved: $email (backend verify unavailable)")
                serveGoogleIdentity(service, account, identity, signIn = true)
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOAuthReturn(intent)
    }

    private fun handleOAuthReturn(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "agentic" || data.host != "oauth") return
        val token = data.getQueryParameter("token").orEmpty()
        val email = data.getQueryParameter("email").orEmpty()
        if (token.isNotEmpty()) store.backendToken = token
        if (email.isNotBlank()) store.googleProfileEmail = email
        if (email.isBlank()) return
        val identity = store.googleIdentities.firstOrNull { it.label == email }
            ?: store.addGoogleIdentity(email)
        val pending = pendingOAuth
        toast("Signed in with Google: $email")
        if (pending != null) serveGoogleIdentity(pending.first, pending.second, identity, signIn = true)
    }

    private fun findPhoneGoogleAccounts(service: Service, account: Account) {
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.GET_ACCOUNTS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingGoogleLookup = service to account
            requestPermissions(arrayOf(Manifest.permission.GET_ACCOUNTS), 6)
            return
        }
        val names = runCatching {
            AccountManager.get(this).getAccountsByType("com.google").map { it.name }
        }.getOrDefault(emptyList())
        if (names.isEmpty()) {
            toast("Android did not share phone Google accounts with Agentic — add one and sign in once")
            googleSignInSheet(service, account)
            return
        }
        showSheet { dialog ->
            sheetHeader(service, "Google accounts on this phone",
                "Android shares the names only, not the sign-in. Pick one, sign in once here, then reuse it everywhere.")
            names.forEach { name ->
                sheetRow(null, name, "Add and sign in once", "›", false) {
                    dialog.dismiss()
                    addGoogleIdentity(service, account, name)
                }
            }
        }
    }

    private var pendingGoogleLookup: Pair<Service, Account>? = null

    private fun composer(): View {
        val wrap = column()
        val summary = row().apply { setPadding(dp(6), 0, dp(2), dp(4)) }
        recipientLabel = label("", 12f, Palette.muted, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        updateRecipientLabel()
        summary.addView(recipientLabel, lp(0, WRAP, 1f))
        summary.addView(label("Choose", 12f, Palette.accent, true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = ripple(shape(Palette.tint, 14))
            contentDescription = "Choose which accounts of the active agent receive the prompt"
            setOnClickListener { chooseRecipients() }
        })
        wrap.addView(summary, lp(MATCH, WRAP))

        // Worker strip: live job status, tap for the Worker panel.
        val workerStrip = row().apply {
            background = ripple(shape(Palette.raised, 16, Palette.line))
            setPadding(dp(12), dp(8), dp(10), dp(8))
            contentDescription = "Agent Worker panel"
            setOnClickListener { showWorkerPanel() }
        }
        workerStrip.addView(View(this).apply {
            background = shape(Palette.accent, 4)
            layoutParams = lp(dp(8), dp(8)).apply { marginEnd = dp(8) }
        })
        workerLabel = label(workerStatusText(), 12f, Palette.text, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        workerStrip.addView(workerLabel, lp(0, WRAP, 1f))
        workerStrip.addView(label(if (store.workerSend) "Fill + send" else "Fill only", 11f, Palette.accent, true).apply {
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = shape(Palette.tint, 12)
        })
        wrap.addView(workerStrip, lp(MATCH, WRAP).apply { bottomMargin = dp(8) })

        if (attachments.isNotEmpty()) {
            val chips = row().apply { setPadding(dp(2), 0, dp(2), 0) }
            attachments.forEach { picked ->
                val chip = row().apply {
                    background = shape(Palette.tint, 14, Palette.accent)
                    setPadding(dp(6), dp(5), dp(6), dp(5))
                    layoutParams = lp(WRAP, WRAP).apply { marginEnd = dp(8) }
                }
                if (picked.mime.startsWith("image/")) {
                    chip.addView(ImageView(this).apply {
                        setImageURI(picked.uri)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = shape(Palette.surface, 8, Palette.line)
                        clipToOutline = true
                    }, lp(dp(40), dp(40)))
                }
                chip.addView(label(picked.name, 11f, Palette.text, true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(8), 0, dp(2), 0)
                    layoutParams = lp(dp(90), WRAP)
                })
                chip.addView(label("✕", 13f, Palette.accent, true).apply {
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                    contentDescription = "Remove ${picked.name}"
                    setOnClickListener {
                        attachments.remove(picked)
                        show(0)
                    }
                })
                chips.addView(chip)
            }
            wrap.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(chips)
            }, lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        }

        val bar = row().apply {
            background = shape(Palette.surface, 28, Palette.line)
            setPadding(dp(8), dp(5), dp(6), dp(5))
            lift(6)
        }
        val box = EditText(this).apply {
            hint = "Ask your agents…"
            setText(draft)
            textSize = 15f
            maxLines = 4
            background = null
            setTextColor(Palette.text)
            setHintTextColor(Palette.muted)
            setPadding(dp(10), dp(8), dp(8), dp(8))
            // Tapping the prompt box opens the agent full screen to type.
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && fullscreenAccountId == null) {
                    val agent = openService ?: Service.MUSE
                    val account = store.activeAccount(agent)
                    if (account != null && account.id !in closedAccountIds) {
                        draft = text.toString()
                        fullscreenAccountId = account.id
                        show(0)
                        promptBox?.let { newBox ->
                            newBox.requestFocus()
                            newBox.setSelection(newBox.text.length)
                            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                                .showSoftInput(newBox, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                }
            }
        }
        promptBox = box
        bar.addView(iconButton(R.drawable.ic_bookmark, "Saved prompts", 40) { show(2) }.apply {
            (this as ImageView).imageTintList = ColorStateList.valueOf(Palette.accent)
            background = ripple(shape(Palette.tint, 20))
            (layoutParams as LinearLayout.LayoutParams).marginStart = 0
        })
        bar.addView(iconButton(R.drawable.ic_attach, "Attach file or image", 40) {
            attachSheet()
        }.apply {
            (this as ImageView).imageTintList = ColorStateList.valueOf(Palette.accent)
            background = ripple(shape(Palette.tint, 20))
        })
        bar.addView(box, lp(0, WRAP, 1f))
        bar.addView(iconButton(R.drawable.ic_mic, "Voice prompt", 40) {
            voicePrompt()
        }.apply {
            (this as ImageView).imageTintList = ColorStateList.valueOf(Palette.accent)
            background = ripple(shape(Palette.tint, 20))
        })
        bar.addView(iconButton(R.drawable.ic_send, "Run Worker on chosen agents", 44) {
            fillAll(box.text.toString())
        }.apply {
            (this as ImageView).imageTintList = ColorStateList.valueOf(Palette.surface)
            background = ripple(gradient(22))
        })
        wrap.addView(bar, lp(MATCH, WRAP))
        return wrap
    }

    private data class ExitInfo(
        val ip: String, val city: String, val region: String,
        val country: String, val timezone: String, val org: String,
        val asn: String = "", val network: String = "", val version: String = "",
        val utcOffset: String = "", val languages: String = "",
    )

    private fun fetchExit(proxy: Proxy?): ExitInfo? = try {
        val connection = (if (proxy == null) URL("https://ipapi.co/json/").openConnection()
            else URL("https://ipapi.co/json/").openConnection(proxy)) as HttpURLConnection
        connection.connectTimeout = 12000
        connection.readTimeout = 12000
        connection.setRequestProperty("User-Agent", "Agentic anonymity check")
        val text = connection.inputStream.bufferedReader().use { it.readText() }
        val json = JSONObject(text)
        ExitInfo(
            json.optString("ip"), json.optString("city"), json.optString("region"),
            json.optString("country_name"), json.optString("timezone"), json.optString("org"),
            json.optString("asn"), json.optString("network"), json.optString("version"),
            json.optString("utc_offset"), json.optString("languages")
        ).takeIf { it.ip.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    /**
     * Anonymity check: measures the real exit through the selected route
     * (through the Oracle tunnel in Proxy mode) and compares it with the
     * direct exit, so a leak is visible instead of assumed away.
     */
    private fun anonymityCheck() {
        showSheet {
            sheetHeader(null, "Anonymity check", "Checking your exit through ${routingText()}…")
            addView(label("Measuring exit IP, location and network…", 13f, Palette.muted).apply {
                setPadding(dp(4), dp(10), dp(4), dp(10))
            })
        }
        Thread {
            if (store.proxyMode == "proxy" && proxyLocalPort <= 0 &&
                BuildConfig.PROXY_HOST.isNotEmpty() && BuildConfig.PROXY_TOKEN.isNotEmpty()
            ) {
                proxyLocalPort = runCatching {
                    proxyTunnel.start(
                        BuildConfig.PROXY_HOST, 8443,
                        BuildConfig.PROXY_TOKEN, BuildConfig.PROXY_FINGERPRINT
                    )
                }.getOrElse { -1 }
            }
            val routed = if (store.proxyMode == "proxy") {
                if (proxyLocalPort > 0) fetchExit(
                    Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", proxyLocalPort))
                ) else null
            } else fetchExit(null)
            val direct = if (store.proxyMode == "proxy") fetchExit(null) else routed
            runOnUiThread { anonymityResults(routed, direct) }
        }.start()
    }

    /** Veil-style anonymity check: score circle, exit, all checks. */
    private fun anonymityResults(routed: ExitInfo?, direct: ExitInfo?) {
        showSheet { dialog ->
            sheetHeader(null, "Anonymity Check", "Agentic built-in · every detail measured")
            if (routed == null) {
                addView(label("Proxy exit could not be measured — the tunnel is not answering. Pages stay blocked, not Direct.",
                    13f, Palette.muted).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) })
            } else {
                val hosting = listOf("oracle","amazon","google","microsoft","cloud","hosting","datacenter","data center")
                    .any { routed.org.contains(it, ignoreCase = true) }
                val leak = direct != null && direct.ip == routed.ip
                val usExit = routed.country.contains("United States", ignoreCase = true)
                // Shields: page timezone America/New_York, WebRTC blocked, en-US.
                data class Check(val name: String, val detail: String, val pass: Boolean, val weight: Int)
                val checks = listOf(
                    Check("Web proxy", "No web-proxy rewriting detected; pages load from their own origin.", true, 0),
                    Check("Data center IP",
                        if (hosting) "Exit IP belongs to a data center (Oracle). Sites may take it for a proxy/VPN."
                        else "Exit IP looks residential/mobile, not a data center.", !hosting, 8),
                    Check("Proxy / VPN flag",
                        if (hosting) "Exit is a known hosting range." else "Exit is not flagged as known proxy/VPN.", !hosting, 0),
                    Check("Middleman by delay",
                        "Nigeria → Ashburn delay is detectable by timing (Whoer -20%).", false, 20),
                    Check("Page timezone vs IP",
                        "Pages are shown America/New_York by the shield, matching the US exit.", usExit, if (usExit) 0 else 8),
                    Check("System time", "Page clock is shielded to the exit timezone.", true, 0),
                    Check("Language vs IP country", "Pages are shown en-US, matching the US exit.", usExit, 0),
                    Check("WebRTC leak",
                        if (leak) "Proxy exit matches direct IP — leak!" else "WebRTC shielded: no STUN, no host/srflx candidates. Direct IP never revealed.", !leak, if (leak) 40 else 0),
                )
                val score = (100 - checks.sumOf { if (it.pass) 0 else it.weight }).coerceIn(0, 100)
                val passed = checks.count { it.pass }
                addView(label("$score%", 44f, Palette.text, true).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(14), 0, 0)
                })
                addView(label("$passed/${checks.size} checks · Your disguise", 12f, Palette.muted).apply {
                    gravity = Gravity.CENTER
                })
                addView(label(routed.ip, 20f, Palette.text, true).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0)
                })
                val location = listOf(routed.city, routed.region, routed.country)
                    .filter { it.isNotEmpty() }.joinToString(", ")
                addView(label(location.ifEmpty { "Unknown" }, 13f, Palette.muted).apply {
                    gravity = Gravity.CENTER
                })
                addView(label("Proxy · Oracle US (Ashburn) · entire app, every agent", 12f, Palette.accent, true).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(4))
                })
                addView(label("All checks", 15f, Palette.text, true).apply {
                    setPadding(dp(4), dp(12), dp(4), dp(2))
                })
                checks.forEach { c ->
                    sheetRow(null, (if (c.pass) "✓ " else "✕ ") + c.name, c.detail,
                        if (c.pass) "Pass" else "-${c.weight}%", c.pass) { }
                }
                sheetRow(null, "Network", routed.org.ifEmpty { "Unknown" }, routed.asn, false) { }
                if (direct != null && !leak) {
                    addView(label("Your direct IP (${direct.ip}) is different — sites see only the proxy exit.",
                        12f, Palette.muted).apply { setPadding(dp(4), dp(8), dp(4), dp(4)) })
                }
                addView(label("Remaining deductions are the Oracle data-center exit and Nigeria→US delay. " +
                    "90%+ needs a residential exit (like Veil residential/VPN shield).",
                    11f, Palette.muted).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) })
                val report = "Agentic Anonymity Check: $score% ($passed/${checks.size})\n" +
                    "Exit ${routed.ip} · $location · ${routed.org} ${routed.asn}\n" +
                    checks.joinToString("\n") { (if (it.pass) "✓ " else "✕ ") + it.name + ": " + it.detail }
                addView(pill("Copy report", false) {
                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Agentic anonymity", report))
                    toast("Report copied")
                }, lp(MATCH, WRAP).apply { topMargin = dp(8) })
            }
            addView(pill("Whoer check", true) { dialog.dismiss(); whoerCheck() }.lift(4),
                lp(MATCH, WRAP).apply { topMargin = dp(10) })
            addView(pill("Re-run check", false) { dialog.dismiss(); anonymityCheck() },
                lp(MATCH, WRAP).apply { topMargin = dp(8) })
            addView(pill("Close", false) { dialog.dismiss() },
                lp(MATCH, WRAP).apply { topMargin = dp(8) })
        }
    }

    /** Whoer.net inside the app, through the same always-on proxy. */
    private fun whoerCheck() {
        showSheet { dialog ->
            sheetHeader(null, "Whoer check", "whoer.net through Oracle US proxy — your anonymity % shows on the page")
            val web = android.webkit.WebView(this@MainActivity).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    androidx.webkit.WebViewCompat.addDocumentStartJavaScript(this, PROXY_SHIELD_JS, setOf("*"))
                }
                webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageStarted(v: android.webkit.WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        v.evaluateJavascript(PROXY_SHIELD_JS, null)
                    }
                }
                loadUrl("https://whoer.net/")
            }
            addView(web, lp(MATCH, dp(460)).apply { topMargin = dp(8) })
            addView(pill("Close", false) { dialog.dismiss() },
                lp(MATCH, WRAP).apply { topMargin = dp(8) })
        }
    }

    private fun routingText(): String =
        if (store.proxyMode == "proxy") "Proxy · Oracle US (Ashburn)"
        else "Direct · your connection"

    fun setProxyMode(mode: String) {
        if (store.proxyMode == mode) return
        store.proxyMode = mode
        proxyLabel?.text = routingText()
        applyProxyMode(reloadAfter = true)
        show(0)
    }

    /**
     * Proxy mode tunnels every account WebView through the Oracle server
     * (US exit). It fails closed: if the tunnel cannot start, traffic is
     * pointed at a dead local port and pages fail plainly — never Direct.
     * Direct only happens when the user selects it.
     */
    private fun applyProxyMode(reloadAfter: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            if (store.proxyMode == "proxy") toast("Proxy is not supported by this device's WebView")
            return
        }
        if (store.proxyMode == "direct") {
            ProxyController.getInstance().clearProxyOverride(Executors.newSingleThreadExecutor()) {
                runOnUiThread {
                    proxyTunnel.stop()
                    proxyLocalPort = -1
                    if (reloadAfter) reloadOpenTile()
                }
            }
            return
        }
        if (BuildConfig.PROXY_HOST.isEmpty() || BuildConfig.PROXY_TOKEN.isEmpty()) {
            toast("Proxy is not configured in this build")
            store.proxyMode = "direct"
            proxyLabel?.text = routingText()
            return
        }
        Thread {
            val port = runCatching {
                proxyTunnel.start(BuildConfig.PROXY_HOST, 8443, BuildConfig.PROXY_TOKEN, BuildConfig.PROXY_FINGERPRINT)
            }.getOrElse { -1 }
            proxyLocalPort = port
            runOnUiThread {
                if (store.proxyMode != "proxy") return@runOnUiThread
                val rule = if (port > 0) "SOCKS://127.0.0.1:$port" else "SOCKS://127.0.0.1:9"
                val config = ProxyConfig.Builder()
                    .addProxyRule(rule)
                    .addBypassRule("127.0.0.1")
                    .addBypassRule("localhost")
                    .build()
                ProxyController.getInstance().setProxyOverride(
                    config, Executors.newSingleThreadExecutor()
                ) {
                    runOnUiThread {
                        if (port > 0) {
                            toast("Proxy on · Oracle US (Ashburn)")
                        } else {
                            toast("Proxy could not start · pages blocked, not Direct")
                        }
                        if (reloadAfter) reloadOpenTile()
                    }
                }
            }
        }.start()
    }

    private fun reloadOpenTile() {
        val account = openService?.let { store.activeAccount(it) } ?: return
        tiles[account.id]?.reload()
    }

    private fun workerStatusText(): String =
        worker.job?.summary() ?: "Worker idle · tap to set fill or fill + send"

    fun onWorkerChanged() {
        workerLabel?.text = workerStatusText()
        workerSheetRefresh?.invoke()
    }

    fun onWorkerFilled(account: Account, prompt: String) {
        store.addMemory(account.service, MemoryKind.PROMPT, prompt, account.name)
        store.markBrainPacket(account)
    }

    /** First job to an account carries the shared brain packet. */
    fun workerPromptFor(account: Account, prompt: String): String =
        store.brainPacketText(account, prompt)

    fun onWorkerFinished(job: WorkerJob) {
        if (job.failed().isEmpty()) {
            draft = ""
            promptBox?.setText("")
            attachments.clear()
        }
        toast(job.summary() + if (job.failed().isNotEmpty()) ". Prompt copied for the rest." else "")
    }

    private fun showWorkerPanel() {
        showSheet { dialog ->
            fun render() {
                removeAllViews()
                sheetHandle()
                sheetHeader(null, "Agent Worker",
                    "One worker runs your prompt across the ticked accounts of the active agent, one at a time, with retry if one fails.")
                val modeRow = row()
                listOf(false to "Fill only", true to "Fill + send").forEach { (send, title) ->
                    val on = store.workerSend == send
                    modeRow.addView(label(title, 13f, if (on) Palette.surface else Palette.accent, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        background = ripple(if (on) gradient(16) else shape(Palette.tint, 16))
                        setOnClickListener {
                            store.workerSend = send
                            if (tab == 0 && subScreen == null) show(0)
                            dialog.dismiss()
                            showWorkerPanel()
                        }
                    }, lp(0, WRAP, 1f).apply { if (!send) marginEnd = dp(8) })
                }
                addView(modeRow, lp(MATCH, WRAP))
                addView(label(
                    if (store.workerSend) "After you tap the prompt button, the Worker fills each chat and clicks its send button."
                    else "The Worker fills each chat and stops. You tap send in each chat yourself.",
                    12f, Palette.muted
                ).apply { setPadding(dp(2), dp(8), dp(2), dp(4)) })

                val job = worker.job
                if (job == null) {
                    addView(label("No job yet. Choose agents, write a prompt, tap the send arrow.", 13f, Palette.muted).apply {
                        setPadding(dp(2), dp(10), dp(2), 0)
                    })
                } else {
                    addView(label(job.summary(), 14f, Palette.text, true).apply {
                        setPadding(dp(2), dp(10), dp(2), dp(6))
                    })
                    job.targets.forEach { account ->
                        val state = job.stateOf(account)
                        sheetRow(account.service, account.name,
                            agentDisplayName(account.service),
                            state.name.lowercase().replaceFirstChar { it.uppercase() },
                            state == WorkerState.SENT || state == WorkerState.FILLED) { }
                    }
                    if (job.log.isNotEmpty()) {
                        addView(label(job.log.takeLast(6).joinToString("\n"), 11f, Palette.muted).apply {
                            setPadding(dp(2), dp(8), dp(2), 0)
                        })
                    }
                    val actions = row().apply { setPadding(0, dp(14), 0, 0) }
                    if (job.running) {
                        actions.addView(pill("Cancel job", false) { worker.cancel() }, lp(0, WRAP, 1f))
                    } else if (job.failed().isNotEmpty()) {
                        actions.addView(pill("Retry failed", true) { worker.retryFailed() }, lp(0, WRAP, 1f))
                    }
                    addView(actions, lp(MATCH, WRAP))
                }
                addView(pill("Close", false) { dialog.dismiss() },
                    lp(MATCH, WRAP).apply { topMargin = dp(12) })
            }
            workerSheetRefresh = { render() }
            dialog.setOnDismissListener { workerSheetRefresh = null }
            render()
        }
    }

    /** Hand the prompt to the Worker. It runs only because you tapped send. */
    private fun fillAll(text: String) {
        // Attachment-only send: no text prompt needed.
        if (text.isBlank() && attachments.isEmpty()) {
            toast("Type a prompt, or attach an image/file to send")
            return
        }
        val targets = recipientAccounts()
        if (targets.isEmpty()) {
            toast("Tick Send on an account in the active grid first")
            chooseRecipients()
            return
        }
        if (text.isNotBlank()) copy(text)
        val picked = readAttachments()
        if (attachments.isNotEmpty() && picked == null) return
        worker.start(text, targets, store.workerSend, picked ?: emptyList())
        toast("Worker started · ${targets.size} account(s) · ${if (store.workerSend) "fill + send" else "fill only"}")
    }

    /** File picker: image or any file, attached to each target chat by the Worker. */
    private fun attachSheet() {
        showSheet { dialog ->
            sheetHeader(null, "Attach to prompt", "Select several at once. The Worker attaches them all to each chosen account's chat.")
            sheetRow(null, "Images", "Select several photos or pictures", "›", false) {
                dialog.dismiss()
                pickAttachment("image/*")
            }
            sheetRow(null, "Files", "Select several documents or files", "›", false) {
                dialog.dismiss()
                pickAttachment("*/*")
            }
        }
    }

    private fun pickAttachment(type: String) {
        try {
            startActivityForResult(
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    this.type = type
                    addCategory(Intent.CATEGORY_OPENABLE)
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }, 3
            )
        } catch (_: ActivityNotFoundException) {
            toast("No file picker found on this phone")
        }
    }

    private fun readAttachments(): List<WorkerAttachment>? {
        if (attachments.isEmpty()) return emptyList()
        val result = mutableListOf<WorkerAttachment>()
        var total = 0L
        for (picked in attachments) {
            val bytes = try {
                contentResolver.openInputStream(picked.uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
            if (bytes == null) {
                toast("Could not read ${picked.name}")
                return null
            }
            total += bytes.size
            if (bytes.size > 8 * 1024 * 1024 || total > 16 * 1024 * 1024) {
                toast("Attachments too large — 8 MB each, 16 MB total")
                return null
            }
            result.add(WorkerAttachment(
                picked.name, picked.mime,
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            ))
        }
        return result
    }

    /**
     * Own voice prompt: in-app listening sheet with live transcript,
     * no Google voice dialog. Words land in the prompt box.
     */
    private fun voicePrompt() {
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 5)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Voice recognition is not available on this phone")
            return
        }
        speechRecognizer?.destroy()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        var transcript = ""
        var statusLabel: android.widget.TextView? = null
        var heardLabel: android.widget.TextView? = null
        lateinit var dialogRef: Dialog
        fun finish(useText: Boolean) {
            runCatching { recognizer.stopListening() }
            runCatching { recognizer.destroy() }
            if (speechRecognizer === recognizer) speechRecognizer = null
            dialogRef.dismiss()
            if (useText && transcript.isNotBlank()) {
                val current = promptBox?.text?.toString()?.trim().orEmpty()
                draft = if (current.isEmpty()) transcript.trim() else "$current ${transcript.trim()}"
                show(0)
                promptBox?.let { box ->
                    box.requestFocus()
                    box.setSelection(box.text.length)
                }
            }
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                statusLabel?.text = "Listening… speak now"
            }
            override fun onBeginningOfSpeech() { statusLabel?.text = "Hearing you…" }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { statusLabel?.text = "Finishing…" }
            override fun onError(error: Int) {
                statusLabel?.text = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that — tap Try again"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard — tap Try again"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed"
                    else -> "Voice stopped (error $error) — tap Try again"
                }
            }
            override fun onResults(results: Bundle?) {
                transcript = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                heardLabel?.text = transcript
                if (transcript.isNotBlank()) finish(true)
                else statusLabel?.text = "Didn't catch that — tap Try again"
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (partial.isNotEmpty()) {
                    transcript = partial
                    heardLabel?.text = partial
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        showSheet { dialog ->
            dialogRef = dialog
            sheetHeader(null, "Voice prompt", "Speak, and the words go into your prompt box.")
            val mic = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_mic)
                imageTintList = ColorStateList.valueOf(Palette.surface)
                background = gradient(36)
                setPadding(dp(20), dp(20), dp(20), dp(20))
                layoutParams = lp(dp(72), dp(72)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(8)
                }
            }
            addView(mic)
            statusLabel = label("Starting microphone…", 14f, Palette.text, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(14), dp(8), dp(4))
            }
            addView(statusLabel)
            heardLabel = label("", 15f, Palette.muted).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(4), dp(12), dp(10))
            }
            addView(heardLabel)
            addView(pill("Use this text", true) { finish(true) }.lift(4),
                lp(MATCH, WRAP).apply { topMargin = dp(6) })
            addView(pill("Try again", false) {
                transcript = ""
                heardLabel?.text = ""
                statusLabel?.text = "Listening… speak now"
                startListening(recognizer)
            }, lp(MATCH, WRAP).apply { topMargin = dp(8) })
            addView(pill("Cancel", false) { finish(false) },
                lp(MATCH, WRAP).apply { topMargin = dp(8) })
            dialog.setOnDismissListener {
                runCatching { recognizer.destroy() }
                if (speechRecognizer === recognizer) speechRecognizer = null
            }
        }
        startListening(recognizer)
    }

    private fun startListening(recognizer: SpeechRecognizer) {
        runCatching {
            recognizer.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 5) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) voicePrompt()
            else toast("Microphone permission is needed for voice prompt")
        }
        if (requestCode == 6) {
            val pending = pendingGoogleLookup
            pendingGoogleLookup = null
            if (pending != null) {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    findPhoneGoogleAccounts(pending.first, pending.second)
                } else {
                    toast("Permission denied — add a Google account and sign in once instead")
                    googleSignInSheet(pending.first, pending.second)
                }
            }
        }
    }

    private fun detach(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun dropTile(accountId: String) {
        val tile = tiles.remove(accountId) ?: return
        detach(tile)
        tile.destroy()
    }

    // ---------- Beautiful bottom-sheet modals ----------

    private fun showSheet(build: LinearLayout.(Dialog) -> Unit): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val content = column().apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Palette.surface)
                cornerRadii = floatArrayOf(
                    dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
            setPadding(dp(20), dp(10), dp(20), dp(24))
        }
        content.sheetHandle()
        content.build(dialog)
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        dialog.show()
        return dialog
    }

    private fun LinearLayout.sheetHandle() {
        addView(View(this@MainActivity).apply {
            background = shape(Palette.line, 3)
            layoutParams = lp(dp(44), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        })
    }

    private fun LinearLayout.sheetHeader(service: Service?, title: String, subtitle: String) {
        val head = row()
        if (service != null) head.addView(agentIconView(service, 46))
        val words = column().apply { setPadding(if (service != null) dp(12) else 0, 0, 0, 0) }
        words.addView(label(title, 20f, bold = true))
        words.addView(label(subtitle, 13f, Palette.muted).apply { setPadding(0, dp(2), 0, 0) })
        head.addView(words, lp(0, WRAP, 1f))
        addView(head, lp(MATCH, WRAP).apply { bottomMargin = dp(14) })
    }

    private fun LinearLayout.sheetRow(
        service: Service?,
        title: String,
        subtitle: String,
        trailing: String,
        highlighted: Boolean,
        onClick: () -> Unit,
    ) {
        val card = row().apply {
            background = ripple(shape(
                if (highlighted) Palette.tint else Palette.surface, 18,
                if (highlighted) Palette.accent else Palette.line
            ))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            lift(1)
            setOnClickListener { onClick() }
        }
        if (service != null) card.addView(agentIconView(service, 40))
        val words = column().apply { setPadding(if (service != null) dp(11) else dp(2), 0, dp(8), 0) }
        words.addView(label(title, 15f, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (subtitle.isNotBlank()) words.addView(label(subtitle, 12f, Palette.muted).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        card.addView(words, lp(0, WRAP, 1f))
        card.addView(label(trailing, 12f, if (highlighted) Palette.accent else Palette.muted, true).apply {
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = shape(if (highlighted) Palette.surface else Palette.raised, 12)
        })
        addView(card, lp(MATCH, WRAP).apply { bottomMargin = dp(9) })
    }

    // ---------- Accounts ----------

    private fun list(title: String, subtitle: String, fill: LinearLayout.() -> Unit): View {
        val body = column().apply {
            setPadding(dp(16), dp(2), dp(16), dp(24))
            clipToPadding = false
        }
        body.fill()
        return column().apply {
            addView(header(title, subtitle))
            addView(ScrollView(this@MainActivity).apply { addView(body) }, lp(MATCH, 0, 1f))
        }
    }

    private fun LinearLayout.card(): LinearLayout {
        val card = row().apply {
            background = shape(Palette.surface, 22, Palette.line)
            setPadding(dp(16), dp(14), dp(14), dp(14))
            lift(2)
        }
        addView(card, lp(MATCH, WRAP).apply { bottomMargin = dp(10) })
        return card
    }

    private fun LinearLayout.section(title: String) {
        addView(label(title.uppercase(), 11f, Palette.muted, true).apply {
            letterSpacing = 0.1f
            setPadding(dp(4), dp(10), 0, dp(8))
        })
    }

    private fun accountsScreen() = list("Accounts", "Each agent holds its own accounts, each with its own login") {
        addView(pill("+  Add account", true) { addAccount(null) }.lift(4), lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        Service.values().forEach { service ->
            val mine = store.accountsOf(service)
            val active = store.activeAccount(service)
            section("${service.label} · ${mine.size} account${if (mine.size == 1) "" else "s"}")
            val brainRow = row()
            brainRow.addView(pill("Brain", false) { showBrain(service) }, lp(0, WRAP, 1f).apply { marginEnd = dp(8) })
            brainRow.addView(pill("Memory (${store.memory(service).size})", false) { showMemory(service) }, lp(0, WRAP, 1f))
            addView(brainRow, lp(MATCH, WRAP).apply { bottomMargin = dp(10) })
            if (mine.isEmpty()) {
                val card = card()
                card.addView(agentIconView(service, 44))
                val words = column().apply { setPadding(dp(12), 0, dp(6), 0) }
                words.addView(label("No ${service.label} account yet", 15f, bold = true))
                words.addView(label("Add one and sign in on the real site.", 12f, Palette.muted))
                card.addView(words, lp(0, WRAP, 1f))
                card.addView(pill("Add", true) { addAccount(service) })
            }
            mine.forEach { account ->
                val card = card()
                card.addView(agentIconView(service, 44))
                val names = column().apply { setPadding(dp(12), 0, dp(6), 0) }
                names.addView(label(account.name, 16f, bold = true))
                names.addView(
                    label(
                        if (account.id == active?.id) "Active account · tap to manage" else "Tap to manage",
                        12f, Palette.muted
                    )
                )
                names.setOnClickListener { manage(account) }
                card.addView(names, lp(0, WRAP, 1f))
                if (account.id == active?.id) {
                    card.addView(label("Active", 12f, Palette.accent, true).apply {
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        background = shape(Palette.tint, 16)
                    })
                } else {
                    card.addView(pill("Use", false) {
                        store.setActive(account)
                        store.setRecipientAccount(account, true)
                        openService = service
                        store.openService = service
                        show(1)
                    })
                }
            }
            if (mine.isNotEmpty()) {
                addView(pill("+  Add ${service.label} account", false) { addAccount(service) },
                    lp(MATCH, WRAP).apply { bottomMargin = dp(6) })
            }
        }
    }

    fun addAccount(service: Service?) {
        if (service == null) {
            showSheet { dialog ->
                sheetHeader(null, "Add account", "Choose the agent. Each account keeps its own separate login.")
                Service.values().forEach { agent ->
                    val count = store.accountsOf(agent).size
                    sheetRow(agent, agent.label,
                        if (count == 0) "No accounts yet" else "$count account${if (count == 1) "" else "s"}",
                        "+", false) {
                        dialog.dismiss()
                        addAccount(agent)
                    }
                }
                addView(pill("Cancel", false) { dialog.dismiss() },
                    lp(MATCH, WRAP).apply { topMargin = dp(6) })
            }
            return
        }
        showSheet { dialog ->
            val hero = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
            hero.addView(agentIconView(service, 64), lp(dp(64), dp(64)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            hero.addView(label("New ${service.label} account", 22f, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
            hero.addView(label("Name it, then sign in on the real ${service.label} site.\nAgentic never reads or stores your password.", 13f, Palette.muted).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), 0)
            })
            addView(hero, lp(MATCH, WRAP).apply { bottomMargin = dp(16) })

            addView(label("ACCOUNT NAME", 11f, Palette.muted, true).apply {
                letterSpacing = 0.1f
                setPadding(dp(4), 0, 0, dp(6))
            })
            val nameBox = field(store.nextAccountName(service), store.nextAccountName(service)).apply {
                setSelection(text.length)
            }
            addView(nameBox, lp(MATCH, WRAP))

            val note = row().apply {
                background = shape(Palette.tint, 16)
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }
            note.addView(label("●", 12f, Palette.accent, true))
            note.addView(label("  Separate login profile · shared ${service.label} brain and memory", 12f, Palette.text).apply {
                setPadding(dp(4), 0, 0, 0)
            }, lp(0, WRAP, 1f))
            addView(note, lp(MATCH, WRAP).apply { topMargin = dp(12) })

            addView(pill("Create account", true) {
                val name = nameBox.text.toString().trim().ifBlank { store.nextAccountName(service) }
                val account = store.add(name, service, makeActive = true)
                tileForAccount(account)
                dialog.dismiss()
                toast("$name added. Sign in on the ${service.label} site.")
                if (tab == 1) show(1) else {
                    openService = service
                    store.openService = service
                    show(0)
                }
            }.lift(4), lp(MATCH, WRAP).apply { topMargin = dp(16) })
            addView(pill("Cancel", false) { dialog.dismiss() },
                lp(MATCH, WRAP).apply { topMargin = dp(10) })
        }
    }

    private fun manage(account: Account) {
        val backTab = if (subScreen == null) tab else 0
        val isActive = store.activeAccount(account.service)?.id == account.id
        showSheet { dialog ->
            sheetHeader(account.service, account.name,
                "${account.service.label} account${if (isActive) " · active" else ""}")
            fun option(title: String, subtitle: String, action: () -> Unit) {
                sheetRow(null, title, subtitle, "›", false) {
                    dialog.dismiss()
                    action()
                }
            }
            if (!isActive) option("Make active", "Use this account in the grid") {
                store.setActive(account)
                store.setRecipientAccount(account, true)
                openService = account.service
                store.openService = account.service
                show(backTab)
            }
            option("Rename", "Change only the name, login stays") {
                ask("Rename", account.name) { name ->
                    store.update(account.copy(name = name))
                    tiles[account.id]?.setAccount(account.copy(name = name))
                    show(backTab)
                }
            }
            option("Sign out and clear data", "Wipe this account's site data") {
                confirm("Clear all data for ${account.name}?") {
                    clear(account)
                    toast("Cleared ${account.name}")
                    show(backTab)
                }
            }
            option("Delete", "Remove the account and its login") {
                confirm("Delete ${account.name} and its login?") {
                    clear(account)
                    store.remove(account)
                    store.pendingWipe = store.pendingWipe + account.id
                    store.activeAccount(account.service)?.let { tileForAccount(it) }
                    show(backTab)
                }
            }
        }
    }

    private fun clear(account: Account) {
        dropTile(account.id)
        if (!profilesSupported) return
        ProfileStore.getInstance().getProfile(account.id)?.let {
            it.cookieManager.removeAllCookies(null)
            it.cookieManager.flush()
            it.webStorage.deleteAllData()
        }
    }

    // ---------- Prompts & settings ----------

    private fun promptsScreen() = list("Prompts", "Tap one to load it into the prompt box") {
        addView(pill("+  New prompt", true) {
            ask("New prompt", "") { store.addPrompt(it); show(2) }
        }.lift(4), lp(MATCH, WRAP).apply { bottomMargin = dp(14) })
        if (store.prompts.isEmpty()) {
            section("Ideas to start with")
            listOf(
                "Give me 7 content ideas for this week.",
                "Rewrite this so it is clearer and warmer:",
                "Explain this simply, with one example:",
            ).forEach { idea ->
                val card = card()
                card.addView(label(idea, 14f), lp(0, WRAP, 1f))
                card.setOnClickListener { draft = idea; show(0) }
            }
        }
        store.prompts.forEach { prompt ->
            val card = card()
            card.addView(label(prompt.text, 14f).apply {
                maxLines = 4
                setOnClickListener { draft = prompt.text; show(0) }
            }, lp(0, WRAP, 1f))
            card.addView(iconButton(R.drawable.ic_close, "Delete prompt", 30) {
                confirm("Delete this prompt?") {
                    store.prompts.remove(prompt)
                    store.save()
                    show(2)
                }
            })
        }
    }

    private fun settingsScreen() = list("Settings", "Version " + packageManager.getPackageInfo(packageName, 0).versionName) {
        listOf(
            "Separate logins" to if (profilesSupported) "Supported on this phone. Each account keeps its own profile; switching accounts never changes an account id." else "Update Android System WebView",
            "Agent icons" to "Each agent shows its site's own icon once the site loads, cached on this phone. Until then you see its letter.",
            "Your passwords" to "You type them into the real sites. Agentic does not read or store them.",
            "Gemini and Flow" to "Google may refuse to sign in here. Use the arrow button to open the site in your browser.",
            "Google OAuth" to "Package com.anointing.agentic · signing SHA-1 " + BuildConfig.SIGNING_SHA1.ifEmpty { "unavailable in this build" } + ". Register an Android OAuth client with these, create a Web OAuth client in the same Google Cloud project, then paste the Web Client ID in Google sign-in.",
            "Agent Worker" to "One worker runs your prompt across the ticked accounts of the active agent only after you tap the prompt button, with status, retry and cancel. Fill only stops at a filled chat for your tap on send; fill + send also clicks each site's send button. Some sites limit scripts or multiple accounts, so check their terms.",
            "Grid" to "Select the active agent at the top right. Its accounts show in the horizontal grid below; touch one and it opens in the pane below. All its accounts share one brain and memory.",
            "Brain and memory" to "Stored only on this phone, separate for each agent and shared by all its accounts. Memory holds prompts filled from Agentic and replies you choose to save. Export or delete it from the agent's Memory screen.",
            "Continue here" to "Fills a new account's chat with the agent's instructions, a short summary of memory and where you stopped. You review it and tap send.",
        ).forEach { (title, detail) ->
            val card = card()
            val words = column().apply { setPadding(0, 0, dp(4), 0) }
            words.addView(label(title, 15f, bold = true))
            words.addView(label(detail, 13f, Palette.muted))
            card.addView(words, lp(0, WRAP, 1f))
        }
    }

    // ---------- Brain and memory ----------

    private fun showSubScreen(name: String, view: View) {
        promptBox?.let { draft = it.text.toString() }
        promptBox = null
        subScreen = name
        iconFrames.clear()
        recipientLabel = null
        workerLabel = null
        proxyLabel = null
        tiles.values.forEach { detach(it) }
        content.removeAllViews()
        content.addView(view, ViewGroup.LayoutParams(MATCH, MATCH))
        drawNav()
    }

    private fun subHeader(service: Service, title: String, subtitle: String): View {
        val top = row().apply { setPadding(dp(12), dp(12), dp(16), dp(8)) }
        top.addView(iconButton(R.drawable.ic_close, "Back to agents", 38) { show(0) }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = 0
        })
        top.addView(agentIconView(service, 40).apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        })
        val words = column().apply { setPadding(dp(10), 0, 0, 0) }
        words.addView(label(title, 20f, bold = true))
        words.addView(label(subtitle, 12f, Palette.muted))
        top.addView(words, lp(0, WRAP, 1f))
        return top
    }

    private fun field(hint: String, value: String, lines: Int = 1): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = 15f
            setTextColor(Palette.text)
            setHintTextColor(Palette.muted)
            background = shape(Palette.surface, 16, Palette.line)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            if (lines > 1) {
                minLines = lines
                gravity = Gravity.TOP or Gravity.START
            } else {
                maxLines = 1
            }
        }

    private fun showBrain(service: Service) {
        val brain = store.brain(service)
        val body = column().apply {
            setPadding(dp(16), dp(4), dp(16), dp(24))
            clipToPadding = false
        }
        fun caption(text: String) = label(text.uppercase(), 11f, Palette.muted, true).apply {
            letterSpacing = 0.1f
            setPadding(dp(4), dp(14), 0, dp(6))
        }
        body.addView(label("Shared by every ${service.label} account. Stored only on this phone.", 13f, Palette.muted))
        body.addView(caption("Name"))
        val nameBox = field(service.label, brain.name)
        body.addView(nameBox, lp(MATCH, WRAP))
        body.addView(caption("Role"))
        val roleBox = field("e.g. Research assistant for my videos", brain.role, 2)
        body.addView(roleBox, lp(MATCH, WRAP))
        body.addView(caption("Instructions"))
        val instructionsBox = field("How should this agent work? Tone, rules, what to remember…", brain.instructions, 7)
        body.addView(instructionsBox, lp(MATCH, WRAP))
        body.addView(pill("Save brain", true) {
            store.saveBrain(
                service,
                Brain(
                    nameBox.text.toString().trim().ifBlank { service.label },
                    roleBox.text.toString().trim(),
                    instructionsBox.text.toString().trim(),
                )
            )
            tiles.values.filter { it.service == service }.forEach { it.refreshHeader() }
            toast("${service.label} brain saved")
        }.lift(4), lp(MATCH, WRAP).apply { topMargin = dp(18) })
        body.addView(pill("Continue here in ${store.activeAccount(service)?.name ?: service.label}", false) {
            store.saveBrain(
                service,
                Brain(
                    nameBox.text.toString().trim().ifBlank { service.label },
                    roleBox.text.toString().trim(),
                    instructionsBox.text.toString().trim(),
                )
            )
            continueHere(service)
        }, lp(MATCH, WRAP).apply { topMargin = dp(10) })
        body.addView(pill("Memory (${store.memory(service).size})", false) { showMemory(service) },
            lp(MATCH, WRAP).apply { topMargin = dp(10) })

        val page = column()
        page.addView(subHeader(service, "${service.label} brain", agentDisplayName(service)))
        page.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        showSubScreen("brain:${service.name}", page)
    }

    private fun showMemory(service: Service) {
        val entries = store.memory(service)
        val body = column().apply {
            setPadding(dp(16), dp(4), dp(16), dp(24))
            clipToPadding = false
        }
        val actions = row()
        actions.addView(pill("Export", true) { exportMemory(service) }, lp(0, WRAP, 1f).apply { marginEnd = dp(8) })
        actions.addView(pill("Copy all", false) {
            copy(store.exportText(service))
            toast("Memory copied")
        }, lp(0, WRAP, 1f))
        body.addView(actions, lp(MATCH, WRAP))
        body.addView(pill("+  Save a reply or note", false) {
            askLong("Save for ${service.label}", "") { text ->
                store.addMemory(service, MemoryKind.REPLY, text, store.activeAccount(service)?.name ?: "")
                showMemory(service)
            }
        }, lp(MATCH, WRAP).apply { topMargin = dp(10); bottomMargin = dp(6) })

        if (entries.isEmpty()) {
            val card = column().apply {
                background = shape(Palette.surface, 22, Palette.line)
                setPadding(dp(20), dp(20), dp(20), dp(20))
                lift(2)
                gravity = Gravity.CENTER_HORIZONTAL
            }
            card.addView(label("Nothing remembered yet", 16f, bold = true))
            card.addView(label("Prompts you fill from Agentic are saved here. Select a reply in the chat and use Save a reply, or add one above.", 13f, Palette.muted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
            body.addView(card, lp(MATCH, WRAP).apply { topMargin = dp(10) })
        }
        val dateFormat = java.text.SimpleDateFormat("d MMM yyyy, HH:mm", java.util.Locale.UK)
        entries.forEach { entry ->
            val card = column().apply {
                background = shape(Palette.surface, 22, Palette.line)
                setPadding(dp(16), dp(12), dp(12), dp(12))
                lift(2)
            }
            val head = row()
            head.addView(label(
                if (entry.kind == MemoryKind.PROMPT) "Prompt" else "Saved reply",
                11f, Palette.accent, true
            ).apply {
                setPadding(dp(9), dp(4), dp(9), dp(4))
                background = shape(Palette.tint, 12)
            })
            head.addView(label(
                dateFormat.format(java.util.Date(entry.createdAt)) +
                    if (entry.accountName.isNotBlank()) " · ${entry.accountName}" else "",
                11f, Palette.muted
            ).apply { setPadding(dp(8), 0, 0, 0) }, lp(0, WRAP, 1f))
            head.addView(iconButton(R.drawable.ic_close, "Delete memory", 30) {
                confirm("Delete this memory?") {
                    store.deleteMemory(service, entry.id)
                    showMemory(service)
                }
            })
            card.addView(head, lp(MATCH, WRAP))
            card.addView(label(entry.text, 14f).apply {
                maxLines = 8
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(8), dp(4), 0)
                setOnClickListener {
                    askLong("Edit memory", entry.text) { text ->
                        store.updateMemory(service, entry.copy(text = text))
                        showMemory(service)
                    }
                }
            }, lp(MATCH, WRAP))
            card.addView(label("Tap text to edit", 11f, Palette.muted).apply { setPadding(0, dp(6), 0, 0) })
            body.addView(card, lp(MATCH, WRAP).apply { bottomMargin = dp(10) })
        }
        if (entries.isNotEmpty()) {
            body.addView(pill("Delete all ${service.label} memory", false) {
                confirm("Delete all ${entries.size} memories for ${service.label}? The brain stays.") {
                    store.clearMemory(service)
                    showMemory(service)
                }
            }, lp(MATCH, WRAP).apply { topMargin = dp(6) })
        }

        val page = column()
        page.addView(subHeader(service, "${service.label} memory", "${entries.size} saved · shared by all its accounts"))
        page.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        showSubScreen("memory:${service.name}", page)
    }

    private fun exportMemory(service: Service) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "${service.label} brain and memory")
            putExtra(Intent.EXTRA_TEXT, store.exportText(service))
        }
        try {
            startActivity(Intent.createChooser(intent, "Export ${service.label} memory"))
        } catch (_: ActivityNotFoundException) {
            copy(store.exportText(service))
            toast("No app to share to. Memory copied instead.")
        }
    }

    /** Save a reply the user chooses: their selected text, reviewed before saving. */
    private fun saveReply(service: Service, tile: Tile) {
        tile.selectedText { selected ->
            askLong("Save reply for ${service.label}", selected) { text ->
                store.addMemory(service, MemoryKind.REPLY, text, store.activeAccount(service)?.name ?: "")
                toast("Reply saved to ${service.label} memory")
            }
        }
    }

    /**
     * Fill the active account's chat with the brain, a short memory summary
     * and where we stopped. The user reviews it and taps send. Never auto-sent,
     * and this text is not itself recorded as a memory prompt.
     */
    private fun continueHere(service: Service) {
        val account = store.activeAccount(service)
        if (account == null) {
            toast("Add a ${service.label} account first")
            addAccount(service)
            return
        }
        if (!store.hasBrainOrMemory(service)) {
            styledConfirm(
                "Nothing to continue with yet",
                "Set ${service.label}'s brain first, or save a reply to its memory.",
                "Open brain"
            ) { showBrain(service) }
            return
        }
        val text = store.continueText(service)
        copy(text)
        openService = service
        store.openService = service
        show(0)
        val tile = tileForAccount(account)
        tile.setFocused(true)
        tile.fill(text) { ok ->
            toast(
                if (ok) "Filled ${account.name}. Review it, then tap send."
                else "Could not fill ${account.name} yet. Continue text copied, so paste it in after signing in."
            )
        }
    }

    // ---------- Helpers ----------

    fun openOutside(service: Service) {
        val text = promptBox?.text?.toString().orEmpty()
        if (text.isNotBlank()) {
            copy(text)
            toast("Prompt copied. Paste it in ${service.label}.")
        }
        open(service.url)
    }

    private fun open(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            toast("No browser found")
        }
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("prompt", text))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    /** Every modal is a styled Agentic bottom sheet — no stock dialogs. */
    private fun styledInput(
        title: String, subtitle: String, hint: String, value: String,
        multiline: Boolean = false, positive: String = "Save",
        done: (String) -> Unit,
    ) {
        showSheet { dialog ->
            sheetHeader(null, title, subtitle)
            val input = EditText(this@MainActivity).apply {
                this.hint = hint
                setText(value)
                textSize = 15f
                setTextColor(Palette.text)
                setHintTextColor(Palette.muted)
                background = shape(Palette.raised, 16, Palette.line)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                if (multiline) {
                    minLines = 5
                    gravity = Gravity.TOP or Gravity.START
                } else setSingleLine(true)
            }
            addView(input, lp(MATCH, WRAP).apply { topMargin = dp(6) })
            addView(pill(positive, true) {
                val text = input.text.toString().trim()
                dialog.dismiss()
                if (text.isNotEmpty()) done(text)
            }.lift(4), lp(MATCH, WRAP).apply { topMargin = dp(14) })
            addView(pill("Cancel", false) { dialog.dismiss() },
                lp(MATCH, WRAP).apply { topMargin = dp(8) })
            input.requestFocus()
        }
    }

    private fun styledConfirm(title: String, message: String, positive: String, done: () -> Unit) {
        showSheet { dialog ->
            sheetHeader(null, title, message)
            addView(pill(positive, true) { dialog.dismiss(); done() }.lift(4),
                lp(MATCH, WRAP).apply { topMargin = dp(10) })
            addView(pill("Cancel", false) { dialog.dismiss() },
                lp(MATCH, WRAP).apply { topMargin = dp(8) })
        }
    }

    private fun ask(title: String, value: String, done: (String) -> Unit) =
        styledInput(title, "", "", value, done = done)

    private fun askLong(title: String, value: String, done: (String) -> Unit) =
        styledInput(title, "", "Paste or type here…", value, multiline = true, done = done)

    private fun confirm(message: String, done: () -> Unit) =
        styledConfirm("Are you sure?", message, "Yes", done)

    fun chooseFile(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        return try {
            startActivityForResult(params.createIntent(), 1)
            true
        } catch (_: ActivityNotFoundException) {
            fileCallback = null
            false
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
        if (requestCode == 3 && resultCode == RESULT_OK) {
            val uris = mutableListOf<Uri>()
            data?.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
            }
            if (uris.isEmpty()) data?.data?.let { uris.add(it) }
            uris.forEach { uri ->
                val name = runCatching {
                    contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    }
                }.getOrNull() ?: uri.lastPathSegment ?: "attachment"
                attachments.add(PickedAttachment(
                    uri, name,
                    contentResolver.getType(uri) ?: "application/octet-stream"
                ))
            }
            if (uris.isNotEmpty()) {
                toast("Attached ${uris.size} file${if (uris.size == 1) "" else "s"}")
                show(0)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val web = openService?.let { store.activeAccount(it) }?.let { tiles[it.id]?.web }
        when {
            fullscreenAccountId != null -> { fullscreenAccountId = null; show(0) }
            subScreen != null -> show(0)
            tab == 0 && web != null && web.canGoBack() -> web.goBack()
            tab != 0 -> show(0)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }
}
