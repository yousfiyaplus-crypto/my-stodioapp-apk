package com.myapp.webapp

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var splashOverlay: LinearLayout

    private val targetUrl = "https://apk-stodio.vercel.app/"
    private val primaryHost = "apk-stodio.vercel.app"
    private val offlineTitle = "انقطع الاتصال بالإنترنت"
    private val offlineMessage = "يرجى التأكد من الشبكة والمحاولة مرة أخرى."
    private var hasLoadedOnce = false

    private var latestSharedText: String = ""

    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null

    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingWebResources: Array<String> = emptyArray()

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            pendingGeoCallback?.invoke(pendingGeoOrigin, granted, false)
            pendingGeoOrigin = null
            pendingGeoCallback = null
        }
        if (requestCode == 1002) {
            val grantedResources = pendingWebResources.filter { res ->
                when (res) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                    else -> false
                }
            }
            if (grantedResources.isNotEmpty()) {
                pendingWebPermissionRequest?.grant(grantedResources.toTypedArray())
            } else {
                pendingWebPermissionRequest?.deny()
            }
            pendingWebPermissionRequest = null
            pendingWebResources = emptyArray()
        }
    }
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "web_app_notifications",
                getString(R.string.app_name),
                NotificationManager.IMPORTANCE_HIGH
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun hasNotificationPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission()) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                1003
            )
        }
    }

    private fun postLocalNotification(title: String?, body: String?) {
        if (!hasNotificationPermission()) return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, "web_app_notifications")
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title?.takeIf { it.isNotBlank() } ?: getString(R.string.app_name))
            .setContentText(body ?: "")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
    }

    inner class RetryBridge {
        @JavascriptInterface
        fun reloadApp() {
            runOnUiThread {
                webView.loadUrl(targetUrl)
            }
        }

        @JavascriptInterface
        fun showNotification(title: String?, body: String?) {
            runOnUiThread {
                postLocalNotification(title, body)
            }
        }

        @JavascriptInterface
        fun requestNotificationPermission() {
            runOnUiThread {
                requestNotificationPermissionIfNeeded()
            }
        }

        @JavascriptInterface
        fun getNotificationPermission(): String {
            return if (hasNotificationPermission()) "granted" else "default"
        }

        @JavascriptInterface
        fun getSharedText(): String = latestSharedText
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.statusBarColor = Color.parseColor("#0F766E")
        window.navigationBarColor = Color.parseColor("#0F766E")
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        createNotificationChannel()
        requestNotificationPermissionIfNeeded()

        webView = findViewById(R.id.webView)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        progressBar = findViewById(R.id.progressBar)
        splashOverlay = findViewById(R.id.splashOverlay)
        if (intent?.action == Intent.ACTION_SEND) {
            latestSharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
                ?: ""
        }

        
        swipeRefresh.isEnabled = false
        swipeRefresh.setColorSchemeColors(Color.parseColor("#0F766E"))
        swipeRefresh.setOnRefreshListener {
            webView.reload()
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        webView.addJavascriptInterface(RetryBridge(), "AndroidAppBridge")

        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            try {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val request = DownloadManager.Request(Uri.parse(url))
                    val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
                    request.setMimeType(mimetype)
                    request.addRequestHeader("User-Agent", userAgent)
                    request.setTitle(fileName)
                    request.setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    request.setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS,
                        fileName
                    )
                    val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(request)
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                if (ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                        1001
                    )
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val allowed = mutableListOf<String>()
                val needed = mutableListOf<String>()
                for (res in request.resources) {
                    if (res == PermissionRequest.RESOURCE_VIDEO_CAPTURE) {
                        allowed.add(res)
                        if (ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.CAMERA
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            needed.add(Manifest.permission.CAMERA)
                        }
                    }
                }
                if (allowed.isEmpty()) {
                    runOnUiThread { request.deny() }
                    return
                }
                if (needed.isEmpty()) {
                    runOnUiThread { request.grant(allowed.toTypedArray()) }
                } else {
                    pendingWebPermissionRequest = request
                    pendingWebResources = allowed.toTypedArray()
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        needed.distinct().toTypedArray(),
                        1002
                    )
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: return false
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false

                if (scheme != "http" && scheme != "https") {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: Exception) {
                        true
                    }
                }

                val reqHost = uri.host?.lowercase() ?: ""
                if (primaryHost.isNotEmpty() && reqHost.isNotEmpty() && reqHost != primaryHost && !reqHost.endsWith(".$primaryHost")) {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                swipeRefresh.isRefreshing = false
                if (!hasLoadedOnce) {
                    hasLoadedOnce = true
                    splashOverlay.animate().alpha(0f).setDuration(240).withEndAction {
                        splashOverlay.visibility = View.GONE
                    }.start()
                }
                val bridgeScript = """
                    (function(){
                      if (!window.AndroidAppBridge) return;
                      function AndroidNotification(title, options) {
                        var body = (options && options.body) ? String(options.body) : '';
                        window.AndroidAppBridge.showNotification(String(title || ''), body);
                      }
                      Object.defineProperty(AndroidNotification, 'permission', {
                        get: function() { return window.AndroidAppBridge.getNotificationPermission(); }
                      });
                      AndroidNotification.requestPermission = function(cb) {
                        window.AndroidAppBridge.requestNotificationPermission();
                        var perm = window.AndroidAppBridge.getNotificationPermission();
                        if (typeof cb === 'function') cb(perm);
                        return Promise.resolve(perm);
                      };
                      if (typeof window.Notification === 'undefined') {
                        window.Notification = AndroidNotification;
                      }
                      if ('ServiceWorkerRegistration' in window && window.ServiceWorkerRegistration.prototype) {
                        window.ServiceWorkerRegistration.prototype.showNotification = function(title, options) {
                          var body = (options && options.body) ? String(options.body) : '';
                          window.AndroidAppBridge.showNotification(String(title || ''), body);
                          return Promise.resolve();
                        };
                      }
                    })();
                """.trimIndent()
                view?.evaluateJavascript(bridgeScript, null)
                if (latestSharedText.isNotEmpty()) {
                    val quotedShare = JSONObject.quote(latestSharedText)
                    view?.evaluateJavascript(
                        "window.AndroidSharedText=" + quotedShare + ";window.dispatchEvent(new CustomEvent('androidSharedContent',{detail:{text:" + quotedShare + "}}));",
                        null
                    )
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    swipeRefresh.isRefreshing = false
                    splashOverlay.visibility = View.GONE
                    showOfflineFallback()
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        val initialPushUrl = intent?.getStringExtra("push_url")?.takeIf {
            it.startsWith("https://") || it.startsWith("http://")
        }
        val initialUrl = if (initialPushUrl != null) {
            val pushHost = Uri.parse(initialPushUrl).host?.lowercase() ?: ""
            if (primaryHost.isEmpty() || pushHost == primaryHost || pushHost.endsWith(".$primaryHost")) {
                initialPushUrl
            } else {
                targetUrl
            }
        } else {
            targetUrl
        }

        if (savedInstanceState != null && initialPushUrl == null) {
            webView.restoreState(savedInstanceState)
        } else {
            webView.loadUrl(initialUrl)
        }
    }

    private fun showOfflineFallback() {
        val html = """
            <!doctype html>
            <html lang="ar" dir="rtl">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <style>
                body { font-family: sans-serif; margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center; background: #0F172A; color: #F8FAFC; padding: 24px; text-align: center; }
                .box { max-width: 340px; }
                h2 { margin: 0 0 10px; font-size: 20px; }
                p { margin: 0 0 22px; font-size: 14px; opacity: 0.78; line-height: 1.6; }
                button { border: 0; border-radius: 12px; padding: 12px 24px; font-size: 14px; font-weight: 700; background: #0F766E; color: #FFFFFF; cursor: pointer; }
              </style>
            </head>
            <body>
              <div class="box">
                <h2>$offlineTitle</h2>
                <p>$offlineMessage</p>
                <button onclick="AndroidAppBridge.reloadApp()">إعادة المحاولة</button>
              </div>
            </body>
            </html>
        """.trimIndent()
        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onPause() {
        // Keep web audio and realtime sockets active in background
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_SEND) {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
                ?: ""
            if (shared.isNotEmpty()) {
                latestSharedText = shared
                val quotedShare = JSONObject.quote(shared)
                webView.evaluateJavascript(
                    "window.AndroidSharedText=" + quotedShare + ";window.dispatchEvent(new CustomEvent('androidSharedContent',{detail:{text:" + quotedShare + "}}));",
                    null
                )
            }
        }
    }
}
