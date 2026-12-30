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
    private val tiles = LinkedHashMap<String, Tile>()
    private var tab = 0
    private var screens = 2
    private var expanded: String? = null
    private var draft = ""
    private var promptBox: EditText? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var profilesSupported = false

    private val tabs = listOf(
        "Grid" to R.drawable.ic_grid,
        "Accounts" to R.drawable.ic_people,
        "Prompts" to R.drawable.ic_bookmark,
        "Settings" to R.drawable.ic_settings,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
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
        promptBox?.let { draft = it.text.toString() }
        promptBox = null
        tab = index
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
                setOnClickListener { expanded = null; show(i) }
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

        val inGrid = store.accounts.filter { it.inGrid }
        val chosen = inGrid.take(screens)
        val open = expanded

        val top = row().apply { setPadding(dp(16), dp(10), dp(12), dp(8)) }
        top.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            scaleX = 1f
            background = shape(Palette.surface, 14, Palette.line)
            clipToOutline = true
            lift(3)
        }, lp(dp(42), dp(42)))
        val titles = column().apply { setPadding(dp(10), 0, 0, 0) }
        titles.addView(label("Agentic", 20f, bold = true))
        titles.addView(label("${chosen.size} live now", 12f, Palette.muted))
        top.addView(titles, lp(0, WRAP, 1f))
        if (open == null) {
            val segments = row().apply {
                background = shape(Palette.surface, 20, Palette.line)
                setPadding(dp(3), dp(3), dp(3), dp(3))
                lift(2)
            }
            (1..4).forEach { n ->
                val on = n == screens
                segments.addView(label("$n", 13f, if (on) Palette.surface else Palette.muted, true).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "$n screens"
                    background = ripple(if (on) gradient(16) else shape(Palette.surface, 16))
                    setOnClickListener { screens = n; show(0) }
                }, lp(dp(32), dp(32)))
            }
            top.addView(segments)
        } else {
            top.addView(iconButton(R.drawable.ic_close, "Back to grid") { expanded = null; show(0) })
        }
        page.addView(top, lp(MATCH, WRAP))
        if (open == null) page.addView(accountStrip(), lp(MATCH, WRAP))

        val visible = chosen.filter { expanded == null || it.id == expanded }
        val grid = column().apply {
            setPadding(dp(8), 0, dp(8), 0)
            clipToPadding = false
        }
        if (visible.isEmpty()) {
            grid.gravity = Gravity.CENTER
            grid.addView(label("No accounts in the grid yet", 15f, Palette.muted))
            grid.addView(pill("Choose accounts", true) { show(1) }, lp(WRAP, WRAP).apply { topMargin = dp(12) })
        } else {
            val rows = when (visible.size) {
                1 -> listOf(visible)
                2 -> visible.map { listOf(it) }
                3 -> listOf(visible.take(1), visible.drop(1))
                else -> visible.chunked(2)
            }
            rows.forEach { cells ->
                val line = LinearLayout(this)
                cells.forEach { account ->
                    val tile = tiles.getOrPut(account.id) { Tile(this, account) }
                    tile.setCompact(expanded == null && visible.size >= 3 && cells.size > 1)
                    line.addView(tile, lp(0, MATCH, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
                }
                grid.addView(line, lp(MATCH, 0, 1f))
            }
        }
        page.addView(grid, lp(MATCH, 0, 1f))
        page.addView(composer(), lp(MATCH, WRAP).apply { setMargins(dp(12), dp(6), dp(12), dp(10)) })
        return page
    }

    /** Every account as a chip; tap to put it in the grid or take it out. */
    private fun accountStrip(): View {
        val strip = row().apply { setPadding(dp(14), dp(2), dp(14), dp(8)) }
        store.accounts.forEach { account ->
            val on = account.inGrid
            val chip = row().apply {
                background = ripple(shape(if (on) Palette.tint else Palette.surface, 18, if (on) Palette.accent else Palette.line))
                setPadding(dp(5), dp(4), dp(12), dp(4))
                setOnClickListener {
                    store.update(account.copy(inGrid = !on))
                    if (on) dropTile(account.id)
                    else if (store.accounts.count { it.inGrid } > screens) toast("Choose more screens to see it")
                    show(0)
                }
            }
            chip.addView(avatar(account.service, 24))
            chip.addView(label(account.name, 12f, if (on) Palette.accent else Palette.muted, on).apply {
                setPadding(dp(7), 0, 0, 0)
            })
            strip.addView(chip, lp(WRAP, WRAP).apply { marginEnd = dp(7) })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }
    }

    private fun composer(): View {
        val bar = row().apply {
            background = shape(Palette.surface, 28, Palette.line)
            setPadding(dp(8), dp(5), dp(6), dp(5))
            lift(6)
        }
        val box = EditText(this).apply {
            hint = "Ask all your agents…"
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
        bar.addView(iconButton(R.drawable.ic_send, "Fill all chats", 44) { fillAll(box.text.toString()) }.apply {
            (this as ImageView).imageTintList = ColorStateList.valueOf(Palette.surface)
            background = ripple(gradient(22))
        })
        return bar
    }

    private fun fillAll(text: String) {
        if (text.isBlank()) return
        val targets = tiles.values.filter { it.isAttachedToWindow }
        if (targets.isEmpty()) return
        copy(text)
        var left = targets.size
        var filled = 0
        targets.forEach { tile ->
            tile.fill(text) { ok ->
                if (ok) filled++
                if (--left == 0) {
                    toast(
                        if (filled == targets.size) "Filled $filled. Tap send in each chat."
                        else "Filled $filled of ${targets.size}. Prompt copied, so paste it into the rest."
                    )
                }
            }
        }
    }

    fun toggleExpand(id: String) {
        expanded = if (expanded == null) id else null
        show(0)
    }

    private fun detach(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun dropTile(id: String) {
        tiles.remove(id)?.let { detach(it); it.destroy() }
        if (expanded == id) expanded = null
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

    private fun accountsScreen() = list("Accounts", "${store.accounts.size} saved, each with its own login") {
        addView(pill("+  Add account", true) { addAccount() }.lift(4), lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        Service.values().forEach { service ->
            val mine = store.accounts.filter { it.service == service }
            if (mine.isEmpty()) return@forEach
            section(service.label)
            mine.forEach { account ->
                val card = card()
                card.addView(avatar(service, 44))
                val names = column().apply { setPadding(dp(12), 0, dp(6), 0) }
                names.addView(label(account.name, 16f, bold = true))
                names.addView(label("Tap to manage", 12f, Palette.muted))
                names.setOnClickListener { manage(account) }
                card.addView(names, lp(0, WRAP, 1f))
                card.addView(android.widget.Switch(this@MainActivity).apply {
                    contentDescription = "Show ${account.name} in grid"
                    isChecked = account.inGrid
                    setOnCheckedChangeListener { _, on ->
                        store.update(account.copy(inGrid = on))
                        if (!on) dropTile(account.id)
                    }
                })
            }
        }
    }

    private fun addAccount() {
        val services = Service.values()
        AlertDialog.Builder(this).setTitle("Add account")
            .setItems(services.map { it.label }.toTypedArray()) { _, i ->
                val service = services[i]
                val number = store.accounts.count { it.service == service } + 1
                store.add("${service.label} $number", service, true)
                show(1)
            }.show()
    }

    private fun manage(account: Account) {
        AlertDialog.Builder(this).setTitle(account.name)
            .setItems(arrayOf("Rename", "Sign out and clear data", "Delete")) { _, i ->
                when (i) {
                    0 -> ask("Rename", account.name) { store.update(account.copy(name = it)); dropTile(account.id); show(1) }
                    1 -> confirm("Clear all data for ${account.name}?") { clear(account.id); toast("Cleared") }
                    else -> confirm("Delete ${account.name} and its login?") {
                        clear(account.id)
                        store.accounts.removeAll { it.id == account.id }
                        store.pendingWipe = store.pendingWipe + account.id
                        store.save()
                        show(1)
                    }
                }
            }.show()
    }

    private fun clear(id: String) {
        dropTile(id)
        if (!profilesSupported) return
        ProfileStore.getInstance().getProfile(id)?.let {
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
            "Separate logins" to if (profilesSupported) "Supported on this phone" else "Update Android System WebView",
            "Your passwords" to "You type them into the real sites. Agentic does not read or store them.",
            "Gemini and Flow" to "Google may refuse to sign in here. Use the arrow button to open the site in your browser.",
            "Sending" to "Agentic fills the chat boxes. You tap send. Some sites limit scripts or multiple accounts, so check their terms.",
        ).forEach { (title, detail) ->
            val card = card()
            val words = column().apply { setPadding(0, 0, dp(4), 0) }
            words.addView(label(title, 15f, bold = true))
            words.addView(label(detail, 13f, Palette.muted))
            card.addView(words, lp(0, WRAP, 1f))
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
        val web = expanded?.let { tiles[it]?.web }
        when {
            tab == 0 && web != null && web.canGoBack() -> web.goBack()
            tab == 0 && expanded != null -> { expanded = null; show(0) }
            tab != 0 -> show(0)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }
}
