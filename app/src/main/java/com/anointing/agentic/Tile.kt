package com.anointing.agentic

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.webkit.WebViewCompat
import org.json.JSONObject

/**
 * One agent in the accordion: a bar (site icon, agent, account, status,
 * recipient toggle) that opens downward into its live chat.
 *
 * The WebView is bound to the active account's own profile and stays alive
 * while the bar is closed. Switching account swaps in a WebView bound to the
 * other account's profile; account ids never change. The browser identity is
 * left exactly as Android provides it. Nothing is ever auto-sent.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class Tile(private val host: MainActivity, val service: Service) : LinearLayout(host) {
    var account: Account? = null
        private set
    var web: WebView? = null
        private set
    var isOpen = false
        private set

    private val body = FrameLayout(host)
    private val actionsRow: LinearLayout
    private val iconFrame: FrameLayout
    private val nameLabel: TextView
    private val statusLabel: TextView
    private val statusDot: View
    private val recipientPill: TextView
    private val chevron: ImageView
    private val accountChip: TextView
    private val progress: ProgressBar
    private var status = "Loading…"
    private var pendingFill: Pair<String, (Boolean) -> Unit>? = null

    init {
        orientation = VERTICAL
        background = host.shape(Palette.surface, 20, Palette.line)
        lift(3)
        clipToOutline = true

        // ---- The bar ----
        val bar = host.row().apply {
            setPadding(host.dp(12), host.dp(10), host.dp(8), host.dp(10))
            contentDescription = "Open ${service.label}"
            setOnClickListener { host.toggleAgent(service) }
        }
        iconFrame = host.agentIcon(service, 38)
        bar.addView(iconFrame)
        val names = host.column().apply { setPadding(host.dp(10), 0, host.dp(6), 0) }
        nameLabel = host.label(service.label, 16f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusLabel = host.label("", 12f, Palette.muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusDot = View(host).apply {
            background = host.shape(Palette.muted, 4)
            layoutParams = lp(host.dp(8), host.dp(8)).apply { marginEnd = host.dp(6) }
        }
        val statusRow = host.row()
        statusRow.addView(statusDot)
        statusRow.addView(statusLabel, lp(0, WRAP, 1f))
        names.addView(nameLabel)
        names.addView(statusRow)
        bar.addView(names, lp(0, WRAP, 1f))

        recipientPill = host.label("Send", 12f, Palette.muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(host.dp(11), host.dp(7), host.dp(11), host.dp(7))
            contentDescription = "Choose whether ${service.label} receives the shared prompt"
            setOnClickListener { host.toggleRecipient(service) }
        }
        bar.addView(recipientPill)
        chevron = ImageView(host).apply {
            setImageResource(R.drawable.ic_chevron)
            imageTintList = ColorStateList.valueOf(Palette.muted)
            contentDescription = "Open or close ${service.label}"
            layoutParams = lp(host.dp(28), host.dp(28)).apply { marginStart = host.dp(2) }
        }
        bar.addView(chevron)
        addView(bar, lp(MATCH, WRAP))

        progress = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = GONE
            progressTintList = ColorStateList.valueOf(Palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(Palette.line)
        }
        addView(progress, lp(MATCH, host.dp(3)))

        // ---- Actions, only while open ----
        actionsRow = host.row().apply {
            setPadding(host.dp(12), host.dp(2), host.dp(8), host.dp(8))
            visibility = GONE
        }
        accountChip = host.label("", 13f, Palette.accent, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(host.dp(12), host.dp(8), host.dp(12), host.dp(8))
            background = ripple(host.shape(Palette.tint, 16))
            contentDescription = "Switch ${service.label} account"
            setOnClickListener { host.switchAccount(service, this@Tile) }
        }
        actionsRow.addView(accountChip, lp(0, WRAP, 1f))
        if (service.google) {
            actionsRow.addView(host.iconButton(R.drawable.ic_open, "Open in browser", 34) { host.openOutside(service) })
        }
        actionsRow.addView(host.iconButton(R.drawable.ic_reload, "Reload", 34) { web?.reload() })
        actionsRow.addView(host.iconButton(R.drawable.ic_more, "${service.label} options", 34) { host.agentMenu(service, this) })
        addView(actionsRow, lp(MATCH, WRAP))

        body.visibility = GONE
        addView(body, lp(MATCH, 0, 1f))
        refreshHeader()
    }

    fun refreshHeader() {
        val display = host.agentDisplayName(service)
        nameLabel.text = display
        statusLabel.text = when {
            account == null -> "No account yet · tap to add"
            display != service.label -> "${service.label} · ${account!!.name} · $status"
            else -> "${account!!.name} · $status"
        }
        val dotColor = when {
            account == null -> Palette.muted
            status == "Ready" -> Palette.success
            status.startsWith("Couldn't") -> Palette.danger
            else -> Palette.warning
        }
        statusDot.background = host.shape(dotColor, 4)
        background = host.shape(Palette.surface, 20, if (isOpen) Palette.accent else Palette.line)
        val on = host.isRecipient(service)
        recipientPill.text = if (on) "✓ Send" else "Send"
        recipientPill.setTextColor(if (on) Palette.surface else Palette.muted)
        recipientPill.background = ripple(
            if (on) host.gradient(16) else host.shape(Palette.raised, 16, Palette.line)
        )
        accountChip.text = (account?.name ?: "Add account") + "  ▾"
        host.refreshAgentIcon(iconFrame, service)
    }

    private fun setStatus(value: String) {
        status = value
        refreshHeader()
    }

    /** Open/close visuals. The host animates this card's height weight. */
    fun setOpen(open: Boolean, animateChevron: Boolean = true) {
        isOpen = open
        actionsRow.visibility = if (open) VISIBLE else GONE
        if (open) {
            body.visibility = VISIBLE
            ensureWeb()
        }
        if (animateChevron) {
            chevron.animate().rotation(if (open) 180f else 0f).setDuration(240).start()
        } else {
            chevron.rotation = if (open) 180f else 0f
        }
        refreshHeader()
    }

    fun bodyVisibleForAnimation() {
        body.visibility = VISIBLE
    }

    fun hideBody() {
        if (!isOpen) body.visibility = GONE
    }

    /** Point this agent at an account (or none), keeping the card alive. */
    fun setAccount(next: Account?) {
        if (next?.id == account?.id) {
            account = next
            refreshHeader()
            if (next != null && web == null && isOpen) ensureWeb()
            return
        }
        pendingFill?.second?.invoke(false)
        pendingFill = null
        web?.let { body.removeView(it); it.destroy() }
        web = null
        account = next
        status = "Loading…"
        body.removeAllViews()
        if (next == null) showEmpty() else if (isOpen) ensureWeb()
        refreshHeader()
    }

    /** Create the WebView if needed, so a closed recipient can still be filled. */
    fun ensureWeb() {
        val current = account ?: run { showEmpty(); return }
        if (web != null) return
        body.removeAllViews()
        val view = createWeb(current)
        web = view
        body.addView(view, ViewGroup.LayoutParams(MATCH, MATCH))
    }

    private fun showEmpty() {
        body.removeAllViews()
        val empty = host.column().apply {
            gravity = Gravity.CENTER
            setPadding(host.dp(24), host.dp(24), host.dp(24), host.dp(24))
        }
        empty.addView(host.agentIcon(service, 52), lp(host.dp(52), host.dp(52)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        empty.addView(host.label("No ${service.label} account yet", 16f, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, host.dp(12), 0, 0)
        })
        empty.addView(host.label("Add an account, then sign in on the real ${service.label} site. Agentic never reads or stores your password.", 13f, Palette.muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, host.dp(6), 0, host.dp(14))
        })
        empty.addView(host.pill("+  Add ${service.label} account", true) { host.addAccount(service) })
        body.addView(empty, ViewGroup.LayoutParams(MATCH, MATCH))
    }

    private fun showError() {
        // Keep the WebView underneath; the card explains and offers a retry.
        if (body.findViewWithTag<View>("error") != null) return
        val card = host.column().apply {
            tag = "error"
            gravity = Gravity.CENTER
            setPadding(host.dp(24), host.dp(24), host.dp(24), host.dp(24))
            setBackgroundColor(Palette.surface)
        }
        card.addView(host.label("Couldn't load ${service.label}", 16f, bold = true).apply { gravity = Gravity.CENTER })
        card.addView(host.label("Check your connection, then try again.", 13f, Palette.muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, host.dp(6), 0, host.dp(14))
        })
        card.addView(host.pill("Try again", true) {
            body.findViewWithTag<View>("error")?.let { body.removeView(it) }
            setStatus("Loading…")
            web?.reload() ?: ensureWeb()
        })
        if (service.google) {
            card.addView(host.pill("Open in browser", false) { host.openOutside(service) }.apply {
                (layoutParams as? LinearLayout.LayoutParams)?.topMargin = host.dp(8)
            })
        }
        body.addView(card, ViewGroup.LayoutParams(MATCH, MATCH))
    }

    private fun hideError() {
        body.findViewWithTag<View>("error")?.let { body.removeView(it) }
    }

    private fun createWeb(forAccount: Account): WebView {
        val view = WebView(host)
        // Must happen before anything else touches the WebView.
        WebViewCompat.setProfile(view, forAccount.id)
        val cookies = WebViewCompat.getProfile(view).cookieManager
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(view, true)

        view.setBackgroundColor(Palette.surface)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            builtInZoomControls = true
            displayZoomControls = false
            // No user-agent override: the site sees the real browser identity.
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                val uri: Uri = request.url
                if (uri.scheme == "https" || uri.scheme == "http") return false
                if (uri.scheme == "mailto" || uri.scheme == "tel") {
                    try {
                        host.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: ActivityNotFoundException) {
                    }
                }
                return true
            }

            override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                setStatus("Loading…")
                hideError()
                if (favicon != null) host.onFavicon(service, favicon)
            }

            override fun onPageFinished(v: WebView, url: String?) {
                setStatus("Ready")
                progress.visibility = GONE
                val pending = pendingFill
                if (pending != null) {
                    pendingFill = null
                    // Give the chat box a moment to appear, then fill. Never send.
                    v.postDelayed({ fillNow(pending.first, pending.second) }, 700)
                }
            }

            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    setStatus("Couldn't load")
                    progress.visibility = GONE
                    showError()
                    pendingFill?.second?.invoke(false)
                    pendingFill = null
                }
            }

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                body.removeView(v)
                v.destroy()
                if (web === v) web = null
                ensureWeb()
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onReceivedIcon(v: WebView, icon: Bitmap?) {
                if (icon != null) host.onFavicon(service, icon)
            }

            override fun onProgressChanged(v: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) VISIBLE else GONE
            }

            override fun onShowFileChooser(v: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams) =
                host.chooseFile(callback, params)
        }
        view.loadUrl(forAccount.service.url)
        return view
    }

    /**
     * Types [text] into the chat box without sending it. Only textareas and rich-text
     * boxes on the service's own site are touched, never login inputs.
     * If the page is still loading, the fill waits for it. The user taps send.
     */
    fun fill(text: String, done: (Boolean) -> Unit) {
        if (account == null) return done(false)
        ensureWeb()
        val view = web ?: return done(false)
        val hostName = view.url?.let { Uri.parse(it).host }
        if (!service.owns(hostName) || status == "Loading…") {
            pendingFill?.second?.invoke(false)
            pendingFill = text to done
            if (view.url == null) view.loadUrl(service.url)
            // Do not wait forever on a page that never finishes.
            view.postDelayed({
                if (pendingFill?.first == text) {
                    val pending = pendingFill
                    pendingFill = null
                    if (pending != null) fillNow(pending.first, pending.second)
                }
            }, 12000)
            return
        }
        fillNow(text, done)
    }

    private fun fillNow(text: String, done: (Boolean) -> Unit) {
        val view = web ?: return done(false)
        if (!service.owns(view.url?.let { Uri.parse(it).host })) return done(false)
        val script = """
            (function(t){
              var boxes = Array.from(document.querySelectorAll('textarea, [contenteditable="true"]'))
                .filter(function(e){ var r = e.getBoundingClientRect(); return r.width > 40 && r.height > 10 && !e.disabled && !e.readOnly; });
              var el = boxes[boxes.length - 1];
              if (!el) return false;
              el.focus();
              if (el.tagName === 'TEXTAREA') {
                Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set.call(el, t);
                el.dispatchEvent(new Event('input', {bubbles: true}));
                return true;
              }
              document.execCommand('selectAll', false, null);
              return document.execCommand('insertText', false, t);
            })(${JSONObject.quote(text)})
        """.trimIndent()
        view.evaluateJavascript(script) { done(it == "true") }
    }

    /** Text the user has selected in the chat, for saving a reply they choose. */
    fun selectedText(done: (String) -> Unit) {
        val view = web ?: return done("")
        if (!service.owns(view.url?.let { Uri.parse(it).host })) return done("")
        view.evaluateJavascript("window.getSelection ? window.getSelection().toString() : ''") { raw ->
            done(runCatching { JSONObject("{\"v\":$raw}").getString("v") }.getOrDefault(""))
        }
    }

    fun destroy() {
        pendingFill = null
        web?.let { body.removeView(it); it.destroy() }
        web = null
    }
}
