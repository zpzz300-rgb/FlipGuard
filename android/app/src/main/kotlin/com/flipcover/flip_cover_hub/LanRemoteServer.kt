package com.flipcover.flip_cover_hub

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.BatteryManager
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct encrypted Wi-Fi/LAN server for instant phone-to-phone screen mirroring, touch control,
 * audio-only live listen, timed mic clips (20s/60s), silent camera/screen snapshots, Gemini key sync,
 * and file transfer without depending on internet speed or relay servers.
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
            // Keep Wireless Debugging alive after reboots / Wi-Fi reconnects even when CCTV isn't recording.
            sched.scheduleWithFixedDelay({
                try { AdbWifi.keepAlive(app) } catch (_: Throwable) {}
            }, 5, 60, TimeUnit.SECONDS)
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

    private fun buildTelemetryJson(): JSONObject {
        val bm = app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val b = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300) / 10.0
        val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return JSONObject()
            .put("name", PairingManager.displayCamName(app))
            .put("battery", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("temp", temp)
            .put("charging", plugged)
            .put("survOn", SurveillanceForegroundService.isServiceRunning)
            .put("torchOn", SurveillanceForegroundService.isTorchOn())
            .put("frontLens", SurveillanceForegroundService.isFrontLens(app))
            .put("quality", if (SurveillanceForegroundService.isServiceRunning) SurveillanceForegroundService.currentEffectiveQuality else (CctvPrefs.getConfig(app)["quality"] as? String ?: "HD"))
            .put("lockQuality", CctvPrefs.lockQuality(app))
            .put("fhdBoostSec", SurveillanceForegroundService.boostRemainingSec())
            .put("captureMode", CctvPrefs.captureMode(app))
            .put("screenReady", FlipRemoteAccessibility.instance != null)
            .put("geminiReady", GeminiClient.key(app).isNotEmpty())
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
                    val typ = j.optString("t")
                    if (typ != "ping" && typ != "discover") continue
                    val myTopic = CctvPrefs.liveSecrets(app).first
                    if (typ == "ping" && j.optString("topic") != myTopic) continue
                    val pong = buildTelemetryJson()
                        .put("t", "pong")
                        .put("topic", myTopic)
                        .put("port", TCP_PORT)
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

    @SuppressLint("MissingPermission")
    private fun handleClient(sock: Socket) {
        var screenTask: ScheduledFuture<*>? = null
        var statusTask: ScheduledFuture<*>? = null
        val outLock = Any()
        val alive = AtomicBoolean(true)
        val screenOn = AtomicBoolean(false)
        val screenHigh = AtomicBoolean(false)
        val micOn = AtomicBoolean(false)
        val recBusy = AtomicBoolean(false)
        var micThread: Thread? = null
        var talkTrack: AudioTrack? = null
        var frameSeq = 0
        var audioSeq = 0

        var rfId = ""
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

            fun sendMediaBytes(kindTag: String, fileName: String, bytes: ByteArray) {
                val mid = UUID.randomUUID().toString().replace("-", "").take(10)
                val b64 = Base64.encodeToString(fileName.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                val chunk = 48_000
                val n = ((bytes.size + chunk - 1) / chunk).coerceAtLeast(1)
                for (i in 0 until n) {
                    if (!alive.get()) return
                    val start = i * chunk
                    val end = minOf(bytes.size, start + chunk)
                    val head = "md:$mid:$i:$n:$kindTag:$b64\n".toByteArray(Charsets.US_ASCII)
                    val pkt = ByteArray(head.size + (end - start))
                    System.arraycopy(head, 0, pkt, 0, head.size)
                    System.arraycopy(bytes, start, pkt, head.size, end - start)
                    sendFrame(true, pkt)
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
            sendJson(JSONObject().put("type", "auth_ok").put("name", PairingManager.displayCamName(app)))

            fun pushStatus() {
                try {
                    sendJson(buildTelemetryJson().put("type", "status").put("lan", true))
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

            fun stopMic() {
                micOn.set(false)
                try { micThread?.interrupt() } catch (_: Exception) {}
                micThread = null
            }

            fun startMic() {
                if (micOn.get()) return
                if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    sendJson(JSONObject().put("type", "note").put("msg", "⚠️ فعّل إذن المايك على الموبايل التاني"))
                    return
                }
                micOn.set(true)
                micThread = Thread({
                    val sr = 16000
                    val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
                    var rec: AudioRecord? = null
                    var ns: NoiseSuppressor? = null
                    var aec: AcousticEchoCanceler? = null
                    try {
                        rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                        if (rec.state != AudioRecord.STATE_INITIALIZED) {
                            rec.release()
                            rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                        }
                        if (rec.state != AudioRecord.STATE_INITIALIZED) {
                            sendJson(JSONObject().put("type", "note").put("msg", "⚠️ المايك مشغول بتطبيق تاني"))
                            return@Thread
                        }
                        try {
                            if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                            if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                        } catch (_: Throwable) {}
                        rec.startRecording()
                        sendJson(JSONObject().put("type", "note").put("msg", "🎧 بدأ الاستماع المباشر بالمايك (بدون كاميرا)"))
                        val pcm = ByteArray(1920) // ~60ms at 16kHz 16-bit mono
                        while (alive.get() && micOn.get()) {
                            val r = rec.read(pcm, 0, pcm.size)
                            if (r > 0) {
                                val head = "au:${++audioSeq}\n".toByteArray(Charsets.US_ASCII)
                                val pkt = ByteArray(head.size + r)
                                System.arraycopy(head, 0, pkt, 0, head.size)
                                System.arraycopy(pcm, 0, pkt, head.size, r)
                                sendFrame(true, pkt)
                            } else if (r < 0) {
                                break
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        micOn.set(false)
                        try { aec?.release() } catch (_: Exception) {}
                        try { ns?.release() } catch (_: Exception) {}
                        try { rec?.stop() } catch (_: Exception) {}
                        try { rec?.release() } catch (_: Exception) {}
                    }
                }, "fg-lan-mic").apply { isDaemon = true; start() }
            }

            fun recordTimedAudio(sec: Int) {
                val durSec = sec.coerceIn(5, 120)
                if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    sendJson(JSONObject().put("type", "note").put("msg", "⚠️ فعّل إذن المايك على الموبايل التاني"))
                    return
                }
                if (!recBusy.compareAndSet(false, true)) {
                    sendJson(JSONObject().put("type", "note").put("msg", "🎙️ فيه تسجيل شغال حالياً، استنى يخلص..."))
                    return
                }
                sendJson(JSONObject().put("type", "note").put("msg", "🎙️ بدأ تسجيل صوت $durSec ثانية وسيُرسل تلقائياً..."))
                pool.execute {
                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val fname = "MIC_${durSec}s_$ts.m4a"
                    val outDir = File(app.cacheDir, "lan_clips").apply { mkdirs() }
                    val outFile = File(outDir, fname)
                    var mr: MediaRecorder? = null
                    try {
                        @Suppress("DEPRECATION")
                        mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(app) else MediaRecorder()
                        mr.setAudioSource(MediaRecorder.AudioSource.MIC)
                        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        mr.setAudioEncodingBitRate(64_000)
                        mr.setAudioSamplingRate(44_100)
                        mr.setOutputFile(outFile.absolutePath)
                        mr.prepare()
                        mr.start()
                        val endAt = System.currentTimeMillis() + durSec * 1000L
                        while (alive.get() && System.currentTimeMillis() < endAt) {
                            Thread.sleep(250)
                        }
                        try { mr.stop() } catch (_: Exception) {}
                        mr.release()
                        mr = null
                        if (alive.get() && outFile.exists() && outFile.length() > 100) {
                            val bytes = outFile.readBytes()
                            sendMediaBytes("audio", fname, bytes)
                            DailyStats.event(app, "🎙️", "تسجيل صوت $durSec ثانية أُرسل لـ $who")
                        } else {
                            sendJson(JSONObject().put("type", "note").put("msg", "⚠️ فشل تسجيل المقطع الصوتي"))
                        }
                    } catch (e: Throwable) {
                        sendJson(JSONObject().put("type", "note").put("msg", "⚠️ تعذر التسجيل الصوتي: ${e.message?.take(60)}"))
                    } finally {
                        try { mr?.release() } catch (_: Exception) {}
                        try { outFile.delete() } catch (_: Exception) {}
                        recBusy.set(false)
                    }
                }
            }

            fun ensureTalkTrack(): AudioTrack? {
                talkTrack?.let { if (it.state == AudioTrack.STATE_INITIALIZED) return it }
                return try {
                    val sr = 16000
                    val min = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
                    AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(min * 2)
                        .build().apply {
                            play()
                            talkTrack = this
                        }
                } catch (_: Throwable) {
                    null
                }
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
                        cmd == "mic:1" -> startMic()
                        cmd == "mic:0" -> stopMic()
                        cmd == "bye" -> {
                            alive.set(false)
                            break
                        }
                        cmd == "ping" -> sendJson(JSONObject().put("type", "pong"))
                        cmd.startsWith("rmt:rec_audio:") -> {
                            val sec = cmd.removePrefix("rmt:rec_audio:").toIntOrNull() ?: 20
                            recordTimedAudio(sec)
                        }
                        cmd == "rmt:snap_cam" -> {
                            sendJson(JSONObject().put("type", "note").put("msg", "📸 جاري التقاط صورة صامتة بالكاميرا..."))
                            pool.execute {
                                val jpg = SilentCamSnap.capture(app)
                                if (jpg != null) {
                                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                    try { sendMediaBytes("image", "CAM_$ts.jpg", jpg) } catch (_: Exception) {}
                                } else {
                                    sendJson(JSONObject().put("type", "note").put("msg", "⚠️ الكاميرا مشغولة أو تحتاج إذن كاميرا"))
                                }
                            }
                        }
                        cmd == "rmt:snap_scr" -> {
                            pool.execute {
                                val f = FlipRemoteAccessibility.instance?.captureScreenJpeg(1280, 84)
                                if (f != null) {
                                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                    try { sendMediaBytes("image", "SCR_$ts.jpg", f.jpeg) } catch (_: Exception) {}
                                } else {
                                    sendJson(JSONObject().put("type", "note").put("msg", "⚠️ فعّل إمكانية الوصول لالتقاط الشاشة"))
                                }
                            }
                        }
                        cmd == "rmt:surv:start" -> {
                            CctvPrefs.saveConfig(app, mapOf("liveEnabled" to true))
                            SurveillanceForegroundService.start(app)
                            sendJson(JSONObject().put("type", "note").put("msg", "📹 تم تشغيل المراقبة والكاميرا على الجهاز"))
                            pushStatus()
                        }
                        cmd == "rmt:surv:stop" -> {
                            SurveillanceForegroundService.stop(app)
                            sendJson(JSONObject().put("type", "note").put("msg", "⏹️ تم إيقاف المراقبة على الجهاز"))
                            pushStatus()
                        }
                        cmd.startsWith("rmt:surv:qual:") -> {
                            val sub = cmd.removePrefix("rmt:surv:qual:")
                            when (sub) {
                                "lock:1" -> {
                                    CctvPrefs.saveConfig(app, mapOf("lockQuality" to true))
                                    SurveillanceForegroundService.applyQualitySettings(app)
                                    sendJson(JSONObject().put("type", "note").put("msg", "🔒 اتثبّتت الجودة مهما الجهاز سخن"))
                                }
                                "lock:0" -> {
                                    CctvPrefs.saveConfig(app, mapOf("lockQuality" to false))
                                    SurveillanceForegroundService.applyQualitySettings(app)
                                    sendJson(JSONObject().put("type", "note").put("msg", "🌡️ الحماية الحرارية التلقائية رجعت"))
                                }
                                else -> {
                                    if (sub.startsWith("boost:")) {
                                        val mins = sub.removePrefix("boost:").toIntOrNull() ?: 0
                                        val set = SurveillanceForegroundService.setTimedFhdBoost(app, mins)
                                        val msg = if (set > 0) "🎬 اتشغّل 1080p مؤقتاً لمدة $set دقيقة وهيرجع بعدها تلقائي" else "🎥 رجع للجودة الأساسية (720p HD)"
                                        sendJson(JSONObject().put("type", "note").put("msg", msg))
                                    } else {
                                        SurveillanceForegroundService.setTimedFhdBoost(app, 0)
                                        val q = SurveillanceForegroundService.setRemoteQuality(app, sub, lock = true)
                                        val label = when (q) { "FHD" -> "1080p FHD 🔒"; "SD" -> "480p"; else -> "720p HD 🔒" }
                                        sendJson(JSONObject().put("type", "note").put("msg", "🎬 اتظبط التصوير على $label"))
                                    }
                                }
                            }
                            pushStatus()
                        }
                        cmd.startsWith("rmt:surv:mode:") -> {
                            val mode = SurveillanceForegroundService.setRemoteCaptureMode(app, cmd.removePrefix("rmt:surv:mode:"))
                            sendJson(JSONObject().put("type", "note").put("msg", "🎚️ وضع المراقبة: ${CctvPrefs.captureModeLabel(mode)}"))
                            pushStatus()
                        }
                        cmd == "rmt:surv:lens:flip" -> {
                            val front = SurveillanceForegroundService.toggleLens(app)
                            sendJson(JSONObject().put("type", "note").put("msg", if (front) "🤳 اتقلبت للكاميرا الأمامية" else "📷 اتقلبت للكاميرا الخلفية"))
                            pushStatus()
                        }
                        cmd.startsWith("rmt:surv:torch:") -> {
                            val mode = cmd.removePrefix("rmt:surv:torch:")
                            val ok = SurveillanceForegroundService.setRemoteTorch(app, mode)
                            val nowOn = SurveillanceForegroundService.isTorchOn()
                            val msg = when {
                                !ok && mode == "on" -> "⚠️ الفلاش مش متاح (كاميرا أمامية أو الهاتف مطوي نص طية)"
                                nowOn -> "🔦 الكشاف اشتغل"
                                else -> "🔦 الكشاف اتطفى"
                            }
                            sendJson(JSONObject().put("type", "note").put("msg", msg))
                            pushStatus()
                        }
                        cmd == "rmt:face_snap" -> {
                            sendJson(JSONObject().put("type", "note").put("msg", "👤 جاري التقاط وش من المراقبة..."))
                            pool.execute {
                                val (res, jpg) = SurveillanceForegroundService.captureFaceNowBytes(app)
                                if (res == 1 && jpg != null) {
                                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                    try { sendMediaBytes("image", "FACE_$ts.jpg", jpg) } catch (_: Exception) {}
                                } else {
                                    val msg = if (res == 0) "⚠️ مفيش وش واضح قدام الكاميرا دلوقتي" else "⚠️ المراقبة مش شغالة على الجهاز ده"
                                    sendJson(JSONObject().put("type", "note").put("msg", msg))
                                }
                            }
                        }
                        cmd.startsWith("rmt:rename:") -> {
                            val newName = decodeB64(cmd.removePrefix("rmt:rename:")).trim().take(40)
                            if (newName.isNotEmpty()) {
                                CctvPrefs.saveConfig(app, mapOf("camLabel" to newName))
                                CloudLink.beatSoon()
                                sendJson(JSONObject().put("type", "note").put("msg", "✏️ تم تغيير اسم الكاميرا إلى $newName"))
                                pushStatus()
                            } else {
                                sendJson(JSONObject().put("type", "note").put("msg", "⚠️ الاسم فاضي"))
                            }
                        }
                        cmd.startsWith("rmt:siren:") -> {
                            val sec = cmd.removePrefix("rmt:siren:").toIntOrNull() ?: 10
                            if (sec <= 0) {
                                ShopSpeaker.stopSiren()
                                sendJson(JSONObject().put("type", "note").put("msg", "🔇 السرينة وقفت"))
                            } else {
                                ShopSpeaker.siren(app, sec.coerceIn(3, 60))
                                sendJson(JSONObject().put("type", "note").put("msg", "🚨 السرينة شغالة ($sec ث)"))
                            }
                            pushStatus()
                        }
                        cmd.startsWith("rmt:synckey:") -> {
                            val newKey = decodeB64(cmd.removePrefix("rmt:synckey:")).trim()
                            GeminiClient.setKey(app, newKey)
                            CameraEngine.configure(mapOf("geminiApiKey" to newKey))
                            val myName = PairingManager.displayCamName(app)
                            sendJson(
                                JSONObject().put("type", "note").put(
                                    "msg",
                                    if (newKey.isEmpty()) "🗑️ تم مسح مفتاح Gemini من $myName"
                                    else "🤖 تم حفظ مفتاح Gemini على $myName بنجاح"
                                )
                            )
                            pushStatus()
                        }
                        cmd.startsWith("rmt:syncturn:") -> {
                            val raw = decodeB64(cmd.removePrefix("rmt:syncturn:")).trim()
                            val ok = try { TurnCreds.importBundle(app, JSONObject(raw)) } catch (_: Exception) { false }
                            val myName = PairingManager.displayCamName(app)
                            sendJson(JSONObject().put("type", "note").put("msg", if (ok) "🌐 تم حفظ TURN على $myName" else "⚠️ تعذّر حفظ TURN"))
                        }
                        cmd.startsWith("rmt:syncmycloud:") -> {
                            val raw = decodeB64(cmd.removePrefix("rmt:syncmycloud:")).trim()
                            val ok = try { MyCloudUploader.importAuthBundle(app, JSONObject(raw)) } catch (_: Exception) { false }
                            val myName = PairingManager.displayCamName(app)
                            sendJson(JSONObject().put("type", "note").put("msg", if (ok) "☁️ تم ربط My Cloud Home على $myName" else "⚠️ تعذّر ربط My Cloud Home"))
                        }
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
                    val headStr = String(payload, 0, nl, Charsets.US_ASCII)
                    if (headStr == "tk") {
                        // Incoming 2-way voice talk PCM from viewer -> play cleanly on remote phone speaker
                        val pcm = payload.copyOfRange(nl + 1, payload.size)
                        ensureTalkTrack()?.write(pcm, 0, pcm.size)
                        continue
                    }
                    val head = headStr.split(':')
                    if (head.size != 5 || head[0] != "rf") continue
                    val id = head[1].take(16)
                    val i = head[2].toIntOrNull() ?: continue
                    val n = head[3].toIntOrNull() ?: continue
                    val safeName = decodeB64(head[4]).replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "file_${System.currentTimeMillis()}" }
                    if (n !in 1..2048 || i !in 0 until n) continue
                    if (rfId != id || rfParts?.size != n) {
                        rfId = id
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
            micOn.set(false)
            try { micThread?.interrupt() } catch (_: Exception) {}
            try { talkTrack?.stop(); talkTrack?.release() } catch (_: Exception) {}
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
