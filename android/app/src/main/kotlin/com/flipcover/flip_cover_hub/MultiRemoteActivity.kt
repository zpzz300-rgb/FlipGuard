package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.webrtc.PeerConnectionFactory
import kotlin.math.hypot

/**
 * Multi-Phone Side-by-Side Remote Control Grid + Phone-to-Phone Drag/Transfer (v2.8.1).
 * Uses RemoteSessionClient for Direct LAN (<150ms) + slim DataChannel WebRTC fallback.
 */
class MultiRemoteActivity : Activity() {

    companion object {
        private const val REQ_PICK_FILE = 8915

        fun open(ctx: Context, ids: List<String>? = null): Boolean {
            val all = PairingManager.list(ctx)
            val pick = all.filter { ids.isNullOrEmpty() || ids.contains(it["id"]) }.take(4)
            if (pick.isEmpty()) return false
            val selectedIds = ArrayList<String>()
            for (c in pick) {
                val id = c["id"] as? String ?: continue
                selectedIds.add(id)
                PairingManager.markOpened(ctx, id)
            }
            if (selectedIds.isEmpty()) return false
            val i = Intent(ctx, MultiRemoteActivity::class.java)
                .putStringArrayListExtra("ids", selectedIds)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            return true
        }
    }

    private data class Palette(
        val name: String,
        val bg: Int,
        val card: Int,
        val headerBg: Int,
        val accent: Int,
        val secondary: Int,
        val text: Int,
        val muted: Int,
        val chipBg: Int,
        val screenBg: Int
    )

    private val palettes = listOf(
        Palette("🌸 وردي WE", 0xFFFFF5F8.toInt(), 0xFFFFFFFF.toInt(), 0xFFD81B60.toInt(), 0xFFC2185B.toInt(), 0xFF6A1B9A.toInt(), 0xFF281726.toInt(), 0xFF7B5E72.toInt(), 0xFFFCE4EC.toInt(), 0xFF140D12.toInt()),
        Palette("🟣 My WE", 0xFFFAF5FF.toInt(), 0xFFFFFFFF.toInt(), 0xFF6A1B9A.toInt(), 0xFF7B1FA2.toInt(), 0xFFD81B60.toInt(), 0xFF23192D.toInt(), 0xFF6B556B.toInt(), 0xFFF3E5F5.toInt(), 0xFF120D1A.toInt()),
        Palette("🟢 اتصالات e&", 0xFFF6FBF2.toInt(), 0xFFFFFFFF.toInt(), 0xFF5D8A14.toInt(), 0xFF689F38.toInt(), 0xFFD81B60.toInt(), 0xFF1B2B17.toInt(), 0xFF53694D.toInt(), 0xFFE8F5E9.toInt(), 0xFF0E140D.toInt()),
        Palette("🖤 داكن", 0xFF0F1419.toInt(), 0xFF18202B.toInt(), 0xFF1E293B.toInt(), 0xFFFF4081.toInt(), 0xFF7C4DFF.toInt(), 0xFFF8FAFC.toInt(), 0xFF94A3B8.toInt(), 0xFF263244.toInt(), 0xFF05080D.toInt())
    )
    private var palIdx = 0

    private inner class DeviceTile(
        val id: String,
        val name: String,
        val topic: String,
        val key: String,
        val savedLanIp: String?
    ) {
        lateinit var card: LinearLayout
        lateinit var statusTv: TextView
        lateinit var screenIv: ImageView
        lateinit var dragChip: TextView
        var client: RemoteSessionClient? = null
        @Volatile var lastW = 0
        @Volatile var lastH = 0
        var downX = 0f
        var downY = 0f
        var downMs = 0L
        var relayTargetTile: DeviceTile? = null
    }

    private val tiles = ArrayList<DeviceTile>()
    private var sharedFactory: PeerConnectionFactory? = null
    @Volatile private var alive = true
    private var pendingFileTargets: List<DeviceTile> = emptyList()

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var gridLayout: GridLayout
    private lateinit var styleBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ids = intent.getStringArrayListExtra("ids") ?: ArrayList()
        val all = PairingManager.list(this)
        for (c in all) {
            val id = c["id"] as? String ?: continue
            if (ids.isNotEmpty() && id !in ids) continue
            val url = c["url"] as? String ?: continue
            val frag = url.substringAfter('#', "")
            val params = frag.split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to Uri.decode(it.substring(i + 1))
            }.toMap()
            val t = params["t"] ?: continue
            val k = params["k"] ?: continue
            val n = (c["name"] as? String)?.ifBlank { params["n"] ?: "جهاز" } ?: "جهاز"
            val rawCam = PairingManager.get(this, id)
            val lanIp = rawCam?.optString("lanIp")
            tiles.add(DeviceTile(id, n, t, k, lanIp))
            if (tiles.size >= 4) break
        }
        if (tiles.isEmpty()) {
            Toast.makeText(this, "اربط موبايل أو أكتر من تبويب أجهزتنا الأول", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()

        Thread {
            try {
                sharedFactory = RemoteSessionClient.createFactory(applicationContext)
            } catch (_: Throwable) {
            }
            for (tile in tiles) {
                if (!alive) break
                val c = RemoteSessionClient(
                    applicationContext, tile.id, tile.topic, tile.key, tile.savedLanIp, sharedFactory,
                    object : RemoteSessionClient.Listener {
                        override fun onStatus(msg: String) = runOnUiThread { tile.statusTv.text = msg }
                        override fun onFrame(bmp: Bitmap, width: Int, height: Int) {
                            tile.lastW = width
                            tile.lastH = height
                            runOnUiThread {
                                if (alive) tile.screenIv.setImageBitmap(bmp) else bmp.recycle()
                            }
                        }

                        override fun onTelemetry(battery: Int, temp: Double, screenReady: Boolean) = runOnUiThread {
                            tile.statusTv.text = "🟢 $battery% • ${"%.0f".format(temp)}°C" + if (!screenReady) " ⚠️" else ""
                        }

                        override fun onToast(msg: String) = runOnUiThread {
                            Toast.makeText(this@MultiRemoteActivity, "${tile.name}: $msg", Toast.LENGTH_SHORT).show()
                        }

                        override fun onClipboard(text: String) {
                            val dst = tile.relayTargetTile
                            tile.relayTargetTile = null
                            runOnUiThread {
                                if (text.isEmpty()) {
                                    Toast.makeText(this@MultiRemoteActivity, "مفيش نص في حافظة أو شاشة ${tile.name}", Toast.LENGTH_SHORT).show()
                                    return@runOnUiThread
                                }
                                try {
                                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("FlipGuard", text))
                                } catch (_: Exception) {
                                }
                                if (dst != null) {
                                    val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                                    dst.client?.sendCmd("rmt:setclip:$b64")
                                    dst.client?.sendCmd("rmt:text:$b64")
                                    Toast.makeText(this@MultiRemoteActivity, "✓ اتسحب من ${tile.name} ← واتبعت لـ ${dst.name}", Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(this@MultiRemoteActivity, "📋 اتسحب النص واتنسخ للموبايل ده", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                )
                tile.client = c
                c.start()
            }
        }.start()
    }

    private fun buildUi() {
        val pal = palettes[palIdx]
        window.statusBarColor = pal.headerBg
        window.navigationBarColor = pal.card

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(pal.bg)
        }

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 16, 20, 16)
            setBackgroundColor(pal.headerBg)
        }

        val closeBtn = headerBtn("✕", 0x33FFFFFF) { finish() }
        val titleTv = TextView(this).apply {
            text = "📱 شاشات الأجهزة معاً (${tiles.size})"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(14, 0, 10, 0)
        }
        val transferBtn = headerBtn("⇄ سحب ونقل", pal.secondary) { openRelaySheet() }
        styleBtn = headerBtn(pal.name, 0x33FFFFFF) {
            palIdx = (palIdx + 1) % palettes.size
            rebuildTheme()
        }

        topBar.addView(closeBtn)
        topBar.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(transferBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 8 })
        topBar.addView(styleBtn)
        rootLayout.addView(topBar)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val cols = if (resources.displayMetrics.widthPixels >= (600 * resources.displayMetrics.density) || tiles.size >= 2) 2 else 1
        gridLayout = GridLayout(this).apply {
            columnCount = cols
            setPadding(10, 10, 10, 18)
        }
        for (tile in tiles) gridLayout.addView(buildTileView(tile))
        scroll.addView(gridLayout)
        rootLayout.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(rootLayout)
        rebuildTheme()
    }

    private fun buildTileView(tile: DeviceTile): View {
        val pal = palettes[palIdx]
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 10, 12, 10)
        }
        tile.card = card

        card.setOnDragListener { v, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> { v.alpha = 0.82f; true }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> { v.alpha = 1f; true }
                DragEvent.ACTION_DROP -> {
                    v.alpha = 1f
                    val srcId = event.clipData?.getItemAt(0)?.text?.toString()
                    val src = tiles.firstOrNull { it.id == srcId }
                    if (src != null && src !== tile) {
                        src.relayTargetTile = tile
                        src.client?.sendCmd("rmt:getclip")
                        Toast.makeText(this, "⏳ بيسحب من ${src.name} لـ ${tile.name}...", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                else -> false
            }
        }

        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 0, 4, 6)
        }
        val nameBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameTv = TextView(this).apply {
            text = tile.name
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
        }
        tile.statusTv = TextView(this).apply {
            text = "⏳ بيتصل..."
            textSize = 11f
            setTextColor(pal.muted)
        }
        nameBox.addView(nameTv)
        nameBox.addView(tile.statusTv)

        tile.dragChip = TextView(this).apply {
            text = "⇄ اسحب"
            textSize = 11f
            setTextColor(pal.accent)
            setPadding(14, 8, 14, 8)
            setOnLongClickListener { view ->
                val data = ClipData.newPlainText("fg_tile_id", tile.id)
                view.startDragAndDrop(data, View.DragShadowBuilder(view), tile, 0)
                true
            }
            setOnClickListener {
                Toast.makeText(this@MultiRemoteActivity, "اسحب الزرار ده وحطه على تليفون تاني لنقل النص فوراً!", Toast.LENGTH_SHORT).show()
            }
        }

        val zoomBtn = miniBtn("⤢", pal.accent) { RemoteViewerActivity.open(this, tile.id) }
        val camBtn = miniBtn("📹", pal.secondary) { ViewerActivity.open(this, tile.id) }

        hdr.addView(nameBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(tile.dragChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        hdr.addView(camBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        hdr.addView(zoomBtn)
        card.addView(hdr)

        val screenH = (resources.displayMetrics.heightPixels * 0.42).toInt().coerceIn(420, 900)
        val wrap = FrameLayout(this)
        tile.screenIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(pal.screenBg)
            setOnTouchListener { _, ev -> handleTileTouch(tile, ev) }
        }
        wrap.addView(tile.screenIv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, screenH))
        card.addView(wrap)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 2)
        }
        val bBack = miniBtn("◀", pal.chipBg, pal.text) { tile.client?.sendCmd("rmt:nav:back") }
        val bHome = miniBtn("🏠", pal.chipBg, pal.text) { tile.client?.sendCmd("rmt:nav:home") }
        val bWake = miniBtn("☀️", pal.chipBg, pal.text) { tile.client?.sendCmd("rmt:nav:wake") }
        val bText = miniBtn("⌨️", pal.chipBg, pal.text) { promptSendText(tile) }
        val bFile = miniBtn("📤 ملف", pal.accent, Color.WHITE) {
            pendingFileTargets = listOf(tile)
            pickFile()
        }
        listOf(bBack, bHome, bWake, bText, bFile).forEachIndexed { idx, btn ->
            bar.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (idx > 0) marginStart = 6 })
        }
        card.addView(bar)

        card.layoutParams = GridLayout.LayoutParams().apply {
            width = 0
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            setMargins(8, 8, 8, 8)
        }
        return card
    }

    private fun rebuildTheme() {
        val pal = palettes[palIdx]
        window.statusBarColor = pal.headerBg
        window.navigationBarColor = pal.card
        rootLayout.setBackgroundColor(pal.bg)
        topBar.setBackgroundColor(pal.headerBg)
        styleBtn.text = pal.name
        for (t in tiles) {
            t.card.background = GradientDrawable().apply {
                setColor(pal.card)
                cornerRadius = 28f
                setStroke(3, pal.accent and 0x44FFFFFF or 0x33000000)
            }
            t.screenIv.setBackgroundColor(pal.screenBg)
            t.dragChip.background = GradientDrawable().apply {
                setColor(pal.chipBg)
                cornerRadius = 20f
            }
            t.dragChip.setTextColor(pal.accent)
        }
    }

    private fun headerBtn(label: String, bgColor: Int, act: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.WHITE)
        minHeight = 0
        minimumHeight = 0
        setPadding(20, 12, 20, 12)
        background = GradientDrawable().apply { setColor(bgColor); cornerRadius = 22f }
        setOnClickListener { act() }
    }

    private fun miniBtn(label: String, bgColor: Int, fgColor: Int = Color.WHITE, act: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(fgColor)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        setPadding(10, 10, 10, 10)
        background = GradientDrawable().apply { setColor(bgColor); cornerRadius = 18f }
        setOnClickListener { act() }
    }

    private fun openRelaySheet() {
        val names = tiles.map { it.name }.toTypedArray()
        val opts = arrayOf(
            "📋 سحب النص/الحافظة من تليفون ← تليفون",
            "📤 إرسال ملف من هذا الجهاز لكل الأجهزة (${tiles.size})",
            "⌨️ كتابة نص وإرساله لكل الأجهزة (${tiles.size})"
        )
        AlertDialog.Builder(this)
            .setTitle("⇄ السحب والنقل بين الأجهزة")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> pickSourceAndTarget(names)
                    1 -> { pendingFileTargets = tiles.toList(); pickFile() }
                    2 -> promptBroadcastText()
                }
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun pickSourceAndTarget(names: Array<String>) {
        if (tiles.size < 2) {
            Toast.makeText(this, "محتاج جهازين مفتوحين على الأقل للسحب بينهم", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this).setTitle("١) الجهاز اللي هتسحب منه النص:").setItems(names) { _, sIdx ->
            AlertDialog.Builder(this).setTitle("٢) الجهاز اللي هتودّيله النص:").setItems(names) { _, dIdx ->
                if (sIdx == dIdx) return@setItems
                val src = tiles[sIdx]
                val dst = tiles[dIdx]
                src.relayTargetTile = dst
                src.client?.sendCmd("rmt:getclip")
            }.show()
        }.show()
    }

    private fun promptBroadcastText() {
        val et = EditText(this).apply { hint = "النص هيتبعت لكل الأجهزة..."; setPadding(28, 20, 28, 20) }
        AlertDialog.Builder(this).setTitle("⌨️ إرسال نص للكل").setView(et)
            .setPositiveButton("إرسال") { _, _ ->
                val txt = et.text?.toString() ?: ""
                if (txt.isNotEmpty()) {
                    val b64 = Base64.encodeToString(txt.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    tiles.forEach { t -> t.client?.sendCmd("rmt:text:$b64"); t.client?.sendCmd("rmt:setclip:$b64") }
                }
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun promptSendText(tile: DeviceTile) {
        val et = EditText(this).apply { hint = "اكتب النص لـ ${tile.name}..."; setPadding(28, 20, 28, 20) }
        AlertDialog.Builder(this).setTitle("⌨️ كتابة لـ ${tile.name}").setView(et)
            .setPositiveButton("إرسال") { _, _ ->
                val txt = et.text?.toString() ?: ""
                if (txt.isNotEmpty()) {
                    val b64 = Base64.encodeToString(txt.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    tile.client?.sendCmd("rmt:text:$b64")
                }
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun pickFile() {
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
            pendingFileTargets.forEach { it.client?.sendFile(uri) }
        }
    }

    private fun handleTileTouch(tile: DeviceTile, ev: MotionEvent): Boolean {
        if (tile.lastW <= 0 || tile.lastH <= 0) return false
        tile.screenIv.parent?.requestDisallowInterceptTouchEvent(true)
        val pt = toNormalized(tile, ev.x, ev.y) ?: return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tile.downX = ev.x
                tile.downY = ev.y
                tile.downMs = ev.eventTime
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dist = hypot((ev.x - tile.downX).toDouble(), (ev.y - tile.downY).toDouble())
                val start = toNormalized(tile, tile.downX, tile.downY) ?: pt
                if (dist < 18.0) {
                    tile.client?.sendCmd("rmt:tap:${"%.4f".format(java.util.Locale.US, pt.first)}:${"%.4f".format(java.util.Locale.US, pt.second)}")
                } else {
                    val dur = (ev.eventTime - tile.downMs).coerceIn(90L, 900L)
                    tile.client?.sendCmd(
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

    private fun toNormalized(tile: DeviceTile, vx: Float, vy: Float): Pair<Float, Float>? {
        val vw = tile.screenIv.width.toFloat()
        val vh = tile.screenIv.height.toFloat()
        if (vw <= 0f || vh <= 0f || tile.lastW <= 0 || tile.lastH <= 0) return null
        val bw = tile.lastW.toFloat()
        val bh = tile.lastH.toFloat()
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

    override fun onDestroy() {
        alive = false
        for (tile in tiles) tile.client?.destroy()
        super.onDestroy()
    }
}
