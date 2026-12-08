package com.echoo.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.echoo.app.bridge.EchooAndroidBridge
import java.io.File
import java.net.URLDecoder

class MainActivity : ComponentActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var androidBridge: EchooAndroidBridge

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCameraUri: Uri? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingBridgePermissionCallback: ((Boolean) -> Unit)? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback ?: return@registerForActivityResult
        filePathCallback = null
        val camUri = pendingCameraUri
        pendingCameraUri = null

        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        if (uris != null && uris.isNotEmpty()) {
            callback.onReceiveValue(uris)
        } else if (result.resultCode == RESULT_OK && camUri != null) {
            callback.onReceiveValue(arrayOf(camUri))
        } else {
            callback.onReceiveValue(null)
        }
    }

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val bridgeCb = pendingBridgePermissionCallback
        pendingBridgePermissionCallback = null
        bridgeCb?.invoke(granted)

        val webReq = pendingWebPermissionRequest
        pendingWebPermissionRequest = null
        if (webReq != null) {
            if (granted) webReq.grant(webReq.resources) else webReq.deny()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        applyEdgeToEdgeTheme(systemDark)
        super.onCreate(savedInstanceState)

        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(if (systemDark) Color.parseColor("#121214") else Color.WHITE)
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            WindowInsetsCompat.CONSUMED
        }

        rootContainer.addView(webView)
        setContentView(rootContainer)

        androidBridge = EchooAndroidBridge(
            context = this,
            webView = webView,
            onThemeChanged = { isDark -> applyEdgeToEdgeTheme(isDark) },
            onRequestPermission = { permission, callback ->
                if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
                    callback(true)
                } else {
                    pendingBridgePermissionCallback = callback
                    runtimePermissionLauncher.launch(permission)
                }
            }
        )

        configureWebView()
        setupBackHandler()

        webView.loadUrl("file:///android_asset/index.html")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
        }

        webView.addJavascriptInterface(androidBridge, "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme == "file" || scheme == "about" || scheme == "data" || scheme == "blob") {
                    return false
                }
                return runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                }.getOrDefault(false)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                pendingCameraUri = null

                val wantsCapture = fileChooserParams?.isCaptureEnabled == true
                if (wantsCapture) {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        if (launchCameraCapture()) return true
                    } else {
                        pendingBridgePermissionCallback = { granted ->
                            if (granted && launchCameraCapture()) {
                                // camera launched
                            } else {
                                launchStandardFilePicker(fileChooserParams)
                            }
                        }
                        runtimePermissionLauncher.launch(Manifest.permission.CAMERA)
                        return true
                    }
                }
                return launchStandardFilePicker(fileChooserParams)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request ?: return
                val needsAudio = PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources
                if (needsAudio && ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingWebPermissionRequest = request
                    runtimePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    request.grant(request.resources)
                }
            }
        }

        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (url.startsWith("data:", ignoreCase = true)) {
                val decoded = decodeDataUrl(url)
                if (decoded != null) {
                    val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                    val ok = androidBridge.saveTextFile(name, decoded)
                    Toast.makeText(this, if (ok) "Saved to Downloads/Echoo/$name" else "Save failed", Toast.LENGTH_SHORT).show()
                }
            } else if (url.startsWith("blob:", ignoreCase = true)) {
                val safeName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val safeMime = mimeType ?: "application/octet-stream"
                val quotedName = org.json.JSONObject.quote(safeName)
                val quotedMime = org.json.JSONObject.quote(safeMime)
                val quotedUrl = org.json.JSONObject.quote(url)
                webView.evaluateJavascript(
                    """
                    fetch($quotedUrl).then(r => r.blob()).then(blob => {
                      const fr = new FileReader();
                      fr.onload = () => {
                        const saved = window.AndroidBridge && window.AndroidBridge.saveFileBase64($quotedName, $quotedMime, String(fr.result || ''));
                        if (typeof toast === 'function') toast(saved ? ('Saved: ' + saved) : 'Save failed');
                      };
                      fr.readAsDataURL(blob);
                    }).catch(() => {});
                    """.trimIndent(),
                    null
                )
            } else {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
    }

    private fun launchCameraCapture(): Boolean {
        return try {
            val photoFile = File.createTempFile("echoo_cam_", ".jpg", cacheDir)
            val photoUri = FileProvider.getUriForFile(this, "${BuildConfig.APPLICATION_ID}.fileprovider", photoFile)
            pendingCameraUri = photoUri
            val camIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            fileChooserLauncher.launch(camIntent)
            true
        } catch (_: Exception) {
            pendingCameraUri = null
            false
        }
    }

    private fun launchStandardFilePicker(fileChooserParams: WebChromeClient.FileChooserParams?): Boolean {
        return try {
            val intent = fileChooserParams?.createIntent()
                ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
            fileChooserLauncher.launch(intent)
            true
        } catch (_: Exception) {
            filePathCallback?.onReceiveValue(null)
            filePathCallback = null
            false
        }
    }

    private fun decodeDataUrl(dataUrl: String): String? {
        val comma = dataUrl.indexOf(',')
        if (comma < 0) return null
        val header = dataUrl.substring(0, comma)
        val payload = dataUrl.substring(comma + 1)
        return runCatching {
            if (header.contains(";base64", ignoreCase = true)) {
                String(android.util.Base64.decode(payload, android.util.Base64.DEFAULT), Charsets.UTF_8)
            } else {
                URLDecoder.decode(payload, "UTF-8")
            }
        }.getOrNull()
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(window.__echooHandleAndroidBack ? window.__echooHandleAndroidBack() : false)"
                ) { result ->
                    if (result != "true") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    private fun applyEdgeToEdgeTheme(isDark: Boolean) {
        val bg = if (isDark) Color.parseColor("#121214") else Color.WHITE
        enableEdgeToEdge(
            statusBarStyle = if (isDark) SystemBarStyle.dark(bg) else SystemBarStyle.light(bg, bg),
            navigationBarStyle = if (isDark) SystemBarStyle.dark(bg) else SystemBarStyle.light(bg, bg)
        )
        if (::rootContainer.isInitialized) {
            rootContainer.setBackgroundColor(bg)
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if (typeof applyLook === 'function') applyLook();", null)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::androidBridge.isInitialized) {
            androidBridge.onHostResume()
        }
    }

    override fun onDestroy() {
        if (::androidBridge.isInitialized) {
            androidBridge.destroy()
        }
        if (::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }
}
