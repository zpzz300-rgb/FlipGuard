package com.flipcover.flip_cover_hub

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Dual-transport client shared by RemoteViewerActivity and MultiRemoteActivity:
 *  1) Fast Direct Encrypted LAN (UDP 18766 discovery + TCP 18765) -> < 150ms on same Wi-Fi, works with zero/weak internet.
 *  2) Slim DataChannel-only WebRTC over ntfy.sh -> works anywhere over 4G/cellular internet without video codec negotiation overhead.
 */
class RemoteSessionClient(
    private val app: Context,
    private val id: String,
    private val topic: String,
    private val key: String,
    private val savedLanIp: String?,
    private val sharedFactory: PeerConnectionFactory?,
    private val listener: Listener,
    private val initialAudioOnly: Boolean = false
) {
    interface Listener {
        fun onStatus(msg: String)
        fun onFrame(bmp: Bitmap, width: Int, height: Int)
        fun onTelemetry(battery: Int, temp: Double, screenReady: Boolean)
        fun onToast(msg: String)
        fun onClipboard(text: String)
        fun onNameResolved(name: String) {}
        fun onMediaReceived(path: String, kind: String, name: String) {}
    }

    companion object {
        private const val NTFY = "https://ntfy.sh"
        private val sharedRtcExec = Executors.newSingleThreadExecutor { r -> Thread(r, "rmt-rtc-shared").apply { isDaemon = true } }
        @Volatile private var webrtcInit = false

        fun createFactory(ctx: Context): PeerConnectionFactory {
            if (!webrtcInit) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext).createInitializationOptions()
                )
                webrtcInit = true
            }
            return PeerConnectionFactory.builder().createPeerConnectionFactory()
        }
    }

    private val ioExec = Executors.newCachedThreadPool { r -> Thread(r, "rmt-cli-io").apply { isDaemon = true } }
    private val sid = UUID.randomUUID().toString().replace("-", "").take(16)

    @Volatile private var alive = true
    @Volatile private var highQual = false
    @Volatile private var screenWant = !initialAudioOnly
    @Volatile private var micWant = initialAudioOnly
    @Volatile private var audioBoost = false
    @Volatile private var talkOn = false
    @Volatile private var mode = 0 // 0=connecting, 1=LAN active, 2=WebRTC active

    // LAN state
    private var lanSock: Socket? = null
    private var lanOut: DataOutputStream? = null
    private val lanWriteLock = Any()

    // Live audio playback + talkback
    private var micTrack: AudioTrack? = null
    private var talkThread: Thread? = null

    // WebRTC state
    private var ownFactory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var dc: DataChannel? = null
    private var listenConn: HttpURLConnection? = null
    @Volatile private var offerSent = false
    @Volatile private var answerGot = false
    private var lastPresenceOffMsg: String? = null

    // Chunk assembler (screen & incoming media files)
    private var curFrameId = -1
    private var curParts: Array<ByteArray?>? = null
    private var curGot = 0
    private var curMedId = ""
    private var curMedKind = ""
    private var curMedName = ""
    private var curMedParts: Array<ByteArray?>? = null
    private var curMedGot = 0
    private var resolvedName = ""

    fun setHighQuality(high: Boolean) {
        highQual = high
        if (screenWant) sendCmd(if (high) "screen:hq" else "screen:1")
    }

    fun setScreenEnabled(on: Boolean) {
        screenWant = on
        sendCmd(if (!on) "screen:0" else if (highQual) "screen:hq" else "screen:1")
    }

    fun setMicListen(on: Boolean) {
        micWant = on
        if (!on) stopMicTrack()
        sendCmd(if (on) "mic:1" else "mic:0")
    }

    fun setAudioBoost(on: Boolean) {
        audioBoost = on
    }

    @SuppressLint("MissingPermission")
    fun setTalkEnabled(on: Boolean) {
        if (!on) {
            talkOn = false
            try { talkThread?.interrupt() } catch (_: Exception) {}
            talkThread = null
            return
        }
        if (mode != 1) {
            listener.onToast("المكالمة المباشرة متاحة على اتصال الواي فاي المباشر")
            return
        }
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.onToast("فعّل إذن الميكروفون للتطبيق")
            return
        }
        if (talkOn) return
        talkOn = true
        talkThread = Thread({
            val sr = 16000
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
            var rec: AudioRecord? = null
            try {
                rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                }
                if (rec.state != AudioRecord.STATE_INITIALIZED) return@Thread
                rec.startRecording()
                val pcm = ByteArray(1920)
                val head = "tk\n".toByteArray(Charsets.US_ASCII)
                while (alive && talkOn && mode == 1) {
                    val r = rec.read(pcm, 0, pcm.size)
                    if (r > 0) {
                        val pkt = ByteArray(head.size + r)
                        System.arraycopy(head, 0, pkt, 0, head.size)
                        System.arraycopy(pcm, 0, pkt, head.size, r)
                        synchronized(lanWriteLock) {
                            val out = lanOut ?: break
                            out.writeByte(1)
                            out.writeInt(pkt.size)
                            out.write(pkt)
                            out.flush()
                        }
                    } else if (r < 0) break
                }
            } catch (_: Throwable) {
            } finally {
                talkOn = false
                try { rec?.stop() } catch (_: Exception) {}
                try { rec?.release() } catch (_: Exception) {}
            }
        }, "rmt-talk-tx").apply { isDaemon = true; start() }
    }

    fun start() {
        listener.onStatus("⏳ بيتصل بشاشة الموبايل...")
        tryLanConnect()
        // Wait 750ms for LAN first; if on remote network, launch WebRTC DataChannel automatically.
        ioExec.execute {
            try { Thread.sleep(750) } catch (_: InterruptedException) { return@execute }
            if (alive && mode == 0) {
                connectRtc()
            }
        }
    }

    private fun tryLanConnect() {
        ioExec.execute {
            val probeIp = discoverLanIp()
            if (!alive || mode == 1) return@execute
            if (probeIp != null) {
                if (openLanTcp(probeIp)) return@execute
            }
            if (!savedLanIp.isNullOrBlank() && savedLanIp != probeIp) {
                openLanTcp(savedLanIp)
            }
        }
    }

    private fun discoverLanIp(): String? {
        var sock: DatagramSocket? = null
        return try {
            sock = DatagramSocket()
            sock.broadcast = true
            sock.soTimeout = 900
            val pingJson = JSONObject().put("t", "ping").put("topic", topic)
            val data = LiveCrypto.seal(key, pingJson).toByteArray(Charsets.US_ASCII)

            val targets = LinkedHashSet<InetAddress>()
            if (!savedLanIp.isNullOrBlank()) {
                try { targets.add(InetAddress.getByName(savedLanIp)) } catch (_: Exception) {}
            }
            try { targets.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia: InterfaceAddress in iface.interfaceAddresses) {
                    val addr = ia.address as? Inet4Address ?: continue
                    ia.broadcast?.let { targets.add(it) }
                    val b = addr.address
                    b[3] = 255.toByte()
                    try { targets.add(InetAddress.getByAddress(b)) } catch (_: Exception) {}
                }
            }
            for (t in targets) {
                try { sock.send(DatagramPacket(data, data.size, t, LanRemoteServer.UDP_PORT)) } catch (_: Exception) {}
            }

            val rx = ByteArray(4096)
            val deadline = System.currentTimeMillis() + 1000L
            while (System.currentTimeMillis() < deadline && alive && mode == 0) {
                try {
                    val p = DatagramPacket(rx, rx.size)
                    sock.receive(p)
                    val s = String(p.data, p.offset, p.length, Charsets.UTF_8).trim()
                    val j = LiveCrypto.open(key, s) ?: continue
                    if (j.optString("t") == "pong" && j.optString("topic") == topic) {
                        val ip = p.address.hostAddress
                        Log.i("FlipGuard", "lan: discovered $ip for $topic")
                        return ip
                    }
                } catch (_: Exception) {
                    break
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    private fun openLanTcp(ip: String): Boolean {
        var sock: Socket? = null
        try {
            sock = Socket()
            sock.connect(InetSocketAddress(ip, LanRemoteServer.TCP_PORT), 1400)
            sock.tcpNoDelay = true
            sock.soTimeout = 40_000
            val dos = DataOutputStream(sock.getOutputStream())
            val dis = DataInputStream(sock.getInputStream())

            val auth = LiveCrypto.seal(
                key,
                JSONObject().put("t", "auth").put("topic", topic).put("dev", PairingManager.deviceName(app))
            ).toByteArray(Charsets.UTF_8)
            dos.writeByte(0)
            dos.writeInt(auth.size)
            dos.write(auth)
            dos.flush()

            val k0 = dis.readByte().toInt()
            val l0 = dis.readInt()
            if (k0 != 0 || l0 !in 2..4096) {
                sock.close()
                return false
            }
            val b0 = ByteArray(l0)
            dis.readFully(b0)
            val r0 = JSONObject(String(b0, Charsets.UTF_8))
            if (r0.optString("type") != "auth_ok") {
                sock.close()
                return false
            }

            synchronized(this) {
                if (!alive) { sock.close(); return false }
                mode = 1
                lanSock = sock
                lanOut = dos
            }
            PairingManager.saveLanIp(app, id, ip)
            resolvedName = r0.optString("name", "").trim()
            if (resolvedName.isNotEmpty()) {
                PairingManager.updateDeviceMeta(app, id, name = resolvedName, lanIp = ip)
                listener.onNameResolved(resolvedName)
            }
            closeWebRtcQuietly()
            listener.onStatus(if (micWant && !screenWant) "🎧 متصل مباشر (صوت فقط — بدون كاميرا)" else "🟢 متصل مباشر (Wi-Fi محلي سريع)")
            if (screenWant) sendCmd(if (highQual) "screen:hq" else "screen:1")
            if (micWant) sendCmd("mic:1")
            // Auto-sync Gemini key if present on viewer and remote device reports none yet
            val localKey = GeminiClient.key(app)
            if (localKey.isNotEmpty()) {
                val remoteHas = PairingManager.get(app, id)?.optBoolean("geminiReady", false) == true
                if (!remoteHas) {
                    val b64 = Base64.encodeToString(localKey.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    sendCmd("rmt:synckey:$b64")
                }
            }

            while (alive && mode == 1) {
                val fk = dis.readByte().toInt()
                val fl = dis.readInt()
                if (fl < 0 || fl > 2_000_000) break
                val payload = ByteArray(fl)
                dis.readFully(payload)
                if (fk == 1) handleScreenChunk(payload)
                else handleControlReply(String(payload, Charsets.UTF_8))
            }
            return true
        } catch (_: Exception) {
            try { sock?.close() } catch (_: Exception) {}
            if (mode == 1) {
                mode = 0
                if (alive) {
                    listener.onStatus("⚠️ انقطع الواي فاي المحلي — يحاول الاتصال عن بُعد...")
                    connectRtc()
                }
            }
            return false
        }
    }

    private fun connectRtc() {
        if (!alive || mode != 0) return
        sharedRtcExec.execute {
            if (!alive || mode != 0) return@execute
            try {
                val f = sharedFactory ?: createFactory(app).also { ownFactory = it }
                val servers = listOf(
                    PeerConnection.IceServer.builder(listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")).createIceServer(),
                    PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()
                )
                val cfg = PeerConnection.RTCConfiguration(servers).apply {
                    sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                    rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                }
                val peer = f.createPeerConnection(cfg, object : PeerConnection.Observer {
                    override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
                    override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
                    override fun onConnectionChange(s: PeerConnection.PeerConnectionState?) {
                        if (mode == 1) return
                        when (s) {
                            PeerConnection.PeerConnectionState.CONNECTED -> {
                                mode = 2
                                listener.onStatus("🟢 متصل عن بُعد — تقدر تتحكم بالشاشة")
                            }
                            PeerConnection.PeerConnectionState.FAILED -> listener.onStatus("❌ تعذر الاتصال (تأكد من النت هناك)")
                            PeerConnection.PeerConnectionState.DISCONNECTED -> listener.onStatus("⚠️ الاتصال بيقطع...")
                            else -> {}
                        }
                    }

                    override fun onIceConnectionReceivingChange(b: Boolean) {}
                    override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
                        if (s == PeerConnection.IceGatheringState.COMPLETE) sendOfferWhenGathered()
                    }

                    override fun onIceCandidate(c: IceCandidate?) {}
                    override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
                    override fun onAddStream(m: MediaStream?) {}
                    override fun onRemoveStream(m: MediaStream?) {}
                    override fun onDataChannel(d: DataChannel?) {}
                    override fun onRenegotiationNeeded() {}
                }) ?: run {
                    listener.onStatus("❌ فشل تهيئة WebRTC")
                    return@execute
                }
                pc = peer
                // Slim DataChannel-only offer (~1.1 KB, avoids media codec mismatch & ntfy 4KB limit!)
                val chan = peer.createDataChannel("ctrl", DataChannel.Init().apply { ordered = true })
                dc = chan
                chan.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(p: Long) {}
                    override fun onStateChange() {
                        val st = try { chan.state() } catch (_: Exception) { null }
                        if (st == DataChannel.State.OPEN && mode != 1) {
                            mode = 2
                            listener.onStatus("🟢 متصل عن بُعد — بيحمّل الشاشة...")
                            sendCmd(if (highQual) "screen:hq" else "screen:1")
                        }
                    }

                    override fun onMessage(buf: DataChannel.Buffer) {
                        val bytes = ByteArray(buf.data.remaining()).also { buf.data.get(it) }
                        if (buf.binary) handleScreenChunk(bytes)
                        else handleControlReply(String(bytes, Charsets.UTF_8))
                    }
                })

                peer.createOffer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        desc ?: return
                        sharedRtcExec.execute {
                            pc?.setLocalDescription(object : SdpObserver {
                                override fun onCreateSuccess(d: SessionDescription?) {}
                                override fun onSetSuccess() {
                                    ioExec.execute {
                                        try {
                                            Thread.sleep(2000)
                                            sendOfferWhenGathered(forceResend = false)
                                            // Retry every 14s on weak internet until answer arrives
                                            for (retry in 1..3) {
                                                Thread.sleep(14_000)
                                                if (!alive || mode != 0 || answerGot) break
                                                sendOfferWhenGathered(forceResend = true)
                                            }
                                        } catch (_: InterruptedException) {
                                        }
                                    }
                                }
                                override fun onCreateFailure(e: String?) {}
                                override fun onSetFailure(e: String?) {}
                            }, desc)
                        }
                    }

                    override fun onSetSuccess() {}
                    override fun onCreateFailure(e: String?) { listener.onStatus("❌ فشل تجهيز الطلب: $e") }
                    override fun onSetFailure(e: String?) {}
                }, MediaConstraints())

                startListenAnswers()
            } catch (e: Exception) {
                listener.onStatus("❌ خطأ اتصال: ${e.message}")
            }
        }
    }

    private fun sendOfferWhenGathered(forceResend: Boolean = false) {
        if ((!forceResend && offerSent) || !alive || mode == 1 || answerGot) return
        val sdp = pc?.localDescription?.description ?: return
        offerSent = true
        val hint = lastPresenceOffMsg
        listener.onStatus(if (hint != null) hint else if (forceResend) "🔄 النت ضعيف — يعيد إرسال طلب الشاشة..." else "📡 بيبعت طلب الشاشة للموبايل التاني...")
        ioExec.execute {
            val payload = JSONObject()
                .put("v", "FG1")
                .put("t", "offer")
                .put("sid", sid)
                .put("ts", System.currentTimeMillis())
                .put("dev", PairingManager.deviceName(app))
                .put("sdp", sdp)
            val body = LiveCrypto.seal(key, payload)
            try {
                val c = URL("$NTFY/$topic").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 12_000
                c.readTimeout = 12_000
                c.setRequestProperty("Content-Type", "text/plain")
                c.setRequestProperty("User-Agent", "FlipGuard")
                c.outputStream.use { it.write(body.toByteArray(Charsets.US_ASCII)) }
                val code = c.responseCode
                c.disconnect()
                Log.i("FlipGuard", "rmt: sent offer len=${body.length} http=$code retry=$forceResend")
            } catch (_: Exception) {
                if (mode != 1) listener.onStatus("❌ النت ضعيف — تأكد من الإنترنت أو وصّل على نفس الواي فاي")
            }
        }
    }

    private fun startListenAnswers() {
        ioExec.execute {
            try {
                val c = URL("$NTFY/${topic}r/json?since=12h").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 90_000
                c.setRequestProperty("User-Agent", "FlipGuard")
                listenConn = c
                BufferedReader(InputStreamReader(c.inputStream)).use { br ->
                    while (alive && mode != 1) {
                        val line = br.readLine() ?: break
                        val j = try { JSONObject(line) } catch (_: Exception) { continue }
                        if (j.optString("event") != "message") continue
                        val att = j.optJSONObject("attachment")
                        val rawBody = if (att != null) {
                            val u = att.optString("url")
                            if (u.startsWith("$NTFY/")) fetchText(u) ?: continue else continue
                        } else j.optString("message")
                        val m = LiveCrypto.open(key, rawBody) ?: continue
                        val msgType = m.optString("t")
                        if (msgType == "presence") {
                            if (m.optBoolean("on", true)) {
                                lastPresenceOffMsg = null
                            } else if (!answerGot) {
                                lastPresenceOffMsg = "⚠️ الموبايل التاني قفل المراقبة/النت — جاري المحاولة..."
                                listener.onStatus(lastPresenceOffMsg!!)
                            }
                            continue
                        }
                        if (m.optString("sid") != sid) continue
                        when (msgType) {
                            "answer" -> if (!answerGot) {
                                answerGot = true
                                val sdp = m.optString("sdp")
                                Log.i("FlipGuard", "rmt: got answer len=${sdp.length}")
                                sharedRtcExec.execute {
                                    pc?.setRemoteDescription(object : SdpObserver {
                                        override fun onCreateSuccess(d: SessionDescription?) {}
                                        override fun onSetSuccess() {}
                                        override fun onCreateFailure(e: String?) {}
                                        override fun onSetFailure(e: String?) {
                                            Log.w("FlipGuard", "rmt: setRemote answer fail=$e")
                                        }
                                    }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
                                }
                            }
                            "busy" -> listener.onStatus(m.optString("msg", "الموبايل مشغول"))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun fetchText(u: String): String? = try {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        val txt = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        c.disconnect()
        txt
    } catch (_: Exception) {
        null
    }

    fun sendCmd(cmd: String) {
        if (!alive) return
        if (mode == 1) {
            ioExec.execute {
                try {
                    val b = cmd.toByteArray(Charsets.UTF_8)
                    synchronized(lanWriteLock) {
                        val out = lanOut ?: return@execute
                        out.writeByte(0)
                        out.writeInt(b.size)
                        out.write(b)
                        out.flush()
                    }
                } catch (_: Exception) {
                }
            }
            return
        }
        val chan = dc ?: return
        try {
            if (chan.state() == DataChannel.State.OPEN) {
                chan.send(DataChannel.Buffer(ByteBuffer.wrap(cmd.toByteArray(Charsets.UTF_8)), false))
            }
        } catch (_: Exception) {
        }
    }

    fun sendFile(uri: Uri) {
        if (!alive || (mode == 0)) {
            listener.onToast("الاتصال مش مفتوح لسه")
            return
        }
        var name = "file_${System.currentTimeMillis()}"
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {
        }
        val b64Name = Base64.encodeToString(name.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        listener.onStatus("📤 بيبعت: $name ...")
        ioExec.execute {
            val all = try {
                app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            } ?: return@execute
            if (all.size > 24 * 1024 * 1024) {
                listener.onToast("الملف أكبر من 24 ميجا")
                return@execute
            }
            val chunk = if (mode == 1) 60_000 else 12_000
            val n = ((all.size + chunk - 1) / chunk).coerceAtLeast(1)
            val fid = UUID.randomUUID().toString().replace("-", "").take(10)
            for (i in 0 until n) {
                if (!alive) return@execute
                val start = i * chunk
                val end = minOf(all.size, start + chunk)
                val head = "rf:$fid:$i:$n:$b64Name\n".toByteArray(Charsets.US_ASCII)
                val pkt = ByteArray(head.size + (end - start))
                System.arraycopy(head, 0, pkt, 0, head.size)
                System.arraycopy(all, start, pkt, head.size, end - start)
                if (mode == 1) {
                    synchronized(lanWriteLock) {
                        val out = lanOut ?: return@execute
                        out.writeByte(1)
                        out.writeInt(pkt.size)
                        out.write(pkt)
                        out.flush()
                    }
                } else {
                    val chan = dc ?: return@execute
                    var spins = 0
                    while (chan.bufferedAmount() > 350_000L && spins++ < 80) Thread.sleep(25)
                    chan.send(DataChannel.Buffer(ByteBuffer.wrap(pkt), true))
                }
            }
            listener.onStatus("📤 اتبعت: $name")
        }
    }

    private fun ensureMicTrack(): AudioTrack? {
        micTrack?.let { if (it.state == AudioTrack.STATE_INITIALIZED) return it }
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
                    micTrack = this
                }
        } catch (_: Throwable) {
            null
        }
    }

    private fun stopMicTrack() {
        try { micTrack?.stop() } catch (_: Exception) {}
        try { micTrack?.release() } catch (_: Exception) {}
        micTrack = null
    }

    private fun handleScreenChunk(raw: ByteArray) {
        val nl = raw.indexOfFirst { it == '\n'.code.toByte() }
        if (nl !in 1..220) return
        val head = String(raw, 0, nl, Charsets.US_ASCII).split(':')
        if (head[0] == "au") {
            if (!micWant) return
            val pcmLen = raw.size - (nl + 1)
            if (pcmLen <= 0) return
            val pcm = raw.copyOfRange(nl + 1, raw.size)
            if (audioBoost) {
                var idx = 0
                while (idx + 1 < pcm.size) {
                    val lo = pcm[idx].toInt() and 0xFF
                    val hi = pcm[idx + 1].toInt()
                    val s = (hi shl 8) or lo
                    val amplified = (s * 2.4f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    pcm[idx] = (amplified and 0xFF).toByte()
                    pcm[idx + 1] = ((amplified shr 8) and 0xFF).toByte()
                    idx += 2
                }
            }
            ensureMicTrack()?.write(pcm, 0, pcm.size)
            return
        }
        if (head[0] == "md" && head.size == 6) {
            val mid = head[1].take(16)
            val i = head[2].toIntOrNull() ?: return
            val n = head[3].toIntOrNull() ?: return
            val kindTag = head[4]
            val nameDec = try {
                String(Base64.decode(head[5], Base64.URL_SAFE or Base64.NO_PADDING), Charsets.UTF_8)
            } catch (_: Exception) {
                "clip_${System.currentTimeMillis()}"
            }
            if (n !in 1..1024 || i !in 0 until n) return
            if (curMedId != mid || curMedParts?.size != n) {
                curMedId = mid
                curMedKind = kindTag
                curMedName = nameDec
                curMedParts = arrayOfNulls(n)
                curMedGot = 0
            }
            val mparts = curMedParts ?: return
            if (mparts[i] == null) {
                mparts[i] = raw.copyOfRange(nl + 1, raw.size)
                curMedGot++
            }
            if (curMedGot >= n) {
                curMedParts = null
                curMedId = ""
                val total = mparts.sumOf { it?.size ?: 0 }
                val all = ByteArray(total)
                var off = 0
                for (p in mparts) {
                    if (p == null) return
                    System.arraycopy(p, 0, all, off, p.size)
                    off += p.size
                }
                val prefix = (resolvedName.ifBlank { "Device" }).replace(Regex("[^A-Za-z0-9_\\-]"), "_").take(18)
                val saved = RemoteLanHub.saveReceivedFile(app, "${prefix}_$curMedName", all)
                listener.onMediaReceived(saved.absolutePath, curMedKind, saved.name)
            }
            return
        }
        if (head.size != 6 || head[0] != "sc") return
        val fid = head[1].toIntOrNull() ?: return
        val i = head[2].toIntOrNull() ?: return
        val n = head[3].toIntOrNull() ?: return
        val w = head[4].toIntOrNull() ?: return
        val h = head[5].toIntOrNull() ?: return
        if (n !in 1..64 || i !in 0 until n) return
        val jpg: ByteArray
        if (n == 1 && i == 0) {
            jpg = raw.copyOfRange(nl + 1, raw.size)
        } else {
            if (curFrameId != fid || curParts?.size != n) {
                curFrameId = fid
                curParts = arrayOfNulls(n)
                curGot = 0
            }
            val parts = curParts ?: return
            if (parts[i] == null) {
                parts[i] = raw.copyOfRange(nl + 1, raw.size)
                curGot++
            }
            if (curGot < n) return
            curParts = null
            val total = parts.sumOf { it?.size ?: 0 }
            jpg = ByteArray(total)
            var off = 0
            for (p in parts) {
                if (p == null) return
                System.arraycopy(p, 0, jpg, off, p.size)
                off += p.size
            }
        }
        val bmp = BitmapFactory.decodeByteArray(jpg, 0, jpg.size) ?: return
        listener.onFrame(bmp, w, h)
    }

    private fun handleControlReply(text: String) {
        val j = try { JSONObject(text) } catch (_: Exception) { return }
        when (j.optString("type")) {
            "status" -> {
                val bat = j.optInt("battery", -1)
                val temp = j.optDouble("temp", -1.0)
                val ready = j.optBoolean("screenReady", true)
                val rName = j.optString("name", "").trim()
                if (rName.isNotEmpty() && rName != resolvedName) {
                    resolvedName = rName
                    listener.onNameResolved(rName)
                }
                PairingManager.updateDeviceMeta(
                    app, id,
                    name = rName.takeIf { it.isNotBlank() },
                    battery = bat,
                    temp = temp,
                    charging = j.optBoolean("charging", false),
                    survOn = j.optBoolean("survOn", false),
                    geminiReady = j.optBoolean("geminiReady", false)
                )
                if (bat >= 0) listener.onTelemetry(bat, temp, ready)
            }
            "rmt_err" -> listener.onStatus("⚠️ " + j.optString("msg"))
            "note", "rf" -> {
                val msg = j.optString("msg")
                if (msg.isNotEmpty()) listener.onToast(msg)
            }
            "clip" -> listener.onClipboard(j.optString("text", ""))
            "end" -> listener.onStatus(j.optString("msg", "انتهى الاتصال"))
        }
    }

    private fun closeWebRtcQuietly() {
        try { listenConn?.disconnect() } catch (_: Exception) {}
        sharedRtcExec.execute {
            try { dc?.close(); dc?.dispose() } catch (_: Exception) {}
            try { pc?.dispose() } catch (_: Exception) {}
            dc = null
            pc = null
        }
    }

    fun destroy() {
        alive = false
        talkOn = false
        try { talkThread?.interrupt() } catch (_: Exception) {}
        stopMicTrack()
        sendCmd("mic:0")
        sendCmd("screen:0")
        sendCmd("bye")
        try { lanSock?.close() } catch (_: Exception) {}
        closeWebRtcQuietly()
        sharedRtcExec.execute {
            try { ownFactory?.dispose() } catch (_: Exception) {}
            ownFactory = null
        }
        ioExec.shutdownNow()
    }
}
