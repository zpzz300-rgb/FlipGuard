package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot

/**
 * Full Phone-to-Phone Remote Screen & Control Viewer (v2.8.1).
 * Uses RemoteSessionClient (Direct encrypted LAN <150ms on same Wi-Fi + DataChannel-only WebRTC fallback).
 */
class RemoteViewerActivity : Activity() {

    companion object {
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
            val lanIp = cam.optString("lanIp", "")
            val intent = Intent(ctx, RemoteViewerActivity::class.java)
                .putExtra("id", id)
                .putExtra("topic", topic)
                .putExtra("key", key)
                .putExtra("name", name)
                .putExtra("lanIp", lanIp)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            return true
        }
    }

    private var devId = ""
    private var devName = "موبايل"
    private lateinit var statusTv: TextView
    private lateinit var infoTv: TextView
    private lateinit var screenIv: ImageView
    private lateinit var qualityBtn: Button
    private var client: RemoteSessionClient? = null

    @Volatile private var alive = true
    @Volatile private var highQual = false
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
                override fun onFrame(bmp: Bitmap, width: Int, height: Int) {
                    lastW = width
                    lastH = height
                    runOnUiThread {
                        if (alive) screenIv.setImageBitmap(bmp) else bmp.recycle()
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
            }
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
            client?.setHighQuality(highQual)
        }
        val wakeBtn = chipButton("☀️", "#5D8A14") { client?.sendCmd("rmt:nav:wake") }

        topBar.addView(closeBtn)
        topBar.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(multiBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 8 })
        topBar.addView(qualityBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 8 })
        topBar.addView(wakeBtn)
        root.addView(topBar)

        screenIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.parseColor("#140D12"))
            setOnTouchListener { _, ev -> handleScreenTouch(ev) }
        }
        root.addView(screenIv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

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
            "◀ رجوع" to { client?.sendCmd("rmt:nav:back"); Unit },
            "🏠 الرئيسية" to { client?.sendCmd("rmt:nav:home"); Unit },
            "❐ التطبيقات" to { client?.sendCmd("rmt:nav:recents"); Unit },
            "🔔 الستارة" to { client?.sendCmd("rmt:nav:notifs"); Unit },
            "🔒 قفل" to { client?.sendCmd("rmt:nav:lock"); Unit }
        )
        r1Btns.forEachIndexed { idx, (label, act) ->
            val b = chipButton(label, "#FCE4EC", 12f, act).apply { setTextColor(Color.parseColor("#880E4F")) }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (idx > 0) marginStart = 8 }
            row1.addView(b, lp)
        }
        bot.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 0)
        }
        val bText = chipButton("⌨️ نص", "#6A1B9A", 12f) { promptAndSendText() }
        val bPull = chipButton("📋 سحب نص", "#D81B60", 12f) { client?.sendCmd("rmt:getclip") }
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
        client?.destroy()
        super.onDestroy()
    }
}
