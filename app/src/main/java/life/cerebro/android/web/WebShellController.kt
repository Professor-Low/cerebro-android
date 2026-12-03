package life.cerebro.android.web

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.provider.MediaStore
import android.util.Base64
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import life.cerebro.android.R
import life.cerebro.android.app.AppInfo
import life.cerebro.android.app.AppModel
import life.cerebro.android.core.CerebroClient
import life.cerebro.android.core.Messages
import life.cerebro.android.core.PairingLink
import life.cerebro.android.core.SessionBootstrap
import life.cerebro.android.core.Unreachable
import life.cerebro.android.core.UrlParts
import okhttp3.Request
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

/** What the web shell needs from the activity: result launchers can only be registered there. */
interface WebShellHost {
    fun launchForResult(intent: Intent, onResult: (resultCode: Int, data: Intent?) -> Unit)
    fun requestPermissions(permissions: Array<String>, onResult: (Map<String, Boolean>) -> Unit)
}

/**
 * Hosts the user's own Cerebro frontend, unmodified. The native side only logs it in, keeps external links out of
 * it, and fills the gaps WebView leaves (JS dialogs, file inputs + camera, downloads, pull-to-refresh, getUserMedia).
 * Mirrors the iOS `WebShellViewController`.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebShellController(
    private val activity: Activity,
    private val host: WebShellHost,
    private val model: AppModel,
    private val session: AppModel.WebSession,
    private val onFirstLoad: () -> Unit,
) {
    private val serverUrl = session.record.serverUrl
    private val origin = SessionBootstrap.originUrl(serverUrl)
    private val hostName = UrlParts.parse(serverUrl)?.host ?: "The server"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = CerebroClient(serverUrl)

    val webView: CerebroWebView = CerebroWebView(activity)
    val root: SwipeRefreshLayout = SwipeRefreshLayout(activity)

    private var firstLoadDone = false
    private var pendingUrl: String? = null
    /** From the page's touchstart: is whatever is under the finger scrolled to its top? Gates pull-to-refresh. */
    @Volatile private var innerAtTop = true
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var destroyed = false

    init {
        configure()
        root.addView(webView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.setColorSchemeColors(ContextCompat.getColor(activity, R.color.accent))
        root.setProgressBackgroundColorSchemeColor(ContextCompat.getColor(activity, R.color.surface))
        root.setOnChildScrollUpCallback { _, _ -> webView.scrollY > 0 || !innerAtTop }
        root.setOnRefreshListener { if (webView.url == null) bootstrap() else webView.reload() }
        webView.onTwoFingerHold = { model.showSettings.value = true }
        bootstrap()
    }

    private fun configure() {
        webView.setBackgroundColor(ContextCompat.getColor(activity, R.color.background))   // no white flash before first paint
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            setSupportZoom(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = "$userAgentString CerebroAndroid/${AppInfo.VERSION}"
        }
        CookieManager.getInstance().setAcceptCookie(true)                     // persistent cookies
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
        if (life.cerebro.android.BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        installBridge()
        webView.webViewClient = ShellClient()
        webView.webChromeClient = ShellChrome()
        webView.setDownloadListener { url, userAgent, disposition, mime, _ -> download(url, userAgent, disposition, mime) }
    }

    // ---- window.CerebroNative


    private fun installBridge() {
        val rules = setOf(origin)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(webView, "cerebroNativeChannel", rules) { _: WebView, message: WebMessageCompat,
                                                                                         sourceOrigin: Uri, isMainFrame: Boolean, _: JavaScriptReplyProxy ->
                // The listener is origin-scoped already; check again and ignore frames.
                if (!isMainFrame || !SessionBootstrap.sameOrigin(sourceOrigin.toString(), serverUrl)) return@addWebMessageListener
                onBridgeMessage(message.data ?: return@addWebMessageListener)
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, BRIDGE_SCRIPT, rules)
        }
    }

    private fun onBridgeMessage(raw: String) {
        val msg = try { Json.parseToJsonElement(raw).jsonObject } catch (_: Exception) { return }
        when (msg.str("action")) {
            "openSettings" -> model.showSettings.value = true
            "atTop" -> innerAtTop = msg["value"]?.jsonPrimitive?.booleanOrNull ?: true
            "blob" -> saveBlob(msg)
        }
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.content

    // ---- Session

    fun bootstrap() {
        scope.launch {
            try {
                when (val outcome = client.bootstrapSession(session.credential)) {
                    is SessionBootstrap.Outcome.Cookies -> {
                        val cm = CookieManager.getInstance()
                        for (c in outcome.setCookies) {
                            suspendCancellableCoroutine { cont -> cm.setCookie(origin, c) { if (cont.isActive) cont.resume(Unit) } }
                        }
                        cm.flush()
                        if (!destroyed) webView.loadUrl(outcome.landing)
                    }
                    is SessionBootstrap.Outcome.Html ->
                        if (!destroyed) webView.loadDataWithBaseURL(outcome.baseUrl + "/", outcome.html, "text/html", "utf-8", null)
                    SessionBootstrap.Outcome.Unauthorized -> model.webShellUnauthorized()
                    is SessionBootstrap.Outcome.Failed ->
                        model.webShellUnreachable("$hostName couldn't start a web session (HTTP ${outcome.status}).")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                model.webShellUnreachable(Messages.connect(e, hostName))
            } finally {
                root.isRefreshing = false
            }
        }
    }

    /** Routes a notification tap in place when the frontend supports it (`window.cerebroOpenNotifUrl`). */
    fun open(url: String) {
        if (!SessionBootstrap.sameOrigin(url, serverUrl)) return
        if (!firstLoadDone) { pendingUrl = url; return }
        val quoted = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive(url))
        webView.evaluateJavascript(
            "(function(u){try{if(window.cerebroOpenNotifUrl){window.cerebroOpenNotifUrl(u);return 1}}catch(e){}location.href=u;return 0})($quoted)",
            null,
        )
    }

    fun goBack(): Boolean {
        if (!webView.canGoBack()) return false
        webView.goBack()
        return true
    }

    fun onPause() {
        webView.onPause()
        CookieManager.getInstance().flush()
    }

    fun onResume() {
        webView.onResume()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        scope.cancel()
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.destroy()
    }

    private fun revealContent() {
        if (firstLoadDone) return
        firstLoadDone = true
        onFirstLoad()
        pendingUrl?.let { pendingUrl = null; open(it) }
    }

    // ---- External links

    private fun openExternal(url: String) {
        val uri = Uri.parse(url)
        when (uri.scheme?.lowercase()) {
            "http", "https" -> {
                val colors = CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(ContextCompat.getColor(activity, R.color.background))
                    .build()
                try {
                    CustomTabsIntent.Builder()
                        .setDefaultColorSchemeParams(colors)
                        .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
                        .setShowTitle(true)
                        .build()
                        .launchUrl(activity, uri)
                } catch (_: ActivityNotFoundException) {
                    startView(uri)
                }
            }
            "intent" -> {
                // Only ever an implicit VIEW: no components, selectors or extras a page could aim at our own activities.
                val parsed = try { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) } catch (_: Exception) { null } ?: return
                val target = parsed.data
                val fallback = parsed.getStringExtra("browser_fallback_url")
                if (target != null && target.scheme?.lowercase() !in setOf("intent", "javascript", "file", "content")) {
                    if (startView(target)) return
                }
                if (fallback != null && (fallback.startsWith("https://") || fallback.startsWith("http://"))) openExternal(fallback)
            }
            "javascript", "file", "content", "data", "blob" -> Unit
            else -> startView(uri)   // mailto:, tel:, geo:, other apps
        }
    }

    private fun startView(uri: Uri): Boolean = try {
        activity.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(activity, "No app can open this link.", Toast.LENGTH_SHORT).show()
        false
    }

    /** Decides one navigation. Returns true when the web view must not load it. */
    private fun intercept(url: String, mainFrame: Boolean): Boolean {
        val scheme = Uri.parse(url).scheme?.lowercase() ?: return true
        return when (scheme) {
            "http", "https" -> when {
                SessionBootstrap.sameOrigin(url, serverUrl) -> false
                // Embedded third-party frames stay; anything that would replace the app opens in a Custom Tab.
                !mainFrame -> false
                PairingLink.isPairingUrl(url) -> { model.handleOpenUrl(url); true }
                else -> { openExternal(url); true }
            }
            "about", "blob", "data" -> false
            PairingLink.SCHEME -> { model.handleOpenUrl(url); true }
            else -> { if (mainFrame) openExternal(url); true }
        }
    }

    private inner class ShellClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            intercept(request.url.toString(), request.isForMainFrame)

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            innerAtTop = true
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && url != null &&
                SessionBootstrap.sameOrigin(url, serverUrl)) {
                view.evaluateJavascript(BRIDGE_SCRIPT, null)
            }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            root.isRefreshing = false
            revealContent()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            root.isRefreshing = false
            val kind = when (error.errorCode) {
                ERROR_TIMEOUT -> Unreachable.TIMED_OUT
                ERROR_HOST_LOOKUP -> Unreachable.CANNOT_FIND_HOST
                ERROR_CONNECT -> Unreachable.CANNOT_CONNECT
                ERROR_FAILED_SSL_HANDSHAKE -> Unreachable.SECURE_CONNECTION_FAILED
                else -> return   // unsupported scheme, cancelled, etc.
            }
            model.webShellUnreachable(Messages.unreachable(kind, hostName))
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // The renderer died (memory pressure or a crash): start a fresh web session in a new WebView.
            destroy()
            model.connect()
            return true
        }
    }

    // ---- Chrome: windows, dialogs, file inputs, camera/mic

    private inner class ShellChrome : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            // target=_blank / window.open: catch the first URL in a throwaway view, then decide like any navigation.
            val catcher = WebView(activity)
            catcher.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url.toString()
                    if (!intercept(url, mainFrame = true)) webView.loadUrl(url)
                    v.destroy()
                    return true
                }

                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                    v.destroy()
                    return true
                }
            }
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            transport.webView = catcher
            resultMsg.sendToTarget()
            return true
        }

        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            dialog().setMessage(message).setPositiveButton("OK") { _, _ -> result.confirm() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            dialog().setMessage(message)
                .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }

        override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
            val input = EditText(activity).apply { setText(defaultValue.orEmpty()); setSingleLine() }
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            val box = FrameLayout(activity).apply { setPadding(pad, 0, pad, 0); addView(input) }
            dialog().setMessage(message).setView(box)
                .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                .setPositiveButton("OK") { _, _ -> result.confirm(input.text.toString()) }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = callback
            val types = params.acceptTypes.flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val wantsCamera = types.isEmpty() || types.any { it.startsWith("image/") || it.startsWith("video/") || it == "image/*" } ||
                params.isCaptureEnabled
            if (wantsCamera && !granted(Manifest.permission.CAMERA)) {
                host.requestPermissions(arrayOf(Manifest.permission.CAMERA)) { showChooser(params, wantsCamera) }
            } else {
                showChooser(params, wantsCamera)
            }
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            // getUserMedia from the user's own server only; Android still asks once per permission.
            if (!SessionBootstrap.sameOrigin(request.origin.toString(), serverUrl)) { request.deny(); return }
            val wanted = request.resources.mapNotNull {
                when (it) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> it to Manifest.permission.CAMERA
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> it to Manifest.permission.RECORD_AUDIO
                    else -> null
                }
            }
            if (wanted.isEmpty()) { request.deny(); return }
            val missing = wanted.map { it.second }.filterNot(::granted).distinct()
            val grant = {
                val ok = wanted.filter { granted(it.second) }.map { it.first }
                if (ok.isEmpty()) request.deny() else request.grant(ok.toTypedArray())
            }
            if (missing.isEmpty()) grant() else host.requestPermissions(missing.toTypedArray()) { grant() }
        }

        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    private fun dialog() = AlertDialog.Builder(activity, R.style.Theme_Cerebro_Dialog)

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    private fun showChooser(params: WebChromeClient.FileChooserParams, wantsCamera: Boolean) {
        var captureUri: Uri? = null
        val extras = mutableListOf<Intent>()
        if (wantsCamera && granted(Manifest.permission.CAMERA)) {
            val dir = File(activity.cacheDir, "captures").apply { mkdirs() }
            val file = File(dir, "photo-${UUID.randomUUID()}.jpg")
            captureUri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
            extras += Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, captureUri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val pick = try { params.createIntent() } catch (_: Exception) { Intent(Intent.ACTION_GET_CONTENT).setType("*/*") }
            .addCategory(Intent.CATEGORY_OPENABLE)
        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val chooser = Intent.createChooser(pick, null).putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
        try {
            host.launchForResult(chooser) { code, data ->
                val cb = fileCallback ?: return@launchForResult
                fileCallback = null
                var result = WebChromeClient.FileChooserParams.parseResult(code, data)
                if (result.isNullOrEmpty() && code == Activity.RESULT_OK && captureUri != null) {
                    val f = File(File(activity.cacheDir, "captures"), captureUri.lastPathSegment ?: "")
                    if (f.length() > 0) result = arrayOf(captureUri)
                }
                cb.onReceiveValue(result)
            }
        } catch (_: ActivityNotFoundException) {
            fileCallback?.onReceiveValue(null)
            fileCallback = null
        }
    }

    // ---- Downloads -> Share / Save to Downloads

    private fun download(url: String, userAgent: String?, disposition: String?, mime: String?) {
        val scheme = Uri.parse(url).scheme?.lowercase()
        if (scheme == "blob") {
            // Blob URLs live inside the page: read them there and post the bytes over the bridge.
            val name = URLUtil.guessFileName(url, disposition, mime)
            val js = """
                (function(){fetch(${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive(url))}).then(function(r){return r.blob()}).then(function(b){
                  var fr=new FileReader();fr.onload=function(){var s=String(fr.result);window.cerebroNativeChannel&&cerebroNativeChannel.postMessage(
                  JSON.stringify({action:'blob',name:${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive(name))},mime:b.type,data:s.substring(s.indexOf(',')+1)}))};
                  fr.readAsDataURL(b)})})();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
            return
        }
        if (scheme == "data") {
            val comma = url.indexOf(',')
            if (comma < 0) return
            val meta = url.substring(5, comma)
            val bytes = if (meta.endsWith(";base64")) Base64.decode(url.substring(comma + 1), Base64.DEFAULT)
            else Uri.decode(url.substring(comma + 1)).toByteArray()
            val type = meta.substringBefore(';').ifEmpty { "application/octet-stream" }
            finishDownload(writeTemp(URLUtil.guessFileName(url, disposition, type), bytes), type)
            return
        }
        if (scheme != "http" && scheme != "https") return
        Toast.makeText(activity, "Downloading…", Toast.LENGTH_SHORT).show()
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(url)
                        .apply { if (!userAgent.isNullOrEmpty()) header("User-Agent", userAgent) }
                        .apply { CookieManager.getInstance().getCookie(url)?.let { header("Cookie", it) } }
                        .build()
                    CerebroClient.sharedHttp.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                        val name = URLUtil.guessFileName(url, disposition ?: r.header("Content-Disposition"), mime ?: r.header("Content-Type"))
                        val f = newTempFile(name)
                        f.outputStream().use { out -> r.body.byteStream().copyTo(out) }
                        f
                    }
                }
                finishDownload(file, mime)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                dialog().setTitle("Download failed").setMessage(e.message ?: "Couldn't download the file.").setPositiveButton("OK", null).show()
            }
        }
    }

    private fun saveBlob(msg: JsonObject) {
        val data = msg.str("data") ?: return
        val bytes = try { Base64.decode(data, Base64.DEFAULT) } catch (_: Exception) { return }
        val mime = msg.str("mime")?.ifEmpty { null }
        finishDownload(writeTemp(msg.str("name") ?: "download", bytes), mime)
    }

    private fun newTempFile(name: String): File {
        val dir = File(File(activity.cacheDir, "downloads"), UUID.randomUUID().toString()).apply { mkdirs() }
        val safe = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "download" }
        return File(dir, safe)
    }

    private fun writeTemp(name: String, bytes: ByteArray): File = newTempFile(name).apply { writeBytes(bytes) }

    /** Offers Share (any app) and, on Android 10+, Save to Downloads. */
    private fun finishDownload(file: File, mimeHint: String?) {
        if (destroyed) return
        val mime = mimeHint?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        val b = dialog().setTitle(file.name).setMessage("Downloaded from $hostName.")
            .setPositiveButton("Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                activity.startActivity(Intent.createChooser(send, file.name))
            }
            .setNeutralButton("Cancel", null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            b.setNegativeButton("Save to Downloads") { _, _ -> saveToDownloads(file, mime) }
        }
        b.show()
    }

    private fun saveToDownloads(file: File, mime: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val resolver = activity.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val item = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
                    resolver.openOutputStream(item)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(item, values, null, null)
                    true
                } catch (_: Exception) {
                    false
                }
            }
            Toast.makeText(activity, if (ok) "Saved to Downloads" else "Couldn't save to Downloads", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        /** Installed at document start, origin-scoped to the paired server. */
        val BRIDGE_SCRIPT = """
            (function(){
              if (window.CerebroNative) return;
              var ch = window.cerebroNativeChannel;
              var post = function(m){ try { if (ch) ch.postMessage(JSON.stringify(m)); } catch (e) {} };
              window.CerebroNative = Object.freeze({
                platform: 'android',
                version: '${AppInfo.VERSION}',
                openSettings: function(){ post({ action: 'openSettings' }); }
              });
              var scrolled = function(n){
                for (; n && n.nodeType === 1 && n !== document.documentElement; n = n.parentNode) {
                  if (n.scrollTop > 0) {
                    var o = getComputedStyle(n).overflowY;
                    if (o === 'auto' || o === 'scroll' || o === 'overlay') return true;
                  }
                }
                return false;
              };
              document.addEventListener('touchstart', function(e){ post({ action: 'atTop', value: !scrolled(e.target) }); },
                { passive: true, capture: true });
            })();
        """.trimIndent()
    }
}

/** A WebView that reports a two-finger press-and-hold (the gesture that opens native Settings). */
class CerebroWebView(context: Context) : WebView(context) {
    var onTwoFingerHold: (() -> Unit)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 2
    private var startX = 0f
    private var startY = 0f
    private val fire = Runnable {
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onTwoFingerHold?.invoke()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> if (ev.pointerCount == 2) {
                startX = (ev.getX(0) + ev.getX(1)) / 2
                startY = (ev.getY(0) + ev.getY(1)) / 2
                postDelayed(fire, HOLD_MS)
            } else {
                removeCallbacks(fire)
            }
            MotionEvent.ACTION_MOVE -> if (ev.pointerCount >= 2) {
                val x = (ev.getX(0) + ev.getX(1)) / 2
                val y = (ev.getY(0) + ev.getY(1)) / 2
                if (kotlin.math.abs(x - startX) > slop || kotlin.math.abs(y - startY) > slop) removeCallbacks(fire)
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(fire)
        }
        return super.dispatchTouchEvent(ev)
    }

    companion object {
        const val HOLD_MS = 600L
    }
}
