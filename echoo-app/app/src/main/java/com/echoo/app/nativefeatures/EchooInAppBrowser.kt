package com.echoo.app.nativefeatures

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Full-featured native Android WebView browser inside Echoo (inspired by AntiGem BrowserScreen + Eruda).
 * Handles arbitrary https:// sites (bypassing iframe X-Frame-Options), localhost servers, and workspace HTML files,
 * and allows the AI agent to open, inspect, and run JS on active pages.
 */
class EchooInAppBrowser(private val activity: Activity) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var dialog: Dialog? = null
    private var webView: WebView? = null
    private var urlBar: EditText? = null
    private var progressBar: ProgressBar? = null
    private var uaBtn: TextView? = null

    @Volatile
    private var desktopMode: Boolean = false
    @Volatile
    var currentUrl: String = ""
        private set
    @Volatile
    var currentTitle: String = ""
        private set

    private val mobileUa = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUa = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    fun open(target: String, title: String = "Echoo Browser") {
        mainHandler.post {
            ensureDialog(title)
            val wv = webView ?: return@post
            val resolved = resolveTarget(target)
            if (resolved.startsWith("localfile://")) {
                val path = resolved.removePrefix("localfile://")
                val file = AndroidSystemHelper.resolveExistingFile(activity, path) ?: File(path)
                if (file.exists() && file.isFile) {
                    val text = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
                    val isHtml = file.name.endsWith(".html", true) || file.name.endsWith(".htm", true)
                    val html = if (isHtml) text else "<html><body style='font-family:monospace;white-space:pre-wrap;padding:14px;background:#111318;color:#e5e7eb'>${escapeHtml(text)}</body></html>"
                    val base = "file://${file.parentFile?.absolutePath ?: "/"}//"
                    currentUrl = "file://${file.absolutePath}"
                    currentTitle = file.name
                    urlBar?.setText(file.absolutePath)
                    wv.loadDataWithBaseURL(base, html, "text/html", "UTF-8", null)
                } else {
                    Toast.makeText(activity, "File not found: $path", Toast.LENGTH_SHORT).show()
                }
            } else {
                currentUrl = resolved
                urlBar?.setText(resolved)
                wv.loadUrl(resolved)
            }
            if (dialog?.isShowing != true) {
                runCatching { dialog?.show() }
            }
        }
    }

    fun readActivePageSummary(): JSONObject {
        val wv = webView ?: return JSONObject().put("ok", false).put("error", "Browser not open")
        val ref = AtomicReference<JSONObject?>(null)
        val latch = CountDownLatch(1)
        val js = "(function(){return JSON.stringify({url:location.href,title:document.title,text:(document.body&&document.body.innerText||'').slice(0,8000),links:Array.from(document.querySelectorAll('a[href]')).slice(0,25).map(a=>({text:(a.innerText||'').trim().slice(0,40),href:a.href}))});})();"
        mainHandler.post {
            wv.evaluateJavascript(js) { raw ->
                runCatching {
                    val unquoted = JSONObject("{\"v\":$raw}").getString("v")
                    ref.set(JSONObject(unquoted).put("ok", true))
                }.onFailure {
                    ref.set(JSONObject().put("ok", true).put("url", currentUrl).put("title", currentTitle))
                }
                latch.countDown()
            }
        }
        latch.await(4, TimeUnit.SECONDS)
        return ref.get() ?: JSONObject().put("ok", true).put("url", currentUrl).put("title", currentTitle)
    }

    fun evaluateScript(script: String): String {
        val wv = webView ?: return "Browser not open"
        val ref = AtomicReference<String>("")
        val latch = CountDownLatch(1)
        mainHandler.post {
            wv.evaluateJavascript(script) { raw ->
                ref.set(raw ?: "null")
                latch.countDown()
            }
        }
        latch.await(4, TimeUnit.SECONDS)
        return ref.get()
    }

    fun destroy() {
        mainHandler.post {
            runCatching { webView?.destroy() }
            runCatching { dialog?.dismiss() }
            webView = null
            dialog = null
        }
    }

    private fun resolveTarget(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return "https://duckduckgo.com"
        if (t.startsWith("http://", true) || t.startsWith("https://", true) || t.startsWith("about:", true)) {
            return t
        }
        if (t.startsWith("/") || t.startsWith("file://") || t.endsWith(".html", true) || t.endsWith(".htm", true)) {
            return "localfile://" + t.removePrefix("file://")
        }
        if (t.contains(".") && !t.contains(" ")) {
            return "https://$t"
        }
        return "https://duckduckgo.com/?q=" + URLEncoder.encode(t, "UTF-8")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureDialog(title: String) {
        if (dialog != null && webView != null) return

        val dlg = Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1A1D24"))
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        fun navBtn(label: String, bg: Int = Color.parseColor("#262A34"), fg: Int = Color.WHITE, onClick: () -> Unit): TextView {
            return TextView(activity).apply {
                text = label
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(bg)
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(2), 0, dp(2), 0) }
                setOnClickListener { onClick() }
            }
        }

        val input = EditText(activity).apply {
            hint = "URL or search..."
            setHintTextColor(Color.parseColor("#8A90A0"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111318"))
                cornerRadius = dp(8).toFloat()
                setStroke(1, Color.parseColor("#2E3442"))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(4), 0, dp(4), 0)
            }
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO || (event?.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    open(text.toString(), title)
                    true
                } else false
            }
        }
        urlBar = input

        val prog = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
        }
        progressBar = prog

        val wv = WebView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = mobileUa
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString().orEmpty()
                    if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("file://")) {
                        return false
                    }
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    currentUrl = url.orEmpty()
                    currentTitle = view?.title.orEmpty()
                    if (currentUrl.isNotBlank() && currentUrl != "about:blank" && !currentUrl.startsWith("data:")) {
                        urlBar?.setText(currentUrl)
                    }
                    progressBar?.progress = 100
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar?.progress = newProgress
                }

                override fun onReceivedTitle(view: WebView?, titleStr: String?) {
                    if (!titleStr.isNullOrBlank()) currentTitle = titleStr
                }

                override fun onConsoleMessage(msg: ConsoleMessage?): Boolean = true
            }
        }
        webView = wv

        val modeBtn = navBtn("M", Color.parseColor("#262A34")) {
            desktopMode = !desktopMode
            wv.settings.userAgentString = if (desktopMode) desktopUa else mobileUa
            uaBtn?.text = if (desktopMode) "PC" else "M"
            wv.reload()
            Toast.makeText(activity, if (desktopMode) "Desktop view" else "Mobile view", Toast.LENGTH_SHORT).show()
        }
        uaBtn = modeBtn

        val devBtn = navBtn("{ }", Color.parseColor("#262A34")) {
            val erudaJs = "(function(){if(window.eruda){window.eruda.show();return;}var s=document.createElement('script');s.src='https://cdn.jsdelivr.net/npm/eruda';s.onload=function(){eruda.init();eruda.show();};document.body.appendChild(s);})();"
            wv.evaluateJavascript(erudaJs, null)
            Toast.makeText(activity, "DevTools Inspector loaded", Toast.LENGTH_SHORT).show()
        }

        bar.addView(navBtn("←") { if (wv.canGoBack()) wv.goBack() })
        bar.addView(navBtn("↻") { wv.reload() })
        bar.addView(input)
        bar.addView(modeBtn)
        bar.addView(devBtn)
        bar.addView(navBtn("✕", Color.parseColor("#B91C1C")) { dlg.dismiss() })

        root.addView(bar)
        root.addView(prog)
        root.addView(wv)
        dlg.setContentView(root)
        dlg.setOnDismissListener {
            wv.stopLoading()
        }
        dialog = dlg
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()

    private fun escapeHtml(raw: String): String =
        raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
