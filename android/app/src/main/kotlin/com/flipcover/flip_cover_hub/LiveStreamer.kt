package com.flipcover.flip_cover_hub

import android.content.Context
import android.media.AudioAttributes
import androidx.camera.core.ImageProxy
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.YuvHelper
import org.webrtc.audio.JavaAudioDeviceModule
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Live view from any browser, like a consumer Wi-Fi camera, with no server of our own:
 *
 *  - The viewer page (docs/live, on GitHub Pages) and this phone meet through two public
 *    ntfy.sh topics. Every message is sealed with [LiveCrypto] using the key from the link.
 *  - Video and sound then flow directly phone ↔ browser over WebRTC (DTLS-SRTP encrypted).
 *  - Frames come from the CCTV service's ImageAnalysis stream, so recording never stops.
 *  - The viewer can hold a button to talk (played loud on this phone), ring the bell and
 *    switch the torch through a data channel.
 *
 * One viewer at a time: a new viewer replaces the old one. Sessions end on their own after
 * the configured time or when the phone gets hot.
 */
class LiveStreamer(ctx: Context, private val host: Host) {

    /** What the camera service does for the stream. Called on worker threads. */
    interface Host {
        fun setTorch(on: Boolean): Boolean
        fun temperatureC(): Float
        fun status(): JSONObject
        fun onViewerChanged(watching: Boolean)

        /** Today's numbers and events for the dashboard under the video. */
        fun dash(): JSONObject = JSONObject()

        /** Today's newest face thumbnails (time ms, jpeg). */
        fun faceThumbs(): List<Pair<Long, ByteArray>> = emptyList()

        /** "I'm here / I'm away" from the browser. */
        fun setArmed(on: Boolean) {}
    }

    companion object {
        private const val NTFY = "https://ntfy.sh"
        private const val V = "FG1"

        @Volatile
        private var webrtcLoaded = false
    }

    private val app = ctx.applicationContext
    private val topic: String
    private val key: String

    init {
        val (t, k) = CctvPrefs.liveSecrets(app)
        topic = t
        key = k
    }

    /** Every WebRTC object is created, used and released on this one thread. */
    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "live-rtc").apply { isDaemon = true }
    }
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "live-net").apply { isDaemon = true } }

    // WebRTC calls back on its own threads, also while we shut down: a rejected task must
    // never throw back into native code (that would crash the app).
    private fun post(r: () -> Unit) {
        try {
            worker.execute(r)
        } catch (_: Exception) {
        }
    }

    private fun later(r: () -> Unit, delay: Long, unit: TimeUnit): ScheduledFuture<*>? = try {
        worker.schedule(r, delay, unit)
    } catch (_: Exception) {
        null
    }

    private fun io(r: () -> Unit) {
        try {
            net.execute(r)
        } catch (_: Exception) {
        }
    }

    @Volatile
    private var running = false
    private var listenThread: Thread? = null

    @Volatile
    private var conn: HttpURLConnection? = null
    private val seen = LinkedHashSet<String>()

    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var micTrack: org.webrtc.AudioTrack? = null
    private var idleRelease: ScheduledFuture<*>? = null

    private class Session(val sid: String, val pc: PeerConnection) {
        var dc: DataChannel? = null
        var remoteAudio: org.webrtc.AudioTrack? = null
        var answerSent = false
        var connected = false
        var connectedAt = 0L
        var pttHeld = false
        var pttSince = 0L
        var ticks = 0
        var facesSent = ""
        var player: ClipPlayer? = null
        val tasks = ArrayList<ScheduledFuture<*>?>()
    }

    /** True while a recording plays into the stream instead of the camera picture. */
    @Volatile
    private var playback = false

    private var session: Session? = null

    private val frameLock = Any()

    @Volatile
    private var streaming = false
    private var lastFrameNs = 0L

    @Volatile
    private var frameIntervalNs = 66_000_000L

    val isWatching: Boolean get() = streaming

    // ───────────────────────── lifecycle ─────────────────────────

    fun start() {
        if (running) return
        running = true
        listenThread = Thread({ listenLoop() }, "live-signal").apply {
            isDaemon = true
            start()
        }
        publishPresence(true)
    }

    /**
     * "The camera is on / went off at 09:59, back at 12:00": kept by the relay for 12 h, so a
     * viewer that finds nobody answering can say why instead of just "no answer".
     */
    private fun publishPresence(on: Boolean) {
        val m = JSONObject().put("v", V).put("t", "presence").put("on", on).put("ts", System.currentTimeMillis())
        if (!on) m.put("next", CctvPrefs.nextWindowStartMs(app))
        m.put("name", CctvPrefs.camLabel(app).ifBlank { "FlipGuard" })
        publish(m)
    }

    fun stop() {
        if (running) publishPresence(false)
        running = false
        try {
            conn?.disconnect()
        } catch (_: Exception) {
        }
        listenThread?.interrupt()
        listenThread = null
        try {
            post {
                closeSession(null)
                disposeFactory()
            }
            worker.shutdown()
        } catch (_: Exception) {
        }
        net.shutdown()
    }

    // ───────────────────────── signalling (ntfy.sh) ─────────────────────────

    private fun listenLoop() {
        var backoff = 3_000L
        while (running) {
            try {
                val c = URL("$NTFY/$topic/json").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 100_000 // ntfy sends a keepalive line every ~45 s
                c.setRequestProperty("User-Agent", "FlipGuard")
                conn = c
                c.inputStream.bufferedReader().use { r ->
                    backoff = 3_000L
                    while (running) {
                        val line = r.readLine() ?: break
                        handleLine(line)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
                conn = null
            }
            if (!running) break
            try {
                Thread.sleep(backoff)
            } catch (_: InterruptedException) {
                break
            }
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private fun handleLine(line: String) {
        val j = try {
            JSONObject(line)
        } catch (_: Exception) {
            return
        }
        if (j.optString("event") != "message") return
        // ntfy turns long messages (> 4 KB) into a small attachment: fetch it instead.
        val att = j.optJSONObject("attachment")
        val body = if (att != null) {
            val url = att.optString("url")
            if (!url.startsWith("$NTFY/") || att.optLong("size", 0) !in 1..65_536) return
            fetchText(url) ?: return
        } else {
            j.optString("message")
        }
        val m = LiveCrypto.open(key, body) ?: return
        val sid = m.optString("sid")
        if (sid.isEmpty() || sid.length > 64) return
        // Replayed old offers are useless anyway, but don't even start on them.
        if (abs(System.currentTimeMillis() - m.optLong("ts")) > 10 * 60_000L) return
        when (m.optString("t")) {
            "offer" -> {
                synchronized(seen) {
                    if (!seen.add(sid)) return
                    while (seen.size > 50) seen.remove(seen.iterator().next())
                }
                val sdp = m.optString("sdp")
                post { onOffer(sid, sdp) }
            }
            "bye" -> post { if (session?.sid == sid) closeSession(null) }
        }
    }

    private fun fetchText(url: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "FlipGuard")
        val text = c.inputStream.use { input ->
            val bytes = input.readBytes()
            if (bytes.size > 65_536) null else String(bytes, Charsets.US_ASCII)
        }
        c.disconnect()
        text
    } catch (_: Exception) {
        null
    }

    private fun msg(t: String, sid: String) =
        JSONObject().put("v", V).put("t", t).put("sid", sid).put("ts", System.currentTimeMillis())

    /** Phone → viewer messages go to the "<topic>r" topic, which the viewer page listens on. */
    private fun publish(obj: JSONObject) {
        val body = try {
            LiveCrypto.seal(key, obj)
        } catch (_: Exception) {
            return
        }
        try {
            io {
                try {
                    val c = URL("$NTFY/${topic}r").openConnection() as HttpURLConnection
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.connectTimeout = 15_000
                    c.readTimeout = 15_000
                    c.setRequestProperty("Content-Type", "text/plain")
                    c.setRequestProperty("User-Agent", "FlipGuard")
                    c.outputStream.use { it.write(body.toByteArray(Charsets.US_ASCII)) }
                    c.responseCode
                    c.disconnect()
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    // ───────────────────────── WebRTC session ─────────────────────────

    // Above the point where recording drops to 480p, below the point where it pauses.
    private fun hotLimit() = CctvPrefs.thermalLimit(app) + 1.5f

    private fun onOffer(sid: String, sdp: String) {
        if (!running || sdp.isEmpty()) return
        val temp = host.temperatureC()
        if (temp >= hotLimit()) {
            publish(msg("busy", sid).put("msg", "الموبايل سخن (${"%.0f".format(temp)}°C). البث هيرجع لما يبرد."))
            return
        }
        android.util.Log.i("FlipGuard", "live: new viewer" + if (session != null) " (replaces the one watching)" else "")
        closeSession("فيه حد تاني فتح البث دلوقتي")
        if (!ensureFactory()) {
            publish(msg("busy", sid).put("msg", "البث المباشر مش شغال على الموبايل ده"))
            return
        }
        idleRelease?.cancel(false)
        val pc = factory?.createPeerConnection(rtcConfig(), observerFor(sid)) ?: run {
            publish(msg("busy", sid).put("msg", "تعذر بدء البث، جرّب تاني"))
            return
        }
        val s = Session(sid, pc)
        session = s
        // A viewer that never manages to connect must not hold the session forever.
        s.tasks += later({ if (session === s && !s.connected) closeSession(null) }, 45, TimeUnit.SECONDS)
        pc.setRemoteDescription(
            sdpObs(onSet = { post { if (session === s) onRemoteSet(s) } }, onFail = { fail(s, it) }),
            SessionDescription(SessionDescription.Type.OFFER, sdp)
        )
    }

    private fun onRemoteSet(s: Session) {
        val withMic = CctvPrefs.liveAudio(app)
        for (t in s.pc.transceivers) {
            when (t.mediaType) {
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO -> {
                    t.sender.setTrack(videoTrack, false)
                    t.sender.setStreams(listOf("fg"))
                    t.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)
                }
                MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO -> {
                    if (withMic && micTrack != null) {
                        t.sender.setTrack(micTrack, false)
                        t.sender.setStreams(listOf("fg"))
                        t.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_RECV)
                    } else {
                        t.setDirection(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
                    }
                    (t.receiver.track() as? org.webrtc.AudioTrack)?.let {
                        s.remoteAudio = it
                        it.setEnabled(CctvPrefs.allowTalk(app))
                    }
                }
                else -> {}
            }
        }
        s.pc.createAnswer(
            sdpObs(onCreate = { desc ->
                post {
                    if (session !== s) return@post
                    s.pc.setLocalDescription(
                        sdpObs(onSet = {
                            post {
                                if (session !== s) return@post
                                applyEncoding(s)
                                // Normally ICE gathering completes first; this is the safety net.
                                s.tasks += later({ sendAnswer(s) }, 3, TimeUnit.SECONDS)
                            }
                        }, onFail = { fail(s, it) }),
                        desc
                    )
                }
            }, onFail = { fail(s, it) }),
            MediaConstraints()
        )
    }

    private fun sendAnswer(s: Session) {
        if (session !== s || s.answerSent) return
        val sdp = s.pc.localDescription?.description ?: return
        s.answerSent = true
        publish(msg("answer", s.sid).put("sdp", sdp))
    }

    /** Bitrate/frame-rate caps: plenty for watching a shop, light on data, battery and heat. */
    private fun applyEncoding(s: Session) {
        val saver = CctvPrefs.liveSaver(app)
        frameIntervalNs = if (saver) 100_000_000L else 66_000_000L
        val sender = s.pc.transceivers.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }?.sender
            ?: return
        try {
            val p = sender.parameters
            p.encodings.firstOrNull()?.let { e ->
                e.maxBitrateBps = if (saver) 250_000 else 900_000
                e.maxFramerate = if (saver) 10 else 15
                e.scaleResolutionDownBy = if (saver) 2.0 else 1.0
            }
            // A camera is about seeing faces and hands: when the network or the CPU is short,
            // drop frames per second, not sharpness.
            p.degradationPreference = org.webrtc.RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            sender.setParameters(p)
        } catch (_: Exception) {
        }
    }

    private fun fail(s: Session, why: String) {
        post {
            if (session !== s) return@post
            if (!s.answerSent) publish(msg("busy", s.sid).put("msg", "تعذر الاتصال بالكاميرا، جرّب تاني"))
            closeSession(null)
        }
    }

    private fun onState(sid: String, st: PeerConnection.PeerConnectionState?) {
        val s = session?.takeIf { it.sid == sid } ?: return
        when (st) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                if (s.connected) return
                s.connected = true
                s.connectedAt = System.currentTimeMillis()
                android.util.Log.i("FlipGuard", "live: viewer connected")
                streaming = true
                host.onViewerChanged(true)
                val max = CctvPrefs.liveMaxMs(app)
                s.tasks += later({
                    if (session !== s) return@later
                    sendDc(
                        s,
                        JSONObject().put("type", "end")
                            .put("msg", "خلصت مدة البث (${max / 60_000} دقيقة) عشان البطارية والحرارة. دوس \"اتصل تاني\" لو عايز تكمّل.")
                    )
                    s.tasks += later({ if (session === s) closeSession(null) }, 1, TimeUnit.SECONDS)
                }, max, TimeUnit.MILLISECONDS)
                s.tasks += try {
                    worker.scheduleWithFixedDelay({ if (session === s) tick(s) }, 1, 5, TimeUnit.SECONDS)
                } catch (_: Exception) {
                    null
                }
            }
            PeerConnection.PeerConnectionState.DISCONNECTED -> {
                // Brief network hiccups recover on their own; give it a few seconds.
                s.tasks += later({
                    if (session === s && s.pc.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) {
                        closeSession(null)
                    }
                }, 12, TimeUnit.SECONDS)
            }
            PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> closeSession(null)
            else -> {}
        }
    }

    /** Every 5 s: status to the viewer, heat check, and a stuck talk button is let go. */
    private fun tick(s: Session) {
        val now = System.currentTimeMillis()
        val temp = host.temperatureC()
        if (temp >= hotLimit()) {
            sendDc(s, JSONObject().put("type", "end").put("msg", "البث وقف عشان الموبايل سخن (${"%.0f".format(temp)}°C). التسجيل مكمّل عادي."))
            s.tasks += later({ if (session === s) closeSession(null) }, 1, TimeUnit.SECONDS)
            return
        }
        if (s.pttHeld && now - s.pttSince > 90_000L) releasePtt(s)
        val st = try {
            host.status()
        } catch (_: Exception) {
            JSONObject()
        }
        st.put("type", "status")
        if (s.connected) {
            st.put("left", ((CctvPrefs.liveMaxMs(app) - (now - s.connectedAt)) / 1000).coerceAtLeast(0))
        }
        st.put("talk", CctvPrefs.allowTalk(app))
        st.put("flash", CctvPrefs.allowFlash(app))
        st.put("mic", CctvPrefs.liveAudio(app))
        st.put("armed", CctvPrefs.alertsArmed(app))
        // What this camera version can do, so a newer viewer page only shows working buttons.
        st.put("feat", "siren,say,clips")
        st.put("siren", ShopSpeaker.sirenOn)
        sendDc(s, st)
        s.player?.let { sendDc(s, it.state()) }
        // Dashboard: right away, then every 30 s.
        if (s.ticks++ % 6 == 0) sendDash(s)
    }

    /** Today's numbers, events and (new) face thumbnails; built off the WebRTC thread. */
    private fun sendDash(s: Session) {
        io {
            val d = try {
                host.dash()
            } catch (_: Exception) {
                return@io
            }
            val faces = try {
                host.faceThumbs()
            } catch (_: Exception) {
                emptyList()
            }
            post {
                if (session !== s) return@post
                sendDc(s, d.put("type", "dash"))
                val sig = faces.joinToString(",") { it.first.toString() }
                if (sig == s.facesSent) return@post
                s.facesSent = sig
                sendDc(s, JSONObject().put("type", "faces_reset"))
                // Oldest first, so the newest ends up first in the browser.
                for ((ts, jpeg) in faces.reversed()) {
                    val b64 = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
                    sendDc(s, JSONObject().put("type", "face").put("ts", ts).put("jpg", b64))
                }
            }
        }
    }

    private fun attachChannel(sid: String, dc: DataChannel) {
        val s = session?.takeIf { it.sid == sid } ?: run {
            dc.dispose()
            return
        }
        s.dc = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) {}

            override fun onStateChange() {
                val state = try {
                    dc.state()
                } catch (_: Exception) {
                    return
                }
                post {
                    if (session !== s) return@post
                    if (state == DataChannel.State.OPEN) tick(s)
                    else if (state == DataChannel.State.CLOSED) closeSession(null)
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                if (bytes.size > 512) return
                val text = String(bytes, Charsets.UTF_8)
                post { if (session === s) onControl(s, text) }
            }
        })
    }

    private fun note(text: String) = JSONObject().put("type", "note").put("msg", text)

    private fun onControl(s: Session, text: String) {
        when (text) {
            "ptt:1" -> {
                if (!CctvPrefs.allowTalk(app)) {
                    sendDc(s, note("الكلام من بعيد مقفول من إعدادات التطبيق"))
                    return
                }
                if (!s.pttHeld) {
                    s.pttHeld = true
                    s.pttSince = System.currentTimeMillis()
                    s.remoteAudio?.setEnabled(true)
                    ShopSpeaker.beginLoud(app)
                    ShopSpeaker.blip(app)
                }
            }
            "ptt:0" -> releasePtt(s)
            "bell" -> {
                if (!CctvPrefs.allowTalk(app)) {
                    sendDc(s, note("الصوت من بعيد مقفول من إعدادات التطبيق"))
                    return
                }
                ShopSpeaker.ringBell(app, 3)
                sendDc(s, note("🔔 الجرس رن في المكان"))
            }
            "torch:1", "torch:0" -> {
                val on = text.endsWith("1")
                if (on && !CctvPrefs.allowFlash(app)) {
                    sendDc(s, note("الفلاش من بعيد مقفول من إعدادات التطبيق"))
                    return
                }
                // setTorch waits for the main thread; keep it off the WebRTC worker.
                io {
                    val ok = host.setTorch(on)
                    post {
                        if (session === s) {
                            sendDc(s, note(if (!ok) "الكاميرا مش جاهزة للفلاش" else if (on) "💡 النور شغال" else "⚫ النور اتطفى"))
                            tick(s)
                        }
                    }
                }
            }
            "dash" -> sendDash(s)
            "arm:1", "arm:0" -> {
                val on = text.endsWith("1")
                io {
                    host.setArmed(on)
                    post {
                        if (session === s) {
                            sendDc(s, note(if (on) "🛡️ الإنذارات اشتغلت" else "🙋 الإنذارات اتقفلت (إنت موجود)"))
                            tick(s)
                        }
                    }
                }
            }
            "bye" -> closeSession(null)
            "siren" -> {
                if (!CctvPrefs.allowTalk(app)) {
                    sendDc(s, note("الصوت من بعيد مقفول من إعدادات التطبيق"))
                    return
                }
                ShopSpeaker.siren(app, 15)
                DailyStats.event(app, "🚨", "الصفارة اشتغلت من البث المباشر")
                sendDc(s, note("🚨 الصفارة شغالة 15 ثانية"))
                tick(s)
            }
            "siren:0" -> {
                ShopSpeaker.stopSiren()
                sendDc(s, note("🔕 الصفارة وقفت"))
                tick(s)
            }
            "clips" -> io {
                val items = ClipPlayer.list(app)
                post { if (session === s) sendDc(s, JSONObject().put("type", "clips").put("items", items)) }
            }
            "pb:stop" -> {
                stopPlayback(s)
                sendDc(s, JSONObject().put("type", "pb").put("on", false))
            }
            "pb:pause" -> s.player?.pause(true)
            "pb:play" -> s.player?.pause(false)
            else -> when {
                text.startsWith("say:") -> {
                    val words = text.removePrefix("say:").trim().take(200)
                    if (words.isEmpty()) return
                    if (!CctvPrefs.allowTalk(app)) {
                        sendDc(s, note("الصوت من بعيد مقفول من إعدادات التطبيق"))
                        return
                    }
                    ShopSpeaker.say(app, words)
                    sendDc(s, note("🗣️ الموبايل بيقول: $words"))
                }
                text.startsWith("play:") -> {
                    val parts = text.split(':')
                    val id = parts.getOrNull(1)?.toLongOrNull() ?: return
                    val at = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                    startPlayback(s, id, at)
                }
                text.startsWith("pb:seek:") -> text.removePrefix("pb:seek:").toLongOrNull()?.let { s.player?.seek(it) }
                text.startsWith("pb:speed:") -> text.removePrefix("pb:speed:").toDoubleOrNull()?.let { s.player?.setSpeed(it) }
            }
        }
    }

    private fun startPlayback(s: Session, id: Long, atMs: Long) {
        s.player?.let { p ->
            if (p.clipId == id) {
                p.seek(atMs)
                p.pause(false)
                return
            }
        }
        stopPlayback(s)
        val p = ClipPlayer(
            app, id, atMs,
            sink = { img, rot -> pushImage(img, rot) },
            onState = { st ->
                post {
                    if (session === s && s.player?.clipId == id) {
                        if (!st.optBoolean("on", true)) stopPlayback(s) // could not open: back to live
                        sendDc(s, st)
                    }
                }
            }
        )
        s.player = p
        playback = true
        p.start()
    }

    private fun stopPlayback(s: Session) {
        val p = s.player ?: return
        s.player = null
        playback = false
        p.stop()
    }

    private fun releasePtt(s: Session) {
        if (!s.pttHeld) return
        s.pttHeld = false
        ShopSpeaker.endLoud(app)
    }

    private fun sendDc(s: Session, obj: JSONObject) {
        val dc = s.dc ?: return
        try {
            if (dc.state() != DataChannel.State.OPEN) return
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(obj.toString().toByteArray(Charsets.UTF_8)), false))
        } catch (_: Exception) {
        }
    }

    private fun closeSession(reason: String?) {
        val s = session ?: return
        if (reason != null) sendDc(s, JSONObject().put("type", "end").put("msg", reason))
        session = null
        streaming = false
        s.tasks.forEach { it?.cancel(false) }
        stopPlayback(s)
        releasePtt(s)
        try {
            s.dc?.unregisterObserver()
            s.dc?.close()
            s.dc?.dispose()
        } catch (_: Exception) {
        }
        try {
            s.pc.dispose()
        } catch (_: Exception) {
        }
        if (s.connected) host.onViewerChanged(false)
        // Free the encoder/audio threads if nobody comes back soon.
        idleRelease?.cancel(false)
        if (running) {
            idleRelease = later({ if (session == null) disposeFactory() }, 3, TimeUnit.MINUTES)
        }
    }

    private fun observerFor(sid: String) = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            post { onState(sid, newState) }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) {
                post { session?.takeIf { it.sid == sid }?.let { sendAnswer(it) } }
            }
        }

        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(dc: DataChannel?) {
            dc ?: return
            post { attachChannel(sid, dc) }
        }

        override fun onRenegotiationNeeded() {}
    }

    private fun sdpObs(
        onCreate: ((SessionDescription) -> Unit)? = null,
        onSet: (() -> Unit)? = null,
        onFail: (String) -> Unit
    ) = object : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {
            if (desc != null) onCreate?.invoke(desc) else onFail("empty")
        }

        override fun onSetSuccess() {
            onSet?.invoke()
        }

        override fun onCreateFailure(error: String?) = onFail(error ?: "")
        override fun onSetFailure(error: String?) = onFail(error ?: "")
    }

    private fun rtcConfig(): PeerConnection.RTCConfiguration {
        val servers = listOf(
            PeerConnection.IceServer.builder(listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"))
                .createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()
        )
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            keyType = PeerConnection.KeyType.ECDSA
        }
    }

    /** Loads WebRTC only when the first viewer arrives (it is a large native library). */
    private fun ensureFactory(): Boolean {
        if (factory != null) return true
        return try {
            if (!webrtcLoaded) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions()
                )
                webrtcLoaded = true
            }
            // The viewer's voice plays on the loudspeaker at media volume, not the earpiece.
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val audio = JavaAudioDeviceModule.builder(app)
                .setAudioAttributes(attrs)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true)
                .createAudioDeviceModule()
            adm = audio
            // No EGL context: frames arrive as I420 bytes; hardware encoders take them directly.
            val f = PeerConnectionFactory.builder()
                .setAudioDeviceModule(audio)
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(null, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(null))
                .createPeerConnectionFactory()
            factory = f
            val vs = f.createVideoSource(false)
            vs.capturerObserver.onCapturerStarted(true)
            synchronized(frameLock) { videoSource = vs }
            videoTrack = f.createVideoTrack("fgv", vs)
            val asrc = f.createAudioSource(MediaConstraints())
            audioSource = asrc
            micTrack = f.createAudioTrack("fga", asrc)
            true
        } catch (_: Throwable) {
            disposeFactory()
            false
        }
    }

    private fun disposeFactory() {
        try {
            videoTrack?.dispose()
        } catch (_: Exception) {
        }
        videoTrack = null
        synchronized(frameLock) {
            try {
                videoSource?.capturerObserver?.onCapturerStopped()
                videoSource?.dispose()
            } catch (_: Exception) {
            }
            videoSource = null
        }
        try {
            micTrack?.dispose()
            audioSource?.dispose()
        } catch (_: Exception) {
        }
        micTrack = null
        audioSource = null
        try {
            factory?.dispose()
        } catch (_: Exception) {
        }
        factory = null
        try {
            adm?.release()
        } catch (_: Exception) {
        }
        adm = null
    }

    // ───────────────────────── frames from CameraX ─────────────────────────

    /** Called on the camera analysis thread for every frame; must not close [image]. */
    fun onFrame(image: ImageProxy) {
        if (!streaming || playback) return
        val now = System.nanoTime()
        if (now - lastFrameNs < frameIntervalNs) return
        lastFrameNs = now
        val p = image.planes
        pushI420(
            image.width, image.height, image.imageInfo.rotationDegrees, now,
            arrayOf(p[0].buffer, p[1].buffer, p[2].buffer),
            intArrayOf(p[0].rowStride, p[1].rowStride, p[2].rowStride),
            intArrayOf(p[0].pixelStride, p[1].pixelStride, p[2].pixelStride)
        )
    }

    /** A picture of a recording being played back (decoder thread). Must not close [image]. */
    private fun pushImage(image: android.media.Image, rotation: Int) {
        if (!streaming || !playback) return
        val crop = image.cropRect
        val p = image.planes
        if (p.size < 3) return
        pushI420(
            crop.width(), crop.height(), rotation, System.nanoTime(),
            arrayOf(p[0].buffer, p[1].buffer, p[2].buffer),
            intArrayOf(p[0].rowStride, p[1].rowStride, p[2].rowStride),
            intArrayOf(p[0].pixelStride, p[1].pixelStride, p[2].pixelStride)
        )
    }

    private fun pushI420(w: Int, h: Int, rotation: Int, tsNs: Long, planes: Array<ByteBuffer>, rs: IntArray, ps: IntArray) {
        synchronized(frameLock) {
            val src = videoSource ?: return
            val buf = JavaI420Buffer.allocate(w, h)
            var handed = false
            try {
                copyPlane(planes[0], rs[0], ps[0], buf.dataY, buf.strideY, w, h)
                copyPlane(planes[1], rs[1], ps[1], buf.dataU, buf.strideU, (w + 1) / 2, (h + 1) / 2)
                copyPlane(planes[2], rs[2], ps[2], buf.dataV, buf.strideV, (w + 1) / 2, (h + 1) / 2)
                val frame = VideoFrame(buf, rotation, tsNs)
                handed = true
                src.capturerObserver.onFrameCaptured(frame)
                frame.release()
            } catch (_: Exception) {
                if (!handed) buf.release()
            }
        }
    }

    private var rowScratch = ByteArray(0)
    private var outScratch = ByteArray(0)

    private fun copyPlane(src: ByteBuffer, rs: Int, ps: Int, dst: ByteBuffer, dstStride: Int, w: Int, h: Int) {
        if (ps == 1 && src.isDirect && src.capacity() >= rs * (h - 1) + w) {
            YuvHelper.copyPlane(src, rs, dst, dstStride, w, h)
            return
        }
        // Interleaved chroma (pixelStride 2): pick every other byte, row by row.
        val s = src.duplicate()
        val d = dst.duplicate()
        if (rowScratch.size < rs) rowScratch = ByteArray(rs)
        if (outScratch.size < w) outScratch = ByteArray(w)
        for (y in 0 until h) {
            val base = y * rs
            if (base >= s.limit()) break
            val len = minOf(rs, s.limit() - base)
            s.position(base)
            s.get(rowScratch, 0, len)
            var x = 0
            var i = 0
            while (x < w && i < len) {
                outScratch[x] = rowScratch[i]
                x++
                i += ps
            }
            d.position(y * dstStride)
            d.put(outScratch, 0, w)
        }
    }
}
