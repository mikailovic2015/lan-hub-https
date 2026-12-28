package com.example.lanhub

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.PermissionRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var stateText: TextView
    private lateinit var retryButton: Button
    private var loaded = false
    private val pendingWebPermissions = mutableListOf<PermissionRequest>()
    private var runtimePermissionDialogActive = false
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val mediaPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        val uris = if (result.resultCode == RESULT_OK) FileChooserParams.parseResult(result.resultCode, result.data) else null
        callback?.onReceiveValue(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.statusBarColor = Color.rgb(8, 15, 24)
        window.navigationBarColor = Color.rgb(8, 15, 24)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val permissionsToRequest = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            .filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
            .toMutableList()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (permissionsToRequest.isNotEmpty()) {
            runtimePermissionDialogActive = true
            ActivityCompat.requestPermissions(this, permissionsToRequest.toTypedArray(), WEB_MEDIA_PERMISSION_CODE)
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        buildWebView()
        lifecycleScope.launch { HubStatus.flow.collect(::renderStatus) }
        startHub()
    }

    @Suppress("SetJavaScriptEnabled")
    private fun buildWebView() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(8, 15, 24)) }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = callback
                    val accepted = params?.acceptTypes.orEmpty().flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = if (accepted.size == 1) accepted[0] else "*/*"
                        if (accepted.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, accepted.toTypedArray())
                    }
                    return try { mediaPicker.launch(intent); true } catch (_: Exception) { fileChooserCallback = null; callback?.onReceiveValue(null); false }
                }

                override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                    android.util.Log.w("LANHub-WebView", "${message.messageLevel()}: ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                    return true
                }

                override fun onPermissionRequest(request: PermissionRequest) {
                    runOnUiThread {
                        android.util.Log.i("LANHub-WebView", "media permission origin=${request.origin} resources=${request.resources.joinToString()}")
                        if (!isTrustedOrigin(request)) {
                            request.deny()
                            return@runOnUiThread
                        }
                        val requested = request.resources.filter {
                            it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
                        }
                        if (requested.isEmpty()) {
                            request.deny()
                            return@runOnUiThread
                        }
                        if (hasAndroidPermissions(requested)) request.grant(requested.toTypedArray())
                        else {
                            pendingWebPermissions.add(request)
                            requestMissingMediaPermissions()
                        }
                    }
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest) {
                    pendingWebPermissions.remove(request)
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                    if (request?.isForMainFrame == true) showError(error?.description?.toString())
                }

                @Suppress("DEPRECATION")
                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    showError(description)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url?.let { Uri.parse(it).host } == LOOPBACK) {
                        stateText.visibility = View.GONE
                        retryButton.visibility = View.GONE
                    }
                }

                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: android.net.http.SslError?) {
                    val host = error?.url?.let { Uri.parse(it).host }
                    if (host == LOOPBACK || (host != null && host == localIpv4())) handler?.proceed()
                    else {
                        handler?.cancel()
                        showError("Ошибка TLS: ${error?.primaryError ?: "неизвестная ошибка"}")
                    }
                }
            }
        }
        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(22), dp(28), dp(22))
            setBackgroundColor(Color.rgb(17, 29, 42))
        }
        stateText = TextView(this).apply {
            text = "Запуск LAN Hub…"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        retryButton = Button(this).apply {
            text = "Повторить"
            visibility = View.GONE
            setOnClickListener {
                loaded = false
                if (HubStatus.flow.value.state == State.RUNNING) loadHub() else startHub()
            }
        }
        overlay.addView(stateText, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(retryButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            leftMargin = dp(24); rightMargin = dp(24)
        })
        setContentView(root)
    }

    private fun renderStatus(value: HubState) {
        when (value.state) {
            State.RUNNING -> loadHub()
            State.STARTING -> {
                loaded = false
                stateText.text = "Запуск встроенного сервера…"
                stateText.visibility = View.VISIBLE
                retryButton.visibility = View.GONE
            }
            State.ERROR -> { loaded = false; showError(value.lastError.ifBlank { "Не удалось запустить сервер." }) }
            State.PARTIAL -> { loaded = false; showError(value.lastError.ifBlank { "Сервер запущен частично." }) }
            State.STOPPED -> { loaded = false; showError("Сервер остановлен. Нажмите «Повторить», чтобы запустить его.") }
        }
    }

    private fun loadHub() {
        if (loaded) return
        loaded = true
        stateText.text = "Подключение к LAN Hub…"
        stateText.visibility = View.VISIBLE
        retryButton.visibility = View.GONE
        webView.loadUrl("https://$LOOPBACK:8080")
    }

    private fun showError(message: String?) {
        stateText.text = message?.takeIf { it.isNotBlank() } ?: HubStatus.flow.value.lastError.ifBlank { "Не удалось загрузить интерфейс LAN Hub." }
        stateText.visibility = View.VISIBLE
        retryButton.visibility = View.VISIBLE
    }

    private fun startHub() = ContextCompat.startForegroundService(this, Intent(this, HubService::class.java).setAction("com.example.lanhub.START"))

    private fun isTrustedOrigin(request: PermissionRequest): Boolean {
        val host = request.origin.host ?: return false
        return request.origin.scheme == "https" && (host == LOOPBACK || host == localIpv4())
    }

    private fun hasAndroidPermissions(resources: List<String>): Boolean = resources.all { resource ->
        val permission = when (resource) {
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
            else -> return@all false
        }
        checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun requestMissingMediaPermissions() {
        if (runtimePermissionDialogActive || pendingWebPermissions.isEmpty()) return
        val required = pendingWebPermissions.flatMap { it.resources.toList() }.mapNotNull {
            when (it) {
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                else -> null
            }
        }.distinct().filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (required.isEmpty()) {
            resolveWebPermissionRequests()
            return
        }
        runtimePermissionDialogActive = true
        ActivityCompat.requestPermissions(this, required.toTypedArray(), WEB_MEDIA_PERMISSION_CODE)
    }

    private fun resolveWebPermissionRequests() {
        val requests = pendingWebPermissions.toList()
        pendingWebPermissions.clear()
        requests.forEach { request ->
            val resources = request.resources.filter {
                it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
            }
            if (isTrustedOrigin(request) && resources.isNotEmpty() && hasAndroidPermissions(resources)) request.grant(resources.toTypedArray())
            else request.deny()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == WEB_MEDIA_PERMISSION_CODE) {
            runtimePermissionDialogActive = false
            resolveWebPermissionRequests()
        }
    }

    private fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        pendingWebPermissions.forEach { it.deny() }
        pendingWebPermissions.clear()
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val LOOPBACK = "127.0.0.1"
        private const val WEB_MEDIA_PERMISSION_CODE = 11
    }
}
