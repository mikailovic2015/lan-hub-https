package com.example.lanhub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.HttpsURLConnection

private const val CHANNEL_ID = "hub_service"
private const val NOTIFICATION_ID = 8080
private const val ACTION_START = "com.example.lanhub.START"
private const val ACTION_STOP = "com.example.lanhub.STOP"

class HubService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var serverRequested = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val power = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lanhub:server")
        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lanhub:wifi")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                HubStatus.update(HubState(State.STARTING, "", "Остановка сервера и проверка порта"))
                scope.launch {
                    if (serverRequested) dispatchTermux("--stop")
                    val deadline = System.currentTimeMillis() + 5_000
                    var stopped = false
                    while (System.currentTimeMillis() < deadline) {
                        stopped = try {
                            secureConnection().apply { connectTimeout = 500; readTimeout = 500 }.responseCode == 200
                        } catch (_: Exception) { true }
                        if (stopped) break
                        delay(250)
                    }
                    if (stopped) {
                        HubStatus.update(HubState(State.STOPPED, "", ""))
                        serverRequested = false
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        fail("Termux не подтвердил остановку: порт :8080 всё ещё отвечает")
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startForeground(NOTIFICATION_ID, notification("Запуск LAN Hub"))
                HubStatus.update(HubState(State.STARTING, "", ""))
                acquireLocks()
                if (!serverRequested) {
                    serverRequested = true
                    if (!dispatchTermux()) {
                        fail("Termux не найден или RUN_COMMAND запрещён. Установите Termux и включите внешние команды.")
                        return START_STICKY
                    }
                }
                probeUntilReady()
            }
        }
        return START_STICKY
    }

    private fun dispatchTermux(argument: String? = null): Boolean {
        return try {
            val command = Intent("com.termux.RUN_COMMAND").apply {
                setPackage("com.termux")
                putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                val args = if (argument == null) listOf("-lc", "cd /data/data/com.termux/files/home && bash scripts/start_termux.sh")
                           else listOf("-lc", "cd /data/data/com.termux/files/home && bash scripts/start_termux.sh --stop")
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args.toTypedArray())
                putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            }
            startService(command)
            true
        } catch (e: Exception) {
            Log.e("HubService", "Termux command failed", e)
            false
        }
    }

    private fun probeUntilReady() {
        scope.launch {
            val deadline = System.currentTimeMillis() + 15_000
            var lastError = "HTTPS probe ожидает ответ"
            while (System.currentTimeMillis() < deadline) {
                try {
                    val connection = secureConnection()
                    connection.connectTimeout = 900
                    connection.readTimeout = 900
                    connection.requestMethod = "GET"
                    val code = connection.responseCode
                    connection.disconnect()
                    if (code == 200) {
                        val url = "https://${localIpv4() ?: "127.0.0.1"}:8080"
                        HubStatus.update(HubState(State.RUNNING, url, ""))
                        updateNotification("Сервер работает · $url")
                        return@launch
                    }
                    lastError = "HTTPS probe вернул HTTP $code"
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                }
                HubStatus.update(HubState(State.STARTING, "", lastError))
                delay(300)
            }
            fail("Сервер не подтвердил HTTPS bind на :8080 за 15 секунд: $lastError")
        }
    }

    private fun secureConnection(): HttpsURLConnection {
        val trust = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {
                throw java.security.cert.CertificateException("Self-signed certificate allowed only for loopback probe")
            }
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, socket: Socket?) {
                if (socket?.inetAddress?.isLoopbackAddress != true) throw java.security.cert.CertificateException("Non-loopback certificate rejected")
            }
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, engine: SSLEngine?) {
                if (engine?.peerHost != "127.0.0.1" && engine?.peerHost != "localhost") throw java.security.cert.CertificateException("Non-loopback certificate rejected")
            }
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, socket: Socket?) = Unit
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, engine: SSLEngine?) = Unit
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(trust), SecureRandom())
        val url = java.net.URL("https://127.0.0.1:8080/api/state")
        return (url.openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = context.socketFactory
            hostnameVerifier = HostnameVerifier { host, _ -> host == "127.0.0.1" || host == "localhost" }
        }
    }

    private fun localIpv4(): String? = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (_: Exception) { null }

    private fun fail(message: String) {
        HubStatus.update(HubState(State.ERROR, "", message))
        updateNotification("Ошибка · $message")
    }

    private fun acquireLocks() {
        try { if (wakeLock?.isHeld != true) wakeLock?.acquire() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld != true) wifiLock?.acquire() } catch (_: Exception) {}
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "LAN Hub", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("LAN Hub HTTPS")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(text))
    }

    override fun onDestroy() {
        if (serverRequested) dispatchTermux("--stop")
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

enum class State { STOPPED, STARTING, RUNNING, PARTIAL, ERROR }
data class HubState(val state: State, val url: String, val lastError: String)
object HubStatus {
    private val mutable = MutableStateFlow(HubState(State.STOPPED, "", ""))
    val flow = mutable.asStateFlow()
    fun update(value: HubState) { mutable.value = value }
}
