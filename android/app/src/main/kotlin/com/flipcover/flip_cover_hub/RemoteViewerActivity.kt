package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.hypot

/**
 * Full Phone-to-Phone Remote Screen & Control Viewer (v2.7).
 * Connects directly over the existing encrypted WebRTC + ntfy.sh pairing channel, streams
 * the target device screen frames via DataChannel, forwards touches/swipes/buttons/text,
 * and pushes files directly to the remote phone's Downloads/FlipGuard folder.
 */
class RemoteViewerActivity : Activity() {

    companion object {
        private const val NTFY = "https://ntfy.sh"
        private const val REQ_PICK_FILE = 8812

        fun open(ctx: Context, id: String): Boolean {
            val cam = PairingManager.get(ctx, id) ?: return false
            PairingManager.markOpened(ctx, id)
            val url = cam.optString("url")
            val frag = url.substringAfter('#', "")
            val params = frag.split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to Uri.decode(it.substring(i + 1))
            }.toMap()
            val topic = params["t"] ?: return false
            val key = params["k"] ?: return false
            val name = cam.optString("name").ifBlank { params["n"] ?: "FlipGuard" }
            val intent = Intent(ctx, RemoteViewerActivity::class.java)
                .putExtra("id", id)
                .putExtra("topic", topic)
                .putExtra("key", key)
                .putExtra("name", name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            return true
        }
    }

    private var devId = ""
    private var topic = ""
    private var key = ""
    private var devName = "موبايل"
    private val sid = UUID.randomUUID().toString().replace("-", "").take(16)

    private lateinit var statusTv: TextView
    private lateinit var infoTv: TextView
    private lateinit var screenIv: ImageView
    private lateinit var qualityBtn: Button

    private val rtcExec = Executors.newSingleThreadExecutor { r -> Thread(r, "rmt-rtc").apply { isDaemon = true } }
    private val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "rmt-io").apply { isDaemon = true } }

    @Volatile
    private var alive = true
    @Volatile
    private var highQual = false
    @Volatile
    private var answerGot = false
    @Volatile
    private var listenConn: HttpURLConnection? = null

    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var dc: DataChannel? = null

    private var curFrameId = -1
    private var curParts: Array<ByteArray?>? = null
    private var curGot = 0
    @Volatile
    private var lastW = 0
    @Volatile
    private var lastH = 0

    // Touch-to-gesture tracking
    private var downX = 0f
    private var downY = 0f
    private var downMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        devId = intent.getStringExtra("id") ?: ""
        topic = intent.getStringExtra("topic") ?: ""
        key = intent.getStringExtra("key") ?: ""
        devName = intent.getStringExtra("name") ?: "موبايل"
        if (topic.isEmpty() || key.isEmpty()) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#D81B60")
        window.navigationBarColor = Color.parseColor("#FFFFFF")

        buildUi()
        connectRtc()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FFF5F8"))
        }

        // Top bar (Light Pink + My WE Magenta/Purple gradient feel)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(22, 16, 22, 14)
            setBackgroundColor(Color.parseColor("#D81B60"))
        }
        val closeBtn = chipButton("✕", "#AD1457") { finish() }
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 0, 14, 0)
        }
        val titleTv = TextView(this).apply {
            text = "📱 $devName"
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        statusTv = TextView(this).apply {
            text = "⏳ بيتصل بشاشة الموبايل..."
            setTextColor(Color.parseColor("#FCE4EC"))
            textSize = 12f
        }
        infoTv = TextView(this).apply {
            text = ""
            setTextColor(Color.WHITE)
            textSize = 11f
            visibility = View.GONE
        }
        titleBox.addView(titleTv)
        titleBox.addView(statusTv)
        titleBox.addView(infoTv)

        val multiBtn = chipButton("🧱 الكل", "#6A1B9A") {
            MultiRemoteActivity.open(this)
            finish()
        }
        qualityBtn = chipButton("SD", "#880E4F") {
            highQual = !highQual
            qualityBtn.text = if (highQual) "HD" else "SD"
            sendCmd(if (highQual) "screen:hq" else "screen:1")
        }
        val wakeBtn = chipButton("☀️", "#5D8A14") { sendCmd("rmt:nav:wake") }

        topBar.addView(closeBtn)
        topBar.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(multiBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = 8
        })
        topBar.addView(qualityBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = 8
        })
        topBar.addView(wakeBtn)
        root.addView(topBar)

        // Screen surface
        screenIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.parseColor("#140D12"))
            setOnTouchListener { _, ev -> handleScreenTouch(ev) }
        }
        root.addView(screenIv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Bottom control panel (White + Rose Pink + WE / e&)
        val bot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(16, 12, 16, 18)
        }

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val r1Btns = listOf(
            "◀ رجوع" to { sendCmd("rmt:nav:back") },
            "🏠 الرئيسية" to { sendCmd("rmt:nav:home") },
            "❐ التطبيقات" to { sendCmd("rmt:nav:recents") },
            "🔔 الستارة" to { sendCmd("rmt:nav:notifs") },
            "🔒 قفل" to { sendCmd("rmt:nav:lock") }
        )
        r1Btns.forEachIndexed { idx, (label, act) ->
            val b = chipButton(label, "#FCE4EC", 12f, act).apply {
                setTextColor(Color.parseColor("#880E4F"))
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = 8
            }
            row1.addView(b, lp)
        }
        bot.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 0)
        }
        val bText = chipButton("⌨️ نص", "#6A1B9A", 12f) { promptAndSendText() }
        val bPull = chipButton("📋 سحب نص", "#D81B60", 12f) { sendCmd("rmt:getclip") }
        val bFile = chipButton("📤 ملف", "#5D8A14", 12f) { pickFileToSend() }
        val bCam = chipButton("📹 الكاميرا", "#AD1457", 12f) {
            if (devId.isNotEmpty()) ViewerActivity.open(this, devId)
            finish()
        }
        row2.addView(bText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row2.addView(bPull, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 })
        row2.addView(bFile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 })
        row2.addView(bCam, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 })
        bot.addView(row2)

        root.addView(bot)
        setContentView(root)
    }

    private fun chipButton(text: String, bgHex: String, sizeSp: Float = 13f, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = sizeSp
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(16, 12, 16, 12)
            minHeight = 0
            minimumHeight = 0
            setBackgroundColor(Color.parseColor(bgHex))
            setOnClickListener { onClick() }
        }
    }

    private fun handleScreenTouch(ev: MotionEvent): Boolean {
        if (lastW <= 0 || lastH <= 0) return false
        val pt = toNormalized(ev.x, ev.y) ?: return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downMs = ev.eventTime
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dist = hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble())
                val start = toNormalized(downX, downY) ?: pt
                if (dist < 18.0) {
                    sendCmd("rmt:tap:${"%.4f".format(java.util.Locale.US, pt.first)}:${"%.4f".format(java.util.Locale.US, pt.second)}")
                } else {
                    val dur = (ev.eventTime - downMs).coerceIn(90L, 900L)
                    sendCmd(
                        "rmt:swipe:" +
                            "${"%.4f".format(java.util.Locale.US, start.first)}:" +
                            "${"%.4f".format(java.util.Locale.US, start.second)}:" +
                            "${"%.4f".format(java.util.Locale.US, pt.first)}:" +
                            "${"%.4f".format(java.util.Locale.US, pt.second)}:$dur"
                    )
                }
                return true
            }
        }
        return true
    }

    private fun toNormalized(vx: Float, vy: Float): Pair<Float, Float>? {
        val vw = screenIv.width.toFloat()
        val vh = screenIv.height.toFloat()
        if (vw <= 0f || vh <= 0f || lastW <= 0 || lastH <= 0) return null
        val bw = lastW.toFloat()
        val bh = lastH.toFloat()
        val scale = minOf(vw / bw, vh / bh)
        val dispW = bw * scale
        val dispH = bh * scale
        val offX = (vw - dispW) / 2f
        val offY = (vh - dispH) / 2f
        val nx = (vx - offX) / dispW
        val ny = (vy - offY) / dispH
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
        return nx to ny
    }

    private fun promptAndSendText() {
        val et = EditText(this).apply {
            hint = "اكتب النص هنا..."
            setPadding(32, 24, 32, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("⌨️ إرسال نص للموبايل")
            .setView(et)
            .setPositiveButton("إرسال") { _, _ ->
                val txt = et.text?.toString() ?: ""
                if (txt.isNotEmpty()) {
                    val b64 = Base64.encodeToString(txt.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    sendCmd("rmt:text:$b64")
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun pickFileToSend() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_PICK_FILE)
        } catch (_: Exception) {
            Toast.makeText(this, "ما قدرتش أفتح مدير الملفات", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            pushFileOverDc(uri)
        }
    }

    private fun pushFileOverDc(uri: Uri) {
        val chan = dc
        if (chan == null || chan.state() != DataChannel.State.OPEN) {
            Toast.makeText(this, "الاتصال مش مفتوح لسه", Toast.LENGTH_SHORT).show()
            return
        }
        var name = "file_${System.currentTimeMillis()}"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {
        }
        val b64Name = Base64.encodeToString(name.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        setStatus("📤 بيبعت الملف: $name ...")
        ioExec.execute {
            try {
                val all = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@execute
                if (all.size > 24 * 1024 * 1024) {
                    runOnUiThread { Toast.makeText(this, "الملف أكبر من 24 ميجا", Toast.LENGTH_LONG).show() }
                    return@execute
                }
                val chunk = 12_000
                val n = ((all.size + chunk - 1) / chunk).coerceAtLeast(1)
                val fid = UUID.randomUUID().toString().replace("-", "").take(10)
                for (i in 0 until n) {
                    if (!alive) return@execute
                    var spins = 0
                    while (chan.bufferedAmount() > 350_000L && spins++ < 80) {
                        Thread.sleep(25)
                    }
                    val start = i * chunk
                    val end = minOf(all.size, start + chunk)
                    val head = "rf:$fid:$i:$n:$b64Name\n".toByteArray(Charsets.US_ASCII)
                    val pkt = ByteArray(head.size + (end - start))
                    System.arraycopy(head, 0, pkt, 0, head.size)
                    System.arraycopy(all, start, pkt, head.size, end - start)
                    chan.send(DataChannel.Buffer(ByteBuffer.wrap(pkt), true))
                }
                setStatus("📤 اتبعت: $name — بيستنى تأكيد الحفظ...")
            } catch (e: Exception) {
                setStatus("❌ فشل إرسال الملف: ${e.message}")
            }
        }
    }

    private fun connectRtc() {
        rtcExec.execute {
            try {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(applicationContext).createInitializationOptions()
                )
                val f = PeerConnectionFactory.builder().createPeerConnectionFactory()
                factory = f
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
                        when (s) {
                            PeerConnection.PeerConnectionState.CONNECTED -> setStatus("🟢 متصل — تقدر تلمس الشاشة وتتحكم بالكامل")
                            PeerConnection.PeerConnectionState.FAILED -> setStatus("❌ تعذر الاتصال المباشر بالموبايل")
                            PeerConnection.PeerConnectionState.DISCONNECTED -> setStatus("⚠️ الاتصال اتقطع")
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
                    setStatus("❌ فشل تهيئة WebRTC")
                    return@execute
                }
                pc = peer
                peer.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
                )
                peer.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
                )
                val chan = peer.createDataChannel("ctrl", DataChannel.Init().apply { ordered = true })
                dc = chan
                chan.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(p: Long) {}
                    override fun onStateChange() {
                        val st = try { chan.state() } catch (_: Exception) { null }
                        if (st == DataChannel.State.OPEN) {
                            setStatus("🟢 متصل — بيطلب صورة الشاشة...")
                            sendCmd(if (highQual) "screen:hq" else "screen:1")
                        }
                    }

                    override fun onMessage(buf: DataChannel.Buffer) {
                        val rem = buf.data.remaining()
                        val bytes = ByteArray(rem).also { buf.data.get(it) }
                        if (buf.binary) {
                            handleScreenChunk(bytes)
                        } else {
                            handleControlReply(String(bytes, Charsets.UTF_8))
                        }
                    }
                })

                peer.createOffer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        desc ?: return
                        rtcExec.execute {
                            pc?.setLocalDescription(simpleSdp {
                                // Fallback if gathering takes > 2.5s
                                Thread {
                                    Thread.sleep(2500)
                                    sendOfferWhenGathered()
                                }.start()
                            }, desc)
                        }
                    }

                    override fun onSetSuccess() {}
                    override fun onCreateFailure(e: String?) { setStatus("❌ خطأ في تجهيز الاتصال") }
                    override fun onSetFailure(e: String?) {}
                }, MediaConstraints())

                startListenAnswers()
            } catch (e: Exception) {
                setStatus("❌ خطأ: ${e.message}")
            }
        }
    }

    @Volatile
    private var offerSent = false

    private fun sendOfferWhenGathered() {
        if (offerSent || !alive) return
        val sdp = pc?.localDescription?.description ?: return
        offerSent = true
        setStatus("📡 بيبعت طلب الشاشة للموبايل البعيد...")
        ioExec.execute {
            val payload = JSONObject()
                .put("v", "FG1")
                .put("t", "offer")
                .put("sid", sid)
                .put("ts", System.currentTimeMillis())
                .put("dev", PairingManager.deviceName(applicationContext))
                .put("sdp", sdp)
            val body = LiveCrypto.seal(key, payload)
            try {
                val c = URL("$NTFY/$topic").openConnection() as HttpURLConnection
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
                setStatus("❌ تأكد من الإنترنت على الموبايل")
            }
        }
    }

    private fun startListenAnswers() {
        ioExec.execute {
            try {
                val c = URL("$NTFY/${topic}r/json").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 90_000
                c.setRequestProperty("User-Agent", "FlipGuard")
                listenConn = c
                BufferedReader(InputStreamReader(c.inputStream)).use { br ->
                    while (alive) {
                        val line = br.readLine() ?: break
                        val j = try { JSONObject(line) } catch (_: Exception) { continue }
                        if (j.optString("event") != "message") continue
                        val att = j.optJSONObject("attachment")
                        val rawBody = if (att != null) {
                            val u = att.optString("url")
                            if (u.startsWith("$NTFY/")) fetchText(u) ?: continue else continue
                        } else {
                            j.optString("message")
                        }
                        val m = LiveCrypto.open(key, rawBody) ?: continue
                        if (m.optString("sid") != sid) continue
                        when (m.optString("t")) {
                            "answer" -> if (!answerGot) {
                                answerGot = true
                                val sdp = m.optString("sdp")
                                rtcExec.execute {
                                    pc?.setRemoteDescription(simpleSdp {}, SessionDescription(SessionDescription.Type.ANSWER, sdp))
                                }
                            }
                            "busy" -> setStatus(m.optString("msg", "الموبايل مشغول"))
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

    private fun handleScreenChunk(raw: ByteArray) {
        val nl = raw.indexOfFirst { it == '\n'.code.toByte() }
        if (nl !in 1..96) return
        val head = String(raw, 0, nl, Charsets.US_ASCII).split(':')
        if (head.size != 6 || head[0] != "sc") return
        val fid = head[1].toIntOrNull() ?: return
        val i = head[2].toIntOrNull() ?: return
        val n = head[3].toIntOrNull() ?: return
        val w = head[4].toIntOrNull() ?: return
        val h = head[5].toIntOrNull() ?: return
        if (n !in 1..64 || i !in 0 until n) return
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
        val totalBytes = parts.sumOf { it?.size ?: 0 }
        val jpg = ByteArray(totalBytes)
        var off = 0
        for (p in parts) {
            if (p == null) return
            System.arraycopy(p, 0, jpg, off, p.size)
            off += p.size
        }
        val bmp = BitmapFactory.decodeByteArray(jpg, 0, jpg.size) ?: return
        lastW = w
        lastH = h
        runOnUiThread {
            if (!alive) {
                bmp.recycle()
                return@runOnUiThread
            }
            screenIv.setImageBitmap(bmp)
        }
    }

    private fun handleControlReply(text: String) {
        val j = try { JSONObject(text) } catch (_: Exception) { return }
        when (j.optString("type")) {
            "status" -> {
                val bat = j.optInt("battery", -1)
                val temp = j.optDouble("temp", -1.0)
                val ready = j.optBoolean("screenReady", true)
                runOnUiThread {
                    if (bat >= 0) {
                        infoTv.visibility = View.VISIBLE
                        infoTv.text = "🔋 $bat%   🌡️ ${"%.0f".format(temp)}°C" + if (!ready) "   ⚠️ فعّل إمكانية الوصول هناك" else ""
                    }
                }
            }
            "rmt_err" -> setStatus("⚠️ " + j.optString("msg"))
            "note", "rf" -> {
                val msg = j.optString("msg")
                if (msg.isNotEmpty()) {
                    runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
                }
            }
            "clip" -> {
                val txt = j.optString("text", "")
                runOnUiThread {
                    if (txt.isEmpty()) {
                        Toast.makeText(this, "مفيش نص اتنسخ من الشاشة البعيدة", Toast.LENGTH_SHORT).show()
                    } else {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("FlipGuard", txt))
                        Toast.makeText(this, "📋 اتسحب النص واتنسخ لحافظة موبايلك", Toast.LENGTH_LONG).show()
                    }
                }
            }
            "end" -> setStatus(j.optString("msg", "انتهى الاتصال"))
        }
    }

    private fun sendCmd(cmd: String) {
        val chan = dc ?: return
        try {
            if (chan.state() == DataChannel.State.OPEN) {
                chan.send(DataChannel.Buffer(ByteBuffer.wrap(cmd.toByteArray(Charsets.UTF_8)), false))
            }
        } catch (_: Exception) {
        }
    }

    private fun setStatus(msg: String) {
        runOnUiThread { statusTv.text = msg }
    }

    private fun simpleSdp(onSet: () -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription?) {}
        override fun onSetSuccess() { onSet() }
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) {}
    }

    override fun onDestroy() {
        alive = false
        sendCmd("screen:0")
        sendCmd("bye")
        try { listenConn?.disconnect() } catch (_: Exception) {}
        rtcExec.execute {
            try { dc?.close(); dc?.dispose() } catch (_: Exception) {}
            try { pc?.dispose() } catch (_: Exception) {}
            try { factory?.dispose() } catch (_: Exception) {}
        }
        ioExec.shutdownNow()
        rtcExec.shutdown()
        super.onDestroy()
    }
}
