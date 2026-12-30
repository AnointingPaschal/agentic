package com.anointing.agentic

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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
import androidx.webkit.WebViewFeature

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private val tiles = LinkedHashMap<Service, Tile>()
    private val iconFrames = mutableListOf<Pair<Service, FrameLayout>>()
    private var tab = 0
    private var openService: Service? = null
    private var recipientLabel: android.widget.TextView? = null
    private var accordion: LinearLayout? = null
    private var subScreen: String? = null
    private var accordionHint: View? = null
    private var draft = ""
    private var promptBox: EditText? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var profilesSupported = false

    private val tabs = listOf(
        "Agents" to R.drawable.ic_grid,
        "Accounts" to R.drawable.ic_people,
        "Prompts" to R.drawable.ic_bookmark,
        "Settings" to R.drawable.ic_settings,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        openService = store.openService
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
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        if (profilesSupported) {
            store.accounts.forEach { ProfileStore.getInstance().getProfile(it.id)?.cookieManager?.flush() }
        }
    }

    override fun onDestroy() {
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
        accordion = null
        accordionHint = null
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
        if (!profilesSupported) {
            page.addView(header("Update needed", "Separate logins need a newer Android System WebView."))
            page.addView(pill("Open Play Store", true) {
                open("https://play.google.com/store/apps/details?id=com.google.android.webview")
            }, lp(MATCH, WRAP).apply { setMargins(dp(16), dp(8), dp(16), 0) })
            return page
        }

        val top = row().apply { setPadding(dp(16), dp(10), dp(16), dp(8)) }
        top.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_mark)
            background = shape(Palette.surface, 14, Palette.line)
            clipToOutline = true
            lift(3)
        }, lp(dp(42), dp(42)))
        val titles = column().apply { setPadding(dp(10), 0, 0, 0) }
        titles.addView(label("Agentic", 20f, bold = true))
        titles.addView(label("Tap an agent to open it. Choose who receives your prompt.", 12f, Palette.muted))
        top.addView(titles, lp(0, WRAP, 1f))
        page.addView(top, lp(MATCH, WRAP))

        // Accordion: five agent bars stacked vertically. The open one fills
        // the free space; the others stay as bars. WebViews stay alive.
        if (openService == null) {
            openService = Service.values().firstOrNull { store.isRecipient(it) && store.activeAccount(it) != null }
                ?: Service.MUSE
        }
        val stack = column().apply {
            setPadding(dp(12), dp(2), dp(12), dp(2))
            clipToPadding = false
        }
        accordion = stack
        Service.values().forEach { service ->
            val tile = tiles.getOrPut(service) { Tile(this, service) }
            tile.setAccount(store.activeAccount(service))
            val open = service == openService
            tile.setOpen(open, animateChevron = false)
            if (!open) tile.hideBody()
            if (store.isRecipient(service)) tile.ensureWeb()
            stack.addView(tile, lp(MATCH, if (open) 0 else WRAP, if (open) 1f else 0f).apply {
                setMargins(0, dp(4), 0, dp(4))
            })
        }
        val hint = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = if (openService == null) View.VISIBLE else View.GONE
        }
        hint.addView(label("Tap an agent above to open it", 15f, Palette.muted, true).apply { gravity = Gravity.CENTER })
        hint.addView(label("Its chat opens here. The other agents stay as bars, and their chats stay alive.", 13f, Palette.muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })
        accordionHint = hint
        stack.addView(hint, lp(MATCH, if (openService == null) 0 else WRAP, if (openService == null) 1f else 0f))
        page.addView(stack, lp(MATCH, 0, 1f))
        page.addView(composer(), lp(MATCH, WRAP).apply { setMargins(dp(12), dp(6), dp(12), dp(10)) })
        return page
    }

    /** Tap a bar: open it downward, closing the previous one, with animation. */
    fun toggleAgent(service: Service) {
        val stack = accordion ?: run { openService = service; show(0); return }
        val next = if (openService == service) null else service
        val previous = openService
        openService = next
        store.openService = next
        if (next != null) accordionHint?.visibility = View.GONE
        // Make both bodies visible for the animation, then settle.
        previous?.let { tiles[it]?.bodyVisibleForAnimation() }
        next?.let { tiles[it]?.setOpen(true) }
        if (previous != null && previous != next) tiles[previous]?.setOpen(false)

        val startWeights = Service.values().map { svc ->
            (tiles[svc]?.layoutParams as? LinearLayout.LayoutParams)?.weight ?: 0f
        }
        val endWeights = Service.values().map { if (it == next) 1f else 0f }
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { animator ->
                val t = animator.animatedValue as Float
                Service.values().forEachIndexed { i, svc ->
                    val tile = tiles[svc] ?: return@forEachIndexed
                    val params = tile.layoutParams as LinearLayout.LayoutParams
                    params.weight = startWeights[i] + (endWeights[i] - startWeights[i]) * t
                    params.height = if (params.weight > 0.001f) 0 else WRAP
                    tile.layoutParams = params
                }
                stack.requestLayout()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    Service.values().forEach { svc ->
                        val tile = tiles[svc] ?: return@forEach
                        val params = tile.layoutParams as LinearLayout.LayoutParams
                        val open = svc == openService
                        params.weight = if (open) 1f else 0f
                        params.height = if (open) 0 else WRAP
                        tile.layoutParams = params
                        tile.hideBody()
                    }
                    accordionHint?.let { hint ->
                        val params = hint.layoutParams as LinearLayout.LayoutParams
                        val showHint = openService == null
                        params.weight = if (showHint) 1f else 0f
                        params.height = if (showHint) 0 else WRAP
                        hint.layoutParams = params
                        hint.visibility = if (showHint) View.VISIBLE else View.GONE
                    }
                    stack.requestLayout()
                }
            })
            start()
        }
    }

    fun isRecipient(service: Service) = store.isRecipient(service)

    fun agentDisplayName(service: Service) = store.brain(service).name.ifBlank { service.label }

    fun toggleRecipient(service: Service) {
        if (store.activeAccount(service) == null) {
            toast("Add a ${service.label} account first")
            openService = service
            store.openService = service
            show(0)
            return
        }
        val on = !store.isRecipient(service)
        store.setRecipient(service, on)
        tiles[service]?.refreshHeader()
        if (on) tiles[service]?.ensureWeb()
        updateRecipientLabel()
    }

    private fun recipientNames(): List<Service> =
        Service.values().filter { store.isRecipient(it) && store.activeAccount(it) != null }

    private fun updateRecipientLabel() {
        val names = recipientNames()
        recipientLabel?.text = if (names.isEmpty()) "Fill: nobody chosen yet"
        else "Fill: " + names.joinToString(", ") { agentDisplayName(it) }
    }

    private fun chooseRecipients() {
        val services = Service.values().filter { store.activeAccount(it) != null }
        if (services.isEmpty()) {
            toast("Add an account first")
            return
        }
        val checked = services.map { store.isRecipient(it) }.toBooleanArray()
        AlertDialog.Builder(this).setTitle("Who receives the prompt?")
            .setMultiChoiceItems(
                services.map { "${agentDisplayName(it)} (${it.label}) · ${store.activeAccount(it)?.name}" }.toTypedArray(), checked
            ) { _, i, on -> checked[i] = on }
            .setPositiveButton("Done") { _, _ ->
                services.forEachIndexed { i, service ->
                    store.setRecipient(service, checked[i])
                    tiles[service]?.refreshHeader()
                    if (checked[i]) tiles[service]?.ensureWeb()
                }
                updateRecipientLabel()
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        tiles[service]?.refreshHeader()
    }

    /** Switch which account an agent is using, from its header. It stays open. */
    fun switchAccount(service: Service, tile: Tile?) {
        val mine = store.accountsOf(service)
        if (mine.isEmpty()) return addAccount(service)
        val active = store.activeAccount(service)
        val names = mine.map { (if (it.id == active?.id) "● " else "○ ") + it.name }.toTypedArray() + "+ Add account"
        AlertDialog.Builder(this).setTitle("${service.label} accounts")
            .setItems(names) { _, i ->
                if (i >= mine.size) {
                    addAccount(service)
                } else {
                    val chosen = mine[i]
                    store.setActive(chosen)
                    store.setRecipient(service, true)
                    tiles[service]?.setAccount(chosen)
                    tiles[service]?.refreshHeader()
                    updateRecipientLabel()
                    if (tab != 0) show(tab)
                    toast("${service.label} is now ${chosen.name}")
                    if (store.hasBrainOrMemory(service)) {
                        AlertDialog.Builder(this)
                            .setTitle("Continue here?")
                            .setMessage("Fill ${chosen.name} with ${agentDisplayName(service)}'s instructions, a short summary of memory and where you stopped. You review it and tap send.")
                            .setPositiveButton("Continue here") { _, _ -> continueHere(service) }
                            .setNegativeButton("Not now", null)
                            .show()
                    }
                }
            }.show()
    }

    fun agentMenu(service: Service, tile: Tile) {
        val account = store.activeAccount(service)
        val options = mutableListOf("Continue here", "Save a reply", "Brain", "Memory (${store.memory(service).size})", "Switch account", "Add account")
        if (account != null) options.add("Manage ${account.name}")
        options.add("Reload")
        if (service.google) options.add("Open in browser")
        AlertDialog.Builder(this).setTitle(service.label)
            .setItems(options.toTypedArray()) { _, i ->
                when (options[i]) {
                    "Continue here" -> continueHere(service)
                    "Save a reply" -> saveReply(service, tile)
                    "Brain" -> showBrain(service)
                    "Switch account" -> switchAccount(service, tile)
                    "Add account" -> addAccount(service)
                    "Reload" -> tile.web?.reload()
                    "Open in browser" -> openOutside(service)
                    else -> if (options[i].startsWith("Memory")) showMemory(service) else account?.let { manage(it) }
                }
            }.show()
    }

    private fun composer(): View {
        val wrap = column()
        val summary = row().apply { setPadding(dp(6), 0, dp(2), dp(6)) }
        recipientLabel = label("", 12f, Palette.muted, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        updateRecipientLabel()
        summary.addView(recipientLabel, lp(0, WRAP, 1f))
        summary.addView(label("Choose", 12f, Palette.accent, true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = ripple(shape(Palette.tint, 14))
            contentDescription = "Choose which agents receive the prompt"
            setOnClickListener { chooseRecipients() }
        })
        wrap.addView(summary, lp(MATCH, WRAP))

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
        }
        promptBox = box
        bar.addView(iconButton(R.drawable.ic_bookmark, "Saved prompts", 40) { show(2) }.apply {
            (this as ImageView).imageTintList = ColorStateList.valueOf(Palette.accent)
            background = ripple(shape(Palette.tint, 20))
            (layoutParams as LinearLayout.LayoutParams).marginStart = 0
        })
        bar.addView(box, lp(0, WRAP, 1f))
        bar.addView(iconButton(R.drawable.ic_send, "Fill chosen chats", 44) { fillAll(box.text.toString()) }.apply {
            (this as ImageView).imageTintList = ColorStateList.valueOf(Palette.surface)
            background = ripple(gradient(22))
        })
        wrap.addView(bar, lp(MATCH, WRAP))
        return wrap
    }

    private fun fillAll(text: String) {
        if (text.isBlank()) return
        val targets = recipientNames()
        if (targets.isEmpty()) {
            toast("Choose at least one agent to receive the prompt")
            chooseRecipients()
            return
        }
        copy(text)
        var left = targets.size
        val filled = mutableListOf<Service>()
        val missed = mutableListOf<Service>()
        targets.forEach { service ->
            val tile = tiles.getOrPut(service) { Tile(this, service) }
            tile.setAccount(store.activeAccount(service))
            tile.fill(text) { ok ->
                if (ok) {
                    filled.add(service)
                    store.addMemory(service, MemoryKind.PROMPT, text, store.activeAccount(service)?.name ?: "")
                } else missed.add(service)
                if (--left == 0) {
                    if (missed.isEmpty()) {
                        draft = ""
                        promptBox?.setText("")
                    }
                    toast(
                        when {
                            missed.isEmpty() -> "Filled ${filled.joinToString(", ") { agentDisplayName(it) }}. Tap send in each chat."
                            filled.isEmpty() -> "Could not fill yet. Prompt copied, so paste it in. Open each agent and sign in first."
                            else -> "Filled ${filled.joinToString(", ") { agentDisplayName(it) }}. Prompt copied for ${missed.joinToString(", ") { agentDisplayName(it) }}."
                        }
                    )
                }
            }
        }
    }

    private fun detach(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun dropTile(service: Service) {
        val tile = tiles.remove(service) ?: return
        detach(tile)
        tile.destroy()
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
                        store.setRecipient(service, true)
                        tiles[service]?.setAccount(account)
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
            val services = Service.values()
            AlertDialog.Builder(this).setTitle("Add account for which agent?")
                .setItems(services.map { it.label }.toTypedArray()) { _, i -> addAccount(services[i]) }
                .show()
            return
        }
        ask("New ${service.label} account", store.nextAccountName(service)) { name ->
            val account = store.add(name, service, makeActive = true)
            tiles[service]?.setAccount(account)
            toast("$name added. Sign in on the ${service.label} site.")
            show(if (tab == 1) 1 else 0)
        }
    }

    private fun manage(account: Account) {
        val backTab = if (subScreen == null) tab else 0
        val isActive = store.activeAccount(account.service)?.id == account.id
        val options = mutableListOf<String>()
        if (!isActive) options.add("Make active")
        options.addAll(listOf("Rename", "Sign out and clear data", "Delete"))
        AlertDialog.Builder(this).setTitle(account.name)
            .setItems(options.toTypedArray()) { _, i ->
                when (options[i]) {
                    "Make active" -> {
                        store.setActive(account)
                        store.setRecipient(account.service, true)
                        tiles[account.service]?.setAccount(account)
                        show(backTab)
                    }
                    "Rename" -> ask("Rename", account.name) { name ->
                        store.update(account.copy(name = name))
                        tiles[account.service]?.let { tile ->
                            if (tile.account?.id == account.id) tile.setAccount(account.copy(name = name))
                        }
                        show(backTab)
                    }
                    "Sign out and clear data" -> confirm("Clear all data for ${account.name}?") {
                        clear(account)
                        toast("Cleared ${account.name}")
                        show(backTab)
                    }
                    else -> confirm("Delete ${account.name} and its login?") {
                        clear(account)
                        store.remove(account)
                        store.pendingWipe = store.pendingWipe + account.id
                        // Point the live tile at the fallback account, if one remains.
                        val next = store.activeAccount(account.service)
                        tiles[account.service]?.setAccount(next)
                        show(backTab)
                    }
                }
            }.show()
    }

    private fun clear(account: Account) {
        if (tiles[account.service]?.account?.id == account.id) dropTile(account.service)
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
            "Sending" to "Agentic fills the chat boxes. You tap send. Some sites limit scripts or multiple accounts, so check their terms.",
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
        accordion = null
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
            tiles[service]?.refreshHeader()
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
            AlertDialog.Builder(this)
                .setTitle("Nothing to continue with yet")
                .setMessage("Set ${service.label}'s brain first, or save a reply to its memory.")
                .setPositiveButton("Open brain") { _, _ -> showBrain(service) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val text = store.continueText(service)
        copy(text)
        openService = service
        store.openService = service
        if (tab != 0 || subScreen != null) show(0)
        val tile = tiles.getOrPut(service) { Tile(this, service) }
        tile.setAccount(account)
        tile.setOpen(true, animateChevron = false)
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

    private fun ask(title: String, value: String, done: (String) -> Unit) {
        val input = EditText(this).apply { setText(value) }
        val frame = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        AlertDialog.Builder(this).setTitle(title).setView(frame)
            .setPositiveButton("Save") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askLong(title: String, value: String, done: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(value)
            hint = "Paste or type here…"
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
        }
        val frame = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        AlertDialog.Builder(this).setTitle(title).setView(frame)
            .setPositiveButton("Save") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirm(message: String, done: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("Yes") { _, _ -> done() }
            .setNegativeButton("Cancel", null).show()
    }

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
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val web = openService?.let { tiles[it]?.web }
        when {
            subScreen != null -> show(0)
            tab == 0 && web != null && web.canGoBack() -> web.goBack()
            tab == 0 && openService != null -> openService?.let { toggleAgent(it) }
            tab != 0 -> show(0)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }
}
