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
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.statusBarColor = Color.rgb(8, 15, 24)
        window.navigationBarColor = Color.rgb(8, 15, 24)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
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
            webChromeClient = WebChromeClient()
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

    private fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    companion object { private const val LOOPBACK = "127.0.0.1" }
}
