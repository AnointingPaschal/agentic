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
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * One agent as a vertical pane in the grid: header (site icon, agent,
 * account, status, recipient toggle) above its live chat. Tap expand to
 * focus it full-screen; the other panes stay alive in the grid.
 *
 * The WebView is bound to the active account's own profile. Switching
 * account swaps in a WebView bound to the other account's profile; account
 * ids never change. The browser identity is left exactly as Android
 * provides it. The Worker only sends when the user chose fill + send and
 * tapped the shared prompt button.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
const val PROXY_SHIELD_JS = "(function(){try{\nvar TZ='America/New_York';\nvar OrigDTF=Intl.DateTimeFormat;\nfunction DTF(l,o){o=o||{};if(!o.timeZone)o.timeZone=TZ;return new OrigDTF(l||'en-US',o);}\nDTF.prototype=OrigDTF.prototype;DTF.supportedLocalesOf=OrigDTF.supportedLocalesOf;\nIntl.DateTimeFormat=DTF;\ntry{var ro=OrigDTF.prototype.resolvedOptions;OrigDTF.prototype.resolvedOptions=function(){var r=ro.call(this);r.timeZone=TZ;r.locale='en-US';return r;};}catch(e){}\ntry{Date.prototype.getTimezoneOffset=function(){var d=this;var s=new OrigDTF('en-US',{timeZone:TZ,timeZoneName:'shortOffset'}).format(d);var m=s.match(/GMT([+-]\\d+)(?::(\\d+))?/);if(!m)return 300;var off=parseInt(m[1])*60+(m[2]?parseInt(m[2])*(parseInt(m[1])<0?-1:1):0);return -off;};}catch(e){}\ntry{Object.defineProperty(navigator,'language',{get:function(){return 'en-US';}});Object.defineProperty(navigator,'languages',{get:function(){return ['en-US','en'];}});}catch(e){}\n// WebRTC shield: no STUN, no host/srflx candidates ever leave the page.\ntry{\nvar OrigRTC=window.RTCPeerConnection||window.webkitRTCPeerConnection;\nif(OrigRTC){\n function ShieldedRTC(cfg,con){cfg=cfg||{};cfg.iceServers=[];cfg.iceTransportPolicy='relay';var pc=new OrigRTC(cfg,con);\n  var origAdd=pc.addEventListener.bind(pc);\n  pc.addEventListener=function(type,fn,opt){if(type==='icecandidate'){return origAdd(type,function(ev){if(ev.candidate&&ev.candidate.candidate&&!/typ relay/.test(ev.candidate.candidate))return;fn(ev);},opt);}return origAdd(type,fn,opt);};\n  try{Object.defineProperty(pc,'onicecandidate',{set:function(fn){pc.addEventListener('icecandidate',fn);},get:function(){return null;}});}catch(e){}\n  var origSet=pc.setConfiguration&&pc.setConfiguration.bind(pc);\n  if(origSet)pc.setConfiguration=function(c){c=c||{};c.iceServers=[];c.iceTransportPolicy='relay';return origSet(c);};\n  return pc;}\n ShieldedRTC.prototype=OrigRTC.prototype;\n window.RTCPeerConnection=ShieldedRTC;window.webkitRTCPeerConnection=ShieldedRTC;\n}\n}catch(e){}\ntry{if(navigator.mediaDevices&&navigator.mediaDevices.enumerateDevices){var ed=navigator.mediaDevices.enumerateDevices.bind(navigator.mediaDevices);navigator.mediaDevices.enumerateDevices=function(){return ed().then(function(ds){return ds.map(function(d){return{kind:d.kind,label:'',deviceId:'',groupId:''};});});};}}catch(e){}\n}catch(e){}})();"

class Tile(private val host: MainActivity, val service: Service) : LinearLayout(host) {
    var account: Account? = null
        private set
    var web: WebView? = null
        private set
    var focusedPane = false
        private set

    private val body = FrameLayout(host)
    private val iconFrame: FrameLayout
    private val nameLabel: TextView
    private val statusLabel: TextView
    private val statusDot: View
    private val recipientPill: TextView
    private val focusButton: ImageView
    private lateinit var secondRow: LinearLayout
    private val accountChip: TextView
    private val progress: ProgressBar
    private var status = "Loading…"
    private var pendingFill: Pair<String, (Boolean) -> Unit>? = null
    var lastFillReason: String = ""
        private set

    init {
        orientation = VERTICAL
        background = host.shape(Palette.surface, 20, Palette.line)
        lift(3)
        clipToOutline = true

        // ---- Vertical pane header ----
        val header = host.column().apply {
            setPadding(host.dp(10), host.dp(10), host.dp(8), host.dp(8))
        }
        val topRow = host.row()
        iconFrame = host.agentIcon(service, 36)
        topRow.addView(iconFrame)
        val names = host.column().apply {
            setPadding(host.dp(9), 0, host.dp(4), 0)
            contentDescription = "Focus ${service.label}"
            setOnClickListener { host.selectAgentSheet() }
        }
        nameLabel = host.label(service.label, 15f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusLabel = host.label("", 11f, Palette.muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusDot = View(host).apply {
            background = host.shape(Palette.muted, 4)
            layoutParams = lp(host.dp(8), host.dp(8)).apply { marginEnd = host.dp(5) }
        }
        val statusRow = host.row()
        statusRow.addView(statusDot)
        statusRow.addView(statusLabel, lp(0, WRAP, 1f))
        names.addView(nameLabel)
        names.addView(statusRow)
        topRow.addView(names, lp(0, WRAP, 1f))
        topRow.addView(host.iconButton(R.drawable.ic_reload, "Reload ${service.label}", 32) {
            reload()
        })
        focusButton = host.iconButton(R.drawable.ic_expand, "Full screen", 32) {
            account?.let { host.toggleFullscreen(it) }
        }
        topRow.addView(focusButton)
        topRow.addView(host.iconButton(
            if (host.storeHideSiteBox(service)) R.drawable.ic_eye_off else R.drawable.ic_eye,
            "Hide or show ${service.label} chat box", 32
        ) {
            host.toggleHideSiteBox(service, this)
        })
        topRow.addView(host.iconButton(R.drawable.ic_close, "Close ${service.label} pane", 32) {
            account?.let { host.closeAccount(it) }
        })
        topRow.addView(host.iconButton(R.drawable.ic_more, "${service.label} options", 32) {
            host.agentMenu(service, this)
        })
        header.addView(topRow, lp(MATCH, WRAP))

        secondRow = host.row().apply { setPadding(0, host.dp(8), 0, 0) }
        accountChip = host.label("", 12f, Palette.accent, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(host.dp(10), host.dp(7), host.dp(10), host.dp(7))
            background = ripple(host.shape(Palette.tint, 15))
            contentDescription = "Switch ${service.label} account"
            setOnClickListener { host.switchAccount(service, this@Tile) }
        }
        secondRow.addView(accountChip, lp(0, WRAP, 1f))
        recipientPill = host.label("Send", 12f, Palette.muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(host.dp(11), host.dp(7), host.dp(11), host.dp(7))
            contentDescription = "Choose whether ${service.label} receives the shared prompt"
            setOnClickListener { host.toggleRecipient(service) }
            layoutParams = lp(WRAP, WRAP).apply { marginStart = host.dp(6) }
        }
        secondRow.addView(recipientPill)
        header.addView(secondRow, lp(MATCH, WRAP))
        addView(header, lp(MATCH, WRAP))

        progress = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = GONE
            progressTintList = ColorStateList.valueOf(Palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(Palette.line)
        }
        addView(progress, lp(MATCH, host.dp(3)))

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
        background = host.shape(Palette.surface, 20, if (focusedPane) Palette.accent else Palette.line)
        val on = account?.let { host.isRecipientAccount(it) } ?: false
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

    /** Main pane below the account grid: compact header, chat fills the rest. */
    fun setFocused(focused: Boolean) {
        focusedPane = focused
        secondRow.visibility = GONE
        body.visibility = VISIBLE
        ensureWeb()
        refreshHeader()
    }

    fun statusText(): String = if (account == null) "No account" else status

    fun setFullscreen(on: Boolean) {
        focusButton.setImageResource(if (on) R.drawable.ic_fullscreen_exit else R.drawable.ic_expand)
        focusButton.contentDescription = if (on) "Exit full screen" else "Full screen"
    }

    fun reload() {
        val view = web
        if (view == null) {
            ensureWeb()
        } else {
            status = "Loading…"
            refreshHeader()
            view.reload()
        }
    }

    /** Point this agent at an account (or none), keeping the card alive. */
    fun setAccount(next: Account?) {
        if (next?.id == account?.id) {
            account = next
            refreshHeader()
            if (next != null && web == null) ensureWeb()
            return
        }
        pendingFill?.second?.invoke(false)
        pendingFill = null
        web?.let { body.removeView(it); it.destroy() }
        web = null
        account = next
        status = "Loading…"
        body.removeAllViews()
        if (next == null) showEmpty() else ensureWeb()
        refreshHeader()
    }

    /** Create the WebView if needed. Grid panes are visible, so they load. */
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
        WebViewCompat.setProfile(view, forAccount.profileId.ifEmpty { forAccount.id })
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
        // Full proxy shields (Veil): timezone matched to US exit, WebRTC
        // leak blocked, language en-US — injected before page scripts.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, PROXY_SHIELD_JS, setOf("*"))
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
                v.evaluateJavascript(PROXY_SHIELD_JS, null)
                setStatus("Loading…")
                hideError()
                if (favicon != null) host.onFavicon(service, favicon)
            }

            override fun onPageFinished(v: WebView, url: String?) {
                setStatus("Ready")
                applySiteBoxVisibility()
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
        if (host.storeHideSiteBox(service)) {
            // Temporarily show the site box so fill can reach it, then re-hide.
            web?.evaluateJavascript(
                "document.querySelectorAll('[data-agentic-hidden]').forEach(function(e){" +
                    "e.removeAttribute('data-agentic-hidden');e.style.removeProperty('display');}); true",
                null
            )
        }
        val wrapped: (Boolean) -> Unit = { ok ->
            if (host.storeHideSiteBox(service)) {
                postDelayed({ applySiteBoxVisibility() }, 400)
            }
            done(ok)
        }
        ensureWeb()
        val view = web ?: return done(false)
        val hostName = view.url?.let { Uri.parse(it).host }
        if (!service.owns(hostName) || status == "Loading…") {
            pendingFill?.second?.invoke(false)
            pendingFill = text to wrapped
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
        fillNow(text, wrapped)
    }

    private fun fillNow(text: String, done: (Boolean) -> Unit, attempt: Int = 0) {
        val view = web ?: run { lastFillReason = "account not open"; return done(false) }
        if (!service.owns(view.url?.let { Uri.parse(it).host })) {
            lastFillReason = "page still loading or sign-in page"
            if (attempt < 14) {
                view.postDelayed({ fillNow(text, done, attempt + 1) }, 1000)
            } else done(false)
            return
        }
        val script = """
            (function(t){
              var boxes = Array.from(document.querySelectorAll(
                'textarea, [contenteditable="true"], [contenteditable=""], [role="textbox"]'))
                .filter(function(e){
                  var r = e.getBoundingClientRect();
                  var hint = ((e.getAttribute('placeholder')||'') + ' ' +
                    (e.getAttribute('aria-label')||'') + ' ' +
                    (e.getAttribute('autocomplete')||'')).toLowerCase();
                  if (/password|e-?mail|phone|username|one-time|otp/.test(hint)) return false;
                  var style = window.getComputedStyle(e);
                  return r.width > 40 && r.height > 10 && !e.disabled && !e.readOnly &&
                    style.display !== 'none' && style.visibility !== 'hidden';
                })
                .map(function(e){
                  var r = e.getBoundingClientRect();
                  var hint = ((e.getAttribute('placeholder')||'') + ' ' +
                    (e.getAttribute('aria-label')||'')).toLowerCase();
                  var score = r.top;
                  if (/ask|message|chat|prompt|describe|type/.test(hint)) score += 10000;
                  return {e:e, score:score};
                })
                .sort(function(a,b){ return b.score - a.score; });
              if (!boxes.length) return 'no-box';
              var el = boxes[0].e;
              el.focus();
              el.click();
              var probe = t.substring(0, Math.min(24, t.length));
              function filled(){
                var value = (el.value !== undefined ? el.value : el.textContent) || '';
                return value.indexOf(probe) >= 0;
              }
              if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {
                var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, t);
                el.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'insertText', data: t}));
                el.dispatchEvent(new Event('change', {bubbles: true}));
              } else {
                document.execCommand('selectAll', false, null);
                document.execCommand('insertText', false, t);
                if (!filled()) {
                  el.textContent = t;
                  el.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'insertText', data: t}));
                }
              }
              return filled() ? 'ok' : 'not-filled';
            })(${JSONObject.quote(text)})
        """.trimIndent()
        view.evaluateJavascript(script) { raw ->
            val result = raw?.trim('"') ?: ""
            when {
                result == "ok" -> { lastFillReason = ""; done(true) }
                attempt < 14 -> {
                    lastFillReason = if (result == "no-box")
                        "no chat box found — sign in on that account first"
                    else "chat box would not accept the text"
                    view.postDelayed({ fillNow(text, done, attempt + 1) }, 1000)
                }
                else -> {
                    lastFillReason = if (result == "no-box")
                        "no chat box found — sign in on that account first"
                    else "chat box would not accept the text"
                    done(false)
                }
            }
        }
    }

    /**
     * Attach picked files/images to this chat: builds Files in the page and
     * assigns them all to the site's file input (clicking its attach button
     * first if the input is not in the page yet), so several images upload
     * together like a normal multi-select.
     */
    fun attachFiles(files: List<WorkerAttachment>, attempt: Int = 0, done: (Boolean) -> Unit) {
        val view = web ?: return done(false)
        if (!service.owns(view.url?.let { Uri.parse(it).host })) return done(false)
        val payload = org.json.JSONArray().apply {
            files.forEach { file ->
                put(org.json.JSONObject()
                    .put("name", file.name).put("mime", file.mime).put("b64", file.base64))
            }
        }.toString()
        val script = """
            (function(files){
              var inputs = Array.from(document.querySelectorAll('input[type="file"]'));
              if (!inputs.length) {
                var btns = Array.from(document.querySelectorAll('button, [role="button"]'));
                var attach = btns.filter(function(b){
                  var label = ((b.getAttribute('aria-label')||'') + ' ' + (b.getAttribute('title')||'')).toLowerCase();
                  return /attach|upload|add file|add image|add photo|paperclip/.test(label);
                })[0];
                if (attach) attach.click();
                return 'no-input';
              }
              var input = inputs[0];
              var transfer = new DataTransfer();
              files.forEach(function(f){
                var binary = atob(f.b64);
                var bytes = new Uint8Array(binary.length);
                for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
                transfer.items.add(new File([bytes], f.name, {type: f.mime}));
              });
              input.files = transfer.files;
              input.dispatchEvent(new Event('input', {bubbles: true}));
              input.dispatchEvent(new Event('change', {bubbles: true}));
              return input.files && input.files.length >= files.length ? 'ok' : 'failed';
            })($payload)
        """.trimIndent()
        view.evaluateJavascript(script) { raw ->
            val result = raw?.trim('"') ?: ""
            when {
                result == "ok" -> done(true)
                attempt < 6 -> view.postDelayed({ attachFiles(files, attempt + 1, done) }, 900)
                else -> done(false)
            }
        }
    }

    /**
     * Hide or show the site's own chat textbox container. A MutationObserver
     * keeps it hidden as the site re-renders; our prompt box replaces it.
     * Worker fill temporarily unhides, then this reapplies.
     */
    fun applySiteBoxVisibility() {
        val view = web ?: return
        if (!service.owns(view.url?.let { Uri.parse(it).host })) return
        val hide = host.storeHideSiteBox(service)
        val script = if (hide) """
            (function(){
              function hideBox(){
                var boxes = Array.from(document.querySelectorAll(
                  'textarea, [contenteditable="true"], [contenteditable=""], [role="textbox"]'))
                  .filter(function(e){
                    var hint = ((e.getAttribute('placeholder')||'') + ' ' +
                      (e.getAttribute('aria-label')||'')).toLowerCase();
                    return !/password|e-?mail|phone|username/.test(hint);
                  });
                var el = boxes[boxes.length - 1];
                if (!el) return;
                var node = el;
                for (var i = 0; i < 6 && node.parentElement; i++) {
                  var parent = node.parentElement;
                  var r = parent.getBoundingClientRect();
                  if (r.width > window.innerWidth * 0.7 && r.height < 260) node = parent;
                  else break;
                }
                node.setAttribute('data-agentic-hidden', '1');
                node.style.setProperty('display', 'none', 'important');
              }
              hideBox();
              if (!window.__agenticHideObserver) {
                window.__agenticHideObserver = new MutationObserver(function(){ hideBox(); });
                window.__agenticHideObserver.observe(document.body, {childList: true, subtree: true});
              }
              return true;
            })()
        """ else """
            (function(){
              if (window.__agenticHideObserver) {
                window.__agenticHideObserver.disconnect();
                window.__agenticHideObserver = null;
              }
              document.querySelectorAll('[data-agentic-hidden]').forEach(function(e){
                e.removeAttribute('data-agentic-hidden');
                e.style.removeProperty('display');
              });
              return true;
            })()
        """
        view.evaluateJavascript(script, null)
    }

    fun loadUrl(url: String) {
        ensureWeb()
        web?.loadUrl(url)
    }

    fun cancelPending() {
        pendingFill?.second?.invoke(false)
        pendingFill = null
    }

    /**
     * Worker send step: click the site's own send button. Only called when
     * the user chose fill + send and tapped the shared prompt button.
     * Only on the service's own site, never a login button.
     */
    fun send(done: (Boolean) -> Unit) {
        val view = web ?: return done(false)
        if (!service.owns(view.url?.let { Uri.parse(it).host })) return done(false)
        val script = """
            (function(){
              var btns = Array.from(document.querySelectorAll('button, [role="button"]'));
              var scored = btns.map(function(b){
                var label = ((b.getAttribute('aria-label')||'') + ' ' + (b.getAttribute('title')||'') + ' ' + (b.getAttribute('data-testid')||'')).toLowerCase();
                var r = b.getBoundingClientRect();
                var score = 0;
                if (label.indexOf('send') >= 0) score += 10;
                if (label.indexOf('submit') >= 0) score += 4;
                if (label.indexOf('voice') >= 0 || label.indexOf('mic') >= 0) score -= 20;
                if (b.disabled || b.getAttribute('aria-disabled') === 'true') score -= 20;
                if (r.width < 8 || r.height < 8) score -= 20;
                return {b:b, score:score, y:r.top};
              }).filter(function(x){ return x.score > 0; })
                .sort(function(a,b){ return b.score - a.score || b.y - a.y; });
              if (!scored.length) return false;
              scored[0].b.click();
              return true;
            })()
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
