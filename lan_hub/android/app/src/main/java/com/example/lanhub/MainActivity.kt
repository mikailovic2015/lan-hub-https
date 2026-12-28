package com.example.lanhub

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.app.Activity

class MainActivity : Activity() {
    private lateinit var statusBadge: TextView
    private lateinit var address: TextView
    private lateinit var errorText: TextView
    private lateinit var browserButton: Button
    private lateinit var copyButton: Button
    private var observed: ((HubState) -> Unit)? = null
    private var latest = HubStatus.current

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.statusBarColor = Color.rgb(8, 14, 22)
        window.navigationBarColor = Color.rgb(8, 14, 22)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        buildScreen()
        observed = { state -> runOnUiThread { render(state) } }
        HubStatus.observe(observed!!)
        render(latest)
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 14, 22))
            setPadding(dp(28), dp(16), dp(28), dp(16))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("LAN Hub", 26f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(label("Локальный сервер · HTTPS :8080", 14f, Color.rgb(151, 171, 193)), LinearLayout.LayoutParams(-2, -2))
        root.addView(header)

        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        val left = card().apply { orientation = LinearLayout.VERTICAL }
        statusBadge = label("● Остановлен", 16f, Color.rgb(255, 190, 93), true)
        left.addView(statusBadge)
        left.addView(label("Адрес сервера", 14f, Color.rgb(151, 171, 193)).apply { setPadding(0, dp(12), 0, dp(3)) })
        address = label("https://—:8080", 24f, Color.WHITE, true)
        left.addView(address)
        errorText = label("", 14f, Color.rgb(255, 130, 130)).apply { visibility = View.GONE; setPadding(0, dp(8), 0, 0) }
        left.addView(errorText)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        controls.addView(actionButton("Запустить сервер") { startHub() }, weightParams())
        controls.addView(actionButton("Остановить") { stopHub() }, weightParams(dp(8)))
        browserButton = actionButton("Открыть чат в браузере") { openHub() }
        controls.addView(browserButton, weightParams(dp(8)))
        copyButton = actionButton("Копировать адрес") { copyAddress() }
        controls.addView(copyButton, weightParams(dp(8)))
        left.addView(controls)
        left.addView(label("Сервер работает прямо внутри приложения. Termux не нужен. Чтобы другие устройства подключились, они должны быть в той же локальной сети Wi‑Fi.", 14f, Color.rgb(185, 199, 214)).apply { setPadding(0, dp(12), 0, 0) })

        val right = card().apply { orientation = LinearLayout.VERTICAL }
        right.addView(label("Подключение устройств", 20f, Color.WHITE, true))
        right.addView(label("Откройте адрес сервера на устройствах в той же сети. Номер устройства — только подсказка; для всех используется один адрес.", 14f, Color.rgb(164, 181, 200)).apply { setPadding(0, dp(6), 0, dp(10)) })
        right.addView(deviceRow("Устройство 2", "Подключить второй телефон или планшет"))
        right.addView(deviceRow("Устройство 3", "Подключить ещё одного участника"))
        right.addView(actionButton("Память /sdcard") { requestStorageAccess() }.apply { setPadding(dp(14), 0, dp(14), 0) }, LinearLayout.LayoutParams(-2, dp(46)).apply { topMargin = dp(10) })
        right.addView(label("Фото, видео и голосовые сохраняются в папки Download/ChatMedia и Download/Voice.", 13f, Color.rgb(151, 171, 193)).apply { setPadding(0, dp(9), 0, 0) })

        columns.addView(left, LinearLayout.LayoutParams(0, -1, 1.08f))
        columns.addView(right, LinearLayout.LayoutParams(0, -1, .92f).apply { leftMargin = dp(14) })
        root.addView(columns, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(label("Запуск: нажмите «Запустить сервер» · Подключение: откройте указанный HTTPS-адрес · Остановка: нажмите «Остановить сервер»", 13f, Color.rgb(125, 146, 167)).apply { setPadding(dp(2), dp(10), dp(2), 0) })
        setContentView(root)
    }

    private fun deviceRow(title: String, hint: String): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(28, 41, 56))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(label(title, 15f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(actionButton("Открыть") { openHub() }, LinearLayout.LayoutParams(dp(110), dp(42)))
        box.addView(row)
        box.addView(label(hint, 12f, Color.rgb(157, 176, 196)).apply { setPadding(0, dp(3), 0, 0) })
        return box
    }

    private fun card() = LinearLayout(this).apply {
        setPadding(dp(18), dp(16), dp(18), dp(16))
        setBackgroundColor(Color.rgb(19, 30, 43))
    }

    private fun label(textValue: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = textValue; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun actionButton(textValue: String, click: () -> Unit) = Button(this).apply {
        text = textValue; textSize = 13f; isAllCaps = false; minHeight = dp(44); setOnClickListener { click() }
    }

    private fun weightParams(marginStart: Int = 0) = LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (marginStart > 0) leftMargin = marginStart }

    private fun startHub() {
        if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
            Toast.makeText(this, "Сначала разрешите доступ к /sdcard", Toast.LENGTH_LONG).show()
            requestStorageAccess(); return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 41)
        }
        val intent = Intent(this, HubService::class.java).setAction(HubService.ACTION_START)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    private fun stopHub() {
        startService(Intent(this, HubService::class.java).setAction(HubService.ACTION_STOP))
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else Toast.makeText(this, "Доступ к общему хранилищу включён системным разрешением приложения", Toast.LENGTH_LONG).show()
    }

    private fun openHub() {
        val url = latest.url
        if (latest.state != State.RUNNING || url.isBlank()) {
            Toast.makeText(this, "Сначала дождитесь запуска сервера", Toast.LENGTH_SHORT).show(); return
        }
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { Toast.makeText(this, "Не найдено приложение для открытия ссылки", Toast.LENGTH_LONG).show() }
    }

    private fun copyAddress() {
        if (latest.state != State.RUNNING || latest.url.isBlank()) return
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("LAN Hub", latest.url))
        Toast.makeText(this, "Адрес скопирован", Toast.LENGTH_SHORT).show()
    }

    private fun render(state: HubState) {
        latest = state
        if (!::statusBadge.isInitialized) return
        val (text, color) = when (state.state) {
            State.STOPPED -> "● Остановлен" to Color.rgb(255, 190, 93)
            State.STARTING -> "● Запускается…" to Color.rgb(255, 208, 104)
            State.RUNNING -> "● Работает" to Color.rgb(91, 221, 157)
            State.ERROR -> "● Ошибка" to Color.rgb(255, 119, 119)
        }
        statusBadge.text = text; statusBadge.setTextColor(color)
        address.text = state.url.ifBlank { "https://${HubService.localIpv4() ?: "—"}:8080" }
        errorText.text = state.lastError
        errorText.visibility = if (state.state == State.ERROR && state.lastError.isNotBlank()) View.VISIBLE else View.GONE
        browserButton.isEnabled = state.state == State.RUNNING; browserButton.alpha = if (browserButton.isEnabled) 1f else .45f
        copyButton.isEnabled = state.state == State.RUNNING; copyButton.alpha = if (copyButton.isEnabled) 1f else .45f
    }

    override fun onDestroy() {
        observed?.let { HubStatus.remove(it) }
        super.onDestroy()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
