package com.anointing.agentic

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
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
import android.widget.LinearLayout
import androidx.webkit.WebViewCompat
import org.json.JSONObject

/**
 * One agent's live chat: a header (site icon, account, switcher) and a WebView
 * bound to the active account's own profile. Switching account swaps the
 * WebView for one bound to the other account's profile; ids never change.
 * The browser identity is left exactly as Android provides it.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class Tile(private val host: MainActivity, firstAccount: Account) : LinearLayout(host) {
    var account: Account = firstAccount
        private set
    val service: Service get() = account.service

    private val body = FrameLayout(host)
    var web: WebView = createWeb(firstAccount)
        private set

    private val extras = mutableListOf<View>()
    private lateinit var iconFrame: FrameLayout
    private lateinit var nameLabel: android.widget.TextView
    private lateinit var statusLabel: android.widget.TextView
    private var status = "Loading…"

    init {
        orientation = VERTICAL
        background = host.shape(Palette.surface, 20, Palette.line)
        lift(3)
        clipToOutline = true
        setPadding(host.dp(1), host.dp(1), host.dp(1), host.dp(1))

        val header = host.row().apply { setPadding(host.dp(8), host.dp(6), host.dp(6), host.dp(6)) }
        iconFrame = host.agentIcon(service, 30)
        header.addView(iconFrame)
        val names = host.column().apply {
            setPadding(host.dp(8), 0, host.dp(4), 0)
            contentDescription = "Switch ${service.label} account"
            setOnClickListener { host.switchAccount(service, this@Tile) }
        }
        nameLabel = host.label(account.name, 13f, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        statusLabel = host.label("", 11f, Palette.muted).apply { maxLines = 1 }
        names.addView(nameLabel)
        names.addView(statusLabel)
        header.addView(names, lp(0, WRAP, 1f))

        val switcher = host.label("Switch", 12f, Palette.accent, true).apply {
            gravity = android.view.Gravity.CENTER
            setPadding(host.dp(10), host.dp(6), host.dp(10), host.dp(6))
            background = ripple(host.shape(Palette.tint, 16))
            contentDescription = "Switch ${service.label} account"
            setOnClickListener { host.switchAccount(service, this@Tile) }
        }
        extras.add(switcher)
        header.addView(switcher)
        if (service.google) {
            val open = host.iconButton(R.drawable.ic_open, "Open in browser", 30) { host.openOutside(service) }
            extras.add(open)
            header.addView(open)
        }
        val reload = host.iconButton(R.drawable.ic_reload, "Reload", 30) { web.reload() }
        extras.add(reload)
        header.addView(reload)
        header.addView(host.iconButton(R.drawable.ic_expand, "Expand", 30) { host.toggleExpand(account.id) })
        addView(header, lp(MATCH, WRAP))
        body.addView(web, ViewGroup.LayoutParams(MATCH, MATCH))
        addView(body, lp(MATCH, 0, 1f))
        refreshHeader()
    }

    /** Small tiles keep only the expand button so the name stays readable. */
    fun setCompact(compact: Boolean) {
        extras.forEach { it.visibility = if (compact) GONE else VISIBLE }
    }

    fun refreshHeader() {
        nameLabel.text = account.name
        statusLabel.text = "${service.label} · $status"
        host.refreshAgentIcon(iconFrame, service)
    }

    private fun setStatus(value: String) {
        status = value
        if (::statusLabel.isInitialized) statusLabel.text = "${service.label} · $status"
    }

    /** Point this tile at another account of the same agent, keeping the tile alive. */
    fun switchTo(next: Account) {
        if (next.id == account.id) {
            account = next
            refreshHeader()
            return
        }
        body.removeView(web)
        web.destroy()
        account = next
        setStatus("Loading…")
        web = createWeb(next)
        body.addView(web, ViewGroup.LayoutParams(MATCH, MATCH))
        refreshHeader()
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
                if (favicon != null) host.onFavicon(service, favicon)
            }

            override fun onPageFinished(v: WebView, url: String?) {
                setStatus("Ready")
            }

            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) setStatus("Couldn't load · tap reload")
            }

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                body.removeView(v)
                v.destroy()
                web = createWeb(account)
                body.addView(web, ViewGroup.LayoutParams(MATCH, MATCH))
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onReceivedIcon(v: WebView, icon: Bitmap?) {
                if (icon != null) host.onFavicon(service, icon)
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
     * The user reviews it and taps send.
     */
    fun fill(text: String, done: (Boolean) -> Unit) {
        if (!service.owns(web.url?.let { Uri.parse(it).host })) return done(false)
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
        web.evaluateJavascript(script) { done(it == "true") }
    }

    fun destroy() {
        body.removeView(web)
        web.destroy()
    }
}
