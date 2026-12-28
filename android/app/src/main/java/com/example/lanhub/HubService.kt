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
import androidx.core.app.NotificationCompat
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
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
    private var server: HubHttpServer? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lanhub:server")
        @Suppress("DEPRECATION")
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lanhub:wifi")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            HubStatus.update(HubState(State.STARTING, "", "Остановка HTTPS-сервера"))
            scope.launch {
                try { server?.stop() } catch (_: Exception) { }
                server = null
                var stopped = false
                repeat(12) {
                    if (!probe()) { stopped = true; return@repeat }
                    delay(250)
                }
                if (stopped) {
                    HubStatus.update(HubState(State.STOPPED, "", ""))
                    releaseLocks()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else fail("Порт :8080 всё ещё отвечает после остановки")
            }
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, notification("Запуск LAN Hub"))
        HubStatus.update(HubState(State.STARTING, "", "Готовлю HTTPS-сертификат"))
        acquireLocks()
        scope.launch {
            try {
                if (server == null) {
                    val tls = CertificateStore(this@HubService).serverContext()
                    val instance = HubHttpServer(this@HubService)
                    instance.makeSecure(tls.serverSocketFactory, null)
                    instance.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                    check(instance.isAlive && instance.listeningPort == 8080) {
                        "HTTPS-сервер не привязался к 0.0.0.0:8080"
                    }
                    server = instance
                }
                probeUntilReady()
            } catch (e: Exception) {
                fail("Не удалось запустить встроенный HTTPS-сервер: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        return START_STICKY
    }

    private suspend fun probeUntilReady() {
        val deadline = System.currentTimeMillis() + 15_000
        var last = "HTTPS probe ожидает ответ"
        while (System.currentTimeMillis() < deadline) {
            if (probe()) {
                val url = "https://${localIpv4() ?: "127.0.0.1"}:8080"
                HubStatus.update(HubState(State.RUNNING, url, ""))
                updateNotification("Сервер работает · $url")
                return
            }
            last = "https://127.0.0.1:8080/api/state не вернул HTTP 200"
            HubStatus.update(HubState(State.STARTING, "", last))
            delay(300)
        }
        fail("Встроенный сервер не подтвердил HTTPS bind на :8080: $last")
    }

    private fun probe(): Boolean = try {
        val connection = (java.net.URL("https://127.0.0.1:8080/api/state").openConnection() as HttpsURLConnection)
        connection.sslSocketFactory = loopbackProbeContext().socketFactory
        connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { host, _ -> host == "127.0.0.1" }
        connection.connectTimeout = 900
        connection.readTimeout = 900
        connection.requestMethod = "GET"
        val ok = connection.responseCode == 200
        connection.disconnect()
        ok
    } catch (_: Exception) { false }

    private fun loopbackProbeContext(): SSLContext {
        val trust = object : X509ExtendedTrustManager() {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, s: java.net.Socket?) = Unit
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, e: SSLEngine?) = Unit
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = throw java.security.cert.CertificateException("loopback only")
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, s: java.net.Socket?) {
                if (s?.inetAddress?.isLoopbackAddress != true) throw java.security.cert.CertificateException("loopback only")
            }
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, e: SSLEngine?) {
                if (e?.peerHost != "127.0.0.1") throw java.security.cert.CertificateException("loopback only")
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), SecureRandom()) }
    }

    private fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun fail(message: String) {
        HubStatus.update(HubState(State.ERROR, "", message))
        updateNotification("Ошибка · $message")
    }
    private fun acquireLocks() {
        try { if (wakeLock?.isHeld != true) wakeLock?.acquire() } catch (_: Exception) { }
        try { if (wifiLock?.isHeld != true) wifiLock?.acquire() } catch (_: Exception) { }
    }
    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) { }
    }
    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL_ID, "LAN Hub", NotificationManager.IMPORTANCE_LOW))
    }
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID).setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("LAN Hub HTTPS").setContentText(text).setContentIntent(open).setOngoing(true).build()
    }
    private fun updateNotification(text: String) = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(text))

    override fun onDestroy() {
        try { server?.stop() } catch (_: Exception) { }
        server = null
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}

private class CertificateStore(private val service: HubService) {
    private val dir = File(service.filesDir, "cert")
    private val store = File(dir, "lanhub.p12")
    private val password = "lanhub-local-${service.packageName}".toCharArray()
    private val currentIp: String? get() = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    fun serverContext(): SSLContext {
        dir.mkdirs()
        val certificate = if (store.exists() && certificateMatches()) loadStore() else createStore()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(certificate, password) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
    }
    private fun loadStore() = java.security.KeyStore.getInstance("PKCS12").apply { FileInputStream(store).use { load(it, password) } }
    private fun certificateMatches(): Boolean = try {
        val cert = loadStore().getCertificate("lanhub") as X509Certificate
        val expected = mutableSetOf("127.0.0.1", "localhost").apply { currentIp?.let(::add) }
        val sans = cert.subjectAlternativeNames?.mapNotNull { row -> if (row.size > 1) row[1]?.toString() else null }?.toSet() ?: emptySet()
        expected.all { it in sans }
    } catch (_: Exception) { false }

    private fun createStore(): java.security.KeyStore {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=${currentIp ?: "localhost"}, O=LAN Hub")
        val builder = JcaX509v3CertificateBuilder(subject, BigInteger(160, SecureRandom()), Date(now - 60_000), Date(now + 825L * 24 * 60 * 60 * 1000), subject, keyPair.public)
        val names = mutableListOf(GeneralName(GeneralName.iPAddress, "127.0.0.1"), GeneralName(GeneralName.dNSName, "localhost"))
        currentIp?.let { names.add(GeneralName(GeneralName.iPAddress, it)) }
        builder.addExtension(Extension.subjectAlternativeName, false, GeneralNames(names.toTypedArray()))
        // Use Android's default RSA signature provider (AndroidOpenSSL/Conscrypt), never BC.
        val signingProvider = Signature.getInstance("SHA256withRSA").provider
        val signer = JcaContentSignerBuilder("SHA256withRSA").setProvider(signingProvider.name).build(keyPair.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        cert.checkValidity(Date())
        cert.verify(keyPair.public)
        val ks = java.security.KeyStore.getInstance("PKCS12").apply { load(null, password) }
        ks.setKeyEntry("lanhub", keyPair.private, password, arrayOf(cert))
        val tmp = File(dir, "lanhub.p12.tmp")
        FileOutputStream(tmp).use { ks.store(it, password) }
        if (store.exists()) store.delete()
        check(tmp.renameTo(store)) { "Не удалось сохранить TLS-сертификат" }
        return ks
    }
}

private class HubHttpServer(context: HubService) : NanoHTTPD("0.0.0.0", 8080) {
    private val html = context.assets.open("index.html").bufferedReader().use { it.readText() }
    private val root = File("/sdcard").canonicalFile
    private val lock = Any()
    private val messages = mutableListOf<JSONObject>()
    private val signals = mutableListOf<JSONObject>()
    private var signalId = 0
    private val devicesFile = File(root, "Download/.lanhub/devices.json")
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun serve(session: IHTTPSession): Response = try {
        val path = session.uri.substringBefore('?')
        when {
            session.method == Method.GET && (path == "/" || path == "/index.html") -> text(Response.Status.OK, "text/html; charset=utf-8", html)
            session.method == Method.GET && path == "/api/state" -> state(session)
            session.method == Method.GET && path == "/api/signal" -> getSignals(session)
            session.method == Method.POST && path == "/api/msg" -> postMessage(session)
            session.method == Method.POST && path == "/api/signal" -> postSignal(session)
            session.method == Method.POST && path == "/api/upload" -> postUpload(session)
            session.method == Method.POST && path == "/api/voice" -> postMedia(session, true)
            session.method == Method.POST && path == "/api/chat-media" -> postMedia(session, false)
            session.method == Method.GET && path.startsWith("/files/") -> getFile(session, path.removePrefix("/files/"))
            else -> text(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Not found")
        }
    } catch (e: Exception) {
        text(Response.Status.INTERNAL_ERROR, "application/json; charset=utf-8", "{\"ok\":false,\"error\":${JSONObject.quote(e.message ?: "server error")}}")
    }

    private fun state(session: IHTTPSession): Response {
        val query = session.parameters
        val requested = query["dir"]?.firstOrNull().orEmpty()
        val target = resolve(requested)
        val cleanDir = if (target != null && target.isDirectory) relative(target) else ""
        val entries = JSONArray()
        target?.takeIf { it.isDirectory }?.listFiles()?.filterNot { it.name.startsWith(".") }?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })?.forEach { f ->
            val ext = f.extension.lowercase(Locale.ROOT)
            val kind = when (ext) { "jpg", "jpeg", "png", "webp", "gif" -> "image"; "mp4", "webm", "mov", "mkv" -> "video"; "mp3", "ogg", "wav", "m4a", "flac", "aac" -> "audio"; else -> if (f.isDirectory) "dir" else "other" }
            entries.put(JSONObject().put("name", f.name).put("path", relative(f)).put("is_dir", f.isDirectory)
                .put("size_human", if (f.isDirectory) "Папка" else humanSize(f.length())).put("kind", kind))
        }
        val (deviceId, isNew, event, cookie) = registerDevice(session)
        val snapshot = synchronized(lock) { JSONArray(messages.map { JSONObject(it.toString()) }) }
        val response = JSONObject().put("dir", cleanDir).put("messages", snapshot).put("files", entries)
            .put("device", JSONObject().put("is_new", isNew).put("id", deviceId)).put("systemEvents", event)
        val r = json(Response.Status.OK, response)
        if (cookie) r.addHeader("Set-Cookie", "device_id=$deviceId; Path=/; SameSite=Lax; Max-Age=31536000")
        return r
    }

    private data class DeviceResult(val id: String, val fresh: Boolean, val events: JSONArray, val setCookie: Boolean)
    private fun registerDevice(session: IHTTPSession): DeviceResult = synchronized(lock) {
        var id = session.headers["cookie"]?.split(';')?.map { it.trim() }?.firstNotNullOfOrNull { item -> if (item.startsWith("device_id=")) item.substringAfter('=') else null }
        if (id.isNullOrBlank()) id = session.headers["x-device-id"] ?: session.parameters["device_id"]?.firstOrNull()
        id = id?.take(128)?.takeIf { it.matches(Regex("[A-Za-z0-9._-]+")) }
        val setCookie = id == null
        if (id == null) id = UUID.randomUUID().toString()
        val devices = try {
            devicesFile.parentFile?.mkdirs()
            if (devicesFile.isFile) JSONObject(devicesFile.readText()) else JSONObject()
        } catch (_: Exception) { JSONObject() }
        val fresh = !devices.has(id)
        val events = JSONArray()
        if (fresh) {
            devices.put(id, JSONObject().put("first_seen", System.currentTimeMillis()))
            try {
                val tmp = File(devicesFile.parentFile, "devices.json.tmp")
                tmp.writeText(devices.toString())
                if (devicesFile.exists()) devicesFile.delete()
                tmp.renameTo(devicesFile)
            } catch (_: Exception) { /* /api/state stays available before storage permission is granted. */ }
            events.put(JSONObject().put("id", "sys-${UUID.randomUUID()}").put("type", "system")
                .put("text", "Новое устройство подключено").put("ts", System.currentTimeMillis()))
        }
        DeviceResult(id!!, fresh, events, setCookie)
    }

    private fun postMessage(session: IHTTPSession): Response {
        return try {
            val data = jsonBody(session)
            val content = data.optString("text", "").trim()
            if (content.isEmpty()) return json(Response.Status.BAD_REQUEST, JSONObject().put("ok", false).put("error", "text required"))
            val author = data.optString("author", "Гость").trim().take(24).ifEmpty { "Гость" }
            val message = JSONObject().put("author", author).put("text", content.take(2000)).put("time", clock.format(Date()))
            synchronized(lock) { messages.add(message); trimMessages() }
            json(Response.Status.OK, JSONObject().put("ok", true))
        } catch (e: Exception) {
            json(Response.Status.BAD_REQUEST, JSONObject().put("ok", false).put("error", e.message ?: "invalid message"))
        }
    }

    private fun postSignal(session: IHTTPSession): Response {
        val data = jsonBody(session)
        val payload = data.optJSONObject("payload")
        if (payload != null) synchronized(lock) {
            signalId++
            signals.add(JSONObject().put("id", signalId).put("room", data.optString("room", "lan-room").trim().take(64).ifEmpty { "lan-room" })
                .put("from", data.optString("from").take(32)).put("payload", payload))
            while (signals.size > 500) signals.removeAt(0)
        }
        return json(Response.Status.OK, JSONObject().put("ok", true))
    }

    private fun getSignals(session: IHTTPSession): Response {
        val room = session.parameters["room"]?.firstOrNull().orEmpty().ifEmpty { "lan-room" }.take(64)
        val after = session.parameters["after"]?.firstOrNull()?.toLongOrNull() ?: 0L
        val result = synchronized(lock) { JSONArray(signals.filter { it.optString("room") == room && it.optLong("id") > after }.map { JSONObject(it.toString()) }) }
        return json(Response.Status.OK, result)
    }

    private fun parse(session: IHTTPSession): Map<String, String> {
        val files = mutableMapOf<String, String>()
        session.parseBody(files)
        return files
    }
    private fun postUpload(session: IHTTPSession): Response {
        val temporary = parse(session)
        val saved = JSONArray()
        val destination = File(root, "Download").apply { mkdirs() }
        temporary.filterKeys { it != "postData" }.forEach { (key, path) ->
            val original = session.parameters[key]?.firstOrNull()?.substringAfterLast('/')?.substringAfterLast('\\') ?: return@forEach
            val safe = safeName(original) ?: return@forEach
            val source = File(path)
            if (source.length() <= MAX_UPLOAD) {
                val output = uniqueFile(destination, safe)
                source.copyTo(output, overwrite = false)
                saved.put(output.name)
            }
            source.delete()
        }
        return json(Response.Status.OK, JSONObject().put("ok", true).put("saved", saved))
    }

    private fun postMedia(session: IHTTPSession, voice: Boolean): Response {
        val temporary = parse(session)
        val tempPath = temporary["file"]
        val original = session.parameters["file"]?.firstOrNull()?.substringAfterLast('/')?.substringAfterLast('\\')
        if (tempPath == null || original == null) return json(Response.Status.BAD_REQUEST, JSONObject().put("ok", false).put("error", "file required"))
        val source = File(tempPath)
        val ext = original.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val kind = if (voice) "voice" else session.parameters["kind"]?.firstOrNull().orEmpty()
        val allowed = when (kind) {
            "image" -> setOf("jpg", "jpeg", "png", "webp", "gif")
            "video" -> setOf("mp4", "webm", "mov", "mkv")
            "voice" -> setOf("webm", "m4a", "mp3", "ogg", "wav", "aac")
            else -> emptySet()
        }
        if (ext !in allowed) { source.delete(); return json(Response.Status.BAD_REQUEST, JSONObject().put("ok", false).put("error", if (voice) "invalid audio type" else "invalid media kind")) }
        if (source.length() <= 0L || source.length() > MAX_UPLOAD) {
            source.delete()
            val tooLarge = object : Response.IStatus {
                override fun getRequestStatus() = 413
                override fun getDescription() = "Payload Too Large"
            }
            return newFixedLengthResponse(tooLarge, "application/json; charset=utf-8", "{\"ok\":false}")
        }
        val folder = when (kind) { "image", "video" -> "ChatMedia"; else -> "Voice" }
        val destination = File(root, "Download/$folder").apply { mkdirs() }
        val name = "${kind}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(10)}.$ext"
        val output = File(destination, name)
        source.copyTo(output, overwrite = false)
        source.delete()
        val author = session.parameters["author"]?.firstOrNull().orEmpty().trim().take(24).ifEmpty { "Гость" }
        val rel = relative(output)
        val message = JSONObject().put("author", author).put("time", clock.format(Date()))
        if (voice) message.put("voice_path", rel).put("duration", session.parameters["duration"]?.firstOrNull()?.take(12) ?: "0:00")
        else message.put("media_path", rel).put("media_kind", kind)
        synchronized(lock) { messages.add(message); trimMessages() }
        return json(Response.Status.OK, JSONObject().put("ok", true))
    }

    private fun getFile(session: IHTTPSession, encodedPath: String): Response {
        val decoded = URLDecoder.decode(encodedPath.replace("+", "%2B"), "UTF-8")
        val file = resolve(decoded) ?: return text(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Not found")
        if (!file.isFile || file == root) return text(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Not found")
        val inline = session.parameters["inline"]?.firstOrNull() == "1"
        val type = mime(file.extension.lowercase(Locale.ROOT))
        val response = newFixedLengthResponse(Response.Status.OK, if (inline) type else "application/octet-stream", FileInputStream(file), file.length())
        response.addHeader("Content-Disposition", if (inline && type != "application/octet-stream") "inline" else "attachment; filename*=UTF-8''${java.net.URLEncoder.encode(file.name, "UTF-8")}")
        response.addHeader("Cache-Control", "no-store")
        return response
    }

    private fun jsonBody(session: IHTTPSession): JSONObject {
        val parsed = parse(session)
        // NanoHTTPD puts non-multipart request bodies directly in "postData";
        // multipart fields are temporary file paths and are handled by parse().
        val raw = parsed["postData"]?.trim().orEmpty()
        if (raw.isEmpty()) return JSONObject()
        return JSONObject(raw)
    }
    private fun resolve(rel: String): File? = try {
        val clean = rel.trimStart('/').replace('\\', '/')
        File(root, clean).canonicalFile.takeIf { it == root || it.path.startsWith(root.path + File.separator) }
    } catch (_: Exception) { null }
    private fun relative(file: File): String = file.canonicalFile.relativeTo(root).invariantSeparatorsPath.let { if (it == ".") "" else it }
    private fun safeName(name: String): String? = name.replace('\\', '/').substringAfterLast('/').replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(180).takeIf { it.isNotBlank() && it != "." && it != ".." }
    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var i = 1
        while (candidate.exists()) candidate = File(dir, "${stem}_$i$ext").also { i++ }
        return candidate
    }
    private fun trimMessages() { while (messages.size > 300) messages.removeAt(0) }
    private fun humanSize(size: Long): String {
        if (size < 1024) return "$size Б"
        var value = size.toDouble() / 1024.0
        val units = listOf("КБ", "МБ", "ГБ", "ТБ")
        var index = 0
        while (value >= 1024 && index < units.lastIndex) { value /= 1024; index++ }
        return String.format(Locale.US, "%.1f %s", value, units[index])
    }
    private fun mime(ext: String): String = when (ext) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"
        "mp4" -> "video/mp4"; "webm" -> "video/webm"; "mov" -> "video/quicktime"; "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"; "ogg" -> "audio/ogg"; "wav" -> "audio/wav"; "m4a" -> "audio/mp4"; "aac" -> "audio/aac"; "flac" -> "audio/flac"
        else -> "application/octet-stream"
    }
    private fun json(status: Response.Status, value: Any) = text(status, "application/json; charset=utf-8", value.toString())
    private fun text(status: Response.Status, type: String, value: String): Response {
        val body = value.toByteArray(Charsets.UTF_8)
        return newFixedLengthResponse(status, type, body.inputStream(), body.size.toLong()).apply { addHeader("Cache-Control", "no-store") }
    }
    companion object { private const val MAX_UPLOAD = 1024L * 1024 * 1024 }
}

enum class State { STOPPED, STARTING, RUNNING, PARTIAL, ERROR }
data class HubState(val state: State, val url: String, val lastError: String)
object HubStatus {
    private val mutable = MutableStateFlow(HubState(State.STOPPED, "", ""))
    val flow = mutable.asStateFlow()
    fun update(value: HubState) { mutable.value = value }
}
