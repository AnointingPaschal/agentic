package com.anointing.agentic

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import androidx.webkit.WebViewCompat
import org.json.JSONObject

/** One account's live chat: a header and a WebView bound to that account's own profile. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class Tile(private val host: MainActivity, val account: Account) : LinearLayout(host) {
    private val body = android.widget.FrameLayout(host)
    var web: WebView = createWeb()
        private set

    private val extras = mutableListOf<android.view.View>()

    init {
        orientation = VERTICAL
        background = host.shape(Palette.surface, 20, Palette.line)
        lift(3)
        clipToOutline = true
        setPadding(host.dp(1), host.dp(1), host.dp(1), host.dp(1))

        val header = host.row().apply { setPadding(host.dp(8), host.dp(6), host.dp(6), host.dp(6)) }
        header.addView(host.avatar(account.service, 26))
        header.addView(host.label(account.name, 13f, bold = true).apply {
            maxLines = 1
            setPadding(host.dp(8), 0, 0, 0)
        }, lp(0, WRAP, 1f))
        if (account.service.google) {
            val open = host.iconButton(R.drawable.ic_open, "Open in browser", 30) { host.openOutside(account.service) }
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
    }

    /** Small tiles keep only the expand button so the name stays readable. */
    fun setCompact(compact: Boolean) {
        extras.forEach { it.visibility = if (compact) GONE else VISIBLE }
    }

    private fun createWeb(): WebView {
        val view = WebView(host)
        // Must happen before anything else touches the WebView.
        WebViewCompat.setProfile(view, account.id)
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

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                body.removeView(v)
                v.destroy()
                web = createWeb()
                body.addView(web, ViewGroup.LayoutParams(MATCH, MATCH))
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams) =
                host.chooseFile(callback, params)
        }
        view.loadUrl(account.service.url)
        return view
    }

    /**
     * Types [text] into the chat box without sending it. Only textareas and rich-text
     * boxes on the service's own site are touched, never login inputs.
     */
    fun fill(text: String, done: (Boolean) -> Unit) {
        if (!account.service.owns(web.url?.let { Uri.parse(it).host })) return done(false)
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
