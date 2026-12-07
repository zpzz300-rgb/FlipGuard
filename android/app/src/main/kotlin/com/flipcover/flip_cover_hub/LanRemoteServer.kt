package com.flipcover.flip_cover_hub

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct encrypted Wi-Fi/LAN server for instant phone-to-phone screen mirroring, touch control,
 * and file transfer without depending on internet speed, ntfy.sh, or STUN servers when both
 * devices share the same Wi-Fi/hotspot.
 */
object LanRemoteServer {
    const val TCP_PORT = 18765
    const val UDP_PORT = 18766

    @Volatile
    private var started = false
    private lateinit var app: Context
    private var serverSock: ServerSocket? = null
    private var udpSock: DatagramSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "fg-lan").apply { isDaemon = true } }
    private val sched = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fg-lan-scr").apply { isDaemon = true } }

    fun ensureStarted(ctx: Context) {
        app = ctx.applicationContext
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            Thread({ runUdpResponder() }, "fg-lan-udp").apply { isDaemon = true; start() }
            Thread({ runTcpAccept() }, "fg-lan-tcp").apply { isDaemon = true; start() }
            Log.i("FlipGuard", "lan: server started on tcp=$TCP_PORT udp=$UDP_PORT")
        }
    }

    private fun allKeys(): List<String> {
        val out = ArrayList<String>()
        CctvPrefs.viewers(app).forEach { v ->
            val k = v.optString("key")
            if (k.isNotEmpty()) out.add(k)
        }
        val lk = CctvPrefs.liveSecrets(app).second
        if (lk.isNotEmpty()) out.add(lk)
        return out
    }

    private fun openAnyKey(sealed: String): Pair<String, JSONObject>? {
        for (k in allKeys()) {
            val j = LiveCrypto.open(k, sealed)
            if (j != null) return k to j
        }
        return null
    }

    private fun runUdpResponder() {
        while (started) {
            try {
                val sock = DatagramSocket(UDP_PORT)
                sock.broadcast = true
                udpSock = sock
                val buf = ByteArray(4096)
                while (started) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val msg = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8).trim()
                    val (matchedKey, j) = openAnyKey(msg) ?: continue
                    if (j.optString("t") != "ping") continue
                    val myTopic = CctvPrefs.liveSecrets(app).first
                    if (j.optString("topic") != myTopic) continue
                    val pong = JSONObject()
                        .put("t", "pong")
                        .put("topic", myTopic)
                        .put("port", TCP_PORT)
                        .put("name", CctvPrefs.camLabel(app).ifBlank { PairingManager.deviceName(app) })
                    val replyBytes = LiveCrypto.seal(matchedKey, pong).toByteArray(Charsets.US_ASCII)
                    sock.send(DatagramPacket(replyBytes, replyBytes.size, pkt.address, pkt.port))
                }
            } catch (_: Throwable) {
                try { udpSock?.close() } catch (_: Exception) {}
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun runTcpAccept() {
        while (started) {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(java.net.InetSocketAddress(TCP_PORT))
                }
                serverSock = ss
                while (started) {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                }
            } catch (_: Throwable) {
                try { serverSock?.close() } catch (_: Exception) {}
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun handleClient(sock: Socket) {
        var screenTask: ScheduledFuture<*>? = null
        var statusTask: ScheduledFuture<*>? = null
        val outLock = Any()
        val alive = AtomicBoolean(true)
        val screenOn = AtomicBoolean(false)
        val screenHigh = AtomicBoolean(false)
        var frameSeq = 0

        var rfId = ""
        var rfName = ""
        var rfParts: Array<ByteArray?>? = null
        var rfGot = 0

        try {
            sock.tcpNoDelay = true
            sock.soTimeout = 20_000
            val dis = DataInputStream(sock.getInputStream())
            val dos = DataOutputStream(sock.getOutputStream())

            fun sendFrame(binary: Boolean, data: ByteArray) {
                if (!alive.get()) return
                synchronized(outLock) {
                    if (!alive.get()) return
                    dos.writeByte(if (binary) 1 else 0)
                    dos.writeInt(data.size)
                    dos.write(data)
                    dos.flush()
                }
            }

            fun sendJson(obj: JSONObject) {
                try {
                    sendFrame(false, obj.toString().toByteArray(Charsets.UTF_8))
                } catch (_: Exception) {
                    alive.set(false)
                }
            }

            // First frame must be encrypted auth hello
            val kind = dis.readByte().toInt()
            val len = dis.readInt()
            if (kind != 0 || len !in 10..8192) return
            val authRaw = ByteArray(len)
            dis.readFully(authRaw)
            val (_, auth) = openAnyKey(String(authRaw, Charsets.UTF_8)) ?: return
            val myTopic = CctvPrefs.liveSecrets(app).first
            if (auth.optString("t") != "auth" || auth.optString("topic") != myTopic) return
            val who = auth.optString("dev").ifBlank { "جهاز مربوط" }
            Log.i("FlipGuard", "lan: connected $who (${sock.inetAddress.hostAddress})")

            sock.soTimeout = 45_000
            sendJson(JSONObject().put("type", "auth_ok"))

            fun pushStatus() {
                try {
                    val bm = app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                    val b = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300) / 10.0
                    sendJson(
                        JSONObject()
                            .put("type", "status")
                            .put("battery", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                            .put("temp", temp)
                            .put("screenReady", FlipRemoteAccessibility.instance != null)
                            .put("lan", true)
                    )
                } catch (_: Exception) {
                }
            }
            pushStatus()
            statusTask = sched.scheduleWithFixedDelay({
                if (alive.get()) pushStatus()
            }, 3, 3, TimeUnit.SECONDS)

            fun stopScreen() {
                screenOn.set(false)
                screenTask?.cancel(false)
                screenTask = null
            }

            fun startScreen(high: Boolean) {
                screenHigh.set(high)
                val a11y = FlipRemoteAccessibility.instance
                if (a11y == null) {
                    sendJson(JSONObject().put("type", "rmt_err").put("msg", "فعّل إمكانية الوصول لتطبيق FlipGuard على الموبايل ده"))
                    return
                }
                if (screenOn.get() && screenTask != null) return
                screenOn.set(true)
                a11y.navAction("wake")
                screenTask?.cancel(false)
                screenTask = sched.scheduleWithFixedDelay({
                    if (!alive.get() || !screenOn.get()) return@scheduleWithFixedDelay
                    val srv = FlipRemoteAccessibility.instance ?: return@scheduleWithFixedDelay
                    val hq = screenHigh.get()
                    val dim = if (hq) 720 else 560
                    val qual = if (hq) 72 else 60
                    val frame = srv.captureScreenJpeg(dim, qual) ?: return@scheduleWithFixedDelay
                    val fid = ++frameSeq
                    val head = "sc:$fid:0:1:${frame.width}:${frame.height}\n".toByteArray(Charsets.US_ASCII)
                    val pkt = ByteArray(head.size + frame.jpeg.size)
                    System.arraycopy(head, 0, pkt, 0, head.size)
                    System.arraycopy(frame.jpeg, 0, pkt, head.size, frame.jpeg.size)
                    try {
                        sendFrame(true, pkt)
                    } catch (_: Exception) {
                        alive.set(false)
                    }
                }, 30, 380, TimeUnit.MILLISECONDS)
            }

            while (alive.get()) {
                val fKind = dis.readByte().toInt()
                val fLen = dis.readInt()
                if (fLen < 0 || fLen > 2_000_000) break
                val payload = ByteArray(fLen)
                dis.readFully(payload)
                if (fKind == 0) {
                    val cmd = String(payload, Charsets.UTF_8)
                    when {
                        cmd == "screen:1" -> startScreen(false)
                        cmd == "screen:hq" -> startScreen(true)
                        cmd == "screen:0" -> stopScreen()
                        cmd == "bye" -> {
                            alive.set(false)
                            break
                        }
                        cmd == "ping" -> sendJson(JSONObject().put("type", "pong"))
                        cmd.startsWith("rmt:") -> {
                            val a11y = FlipRemoteAccessibility.instance
                            if (cmd == "rmt:nav:wake") {
                                a11y?.navAction("wake")
                            } else if (a11y == null) {
                                sendJson(JSONObject().put("type", "rmt_err").put("msg", "فعّل إمكانية الوصول على الموبايل ده"))
                            } else {
                                val parts = cmd.split(':')
                                when (parts.getOrNull(1)) {
                                    "tap" -> {
                                        val x = parts.getOrNull(2)?.toFloatOrNull()
                                        val y = parts.getOrNull(3)?.toFloatOrNull()
                                        if (x != null && y != null) a11y.tapNorm(x, y)
                                    }
                                    "swipe" -> {
                                        val x1 = parts.getOrNull(2)?.toFloatOrNull()
                                        val y1 = parts.getOrNull(3)?.toFloatOrNull()
                                        val x2 = parts.getOrNull(4)?.toFloatOrNull()
                                        val y2 = parts.getOrNull(5)?.toFloatOrNull()
                                        val dur = parts.getOrNull(6)?.toLongOrNull() ?: 260L
                                        if (x1 != null && y1 != null && x2 != null && y2 != null) a11y.swipeNorm(x1, y1, x2, y2, dur)
                                    }
                                    "nav" -> a11y.navAction(parts.getOrNull(2) ?: "")
                                    "text" -> {
                                        val txt = decodeB64(cmd.removePrefix("rmt:text:"))
                                        val ok = a11y.injectText(txt)
                                        sendJson(JSONObject().put("type", "note").put("msg", if (ok) "⌨️ تم إدخال النص" else "📋 اتنسخ للحافظة"))
                                    }
                                    "setclip" -> {
                                        val txt = decodeB64(cmd.removePrefix("rmt:setclip:"))
                                        val ok = a11y.setClipboard(txt)
                                        sendJson(JSONObject().put("type", "note").put("msg", if (ok) "📋 اتنسخ لحافظة الجهاز" else "⚠️ تعذر النسخ"))
                                    }
                                    "getclip" -> {
                                        sendJson(JSONObject().put("type", "clip").put("text", a11y.pullClipboardOrVisibleText()))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val nl = payload.indexOfFirst { it == '\n'.code.toByte() }
                    if (nl !in 1..256) continue
                    val head = String(payload, 0, nl, Charsets.US_ASCII).split(':')
                    if (head.size != 5 || head[0] != "rf") continue
                    val id = head[1].take(16)
                    val i = head[2].toIntOrNull() ?: continue
                    val n = head[3].toIntOrNull() ?: continue
                    val safeName = decodeB64(head[4]).replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "file_${System.currentTimeMillis()}" }
                    if (n !in 1..2048 || i !in 0 until n) continue
                    if (rfId != id || rfParts?.size != n) {
                        rfId = id
                        rfName = safeName
                        rfParts = arrayOfNulls(n)
                        rfGot = 0
                    }
                    val parts = rfParts ?: continue
                    if (parts[i] == null) {
                        parts[i] = payload.copyOfRange(nl + 1, payload.size)
                        rfGot++
                    }
                    if (rfGot >= n) {
                        rfParts = null
                        rfId = ""
                        val saved = saveIncomingFile(safeName, parts)
                        if (saved != null) {
                            DailyStats.event(app, "📥", "ملف مستلم ($who): $saved")
                            sendJson(JSONObject().put("type", "rf").put("id", id).put("st", "saved").put("msg", "📥 اتحفظ في Downloads/FlipGuard: $saved"))
                        } else {
                            sendJson(JSONObject().put("type", "rf").put("id", id).put("st", "err").put("msg", "❌ تعذر حفظ الملف"))
                        }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            alive.set(false)
            screenTask?.cancel(false)
            statusTask?.cancel(false)
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun decodeB64(b64: String): String = try {
        String(Base64.decode(b64, Base64.URL_SAFE or Base64.NO_PADDING), Charsets.UTF_8)
    } catch (_: Exception) {
        b64
    }

    private fun saveIncomingFile(name: String, parts: Array<ByteArray?>): String? {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val cv = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/FlipGuard")
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = app.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    app.contentResolver.openOutputStream(uri)?.use { out ->
                        parts.forEach { p -> if (p != null) out.write(p) }
                    }
                    cv.clear()
                    cv.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                    app.contentResolver.update(uri, cv, null, null)
                    return name
                }
            }
            @Suppress("DEPRECATION")
            val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "FlipGuard").apply { mkdirs() }
            File(dir, name).outputStream().use { out -> parts.forEach { p -> if (p != null) out.write(p) } }
            name
        } catch (_: Exception) {
            try {
                val fallback = File(app.getExternalFilesDir("Received"), name).apply { parentFile?.mkdirs() }
                fallback.outputStream().use { out -> parts.forEach { p -> if (p != null) out.write(p) } }
                name
            } catch (_: Exception) {
                null
            }
        }
    }
}
