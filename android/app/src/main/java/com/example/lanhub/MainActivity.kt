package com.example.lanhub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {
    private lateinit var statusBadge: TextView
    private lateinit var urlText: TextView
    private lateinit var errorText: TextView
    private lateinit var qrImage: ImageView
    private lateinit var qrPlaceholder: TextView
    private lateinit var openButton: Button
    private lateinit var stopButton: Button
    private var currentUrl = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.statusBarColor = Color.rgb(9, 15, 24)
        window.navigationBarColor = Color.rgb(9, 15, 24)
        buildScreen()
        lifecycleScope.launch { HubStatus.flow.collect(::renderStatus) }
        if (HubStatus.flow.value.state == State.STOPPED || HubStatus.flow.value.state == State.ERROR) startHub()
    }

    private fun buildScreen() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(18))
            setBackgroundColor(Color.rgb(9, 15, 24))
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        header.addView(TextView(this).apply {
            text = "LAN HUB"
            textSize = 25f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply {
            text = "ЛОКАЛЬНЫЙ ЧАТ · ФАЙЛЫ · ЗВОНКИ"
            textSize = 12f
            letterSpacing = .08f
            setTextColor(Color.rgb(137, 158, 180))
        })
        page.addView(header)

        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        val left = card()
        val right = card()
        columns.addView(left, LinearLayout.LayoutParams(0, -1, 1.08f).apply { marginEnd = dp(8) })
        columns.addView(right, LinearLayout.LayoutParams(0, -1, .92f).apply { marginStart = dp(8) })
        page.addView(columns, LinearLayout.LayoutParams(-1, dp(430)))

        left.addView(label("СЕРВЕР НА ЭТОМ УСТРОЙСТВЕ"))
        val stateRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        statusBadge = TextView(this).apply {
            text = "ПОДКЛЮЧЕНИЕ"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(13), dp(8), dp(13), dp(8))
            background = pill(Color.rgb(130, 96, 28))
        }
        stateRow.addView(statusBadge)
        stateRow.addView(TextView(this).apply {
            text = "  Встроенный HTTPS · порт 8080 · без Termux"
            textSize = 14f
            setTextColor(Color.rgb(166, 184, 202))
        })
        left.addView(stateRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        left.addView(label("АДРЕС ХАБА"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        urlText = TextView(this).apply {
            text = "Получаю адрес…"
            textSize = 23f
            setTextColor(Color.rgb(103, 215, 183))
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = rounded(Color.rgb(15, 27, 39), dp(14))
        }
        left.addView(urlText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        errorText = TextView(this).apply { textSize = 13f; setTextColor(Color.rgb(255, 143, 143)); visibility = View.GONE }
        left.addView(errorText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val start = actionButton("Запустить", Color.rgb(30, 157, 121)) { startHub() }
        stopButton = actionButton("Остановить", Color.rgb(166, 59, 68)) { stopHub() }
        val copy = actionButton("Копировать", Color.rgb(40, 58, 76)) { copyUrl() }
        openButton = actionButton("Открыть в браузере", Color.rgb(42, 91, 158)) { openBrowser("https://127.0.0.1:8080") }
        listOf(start, stopButton, copy, openButton).forEach { b ->
            actions.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(7) })
        }
        left.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(13) })

        val storageRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        storageRow.addView(TextView(this).apply {
            text = "Файлы, фото и голосовые сохраняются в /sdcard/Download."
            textSize = 13f
            setTextColor(Color.rgb(164, 181, 199))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        storageRow.addView(actionButton("Память", Color.rgb(40, 58, 76)) { requestStorageAccess() })
        left.addView(storageRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        right.addView(label("ПОДКЛЮЧЕНИЕ УСТРОЙСТВ"))
        val qrRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        val qrFrame = FrameLayout(this).apply {
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = rounded(Color.WHITE, dp(16))
        }
        qrImage = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        qrPlaceholder = TextView(this).apply { text = "QR появится\nпосле запуска"; gravity = Gravity.CENTER; textSize = 12f; setTextColor(Color.rgb(190, 201, 213)) }
        qrFrame.addView(qrImage, FrameLayout.LayoutParams(dp(166), dp(166), Gravity.CENTER))
        qrFrame.addView(qrPlaceholder, FrameLayout.LayoutParams(dp(166), dp(166), Gravity.CENTER))
        qrImage.visibility = View.GONE
        qrRow.addView(qrFrame)
        val steps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), 0, 0, 0) }
        steps.addView(step("02", "Второе устройство", "Подключите к той же Wi‑Fi сети и откройте адрес хаба в браузере."))
        steps.addView(step("03", "Третье и остальные", "Повторите подключение. Все участники попадут в общий чат."), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(15) })
        qrRow.addView(steps, LinearLayout.LayoutParams(0, -2, 1f))
        right.addView(qrRow, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })

        right.addView(TextView(this).apply {
            text = "Сервер работает только пока это устройство включено и подключено к локальной сети. При первом открытии браузер может показать предупреждение о локальном сертификате HTTPS."
            textSize = 13f
            setTextColor(Color.rgb(148, 168, 188))
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = rounded(Color.rgb(15, 27, 39), dp(12))
        })
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(page) })
        urlText.text = "https://${localIpv4() ?: "IP Wi‑Fi"}:8080"
    }

    private fun renderStatus(value: HubState) {
        val running = value.state == State.RUNNING
        val (caption, color) = when (value.state) {
            State.RUNNING -> "РАБОТАЕТ" to Color.rgb(28, 139, 106)
            State.STARTING -> "ЗАПУСК" to Color.rgb(130, 96, 28)
            State.PARTIAL -> "ЧАСТИЧНО" to Color.rgb(147, 91, 37)
            State.ERROR -> "ОШИБКА" to Color.rgb(154, 53, 64)
            State.STOPPED -> "ОСТАНОВЛЕН" to Color.rgb(75, 88, 102)
        }
        statusBadge.text = caption
        statusBadge.background = pill(color)
        currentUrl = value.url.ifBlank { "https://${localIpv4() ?: "IP Wi‑Fi"}:8080" }
        urlText.text = currentUrl
        errorText.text = value.lastError
        errorText.visibility = if ((value.state == State.ERROR || value.state == State.PARTIAL) && value.lastError.isNotBlank()) View.VISIBLE else View.GONE
        openButton.isEnabled = running
        openButton.alpha = if (running) 1f else .45f
        stopButton.isEnabled = value.state == State.RUNNING || value.state == State.STARTING
        stopButton.alpha = if (stopButton.isEnabled) 1f else .5f
        if (running) showQr(currentUrl) else {
            qrImage.visibility = View.GONE
            qrPlaceholder.visibility = View.VISIBLE
        }
    }

    private fun showQr(value: String) {
        try {
            val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 360, 360)
            val bitmap = Bitmap.createBitmap(360, 360, Bitmap.Config.RGB_565)
            for (y in 0 until 360) for (x in 0 until 360) bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            qrImage.setImageBitmap(bitmap)
            qrPlaceholder.visibility = View.GONE
            qrImage.visibility = View.VISIBLE
        } catch (_: Exception) {
            qrPlaceholder.text = "Не удалось\nсоздать QR"
            qrPlaceholder.visibility = View.VISIBLE
            qrImage.visibility = View.GONE
        }
    }

    private fun startHub() = ContextCompat.startForegroundService(this, Intent(this, HubService::class.java).setAction("com.example.lanhub.START"))
    private fun stopHub() { startService(Intent(this, HubService::class.java).setAction("com.example.lanhub.STOP")) }
    private fun openBrowser(url: String) { if (HubStatus.flow.value.state == State.RUNNING) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    private fun copyUrl() {
        if (HubStatus.flow.value.state != State.RUNNING) return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("LAN Hub", currentUrl))
        android.widget.Toast.makeText(this, "Адрес скопирован", android.widget.Toast.LENGTH_SHORT).show()
    }
    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else android.widget.Toast.makeText(this, "Доступ к памяти уже разрешён", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(17), dp(20), dp(17))
        background = rounded(Color.rgb(18, 29, 42), dp(20))
    }
    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 11f
        letterSpacing = .1f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(128, 151, 174))
    }
    private fun step(number: String, title: String, body: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@MainActivity).apply {
            text = "$number  $title"
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        addView(TextView(this@MainActivity).apply {
            text = body
            textSize = 13f
            setTextColor(Color.rgb(163, 181, 199))
            setPadding(0, dp(5), 0, 0)
        })
    }
    private fun actionButton(textValue: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = textValue
        textSize = 13f
        isAllCaps = false
        maxLines = 1
        setTextColor(Color.WHITE)
        background = rounded(color, dp(12))
        setOnClickListener { onClick() }
    }
    private fun pill(color: Int) = rounded(color, dp(30))
    private fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }
}
