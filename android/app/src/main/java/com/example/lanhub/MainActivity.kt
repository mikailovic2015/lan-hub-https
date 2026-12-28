package com.example.lanhub

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var urlText: TextView
    private lateinit var qr: ImageView
    private lateinit var qrPlaceholder: TextView
    private lateinit var browserButton: Button
    private lateinit var webViewButton: Button
    private lateinit var errorText: TextView
    private lateinit var clockText: TextView
    private var webViewError: TextView? = null
    private var webViewRetry: Button? = null
    private var activeWebView: WebView? = null
    private var webViewLoadFailed = false
    private var webViewRetryRequested = false
    private var hubOpenedAutomatically = false
    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockTick = object : Runnable {
        override fun run() {
            if (::clockText.isInitialized) clockText.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            clockHandler.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.statusBarColor = Color.rgb(8, 15, 24)
        window.navigationBarColor = Color.rgb(8, 15, 24)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        buildUi()
        clockTick.run()
        lifecycleScope.launch { HubStatus.flow.collect { renderStatus(it) } }
        // The app itself opens the Hub UI. The LAN URL is only for other devices.
        startHub()
    }

    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(30), dp(14), dp(30), dp(24))
            setBackgroundColor(Color.rgb(8, 15, 24))
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        header.addView(TextView(this).apply {
            text = "LAN Hub"; textSize = 30f; setTextColor(Color.rgb(239, 247, 252)); typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        clockText = TextView(this).apply { textSize = 19f; setTextColor(Color.rgb(146, 166, 184)); gravity = Gravity.CENTER_VERTICAL }
        header.addView(clockText)
        page.addView(header)

        val cards = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
        val leftCard = card()
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(22), dp(24), dp(22)) }
        left.addView(label("СЕРВЕР", 13f, Color.rgb(133, 159, 178)))
        status = TextView(this).apply { text = "● Остановлен"; textSize = 21f; setTextColor(Color.rgb(255, 196, 94)); setPadding(0, dp(7), 0, dp(5)) }
        left.addView(status)
        urlText = TextView(this).apply {
            text = "https://…:8080"; textSize = 28f; setTextColor(Color.rgb(100, 226, 197)); setTextIsSelectable(true)
            setPadding(0, dp(5), 0, dp(14)); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        left.addView(urlText)
        errorText = TextView(this).apply { textSize = 15f; setTextColor(Color.rgb(255, 137, 137)); visibility = View.GONE; setPadding(0, 0, 0, dp(10)) }
        left.addView(errorText)

        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(button("Запустить") { startHub() }, weightedButtonParams())
        row1.addView(button("Остановить") { stopHub() }, weightedButtonParams())
        row1.addView(button("Копировать") { copyUrl() }, weightedButtonParams())
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        browserButton = button("Браузер") { openBrowser() }
        webViewButton = button("WebView") { openWebView() }
        row2.addView(browserButton, weightedButtonParams())
        row2.addView(webViewButton, weightedButtonParams())
        row2.addView(button("Память") { requestStorageAccess() }, weightedButtonParams())
        controls.addView(row1)
        controls.addView(row2)
        left.addView(controls)
        left.addView(TextView(this).apply {
            text = "Подключите устройства к одной локальной сети. Для внешнего доступа используйте VPN или настройте проброс порта."
            textSize = 16f; setTextColor(Color.rgb(163, 181, 197)); setPadding(0, dp(16), 0, 0); setLineSpacing(dp(3).toFloat(), 1f)
        })
        leftCard.addView(left)

        val rightCard = card()
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        val qrFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE); setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        qr = ImageView(this).apply { contentDescription = "QR ссылка LAN Hub"; scaleType = ImageView.ScaleType.FIT_CENTER }
        qrFrame.addView(qr, FrameLayout.LayoutParams(dp(250), dp(250), Gravity.CENTER))
        qrPlaceholder = TextView(this).apply {
            text = "Сервер не запущен"; textSize = 19f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(35, 52, 64)); visibility = View.VISIBLE
        }
        qrFrame.addView(qrPlaceholder, FrameLayout.LayoutParams(dp(250), dp(250), Gravity.CENTER))
        right.addView(qrFrame)
        right.addView(TextView(this).apply {
            text = "Наведите камеру другого устройства, чтобы открыть чат"; textSize = 16f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(163, 181, 197)); setPadding(0, dp(16), 0, 0); maxLines = 2
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rightCard.addView(right)

        cards.addView(leftCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.12f).apply { marginEnd = dp(12) })
        cards.addView(rightCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.88f))
        page.addView(cards, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false; addView(page) }
        setContentView(scroll)

        val initialUrl = "https://${localIpv4() ?: "127.0.0.1"}:8080"
        urlText.text = initialUrl
        renderStatus(HubStatus.flow.value)
    }

    private fun renderStatus(value: HubState) {
        val (caption, color) = when (value.state) {
            State.RUNNING -> "● Работает · RUNNING" to Color.rgb(81, 220, 169)
            State.ERROR -> "● Ошибка · ERROR" to Color.rgb(255, 119, 119)
            State.PARTIAL -> "● Частично · PARTIAL" to Color.rgb(255, 150, 92)
            State.STARTING -> "● Запуск · STARTING" to Color.rgb(255, 196, 94)
            State.STOPPED -> "● Остановлен · STOPPED" to Color.rgb(150, 170, 188)
        }
        status.text = caption
        status.setTextColor(color)
        val running = value.state == State.RUNNING && value.url.isNotBlank()
        browserButton.isEnabled = running
        browserButton.alpha = if (running) 1f else .45f
        webViewButton.isEnabled = running
        webViewButton.alpha = if (running) 1f else .45f
        if (running) {
            urlText.text = value.url
            renderQr(value.url)
            qr.visibility = View.VISIBLE
            qrPlaceholder.visibility = View.GONE
            if (!hubOpenedAutomatically) {
                hubOpenedAutomatically = true
                openWebView()
            }
            if (webViewRetryRequested) {
                webViewRetryRequested = false
                webViewLoadFailed = false
                activeWebView?.loadUrl(value.url)
            }
        } else {
            qr.visibility = View.GONE
            qrPlaceholder.visibility = View.VISIBLE
        }
        errorText.text = value.lastError
        errorText.visibility = if (value.state == State.ERROR && value.lastError.isNotBlank()) View.VISIBLE else View.GONE
        if (value.state == State.ERROR || value.state == State.STOPPED) {
            webViewLoadFailed = true
            val message = value.lastError.ifBlank { "Сервис остановлен. Запустите сервер и повторите." }
            webViewError?.text = message
            webViewError?.visibility = View.VISIBLE
            webViewRetry?.visibility = View.VISIBLE
        }
    }

    private fun startHub() = ContextCompat.startForegroundService(this, Intent(this, HubService::class.java).setAction("com.example.lanhub.START"))
    private fun stopHub() { startService(Intent(this, HubService::class.java).setAction("com.example.lanhub.STOP")) }
    private fun copyUrl() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("LAN Hub URL", urlText.text))
        Toast.makeText(this, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
    }
    private fun openBrowser() = openUrl(urlText.text.toString())
    private fun openUrl(value: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) }
        catch (_: Exception) { Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openWebView() {
        if (HubStatus.flow.value.state != State.RUNNING) return
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                    if (request?.isForMainFrame == true) showWebViewError(error?.description?.toString())
                }
                @Suppress("DEPRECATION")
                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    showWebViewError(description)
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (HubStatus.flow.value.state == State.RUNNING && !webViewLoadFailed) {
                        webViewError?.visibility = View.GONE
                        webViewRetry?.visibility = View.GONE
                    }
                }
                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: android.net.http.SslError?) {
                    val allowedHost = localIpv4() ?: "127.0.0.1"
                    if (error?.url?.let { Uri.parse(it).host == allowedHost } == true) handler?.proceed() else {
                        handler?.cancel()
                        showWebViewError("Ошибка TLS: ${error?.primaryError ?: "неизвестная ошибка"}")
                    }
                }
            }
            loadUrl(urlText.text.toString())
        }
        activeWebView = web
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        webViewError = TextView(this).apply {
            textSize = 15f; setTextColor(Color.rgb(255, 137, 137)); visibility = View.GONE
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        webViewRetry = button("Повторить") {
            webViewLoadFailed = false
            if (HubStatus.flow.value.state != State.RUNNING) {
                webViewRetryRequested = true
                startHub()
            } else {
                webViewError?.visibility = View.GONE
                webViewRetry?.visibility = View.GONE
                activeWebView?.reload()
            }
        }.apply { visibility = View.GONE }
        panel.addView(webViewError)
        panel.addView(webViewRetry)
        panel.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val dialog = AlertDialog.Builder(this).setTitle("LAN Hub")
            .setView(panel).setPositiveButton("Закрыть", null).create()
        dialog.setOnDismissListener { web.destroy(); activeWebView = null; webViewError = null; webViewRetry = null }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun showWebViewError(details: String?) {
        webViewLoadFailed = true
        val serviceMessage = HubStatus.flow.value.lastError
        webViewError?.text = serviceMessage.ifBlank { details ?: "Не удалось загрузить страницу сервера." }
        webViewError?.visibility = View.VISIBLE
        webViewRetry?.visibility = View.VISIBLE
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30 && !EnvironmentAccess.allowed(this)) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else Toast.makeText(this, "Доступ к общему хранилищу уже разрешён", Toast.LENGTH_SHORT).show()
    }
    private fun renderQr(value: String) {
        try {
            val matrix = MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 280, 280)
            val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) bitmap.setPixel(x, y, if (matrix[x, y]) Color.rgb(11, 27, 38) else Color.WHITE)
            qr.setImageBitmap(bitmap)
        } catch (_: Exception) { }
    }
    private fun card() = MaterialCardView(this).apply {
        radius = dp(22).toFloat()
        setCardBackgroundColor(android.content.res.ColorStateList.valueOf(Color.rgb(17, 29, 42)))
        setStrokeColor(android.content.res.ColorStateList.valueOf(Color.rgb(40, 59, 75)))
        strokeWidth = dp(1)
        cardElevation = dp(2).toFloat()
    }
    private fun button(textValue: String, action: () -> Unit): Button = Button(this).apply {
        text = textValue; textSize = 15f; minHeight = dp(52); minimumHeight = dp(52); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        isAllCaps = false; setPadding(dp(8), 0, dp(8), 0); setTextColor(Color.rgb(236, 245, 250));
        setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(36, 58, 73)))
        setOnClickListener { action() }
    }
    private fun weightedButtonParams() = LinearLayout.LayoutParams(0, dp(56), 1f).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
    private fun label(textValue: String, size: Float, color: Int) = TextView(this).apply { text = textValue; textSize = size; setTextColor(color); letterSpacing = .12f }
    private fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() { clockHandler.removeCallbacks(clockTick); super.onDestroy() }
}

private object EnvironmentAccess {
    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()
}
