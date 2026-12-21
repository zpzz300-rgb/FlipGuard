package com.flipcover.flip_cover_hub

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.camera.core.ImageProxy
import androidx.core.content.ContextCompat
import org.json.JSONArray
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
 * Live view from any browser or the FlipGuard app, like a consumer Wi-Fi camera, with no
 * server of our own:
 *
 *  - The viewer page (docs/live, on GitHub Pages) and this phone meet through two public
 *    ntfy.sh topics. Every message is sealed with [LiveCrypto].
 *  - Who may watch: every phone linked with a pairing code has its own key (named, can be
 *    removed one by one), plus the public link key (QR in settings, Telegram 📺).
 *  - Video and sound then flow directly phone ↔ viewer over WebRTC (DTLS-SRTP encrypted).
 *  - Frames come from the CCTV service's ImageAnalysis stream, so recording never stops.
 *  - Up to [MAX_VIEWERS] watch at the same time. Each one can talk, ring the bell, sound the
 *    siren, switch the torch and play back recordings (only in their own stream).
 */
class LiveStreamer(ctx: Context, private val host: Host, private val standbyOnly: Boolean = false) {

    /** What the camera service does for the stream. Called on worker threads. */
    interface Host {
        fun setTorch(on: Boolean): Boolean
        fun temperatureC(): Float
        fun status(): JSONObject

        /** Someone / nobody is watching (for the notification). */
        fun onViewerChanged(watching: Boolean)

        /** [who] just started watching. */
        fun onViewerJoined(who: String) {}

        /** Today's numbers and events for the dashboard under the video. */
        fun dash(): JSONObject = JSONObject()

        /** Today's newest face thumbnails (time ms, jpeg). */
        fun faceThumbs(): List<Pair<Long, ByteArray>> = emptyList()

        /** "I'm here / I'm away" from the browser. */
        fun setArmed(on: Boolean) {}

        // v2.4: the camera itself from the viewer.
        fun setZoom(z: Float): Boolean = false
        fun setFront(front: Boolean): Boolean = false
        fun saveCamera(): Boolean = false
        fun setAutoLight(on: Boolean) {}

        /** A full-quality photo (JPEG, stamped), or null. Blocks up to ~8 s. */
        fun snapshot(): ByteArray? = null

        /**
         * v2.5: a light pattern so the people in the shop understand what the owner wants:
         * off, on, traffic, fast, strobe, once, double, sos, hold (on while refreshed).
         */
        fun setLight(mode: String): Boolean = setTorch(mode != "off")
    }

    companion object {
        private const val NTFY = "https://ntfy.sh"
        private const val V = "FG1"
        const val MAX_VIEWERS = 3
        private const val LINK_ID = "link"

        private val LIGHT_NOTES = mapOf(
            "off" to "⚫ النور اتطفى",
            "on" to "💡 النور شغال لحد ما تقفله",
            "traffic" to "🚦 النور بيفتح ويقفل ببطء (دقيقتين)",
            "fast" to "⚡ النور بيفتح ويقفل بسرعة (دقيقتين)",
            "strobe" to "✨ وميض متواصل (دقيقة)",
            "once" to "👋 نوّر مرة واحدة",
            "double" to "👀 نبضتين ورا بعض (انتبه)",
            "sos" to "🆘 إشارة استغاثة SOS (دقيقتين)",
            "hold" to "🔦 منوّر طول ما إنت دايس",
        )

        @Volatile
        private var webrtcLoaded = false

        /** Ids of the viewers watching right now ("link" for the public link), for the app's list. */
        @Volatile
        var watchingNow: List<String> = emptyList()
            private set
    }

    private val app = ctx.applicationContext
    private val topic: String = CctvPrefs.liveSecrets(app).first

    /** One allowed phone: its id, name and own key. */
    private class Viewer(val id: String, val name: String, val key: String)

    /** Everyone allowed right now; read fresh so a removed phone stops at once. */
    private fun keyring(): List<Viewer> =
        CctvPrefs.viewers(app).map { Viewer(it.optString("id"), it.optString("name"), it.optString("key")) } +
            Viewer(LINK_ID, "لينك البث", CctvPrefs.liveSecrets(app).second)

    /** Every WebRTC object is created, used and released on this one thread. */
    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "live-rtc").apply { isDaemon = true }
    }
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "live-net").apply { isDaemon = true } }
    private val screenPool = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "live-scr").apply { isDaemon = true }
    }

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
    private var trackSeq = 0

    private class Session(val sid: String, val pc: PeerConnection, val viewer: Viewer, val who: String) {
        var dc: DataChannel? = null
        var photoBusy = false
        var lastLight = ""
        var vcId = ""
        var vcParts: Array<ByteArray?>? = null
        var vcGot = 0
        var remoteAudio: org.webrtc.AudioTrack? = null
        var answerSent = false
        var connected = false
        var connectedAt = 0L
        var pttHeld = false
        var pttSince = 0L
        var ticks = 0
        var facesSent = ""
        var player: ClipPlayer? = null
        var pbSource: VideoSource? = null // guarded by frameLock
        var pbTrack: VideoTrack? = null
        @Volatile var screenOn = false
        var screenHigh = false
        var screenTask: ScheduledFuture<*>? = null
        var screenFrameSeq = 0
        @Volatile var micOn = false
        var micThread: Thread? = null
        var audioSeq = 0
        var rfId = ""
        var rfName = ""
        var rfParts: Array<ByteArray?>? = null
        var rfGot = 0
        val tasks = ArrayList<ScheduledFuture<*>?>()
    }

    /** Only touched on the worker thread. */
    private val sessions = LinkedHashMap<String, Session>()

    private fun live(s: Session) = sessions[s.sid] === s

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
     * viewer that finds nobody answering can say why instead of just "no answer". Sealed once
     * per allowed key, since each phone can only open its own.
     */
    private fun publishPresence(on: Boolean) {
        val m = JSONObject().put("v", V).put("t", "presence").put("on", on).put("ts", System.currentTimeMillis())
        if (!on) m.put("next", CctvPrefs.nextWindowStartMs(app))
        m.put("name", CctvPrefs.camLabel(app).ifBlank { "FlipGuard" })
        keyring().forEach { publish(m, it.key) }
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
                sessions.values.toList().forEach { closeSession(it, null) }
                disposeFactory()
            }
            worker.shutdown()
        } catch (_: Exception) {
        }
        net.shutdown()
        screenPool.shutdownNow()
        watchingNow = emptyList()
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
        // Whose key opens it says who it is; nobody's key → not allowed (or removed).
        var viewer: Viewer? = null
        var m: JSONObject? = null
        for (v in keyring()) {
            if (v.key.isEmpty()) continue
            m = LiveCrypto.open(v.key, body)
            if (m != null) {
                viewer = v
                break
            }
        }
        if (m == null || viewer == null) return
        val sid = m.optString("sid")
        if (sid.isEmpty() || sid.length > 64) return
        // Replayed old offers are useless anyway, but don't even start on them.
        if (abs(System.currentTimeMillis() - m.optLong("ts")) > 10 * 60_000L) return
        when (m.optString("t")) {
            "offer" -> {
                synchronized(seen) {
                    if (!seen.add(sid)) return
                    while (seen.size > 80) seen.remove(seen.iterator().next())
                }
                val sdp = m.optString("sdp")
                val dev = m.optString("dev").take(40)
                // A page coming back after a drop names its old session: free that place first.
                val prev = m.optString("prev")
                val v = viewer
                post {
                    sessions[prev]?.takeIf { it.viewer.id == v.id }?.let { closeSession(it, null) }
                    onOffer(sid, sdp, v, dev)
                }
            }
            "bye" -> post { sessions[sid]?.let { closeSession(it, null) } }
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

    /** Phone → viewer messages go to the "<topic>r" topic, sealed with that viewer's key. */
    private fun publish(obj: JSONObject, key: String) {
        val body = try {
            LiveCrypto.seal(key, obj)
        } catch (_: Exception) {
            return
        }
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
    }

    // ───────────────────────── WebRTC session ─────────────────────────

    // Above the point where recording drops to 480p, below the point where it pauses.
    private fun hotLimit() = CctvPrefs.thermalLimit(app) + 1.5f

    private fun onOffer(sid: String, sdp: String, viewer: Viewer, dev: String) {
        if (!running || sdp.isEmpty()) return
        val who = if (viewer.id == LINK_ID) "لينك البث" + (if (dev.isNotBlank()) " ($dev)" else "") else viewer.name
        val temp = host.temperatureC()
        if (temp >= hotLimit()) {
            publish(
                msg("busy", sid).put("hot", true).put("msg", "الموبايل سخن (${"%.0f".format(temp)}°C). البث هيرجع لما يبرد."),
                viewer.key
            )
            return
        }
        if (sessions.size >= MAX_VIEWERS) {
            // A viewer that never connected (or dropped) makes room first.
            val stale = sessions.values.firstOrNull { !it.connected }
            if (stale != null) {
                closeSession(stale, null)
            } else {
                val names = sessions.values.joinToString("، ") { it.who }
                publish(msg("busy", sid).put("full", true).put("msg", "فيه $MAX_VIEWERS بيتفرجوا دلوقتي ($names). جرّب كمان شوية."), viewer.key)
                return
            }
        }
        android.util.Log.i("FlipGuard", "live: offer from $who (${sessions.size} watching)")
        if (!ensureFactory()) {
            publish(msg("busy", sid).put("msg", "البث المباشر مش شغال على الموبايل ده"), viewer.key)
            return
        }
        idleRelease?.cancel(false)
        val pc = factory?.createPeerConnection(rtcConfig(), observerFor(sid)) ?: run {
            publish(msg("busy", sid).put("msg", "تعذر بدء البث، جرّب تاني"), viewer.key)
            return
        }
        val s = Session(sid, pc, viewer, who)
        sessions[sid] = s
        // A viewer that never manages to connect must not hold a place forever.
        s.tasks += later({ if (live(s) && !s.connected) closeSession(s, null) }, 45, TimeUnit.SECONDS)
        pc.setRemoteDescription(
            sdpObs(onSet = { post { if (live(s)) onRemoteSet(s) } }, onFail = { fail(s, it) }),
            SessionDescription(SessionDescription.Type.OFFER, sdp)
        )
    }

    /** The capture mode changed: send the picture / the sound to the viewers or stop it. */
    fun refreshTracks() = post {
        val mode = CctvPrefs.captureMode(app)
        for (s in sessions.values) {
            for (t in s.pc.transceivers) {
                try {
                    when (t.mediaType) {
                        MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO -> t.sender.setTrack(if (mode == "audio") null else videoTrack, false)
                        MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO ->
                            if (t.direction == RtpTransceiver.RtpTransceiverDirection.SEND_RECV) {
                                t.sender.setTrack(if (mode == "video" || !CctvPrefs.liveAudio(app)) null else micTrack, false)
                            }
                        else -> {}
                    }
                } catch (_: Exception) {
                }
            }
            tick(s)
        }
    }

    private fun onRemoteSet(s: Session) {
        if (standbyOnly) {
            for (t in s.pc.transceivers) {
                try {
                    t.setDirection(RtpTransceiver.RtpTransceiverDirection.INACTIVE)
                } catch (_: Exception) {
                }
            }
        } else {
            val mode = CctvPrefs.captureMode(app)
            // The audio line is always negotiated both ways (talk-back), so the sound can be
            // switched on later without a new connection; only the track is left out.
            val withMic = CctvPrefs.liveAudio(app)
            for (t in s.pc.transceivers) {
                when (t.mediaType) {
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO -> {
                        t.sender.setTrack(if (mode == "audio") null else videoTrack, false)
                        t.sender.setStreams(listOf("fg"))
                        t.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)
                    }
                    MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO -> {
                        if (withMic && micTrack != null) {
                            t.sender.setTrack(if (mode == "video") null else micTrack, false)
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
        }
        s.pc.createAnswer(
            sdpObs(onCreate = { desc ->
                post {
                    if (!live(s)) return@post
                    s.pc.setLocalDescription(
                        sdpObs(onSet = {
                            post {
                                if (!live(s)) return@post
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
        if (!live(s) || s.answerSent) return
        val sdp = s.pc.localDescription?.description ?: return
        s.answerSent = true
        val m = msg("answer", s.sid).put("sdp", sdp)
        // The viewer keeps the relay (24-hour credentials) for its next connection, so both sides can use it.
        val ice = try { TurnCreds.iceJson(app) } catch (_: Exception) { null }
        if (ice != null && ice.length() > 0) m.put("ice", ice).put("iceExp", TurnCreds.expiresAt(app))
        publish(m, s.viewer.key)
    }

    private fun videoSender(s: Session) =
        s.pc.transceivers.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }?.sender

    /** Bitrate/frame-rate caps: plenty for watching a shop, light on data, battery and heat. */
    private fun applyEncoding(s: Session) {
        val saver = CctvPrefs.liveSaver(app)
        frameIntervalNs = if (saver) 100_000_000L else 66_000_000L
        val sender = videoSender(s) ?: return
        try {
            val p = sender.parameters
            p.encodings.firstOrNull()?.let { e ->
                e.maxBitrateBps = if (saver) 220_000 else 550_000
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
            if (!live(s)) return@post
            if (!s.answerSent) publish(msg("busy", s.sid).put("msg", "تعذر الاتصال بالكاميرا، جرّب تاني"), s.viewer.key)
            closeSession(s, null)
        }
    }

    private fun updateWatching() {
        val ids = sessions.values.filter { it.connected }.map { it.viewer.id }
        watchingNow = ids
        val now = ids.isNotEmpty()
        if (now != streaming) {
            streaming = now
            host.onViewerChanged(now)
        }
    }

    private fun onState(sid: String, st: PeerConnection.PeerConnectionState?) {
        val s = sessions[sid] ?: return
        when (st) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                if (s.connected) return
                s.connected = true
                s.connectedAt = System.currentTimeMillis()
                android.util.Log.i("FlipGuard", "live: ${s.who} connected (${sessions.values.count { it.connected }} watching)")
                updateWatching()
                host.onViewerJoined(s.who)
                // Someone who watches may want the phone to speak: have the ready-made phrases ready.
                GeminiVoice.prewarm(app)
                if (s.viewer.id != LINK_ID) io { CctvPrefs.touchViewer(app, s.viewer.id) }
                val max = CctvPrefs.liveMaxMs(app)
                s.tasks += later({
                    if (!live(s)) return@later
                    // The page reconnects by itself ("again"): a short blip, then a fresh session.
                    sendDc(s, JSONObject().put("type", "end").put("again", true).put("msg", "بيجدد الاتصال..."))
                    s.tasks += later({ if (live(s)) closeSession(s, null) }, 1, TimeUnit.SECONDS)
                }, max, TimeUnit.MILLISECONDS)
                s.tasks += try {
                    worker.scheduleWithFixedDelay({ if (live(s)) tick(s) }, 1, 5, TimeUnit.SECONDS)
                } catch (_: Exception) {
                    null
                }
            }
            PeerConnection.PeerConnectionState.DISCONNECTED -> {
                // Brief network hiccups recover on their own; give it a few seconds.
                s.tasks += later({
                    if (live(s) && s.pc.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) {
                        closeSession(s, null)
                    }
                }, 10, TimeUnit.SECONDS)
            }
            PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> closeSession(s, null)
            else -> {}
        }
    }

    /** Every 5 s: status to the viewer, heat and permission checks, a stuck talk button is let go. */
    private fun tick(s: Session) {
        val now = System.currentTimeMillis()
        // Removed from the allowed phones (or the public link was changed): stop right away.
        if (keyring().none { it.id == s.viewer.id && it.key == s.viewer.key }) {
            sendDc(s, JSONObject().put("type", "end").put("revoked", true).put("msg", "صاحب الكاميرا شال الإذن من الموبايل ده."))
            s.tasks += later({ if (live(s)) closeSession(s, null) }, 1, TimeUnit.SECONDS)
            return
        }
        val temp = host.temperatureC()
        if (temp >= hotLimit()) {
            sendDc(s, JSONObject().put("type", "end").put("hot", true).put("msg", "البث وقف عشان الموبايل سخن (${"%.0f".format(temp)}°C). التسجيل مكمّل عادي، والبث هيرجع لوحده لما يبرد."))
            s.tasks += later({ if (live(s)) closeSession(s, null) }, 1, TimeUnit.SECONDS)
            return
        }
        if (s.pttHeld && now - s.pttSince > 90_000L) releasePtt(s)
        val st = try {
            host.status()
        } catch (_: Exception) {
            JSONObject()
        }
        st.put("type", "status")
        st.put("talk", CctvPrefs.allowTalk(app))
        st.put("flash", CctvPrefs.allowFlash(app))
        st.put("mic", CctvPrefs.liveAudio(app) && CctvPrefs.captureMode(app) != "video")
        st.put("mode", CctvPrefs.captureMode(app))
        st.put("armed", CctvPrefs.alertsArmed(app))
        st.put("recQ", SurveillanceForegroundService.currentEffectiveQuality)
        st.put("fhdBoostSec", SurveillanceForegroundService.boostRemainingSec())
        // What this camera version can do, so a newer viewer page only shows working buttons.
        st.put("feat", "siren,say,clips,viewers,again,cam,hqsnap,speed16,lightfx,vol,gvoice,vclip,screen,rmt")
        st.put("screenReady", FlipRemoteAccessibility.instance != null)
        st.put("standby", standbyOnly)
        st.put("siren", ShopSpeaker.sirenOn)
        val (vol, volMax) = ShopSpeaker.talkLevel(app)
        st.put("vol", vol).put("volMax", volMax)
        st.put("voice", if (GeminiClient.key(app).isNotEmpty()) "gemini" else "phone")
        st.put("me", s.who)
        st.put("viewers", JSONArray(sessions.values.filter { it.connected }.map { it.who }))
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
                if (!live(s)) return@post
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
        val s = sessions[sid] ?: run {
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
                    if (!live(s)) return@post
                    if (state == DataChannel.State.OPEN) tick(s)
                    else if (state == DataChannel.State.CLOSED) closeSession(s, null)
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (buffer.binary) {
                    val rem = buffer.data.remaining()
                    if (rem > 40_000) return
                    val raw = ByteArray(rem).also { buffer.data.get(it) }
                    if (raw.size > 3 && raw[0] == 'r'.code.toByte() && raw[1] == 'f'.code.toByte() && raw[2] == ':'.code.toByte()) {
                        post { if (live(s)) onRemoteFilePiece(s, raw) }
                        return
                    }
                    if (rem > 17_000) return
                    post { if (live(s)) onVoicePiece(s, raw) }
                    return
                }
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                if (bytes.size > 4096) return
                val text = String(bytes, Charsets.UTF_8)
                post { if (live(s)) onControl(s, text) }
            }
        })
    }

    private fun note(text: String) = JSONObject().put("type", "note").put("msg", text)

    /**
     * A full-quality photo from the camera itself (not a frame of the stream), sent in pieces
     * over the data channel: {type:'photo', id, i, n, d} with d = a slice of the base64 JPEG.
     */
    private fun sendPhoto(s: Session) {
        if (s.photoBusy) return
        s.photoBusy = true
        io {
            val jpeg = try {
                host.snapshot()
            } catch (_: Exception) {
                null
            }
            post {
                s.photoBusy = false
                if (!live(s)) return@post
                if (jpeg == null) {
                    sendDc(s, JSONObject().put("type", "photo").put("err", "الكاميرا ما صوّرتش دلوقتي، جرّب تاني"))
                    return@post
                }
                val b64 = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
                val piece = 32_000
                val n = (b64.length + piece - 1) / piece
                val id = System.currentTimeMillis()
                for (i in 0 until n) {
                    sendDc(
                        s,
                        JSONObject().put("type", "photo").put("id", id).put("i", i).put("n", n)
                            .put("d", b64.substring(i * piece, minOf(b64.length, (i + 1) * piece)))
                    )
                }
                android.util.Log.i("FlipGuard", "live: full photo sent to ${s.who} (${jpeg.size / 1024} KB)")
            }
        }
    }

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
                    val ok = host.setLight(if (on) "on" else "off")
                    post {
                        if (live(s)) {
                            sendDc(s, note(if (!ok) "الكاميرا مش جاهزة للفلاش" else if (on) "💡 النور شغال" else "⚫ النور اتطفى"))
                            tick(s)
                        }
                    }
                }
            }
            "dash" -> sendDash(s)
            // Sound only / picture only / both, from the watching phone.
            "mode:audio", "mode:video", "mode:av" -> {
                val mode = text.substringAfter(':')
                io {
                    CctvPrefs.saveConfig(app, mapOf("captureMode" to mode))
                    post {
                        if (live(s)) {
                            sendDc(s, note("الوضع: ${CctvPrefs.captureModeLabel(mode)}"))
                            tick(s)
                        }
                    }
                }
            }
            "arm:1", "arm:0" -> {
                val on = text.endsWith("1")
                io {
                    host.setArmed(on)
                    post {
                        if (live(s)) {
                            sendDc(s, note(if (on) "🛡️ الإنذارات اشتغلت" else "🙋 الإنذارات اتقفلت (إنت موجود)"))
                            tick(s)
                        }
                    }
                }
            }
            "bye" -> closeSession(s, null)
            "siren" -> {
                if (!CctvPrefs.allowTalk(app)) {
                    sendDc(s, note("الصوت من بعيد مقفول من إعدادات التطبيق"))
                    return
                }
                ShopSpeaker.siren(app, 15)
                DailyStats.event(app, "🚨", "الصفارة اشتغلت من البث (${s.who})")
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
                post { if (live(s)) sendDc(s, JSONObject().put("type", "clips").put("items", items)) }
            }
            "pb:stop" -> {
                stopPlayback(s)
                sendDc(s, JSONObject().put("type", "pb").put("on", false))
            }
            "pb:pause" -> s.player?.pause(true)
            "pb:play" -> s.player?.pause(false)
            // ── v2.4: the camera itself ──
            "lens:front", "lens:back" -> {
                val front = text.endsWith("front")
                if (host.setFront(front)) {
                    sendDc(s, note(if (front) "🔄 بيقلب للكاميرا الأمامية... ثواني" else "🔄 بيقلب للكاميرا الخلفية... ثواني"))
                } else {
                    sendDc(s, note("الكاميرا مش جاهزة دلوقتي"))
                }
            }
            "cam:save" -> io {
                val ok = host.saveCamera()
                post {
                    if (live(s)) {
                        sendDc(s, note(if (ok) "📌 اتحفظ: الكاميرا هتفضل كده على طول" else "ما قدرتش أحفظ دلوقتي"))
                        tick(s)
                    }
                }
            }
            "autolight:1", "autolight:0" -> {
                val on = text.endsWith("1")
                if (on && !CctvPrefs.allowFlash(app)) {
                    sendDc(s, note("الفلاش من بعيد مقفول من إعدادات التطبيق"))
                    return
                }
                host.setAutoLight(on)
                sendDc(s, note(if (on) "🌙 النور هيشتغل لوحده في الضلمة (وإنت بتتفرج أو لما حاجة تتحرك)" else "النور التلقائي اتقفل"))
                s.tasks += later({ if (live(s)) tick(s) }, 2, TimeUnit.SECONDS)
            }
            "snap:hq" -> sendPhoto(s)
            // ── v2.5: the camera phone's loudness (bell, voice, talk) ──
            "vol:up", "vol:down", "vol:max" -> {
                val (cur, max) = ShopSpeaker.talkLevel(app)
                val want = when (text) {
                    "vol:up" -> cur + 1
                    "vol:down" -> cur - 1
                    else -> max
                }
                val now = ShopSpeaker.setTalkLevel(app, want)
                sendDc(s, note("🔊 الصوت هناك: $now من $max"))
                tick(s)
            }
            else -> when {
                text.startsWith("light:") -> {
                    val mode = text.removePrefix("light:")
                    if (mode !in LIGHT_NOTES) return
                    if (mode != "off" && !CctvPrefs.allowFlash(app)) {
                        sendDc(s, note("الفلاش من بعيد مقفول من إعدادات التطبيق"))
                        return
                    }
                    // "hold" repeats every ~0.4 s while the button is pressed: no note each time.
                    val quiet = mode == "hold" && s.lastLight == "hold"
                    s.lastLight = mode
                    io {
                        val ok = host.setLight(mode)
                        post {
                            if (!live(s)) return@post
                            if (!ok) sendDc(s, note(if (mode == "off") "الكاميرا مش جاهزة" else "الكاميرا دي مالهاش فلاش (الأمامية؟) أو مش جاهزة"))
                            else if (!quiet) {
                                val half = mode != "off" && try { host.status().optBoolean("halfOpen") } catch (_: Exception) { false }
                                sendDc(s, note(if (half) "⚠️ الفليب مش مفتوح على الآخر، وسامسونج مش بتشغّل الفلاش غير وهو مفتوح خالص. افتحه على الآخر والنور هيشتغل" else LIGHT_NOTES.getValue(mode)))
                            }
                            if (!quiet) tick(s)
                        }
                    }
                }
                text.startsWith("qual:") -> {
                    val sub = text.removePrefix("qual:").trim()
                    if (sub.startsWith("boost:")) {
                        val mins = sub.removePrefix("boost:").toIntOrNull() ?: 0
                        val set = SurveillanceForegroundService.setTimedFhdBoost(app, mins)
                        sendDc(s, note(if (set > 0) "🎬 اتشغّل 1080p مؤقت لمدة $set دقيقة" else "🎥 رجع للجودة الأساسية"))
                    } else if (sub in listOf("SD", "HD", "FHD")) {
                        SurveillanceForegroundService.setTimedFhdBoost(app, 0)
                        SurveillanceForegroundService.setRemoteQuality(app, sub, lock = (sub == "FHD"))
                        val lbl = when (sub) { "FHD" -> "1080p"; "SD" -> "480p"; else -> "720p" }
                        sendDc(s, note("🎬 اتغيّرت الجودة إلى $lbl"))
                    }
                    s.tasks += later({ if (live(s)) tick(s) }, 600, TimeUnit.MILLISECONDS)
                }
                text.startsWith("zoom:") -> {
                    val z = text.removePrefix("zoom:").toFloatOrNull() ?: return
                    if (!z.isFinite()) return
                    host.setZoom(z.coerceIn(0.5f, 20f))
                    s.tasks += later({ if (live(s)) tick(s) }, 700, TimeUnit.MILLISECONDS)
                }
                text.startsWith("say:") -> {
                    val words = text.removePrefix("say:").trim().take(200)
                    if (words.isEmpty()) return
                    if (!CctvPrefs.allowTalk(app)) {
                        sendDc(s, note("الصوت من بعيد مقفول من إعدادات التطبيق"))
                        return
                    }
                    val ready = GeminiVoice.isCached(app, words) || GeminiClient.key(app).isEmpty()
                    ShopSpeaker.say(app, words) { why ->
                        post {
                            if (!live(s)) return@post
                            sendDc(s, note(if (why == null) "🗣️ اتقال بصوت Gemini" else "🗣️ اتقال بصوت الموبايل العادي ($why)"))
                        }
                    }
                    sendDc(s, note(if (ready) "🗣️ الموبايل بيقول: $words" else "🗣️ بيجهّز الصوت... ثواني ويتقال"))
                }
                text.startsWith("play:") -> {
                    val parts = text.split(':')
                    val id = parts.getOrNull(1)?.toLongOrNull() ?: return
                    val at = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                    startPlayback(s, id, at)
                }
                text.startsWith("pb:seek:") -> text.removePrefix("pb:seek:").toLongOrNull()?.let { s.player?.seek(it) }
                text.startsWith("pb:speed:") -> text.removePrefix("pb:speed:").toDoubleOrNull()?.let { s.player?.setSpeed(it) }
                text == "screen:1" -> startScreenStream(s, high = false)
                text == "screen:hq" -> startScreenStream(s, high = true)
                text == "screen:0" -> stopScreenStream(s)
                text == "mic:1" -> startMicStream(s)
                text == "mic:0" -> stopMicStream(s)
                text.startsWith("rmt:") -> handleRemoteInput(s, text)
            }
        }
    }

    // ───────────────────────── remote screen, touch & file transfer (v2.7) ─────────────────────────

    private fun startScreenStream(s: Session, high: Boolean) {
        s.screenHigh = high
        if (s.screenOn && s.screenTask != null) return
        val a11y = FlipRemoteAccessibility.instance
        if (a11y == null) {
            sendDc(
                s,
                JSONObject().put("type", "rmt_err")
                    .put("msg", "فعّل 'إمكانية الوصول' لتطبيق FlipGuard على الموبايل البعيد عشان شاشة التحكم تفتح")
            )
            return
        }
        s.screenOn = true
        a11y.navAction("wake")
        s.screenTask?.cancel(false)
        s.screenTask = screenPool.scheduleWithFixedDelay({
            if (!s.screenOn || !live(s)) return@scheduleWithFixedDelay
            val dc = s.dc ?: return@scheduleWithFixedDelay
            try {
                if (dc.state() != DataChannel.State.OPEN) return@scheduleWithFixedDelay
                if (dc.bufferedAmount() > 350_000L) return@scheduleWithFixedDelay
            } catch (_: Exception) {
                return@scheduleWithFixedDelay
            }
            val srv = FlipRemoteAccessibility.instance ?: return@scheduleWithFixedDelay
            val dim = if (s.screenHigh) 720 else 540
            val qual = if (s.screenHigh) 72 else 60
            val frame = srv.captureScreenJpeg(dim, qual) ?: return@scheduleWithFixedDelay
            val fid = ++s.screenFrameSeq
            val chunkSize = 14_000
            val total = ((frame.jpeg.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
            for (i in 0 until total) {
                if (!s.screenOn) break
                val start = i * chunkSize
                val end = minOf(frame.jpeg.size, start + chunkSize)
                val head = "sc:$fid:$i:$total:${frame.width}:${frame.height}\n".toByteArray(Charsets.US_ASCII)
                val pkt = ByteArray(head.size + (end - start))
                System.arraycopy(head, 0, pkt, 0, head.size)
                System.arraycopy(frame.jpeg, start, pkt, head.size, end - start)
                try {
                    dc.send(DataChannel.Buffer(ByteBuffer.wrap(pkt), true))
                } catch (_: Exception) {
                    break
                }
            }
        }, 50L, 400L, TimeUnit.MILLISECONDS)
    }

    private fun stopScreenStream(s: Session) {
        s.screenOn = false
        s.screenTask?.cancel(false)
        s.screenTask = null
    }

    /** The "🎧 مايك مباشر" live-listen button, over the slim DataChannel path (the LAN path has
     *  its own copy of this in LanRemoteServer; this one is what answers when the viewer and this
     *  phone are not on the same network, so the direct TCP socket never connects). */
    private fun startMicStream(s: Session) {
        if (s.micOn) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            sendDc(s, note("⚠️ فعّل إذن المايك على الموبايل التاني"))
            return
        }
        s.micOn = true
        s.micThread = Thread({
            val sr = 16000
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
            var rec: AudioRecord? = null
            try {
                rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                }
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    post { if (live(s)) sendDc(s, note("⚠️ المايك مشغول بتطبيق تاني")) }
                    return@Thread
                }
                rec.startRecording()
                post { if (live(s)) sendDc(s, note("🎧 بدأ الاستماع المباشر بالمايك (بدون كاميرا)")) }
                val pcm = ByteArray(1920) // ~60ms at 16kHz 16-bit mono
                while (s.micOn && live(s)) {
                    val dc = s.dc ?: break
                    if (dc.state() != DataChannel.State.OPEN) break
                    val r = rec.read(pcm, 0, pcm.size)
                    if (r <= 0) { if (r < 0) break else continue }
                    val head = "au:${++s.audioSeq}\n".toByteArray(Charsets.US_ASCII)
                    val pkt = ByteArray(head.size + r)
                    System.arraycopy(head, 0, pkt, 0, head.size)
                    System.arraycopy(pcm, 0, pkt, head.size, r)
                    try {
                        if (dc.bufferedAmount() < 350_000L) dc.send(DataChannel.Buffer(ByteBuffer.wrap(pkt), true))
                    } catch (_: Exception) {
                        break
                    }
                }
            } catch (_: Throwable) {
            } finally {
                s.micOn = false
                try { rec?.stop() } catch (_: Exception) {}
                try { rec?.release() } catch (_: Exception) {}
            }
        }, "fg-rtc-mic").apply { isDaemon = true; start() }
    }

    private fun stopMicStream(s: Session) {
        s.micOn = false
        try { s.micThread?.interrupt() } catch (_: Exception) {}
        s.micThread = null
    }

    private fun handleRemoteInput(s: Session, cmd: String) {
        val a11y = FlipRemoteAccessibility.instance
        if (cmd == "rmt:nav:wake") {
            if (a11y != null) {
                a11y.navAction("wake")
            } else {
                try {
                    val pm = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                    @Suppress("DEPRECATION")
                    pm.newWakeLock(
                        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "FlipGuard:Wake"
                    ).acquire(8_000L)
                } catch (_: Exception) {
                }
            }
            return
        }
        if (a11y == null) {
            sendDc(s, JSONObject().put("type", "rmt_err").put("msg", "فعّل إمكانية الوصول لتطبيق FlipGuard على الموبايل ده"))
            return
        }
        io {
            val parts = cmd.split(':')
            when (parts.getOrNull(1)) {
                "tap" -> {
                    val x = parts.getOrNull(2)?.toFloatOrNull() ?: return@io
                    val y = parts.getOrNull(3)?.toFloatOrNull() ?: return@io
                    a11y.tapNorm(x, y)
                }
                "swipe" -> {
                    val x1 = parts.getOrNull(2)?.toFloatOrNull() ?: return@io
                    val y1 = parts.getOrNull(3)?.toFloatOrNull() ?: return@io
                    val x2 = parts.getOrNull(4)?.toFloatOrNull() ?: return@io
                    val y2 = parts.getOrNull(5)?.toFloatOrNull() ?: return@io
                    val dur = parts.getOrNull(6)?.toLongOrNull() ?: 260L
                    a11y.swipeNorm(x1, y1, x2, y2, dur)
                }
                "nav" -> a11y.navAction(parts.getOrNull(2) ?: "")
                "text" -> {
                    val b64 = cmd.removePrefix("rmt:text:")
                    val txt = try {
                        String(android.util.Base64.decode(b64, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING), Charsets.UTF_8)
                    } catch (_: Exception) {
                        b64
                    }
                    val ok = a11y.injectText(txt)
                    post { if (live(s)) sendDc(s, note(if (ok) "⌨️ تم إدخال النص" else "📋 اتنسخ النص للحافظة")) }
                }
                "setclip" -> {
                    val b64 = cmd.removePrefix("rmt:setclip:")
                    val txt = try {
                        String(android.util.Base64.decode(b64, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING), Charsets.UTF_8)
                    } catch (_: Exception) {
                        b64
                    }
                    val ok = a11y.setClipboard(txt)
                    post { if (live(s)) sendDc(s, note(if (ok) "📋 تم النسخ إلى حافظة الجهاز" else "⚠️ تعذر النسخ")) }
                }
                "getclip" -> {
                    val pulled = a11y.pullClipboardOrVisibleText()
                    post {
                        if (live(s)) {
                            sendDc(s, JSONObject().put("type", "clip").put("text", pulled))
                        }
                    }
                }
            }
        }
    }

    private fun onRemoteFilePiece(s: Session, raw: ByteArray) {
        val nl = raw.indexOfFirst { it == '\n'.code.toByte() }
        if (nl !in 1..256) return
        val head = String(raw, 0, nl, Charsets.US_ASCII).split(':')
        if (head.size != 5 || head[0] != "rf") return
        val id = head[1].take(16)
        val i = head[2].toIntOrNull() ?: return
        val n = head[3].toIntOrNull() ?: return
        val rawName = try {
            String(android.util.Base64.decode(head[4], android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING), Charsets.UTF_8)
        } catch (_: Exception) {
            "file_${System.currentTimeMillis()}"
        }
        val safeName = rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "file_${System.currentTimeMillis()}" }
        if (n !in 1..2048 || i !in 0 until n) return
        if (s.rfId != id || s.rfParts?.size != n) {
            s.rfId = id
            s.rfName = safeName
            s.rfParts = arrayOfNulls(n)
            s.rfGot = 0
        }
        val parts = s.rfParts ?: return
        if (parts[i] == null) {
            parts[i] = raw.copyOfRange(nl + 1, raw.size)
            s.rfGot++
        }
        if (s.rfGot < n) return
        s.rfParts = null
        s.rfId = ""
        val who = s.who
        io {
            val savedName = saveIncomingFile(safeName, parts)
            post {
                if (!live(s)) return@post
                if (savedName != null) {
                    DailyStats.event(app, "📥", "ملف مستلم ($who): $savedName")
                    sendDc(s, JSONObject().put("type", "rf").put("id", id).put("st", "saved").put("msg", "📥 اتحفظ في Downloads/FlipGuard: $savedName"))
                } else {
                    sendDc(s, JSONObject().put("type", "rf").put("id", id).put("st", "err").put("msg", "❌ تعذر حفظ الملف"))
                }
            }
        }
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
            val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "FlipGuard").apply { mkdirs() }
            val outF = java.io.File(dir, name)
            outF.outputStream().use { out -> parts.forEach { p -> if (p != null) out.write(p) } }
            name
        } catch (_: Exception) {
            try {
                val fallback = java.io.File(app.getExternalFilesDir("Received"), name).apply { parentFile?.mkdirs() }
                fallback.outputStream().use { out -> parts.forEach { p -> if (p != null) out.write(p) } }
                name
            } catch (_: Exception) {
                null
            }
        }
    }

    // ───────────────────────── voice clip (v2.6) ─────────────────────────

    /**
     * A recorded voice message arrives in pieces; it is played only once it is whole, so it
     * sounds clean even when live push-to-talk would break up on a weak connection.
     */
    private fun onVoicePiece(s: Session, raw: ByteArray) {
        val nl = raw.indexOfFirst { it == '\n'.code.toByte() }
        if (nl !in 1..64) return
        val head = String(raw, 0, nl, Charsets.US_ASCII).split(':')
        if (head.size != 5 || head[0] != "vc") return
        val id = head[1].take(16)
        val i = head[2].toIntOrNull() ?: return
        val n = head[3].toIntOrNull() ?: return
        val ext = head[4].takeIf { it in setOf("webm", "ogg", "m4a") } ?: return
        if (n !in 1..64 || i !in 0 until n) return
        fun vc(st: String, msg: String? = null) =
            sendDc(s, JSONObject().put("type", "vc").put("id", id).put("st", st).apply { if (msg != null) put("msg", msg) })
        if (!CctvPrefs.allowTalk(app)) {
            if (i == 0) vc("err", "الصوت من بعيد مقفول من إعدادات التطبيق")
            return
        }
        if (s.vcId != id || s.vcParts?.size != n) {
            s.vcId = id
            s.vcParts = arrayOfNulls(n)
            s.vcGot = 0
        }
        val parts = s.vcParts ?: return
        if (parts[i] == null) {
            parts[i] = raw.copyOfRange(nl + 1, raw.size)
            s.vcGot++
        }
        if (s.vcGot < n) return
        s.vcParts = null
        s.vcId = ""
        val who = s.who
        io {
            val file = try {
                val dir = java.io.File(app.cacheDir, "voice_in").apply { mkdirs() }
                dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }
                java.io.File(dir, "vc_${System.currentTimeMillis()}.$ext").apply {
                    outputStream().use { o -> parts.forEach { p -> o.write(p ?: ByteArray(0)) } }
                }
            } catch (_: Exception) {
                null
            }
            post {
                if (file == null) {
                    if (live(s)) vc("err", "ما قدرتش أحفظ المقطع")
                    return@post
                }
                if (live(s)) vc("got")
                DailyStats.event(app, "🎙️", "مقطع صوتي من البث ($who)")
                ShopSpeaker.playFile(app, file) { ok ->
                    post { if (live(s)) vc(if (ok) "played" else "err", if (ok) null else "الموبايل ما قدرش يشغّل نوع الصوت ده") }
                }
            }
        }
    }

    // ───────────────────────── playback (per viewer) ─────────────────────────

    /**
     * The recording goes into this viewer's stream only: their sender switches to a video
     * source of its own, the others keep the live camera picture.
     */
    private fun startPlayback(s: Session, id: Long, atMs: Long) {
        s.player?.let { p ->
            if (p.clipId == id) {
                p.seek(atMs)
                p.pause(false)
                return
            }
        }
        stopPlayback(s)
        val f = factory ?: return
        val sender = videoSender(s) ?: return
        val src = try {
            f.createVideoSource(false).also { it.capturerObserver.onCapturerStarted(true) }
        } catch (_: Exception) {
            return
        }
        val track = f.createVideoTrack("fgpb${++trackSeq}", src)
        synchronized(frameLock) { s.pbSource = src }
        s.pbTrack = track
        sender.setTrack(track, false)
        val p = ClipPlayer(
            app, id, atMs,
            sink = { img, rot -> pushPlayback(s, img, rot) },
            onState = { st ->
                post {
                    if (live(s) && s.player?.clipId == id) {
                        if (!st.optBoolean("on", true)) stopPlayback(s) // could not open: back to live
                        sendDc(s, st)
                    }
                }
            }
        )
        s.player = p
        p.start()
    }

    private fun stopPlayback(s: Session) {
        val p = s.player ?: return
        s.player = null
        p.stop()
        val src = synchronized(frameLock) {
            val x = s.pbSource
            s.pbSource = null
            x
        }
        try {
            videoSender(s)?.setTrack(videoTrack, false)
        } catch (_: Exception) {
        }
        try {
            s.pbTrack?.dispose()
        } catch (_: Exception) {
        }
        s.pbTrack = null
        try {
            src?.capturerObserver?.onCapturerStopped()
            src?.dispose()
        } catch (_: Exception) {
        }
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

    private fun closeSession(s: Session, reason: String?) {
        if (!live(s)) return
        if (reason != null) sendDc(s, JSONObject().put("type", "end").put("msg", reason))
        sessions.remove(s.sid)
        s.tasks.forEach { it?.cancel(false) }
        stopScreenStream(s)
        stopMicStream(s)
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
        if (s.connected) android.util.Log.i("FlipGuard", "live: ${s.who} left")
        updateWatching()
        // Free the encoder/audio threads if nobody comes back soon.
        if (sessions.isEmpty()) {
            idleRelease?.cancel(false)
            if (running) idleRelease = later({ if (sessions.isEmpty()) disposeFactory() }, 3, TimeUnit.MINUTES)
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
                post { sessions[sid]?.let { sendAnswer(it) } }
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
        ) + TurnCreds.iceServers(app) // relay for mobile data / CGNAT, when set up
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
            if (standbyOnly) {
                val f = PeerConnectionFactory.builder()
                    .createPeerConnectionFactory()
                factory = f
                return true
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

    // ───────────────────────── frames ─────────────────────────

    /** Called on the camera analysis thread for every frame; must not close [image]. */
    fun onFrame(image: ImageProxy) {
        if (!streaming) return
        val now = System.nanoTime()
        if (now - lastFrameNs < frameIntervalNs) return
        lastFrameNs = now
        val p = image.planes
        pushI420(
            { videoSource },
            image.width, image.height, image.imageInfo.rotationDegrees, now,
            arrayOf(p[0].buffer, p[1].buffer, p[2].buffer),
            intArrayOf(p[0].rowStride, p[1].rowStride, p[2].rowStride),
            intArrayOf(p[0].pixelStride, p[1].pixelStride, p[2].pixelStride)
        )
    }

    /** A picture of a recording being played back (decoder thread). Must not close [image]. */
    private fun pushPlayback(s: Session, image: android.media.Image, rotation: Int) {
        val crop = image.cropRect
        val p = image.planes
        if (p.size < 3) return
        pushI420(
            { s.pbSource },
            crop.width(), crop.height(), rotation, System.nanoTime(),
            arrayOf(p[0].buffer, p[1].buffer, p[2].buffer),
            intArrayOf(p[0].rowStride, p[1].rowStride, p[2].rowStride),
            intArrayOf(p[0].pixelStride, p[1].pixelStride, p[2].pixelStride)
        )
    }

    /** [target] is read under the frame lock, so a source being disposed is never fed. */
    private fun pushI420(
        target: () -> VideoSource?, w: Int, h: Int, rotation: Int, tsNs: Long,
        planes: Array<ByteBuffer>, rs: IntArray, ps: IntArray
    ) {
        synchronized(frameLock) {
            val src = target() ?: return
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
