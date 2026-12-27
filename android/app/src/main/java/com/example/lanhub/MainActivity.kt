package com.example.lanhub

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var urlText: TextView
    private lateinit var qr: ImageView
    private lateinit var errorText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        buildUi()
        lifecycleScope.launch {
            HubStatus.flow.collect { renderStatus(it) }
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(34), dp(24), dp(34), dp(22))
            setBackgroundColor(0xFF0A121B.toInt())
        }
        val title = TextView(this).apply { text = "LAN Hub"; textSize = 34f; setTextColor(0xFFF1F7FC.toInt()) }
        root.addView(title)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { textSize = 21f; setTextColor(0xFFFFD06B.toInt()); text = "Состояние: STOPPED" }
        urlText = TextView(this).apply { textSize = 25f; setTextColor(0xFF7DE6CE.toInt()); text = "https://…:8080"; setTextIsSelectable(true) }
        errorText = TextView(this).apply { textSize = 16f; setTextColor(0xFFFF9B9B.toInt()); tag = "hub-error" }
        left.addView(status)
        left.addView(urlText, LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
        left.addView(errorText)
        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(button("Запустить сервер") { startHub() })
        actionRow.addView(button("Остановить") { stopHub() })
        actionRow.addView(button("Копировать") { copyUrl() })
        actionRow.addView(button("Открыть в браузере") { openBrowser() })
        left.addView(actionRow)
        left.addView(button("Дать доступ к /sdcard") { requestStorageAccess() })
        left.addView(TextView(this).apply {
            text = "Локальная сеть: устройства должны быть в одной Wi-Fi сети. Внешний доступ: настройте проброс порта или VPN. APK запускает сервер через установленный Termux; Python и файлы остаются в Termux."
            textSize = 17f; setTextColor(0xFFB7C5D2.toInt()); setPadding(0, dp(12), dp(20), 0)
        })
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        qr = ImageView(this).apply { contentDescription = "QR ссылка LAN Hub" }
        right.addView(qr, LinearLayout.LayoutParams(dp(250), dp(250)))
        right.addView(TextView(this).apply { text = "Откройте ссылку на устройстве в локальной сети"; textSize = 16f; setTextColor(0xFFB7C5D2.toInt()) })
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.5f))
        row.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }
        setContentView(scroll)
        val initialUrl = "https://${localIpv4() ?: "127.0.0.1"}:8080"
        urlText.text = initialUrl
        renderQr(initialUrl)
        renderStatus(HubStatus.flow.value)
    }

    private fun renderStatus(value: HubState) {
        val textColor = when (value.state) {
            State.RUNNING -> 0xFF59D7A8.toInt()
            State.ERROR, State.PARTIAL -> 0xFFFF7777.toInt()
            State.STARTING -> 0xFFFFD06B.toInt()
            State.STOPPED -> 0xFF9EADBB.toInt()
        }
        status.text = "Состояние: ${when (value.state) { State.RUNNING -> "RUNNING"; State.STARTING -> "STARTING"; State.STOPPED -> "STOPPED"; State.ERROR -> "ERROR"; State.PARTIAL -> "PARTIAL" }}"
        status.setTextColor(textColor)
        if (value.url.isNotBlank()) {
            urlText.text = value.url
            renderQr(value.url)
        }
        errorText.text = value.lastError
    }

    private fun startHub() {
        val intent = Intent(this, HubService::class.java).setAction("com.example.lanhub.START")
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopHub() {
        startService(Intent(this, HubService::class.java).setAction("com.example.lanhub.STOP"))
    }

    private fun copyUrl() {
        val value = urlText.text.toString()
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("LAN Hub URL", value))
        Toast.makeText(this, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
    }

    private fun openBrowser() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(urlText.text.toString()))) }
        catch (_: Exception) { Toast.makeText(this, "Не удалось открыть браузер", Toast.LENGTH_SHORT).show() }
    }

    private fun requestStorageAccess() {
        Toast.makeText(this, "Дайте Termux доступ к общему хранилищу командой termux-setup-storage", Toast.LENGTH_LONG).show()
        if (Build.VERSION.SDK_INT >= 30 && !EnvironmentAccess.allowed(this)) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }
    }

    private fun renderQr(value: String) {
        try {
            val matrix = MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 256, 256)
            val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) bitmap.setPixel(x, y, if (matrix[x, y]) 0xFF10202C.toInt() else 0xFFE8F2F7.toInt())
            qr.setImageBitmap(bitmap)
        } catch (_: Exception) {}
    }

    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 17f
        minHeight = dp(56)
        setPadding(dp(16), 0, dp(16), 0)
        setOnClickListener { action() }
    }

    private fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

private object EnvironmentAccess {
    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()
}
