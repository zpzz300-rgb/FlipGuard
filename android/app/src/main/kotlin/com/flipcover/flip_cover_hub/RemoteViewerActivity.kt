package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.hypot

/**
 * Full Phone-to-Phone Remote Screen, Audio-Only Monitor, Timed Clips, Silent Snapshots & Gemini AI Viewer (v2.9.0).
 */
class RemoteViewerActivity : Activity() {

    companion object {
        private const val REQ_PICK_FILE = 8812

        fun open(ctx: Context, id: String, audioOnly: Boolean = false): Boolean {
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
            val name = cam.optString("name").ifBlank { params["n"] ?: "موبايل" }
            val lanIp = cam.optString("lanIp", "")
            val intent = Intent(ctx, RemoteViewerActivity::class.java)
                .putExtra("id", id)
                .putExtra("topic", topic)
                .putExtra("key", key)
                .putExtra("name", name)
                .putExtra("lanIp", lanIp)
                .putExtra("audioOnly", audioOnly)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            return true
        }
    }

    private var devId = ""
    private var devName = "موبايل"
    private lateinit var titleTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var infoTv: TextView
    private lateinit var screenIv: ImageView
    private lateinit var audioCard: LinearLayout
    private lateinit var qualityBtn: Button
    private lateinit var modeBtn: Button
    private lateinit var boostBtn: Button
    private lateinit var talkBtn: Button
    private lateinit var listenBtn: Button
    private lateinit var botBar: LinearLayout
    private lateinit var dockPill: Button
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var panelAutoCollapse: Runnable? = null
    private var delayedSnapRunnable: Runnable? = null
    private var botCollapsed = false
    private var client: RemoteSessionClient? = null
    private val aiExec = Executors.newSingleThreadExecutor { r -> Thread(r, "rmt-ai").apply { isDaemon = true } }

    @Volatile private var alive = true
    @Volatile private var highQual = false
    @Volatile private var audioOnlyMode = false
    @Volatile private var micListenOn = false
    @Volatile private var boostOn = false
    @Volatile private var talkOn = false
    @Volatile private var lastW = 0
    @Volatile private var lastH = 0
    private var downX = 0f
    private var downY = 0f
    private var downMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        devId = intent.getStringExtra("id") ?: ""
        val topic = intent.getStringExtra("topic") ?: ""
        val key = intent.getStringExtra("key") ?: ""
        devName = intent.getStringExtra("name") ?: "موبايل"
        val lanIp = intent.getStringExtra("lanIp")
        audioOnlyMode = intent.getBooleanExtra("audioOnly", false)
        micListenOn = audioOnlyMode
        if (topic.isEmpty() || key.isEmpty()) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#D81B60")
        window.navigationBarColor = Color.parseColor("#FFFFFF")

        buildUi()

        client = RemoteSessionClient(
            applicationContext, devId, topic, key, lanIp, null,
            object : RemoteSessionClient.Listener {
                override fun onStatus(msg: String) = runOnUiThread { statusTv.text = msg }
                override fun onNameResolved(name: String) = runOnUiThread {
                    devName = name
                    titleTv.text = "📱 $name"
                }
                override fun onFrame(bmp: Bitmap, width: Int, height: Int) {
                    lastW = width
                    lastH = height
                    runOnUiThread {
                        if (alive && !audioOnlyMode) screenIv.setImageBitmap(bmp) else bmp.recycle()
                    }
                }

                override fun onTelemetry(battery: Int, temp: Double, screenReady: Boolean) = runOnUiThread {
                    infoTv.visibility = View.VISIBLE
                    infoTv.text = "🔋 $battery%   🌡️ ${"%.0f".format(temp)}°C" + if (!screenReady) "   ⚠️ فعّل إمكانية الوصول هناك" else ""
                }

                override fun onToast(msg: String) = runOnUiThread {
                    Toast.makeText(this@RemoteViewerActivity, msg, Toast.LENGTH_SHORT).show()
                }

                override fun onClipboard(text: String) = runOnUiThread {
                    if (text.isEmpty()) {
                        Toast.makeText(this@RemoteViewerActivity, "مفيش نص اتنسخ من الشاشة البعيدة", Toast.LENGTH_SHORT).show()
                    } else {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("FlipGuard", text))
                        Toast.makeText(this@RemoteViewerActivity, "📋 اتسحب النص واتنسخ لحافظة موبايلك", Toast.LENGTH_LONG).show()
                    }
                }

                override fun onMediaReceived(path: String, kind: String, name: String) = runOnUiThread {
                    if (alive) showReceivedMediaDialog(path, kind, name)
                }
            },
            initialAudioOnly = audioOnlyMode
        ).also { it.start() }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.parseColor("#FFF5F8"))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18, 14, 18, 12)
            setBackgroundColor(Color.parseColor("#D81B60"))
        }
        val closeBtn = chipButton("✕", "#AD1457") { finish() }
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 0, 10, 0)
        }
        titleTv = TextView(this).apply {
            text = "📱 $devName"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        statusTv = TextView(this).apply {
            text = if (audioOnlyMode) "🎧 يتصل بالمايك بدون كاميرا..." else "⏳ بيتصل بشاشة الموبايل..."
            setTextColor(Color.parseColor("#FCE4EC"))
            textSize = 11f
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

        modeBtn = chipButton(if (audioOnlyMode) "📱 شاشة" else "🎧 صوت", "#6A1B9A", 12f) { toggleAudioOnlyMode() }
        val multiBtn = chipButton("🧱", "#4A148C", 12f) {
            MultiRemoteActivity.open(this)
            finish()
        }
        qualityBtn = chipButton("SD", "#880E4F", 12f) {
            highQual = !highQual
            qualityBtn.text = if (highQual) "HD" else "SD"
            client?.setHighQuality(highQual)
        }
        val wakeBtn = chipButton("☀️", "#5D8A14", 12f) { client?.sendCmd("rmt:nav:wake") }
        dockPill = chipButton("🎛️ طي", "#263042", 11f) { toggleBotPanel(!botCollapsed) }

        topBar.addView(closeBtn)
        topBar.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(dockPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        topBar.addView(modeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        topBar.addView(multiBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        topBar.addView(qualityBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        topBar.addView(wakeBtn)
        root.addView(topBar)

        val stage = FrameLayout(this)
        screenIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.parseColor("#140D12"))
            setOnTouchListener { _, ev -> handleScreenTouch(ev) }
            visibility = if (audioOnlyMode) View.GONE else View.VISIBLE
        }
        stage.addView(screenIv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        audioCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
            setBackgroundColor(Color.parseColor("#FFF5F8"))
            visibility = if (audioOnlyMode) View.VISIBLE else View.GONE
        }
        val audioTitle = TextView(this).apply {
            text = "🎧 استماع مباشر بالمايك (بدون كاميرا)"
            textSize = 20f
            setTextColor(Color.parseColor("#880E4F"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val audioSub = TextView(this).apply {
            text = "بيبعت صوت المحيط مباشرة على الواي فاي بأقل استهلاك بطارية وباقة — تقدر كمان تتكلم أو تسجل ٢٠ث / دقيقة أو تاخد لقطة فورية."
            textSize = 13f
            setTextColor(Color.parseColor("#5C4B51"))
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 28)
        }
        boostBtn = chipButton("🔊 تضخيم الصوت: عادي", "#AD1457", 14f) {
            boostOn = !boostOn
            client?.setAudioBoost(boostOn)
            boostBtn.text = if (boostOn) "🔊 تضخيم الصوت: عالي (2.4x)" else "🔊 تضخيم الصوت: عادي"
        }
        talkBtn = chipButton("🎙️ ميكروفون متبادل: مقفول", "#6A1B9A", 14f) {
            talkOn = !talkOn
            client?.setTalkEnabled(talkOn)
            talkBtn.text = if (talkOn) "🔴 الميكروفون مفتوح (تحدث الآن)" else "🎙️ ميكروفون متبادل: مقفول"
        }
        val quickMediaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 0)
        }
        val b20 = chipButton("⏱️ سجل 20ث", "#D81B60", 13f) { client?.sendCmd("rmt:rec_audio:20") }
        val b60 = chipButton("⏱️ سجل 1د", "#880E4F", 13f) { client?.sendCmd("rmt:rec_audio:60") }
        val bSnapAudio = chipButton("📸 لقطة صامتة", "#5D8A14", 13f) { client?.sendCmd("rmt:snap_cam") }
        quickMediaRow.addView(b20)
        quickMediaRow.addView(b60, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 10 })
        quickMediaRow.addView(bSnapAudio, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 10 })

        audioCard.addView(audioTitle)
        audioCard.addView(audioSub)
        audioCard.addView(boostBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        audioCard.addView(talkBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 14 })
        audioCard.addView(quickMediaRow)
        stage.addView(audioCard, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        botBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(14, 10, 14, 16)
        }
        val bot = botBar
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val r1Btns = listOf(
            "◀ رجوع" to { client?.sendCmd("rmt:nav:back"); Unit },
            "🏠 الرئيسية" to { client?.sendCmd("rmt:nav:home"); Unit },
            "❐ التطبيقات" to { client?.sendCmd("rmt:nav:recents"); Unit },
            "🔔 الستارة" to { client?.sendCmd("rmt:nav:notifs"); Unit },
            "🔒 قفل" to { client?.sendCmd("rmt:nav:lock"); Unit }
        )
        r1Btns.forEachIndexed { idx, (label, act) ->
            val b = chipButton(label, "#FCE4EC", 11.5f, act).apply { setTextColor(Color.parseColor("#880E4F")) }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (idx > 0) marginStart = 6 }
            row1.addView(b, lp)
        }
        bot.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 0)
        }
        val bText = chipButton("⌨️ نص", "#6A1B9A", 11.5f) { promptAndSendText() }
        val bPull = chipButton("📋 سحب نص", "#D81B60", 11.5f) { client?.sendCmd("rmt:getclip") }
        val bFile = chipButton("📤 ملف", "#5D8A14", 11.5f) { pickFileToSend() }
        val bCam = chipButton("📹 الكاميرا", "#AD1457", 11.5f) {
            if (devId.isNotEmpty()) ViewerActivity.open(this, devId)
            finish()
        }
        row2.addView(bText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row2.addView(bPull, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 6 })
        row2.addView(bFile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 6 })
        row2.addView(bCam, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 6 })
        bot.addView(row2)

        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 0)
        }
        listenBtn = chipButton(if (micListenOn) "🎧 صوت: شغال" else "🎧 اسمع مايك", "#880E4F", 11.5f) {
            micListenOn = !micListenOn
            client?.setMicListen(micListenOn)
            listenBtn.text = if (micListenOn) "🎧 صوت: شغال" else "🎧 اسمع مايك"
        }
        val bRec20 = chipButton("🎙️ 20ث", "#C2185B", 11.5f) { client?.sendCmd("rmt:rec_audio:20") }
        val bRec60 = chipButton("🎙️ 1د", "#AD1457", 11.5f) { client?.sendCmd("rmt:rec_audio:60") }
        val bSnap = chipButton("📸 لقطة", "#00695C", 11.5f) { promptSnapMenu() }
        val bSurv = chipButton("▶️ مراقبة", "#4A148C", 11.5f) { client?.sendCmd("rmt:surv:start") }
        row3.addView(listenBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        row3.addView(bRec20, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { marginStart = 6 })
        row3.addView(bRec60, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { marginStart = 6 })
        row3.addView(bSnap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 6 })
        row3.addView(bSurv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 6 })
        bot.addView(row3)

        root.addView(bot)
        setContentView(root)
        scheduleBotAutoCollapse()
    }

    private fun toggleBotPanel(collapse: Boolean) {
        botCollapsed = collapse
        botBar.visibility = if (collapse) View.GONE else View.VISIBLE
        dockPill.text = if (collapse) "🎛️ قايمة" else "🎛️ طي"
        if (!collapse) scheduleBotAutoCollapse()
    }

    private fun scheduleBotAutoCollapse() {
        panelAutoCollapse?.let { uiHandler.removeCallbacks(it) }
        val r = Runnable {
            if (alive && !audioOnlyMode && !botCollapsed) toggleBotPanel(true)
        }
        panelAutoCollapse = r
        uiHandler.postDelayed(r, 9000L)
    }

    private fun startDelayedSnap(cmd: String, sec: Int = 3) {
        delayedSnapRunnable?.let { uiHandler.removeCallbacks(it) }
        var left = sec
        val r = object : Runnable {
            override fun run() {
                if (!alive) return
                if (left <= 0) {
                    statusTv.text = "📸 تم التقاط الصورة"
                    client?.sendCmd(cmd)
                } else {
                    statusTv.text = "⏱️ لقطة بعد $left ثواني..."
                    left--
                    uiHandler.postDelayed(this, 1000L)
                }
            }
        }
        delayedSnapRunnable = r
        uiHandler.post(r)
    }

    private fun toggleAudioOnlyMode() {
        audioOnlyMode = !audioOnlyMode
        if (audioOnlyMode) {
            micListenOn = true
            client?.setScreenEnabled(false)
            client?.setMicListen(true)
            screenIv.visibility = View.GONE
            audioCard.visibility = View.VISIBLE
            modeBtn.text = "📱 شاشة"
            listenBtn.text = "🎧 صوت: شغال"
            statusTv.text = "🎧 استماع مباشر بالمايك (بدون كاميرا)"
        } else {
            client?.setScreenEnabled(true)
            screenIv.visibility = View.VISIBLE
            audioCard.visibility = View.GONE
            modeBtn.text = "🎧 صوت"
            statusTv.text = "📱 بث الشاشة المباشر"
        }
    }

    private fun promptSnapMenu() {
        scheduleBotAutoCollapse()
        AlertDialog.Builder(this)
            .setTitle("📸 لقطة عن بُعد")
            .setItems(
                arrayOf(
                    "📷 لقطة كاميرا فورية",
                    "📱 لقطة شاشة فورية",
                    "⏱️ لقطة كاميرا بعد 3 ثواني (تثبيت القايمة)",
                    "⏱️ لقطة شاشة بعد 3 ثواني (للقوايم المختفية)"
                )
            ) { _, which ->
                when (which) {
                    0 -> client?.sendCmd("rmt:snap_cam")
                    1 -> client?.sendCmd("rmt:snap_scr")
                    2 -> startDelayedSnap("rmt:snap_cam", 3)
                    3 -> startDelayedSnap("rmt:snap_scr", 3)
                }
            }
            .show()
    }

    private fun showReceivedMediaDialog(path: String, kind: String, name: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 24, 32, 12)
        }
        if (kind == "image") {
            val bmp = BitmapFactory.decodeFile(path)
            if (bmp != null) {
                val iv = ImageView(this).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                    maxHeight = 760
                }
                box.addView(iv)
            }
        } else {
            val tv = TextView(this).apply {
                text = "🎙️ تم استلام مقطع صوتي جاهز:\n$name\n(تقدر تشغّله أو تخلي Gemini يفرّغه ويلخّصه بالعربي)"
                textSize = 14f
            }
            box.addView(tv)
        }
        val ansTv = TextView(this).apply {
            textSize = 13f
            setPadding(0, 16, 0, 0)
            setTextColor(Color.parseColor("#4A148C"))
            visibility = View.GONE
        }
        box.addView(ansTv)

        val dlg = AlertDialog.Builder(this)
            .setTitle(if (kind == "image") "📸 لقطة مستلمة من $devName" else "🎙️ تسجيل صوتي من $devName")
            .setView(box)
            .setPositiveButton(if (kind == "audio") "▶ تشغيل" else "تم", null)
            .setNeutralButton("🤖 اسأل Gemini", null)
            .setNegativeButton("إغلاق", null)
            .create()
        dlg.show()

        if (kind == "audio") {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val playing = RemoteLanHub.togglePlayAudio(path)
                it.let { b -> (b as Button).text = if (playing) "⏹ إيقاف" else "▶ تشغيل" }
            }
        }
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { btn ->
            btn.isEnabled = false
            ansTv.visibility = View.VISIBLE
            ansTv.text = "🤖 جاري التحليل عبر Gemini..."
            aiExec.execute {
                val res = RemoteLanHub.analyzeWithGemini(this, path, null)
                runOnUiThread {
                    if (!alive) return@runOnUiThread
                    btn.isEnabled = true
                    ansTv.text = if (res["ok"] == true) "🤖 Gemini:\n${res["text"]}" else "⚠️ ${res["msg"]}"
                }
            }
        }
    }

    private fun chipButton(text: String, bgHex: String, sizeSp: Float = 13f, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = sizeSp
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(12, 10, 12, 10)
            minHeight = 0
            minimumHeight = 0
            setBackgroundColor(Color.parseColor(bgHex))
            setOnClickListener { onClick() }
        }
    }

    private fun handleScreenTouch(ev: MotionEvent): Boolean {
        if (audioOnlyMode || lastW <= 0 || lastH <= 0) return false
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
                    client?.sendCmd("rmt:tap:${"%.4f".format(java.util.Locale.US, pt.first)}:${"%.4f".format(java.util.Locale.US, pt.second)}")
                } else {
                    val dur = (ev.eventTime - downMs).coerceIn(90L, 900L)
                    client?.sendCmd(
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
        val et = EditText(this).apply { hint = "اكتب النص هنا..."; setPadding(32, 24, 32, 24) }
        AlertDialog.Builder(this)
            .setTitle("⌨️ إرسال نص للموبايل")
            .setView(et)
            .setPositiveButton("إرسال") { _, _ ->
                val txt = et.text?.toString() ?: ""
                if (txt.isNotEmpty()) {
                    val b64 = Base64.encodeToString(txt.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    client?.sendCmd("rmt:text:$b64")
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
            data?.data?.let { client?.sendFile(it) }
        }
    }

    override fun onDestroy() {
        alive = false
        talkOn = false
        panelAutoCollapse?.let { uiHandler.removeCallbacks(it) }
        delayedSnapRunnable?.let { uiHandler.removeCallbacks(it) }
        client?.destroy()
        aiExec.shutdownNow()
        super.onDestroy()
    }
}
