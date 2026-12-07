package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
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
 * Multi-Phone Side-by-Side Remote Control Grid + Phone-to-Phone Drag/Transfer (v2.8).
 * Styled with light rose pink, crisp white cards, and My WE / Etisalat e& accents.
 */
class MultiRemoteActivity : Activity() {

    companion object {
        private const val NTFY = "https://ntfy.sh"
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
        val key: String
    ) {
        val sid = UUID.randomUUID().toString().replace("-", "").take(16)
        lateinit var card: LinearLayout
        lateinit var statusTv: TextView
        lateinit var screenIv: ImageView
        lateinit var dragChip: TextView

        var pc: PeerConnection? = null
        var dc: DataChannel? = null
        var listenConn: HttpURLConnection? = null
        @Volatile var offerSent = false
        @Volatile var answerGot = false
        var curFrameId = -1
        var curParts: Array<ByteArray?>? = null
        var curGot = 0
        @Volatile var lastW = 0
        @Volatile var lastH = 0
        var downX = 0f
        var downY = 0f
        var downMs = 0L

        /** Pending target tile to auto-transfer pulled clipboard text to. */
        var relayTargetTile: DeviceTile? = null
    }

    private val tiles = ArrayList<DeviceTile>()
    private var factory: PeerConnectionFactory? = null
    private val rtcExec = Executors.newSingleThreadExecutor { r -> Thread(r, "multi-rtc").apply { isDaemon = true } }
    private val ioExec = Executors.newCachedThreadPool { r -> Thread(r, "multi-io").apply { isDaemon = true } }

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
            tiles.add(DeviceTile(id, n, t, k))
            if (tiles.size >= 4) break
        }
        if (tiles.isEmpty()) {
            Toast.makeText(this, "اربط موبايلين أو أكتر من تبويب مشاهدة الأول", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        startAllConnections()
    }

    private fun buildUi() {
        val pal = palettes[palIdx]
        window.statusBarColor = pal.headerBg
        window.navigationBarColor = pal.card

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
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

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        val cols = if (resources.displayMetrics.widthPixels >= (600 * resources.displayMetrics.density) || tiles.size >= 2) 2 else 1
        gridLayout = GridLayout(this).apply {
            columnCount = cols
            setPadding(10, 10, 10, 18)
        }
        for (tile in tiles) {
            gridLayout.addView(buildTileView(tile))
        }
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

        // Drop target for dragging text/clipboard from another phone tile!
        card.setOnDragListener { v, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    v.alpha = 0.82f
                    true
                }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                    v.alpha = 1f
                    true
                }
                DragEvent.ACTION_DROP -> {
                    v.alpha = 1f
                    val srcId = event.clipData?.getItemAt(0)?.text?.toString()
                    val src = tiles.firstOrNull { it.id == srcId }
                    if (src != null && src !== tile) {
                        src.relayTargetTile = tile
                        sendCmd(src, "rmt:getclip")
                        Toast.makeText(this, "⏳ بيسحب من ${src.name} لـ ${tile.name}...", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                else -> false
            }
        }

        // Card Header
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

        val zoomBtn = miniBtn("⤢", pal.accent) {
            RemoteViewerActivity.open(this, tile.id)
        }
        val camBtn = miniBtn("📹", pal.secondary) {
            ViewerActivity.open(this, tile.id)
        }

        hdr.addView(nameBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(tile.dragChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        hdr.addView(camBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 6 })
        hdr.addView(zoomBtn)
        card.addView(hdr)

        // Screen Surface
        val screenH = (resources.displayMetrics.heightPixels * 0.42).toInt().coerceIn(420, 900)
        val wrap = FrameLayout(this)
        tile.screenIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(pal.screenBg)
            setOnTouchListener { _, ev -> handleTileTouch(tile, ev) }
        }
        wrap.addView(tile.screenIv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, screenH))
        card.addView(wrap)

        // Bottom mini toolbar
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 2)
        }
        val bBack = miniBtn("◀", pal.chipBg, pal.text) { sendCmd(tile, "rmt:nav:back") }
        val bHome = miniBtn("🏠", pal.chipBg, pal.text) { sendCmd(tile, "rmt:nav:home") }
        val bWake = miniBtn("☀️", pal.chipBg, pal.text) { sendCmd(tile, "rmt:nav:wake") }
        val bText = miniBtn("⌨️", pal.chipBg, pal.text) { promptSendText(tile) }
        val bFile = miniBtn("📤 ملف", pal.accent, Color.WHITE) {
            pendingFileTargets = listOf(tile)
            pickFile()
        }
        listOf(bBack, bHome, bWake, bText, bFile).forEachIndexed { idx, btn ->
            bar.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = 6
            })
        }
        card.addView(bar)

        val lp = GridLayout.LayoutParams().apply {
            width = 0
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            setMargins(8, 8, 8, 8)
        }
        card.layoutParams = lp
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
            val shape = GradientDrawable().apply {
                setColor(pal.card)
                cornerRadius = 28f
                setStroke(3, pal.accent and 0x44FFFFFF or 0x33000000)
            }
            t.card.background = shape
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
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = 22f
        }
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
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = 18f
        }
        setOnClickListener { act() }
    }

    private fun openRelaySheet() {
        val names = tiles.map { it.name }.toTypedArray()
        var srcIdx = 0
        var dstIdx = if (tiles.size > 1) 1 else 0
        val opts = arrayOf(
            "📋 سحب النص/الحافظة من (${tiles[srcIdx].name}) ← (${tiles[dstIdx].name})",
            "📤 إرسال ملف من هذا الجهاز إلى كل الأجهزة (${tiles.size})",
            "⌨️ كتابة نص وإرساله لكل الأجهزة (${tiles.size})"
        )
        AlertDialog.Builder(this)
            .setTitle("⇄ السحب والنقل بين الأجهزة")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> pickSourceAndTarget(names)
                    1 -> {
                        pendingFileTargets = tiles.toList()
                        pickFile()
                    }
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
        AlertDialog.Builder(this)
            .setTitle("١) اختر الجهاز اللي هتسحب منه النص:")
            .setItems(names) { _, sIdx ->
                AlertDialog.Builder(this)
                    .setTitle("٢) اختر الجهاز اللي هتودّيله النص:")
                    .setItems(names) { _, dIdx ->
                        if (sIdx == dIdx) {
                            Toast.makeText(this, "اختر جهاز تاني غير نفس الجهاز", Toast.LENGTH_SHORT).show()
                            return@setItems
                        }
                        val src = tiles[sIdx]
                        val dst = tiles[dIdx]
                        src.relayTargetTile = dst
                        sendCmd(src, "rmt:getclip")
                        Toast.makeText(this, "⏳ بيسحب من ${src.name} لـ ${dst.name}...", Toast.LENGTH_SHORT).show()
                    }.show()
            }.show()
    }

    private fun promptBroadcastText() {
        val et = EditText(this).apply { hint = "النص هيتبعت ويتحط في كل الأجهزة..."; setPadding(28, 20, 28, 20) }
        AlertDialog.Builder(this)
            .setTitle("⌨️ إرسال نص لكل الأجهزة")
            .setView(et)
            .setPositiveButton("إرسال") { _, _ ->
                val txt = et.text?.toString() ?: ""
                if (txt.isNotEmpty()) {
                    val b64 = Base64.encodeToString(txt.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    tiles.forEach { t ->
                        sendCmd(t, "rmt:text:$b64")
                        sendCmd(t, "rmt:setclip:$b64")
                    }
                    Toast.makeText(this, "✓ اتبعت لـ ${tiles.size} أجهزة", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun promptSendText(tile: DeviceTile) {
        val et = EditText(this).apply { hint = "اكتب النص لـ ${tile.name}..."; setPadding(28, 20, 28, 20) }
        AlertDialog.Builder(this)
            .setTitle("⌨️ كتابة لـ ${tile.name}")
            .setView(et)
            .setPositiveButton("إرسال") { _, _ ->
                val txt = et.text?.toString() ?: ""
                if (txt.isNotEmpty()) {
                    val b64 = Base64.encodeToString(txt.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    sendCmd(tile, "rmt:text:$b64")
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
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
            pushFileToTargets(uri, pendingFileTargets)
        }
    }

    private fun pushFileToTargets(uri: Uri, targets: List<DeviceTile>) {
        if (targets.isEmpty()) return
        var name = "file_${System.currentTimeMillis()}"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {
        }
        val b64Name = Base64.encodeToString(name.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        ioExec.execute {
            val all = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            } ?: return@execute
            if (all.size > 24 * 1024 * 1024) {
                runOnUiThread { Toast.makeText(this, "الملف أكبر من 24 ميجا", Toast.LENGTH_LONG).show() }
                return@execute
            }
            val chunk = 12_000
            val n = ((all.size + chunk - 1) / chunk).coerceAtLeast(1)
            val fid = UUID.randomUUID().toString().replace("-", "").take(10)
            for (tile in targets) {
                val chan = tile.dc ?: continue
                if (chan.state() != DataChannel.State.OPEN) continue
                setTileStatus(tile, "📤 يرسل: $name")
                for (i in 0 until n) {
                    if (!alive) break
                    var spins = 0
                    while (chan.bufferedAmount() > 350_000L && spins++ < 80) Thread.sleep(25)
                    val start = i * chunk
                    val end = minOf(all.size, start + chunk)
                    val head = "rf:$fid:$i:$n:$b64Name\n".toByteArray(Charsets.US_ASCII)
                    val pkt = ByteArray(head.size + (end - start))
                    System.arraycopy(head, 0, pkt, 0, head.size)
                    System.arraycopy(all, start, pkt, head.size, end - start)
                    try {
                        chan.send(DataChannel.Buffer(ByteBuffer.wrap(pkt), true))
                    } catch (_: Exception) {
                        break
                    }
                }
            }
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
                    sendCmd(tile, "rmt:tap:${"%.4f".format(java.util.Locale.US, pt.first)}:${"%.4f".format(java.util.Locale.US, pt.second)}")
                } else {
                    val dur = (ev.eventTime - tile.downMs).coerceIn(90L, 900L)
                    sendCmd(
                        tile,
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

    private fun startAllConnections() {
        rtcExec.execute {
            try {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(applicationContext).createInitializationOptions()
                )
                val f = PeerConnectionFactory.builder().createPeerConnectionFactory()
                factory = f
                for (tile in tiles) {
                    connectTile(f, tile)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun connectTile(f: PeerConnectionFactory, tile: DeviceTile) {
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
                    PeerConnection.PeerConnectionState.CONNECTED -> setTileStatus(tile, "🟢 متصل")
                    PeerConnection.PeerConnectionState.FAILED -> setTileStatus(tile, "❌ تعذر الاتصال")
                    PeerConnection.PeerConnectionState.DISCONNECTED -> setTileStatus(tile, "⚠️ منقطع")
                    else -> {}
                }
            }

            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) sendTileOffer(tile)
            }

            override fun onIceCandidate(c: IceCandidate?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(m: MediaStream?) {}
            override fun onRemoveStream(m: MediaStream?) {}
            override fun onDataChannel(d: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }) ?: return
        tile.pc = peer
        peer.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY))
        peer.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY))
        val chan = peer.createDataChannel("ctrl", DataChannel.Init().apply { ordered = true })
        tile.dc = chan
        chan.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(p: Long) {}
            override fun onStateChange() {
                val st = try { chan.state() } catch (_: Exception) { null }
                if (st == DataChannel.State.OPEN) {
                    setTileStatus(tile, "🟢 متصل — جاري العرض")
                    sendCmd(tile, "screen:1")
                }
            }

            override fun onMessage(buf: DataChannel.Buffer) {
                val rem = buf.data.remaining()
                val bytes = ByteArray(rem).also { buf.data.get(it) }
                if (buf.binary) handleTileChunk(tile, bytes) else handleTileReply(tile, String(bytes, Charsets.UTF_8))
            }
        })
        peer.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                desc ?: return
                rtcExec.execute {
                    tile.pc?.setLocalDescription(object : SdpObserver {
                        override fun onCreateSuccess(d: SessionDescription?) {}
                        override fun onSetSuccess() {
                            ioExec.execute {
                                Thread.sleep(2400)
                                sendTileOffer(tile)
                            }
                        }
                        override fun onCreateFailure(e: String?) {}
                        override fun onSetFailure(e: String?) {}
                    }, desc)
                }
            }

            override fun onSetSuccess() {}
            override fun onCreateFailure(e: String?) {}
            override fun onSetFailure(e: String?) {}
        }, MediaConstraints())

        listenTileAnswers(tile)
    }

    private fun sendTileOffer(tile: DeviceTile) {
        if (tile.offerSent || !alive) return
        val sdp = tile.pc?.localDescription?.description ?: return
        tile.offerSent = true
        ioExec.execute {
            val payload = JSONObject()
                .put("v", "FG1")
                .put("t", "offer")
                .put("sid", tile.sid)
                .put("ts", System.currentTimeMillis())
                .put("dev", PairingManager.deviceName(applicationContext))
                .put("sdp", sdp)
            val body = LiveCrypto.seal(tile.key, payload)
            try {
                val c = URL("$NTFY/${tile.topic}").openConnection() as HttpURLConnection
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
                setTileStatus(tile, "❌ فشل الإشارة")
            }
        }
    }

    private fun listenTileAnswers(tile: DeviceTile) {
        ioExec.execute {
            try {
                val c = URL("$NTFY/${tile.topic}r/json").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 90_000
                c.setRequestProperty("User-Agent", "FlipGuard")
                tile.listenConn = c
                BufferedReader(InputStreamReader(c.inputStream)).use { br ->
                    while (alive) {
                        val line = br.readLine() ?: break
                        val j = try { JSONObject(line) } catch (_: Exception) { continue }
                        if (j.optString("event") != "message") continue
                        val att = j.optJSONObject("attachment")
                        val rawBody = if (att != null) {
                            val u = att.optString("url")
                            if (u.startsWith("$NTFY/")) fetchText(u) ?: continue else continue
                        } else j.optString("message")
                        val m = LiveCrypto.open(tile.key, rawBody) ?: continue
                        if (m.optString("sid") != tile.sid) continue
                        when (m.optString("t")) {
                            "answer" -> if (!tile.answerGot) {
                                tile.answerGot = true
                                val sdp = m.optString("sdp")
                                rtcExec.execute {
                                    tile.pc?.setRemoteDescription(object : SdpObserver {
                                        override fun onCreateSuccess(d: SessionDescription?) {}
                                        override fun onSetSuccess() {}
                                        override fun onCreateFailure(e: String?) {}
                                        override fun onSetFailure(e: String?) {}
                                    }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
                                }
                            }
                            "busy" -> setTileStatus(tile, m.optString("msg", "مشغول"))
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

    private fun handleTileChunk(tile: DeviceTile, raw: ByteArray) {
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
        if (tile.curFrameId != fid || tile.curParts?.size != n) {
            tile.curFrameId = fid
            tile.curParts = arrayOfNulls(n)
            tile.curGot = 0
        }
        val parts = tile.curParts ?: return
        if (parts[i] == null) {
            parts[i] = raw.copyOfRange(nl + 1, raw.size)
            tile.curGot++
        }
        if (tile.curGot < n) return
        tile.curParts = null
        val total = parts.sumOf { it?.size ?: 0 }
        val jpg = ByteArray(total)
        var off = 0
        for (p in parts) {
            if (p == null) return
            System.arraycopy(p, 0, jpg, off, p.size)
            off += p.size
        }
        val bmp = BitmapFactory.decodeByteArray(jpg, 0, jpg.size) ?: return
        tile.lastW = w
        tile.lastH = h
        runOnUiThread {
            if (!alive) {
                bmp.recycle()
                return@runOnUiThread
            }
            tile.screenIv.setImageBitmap(bmp)
        }
    }

    private fun handleTileReply(tile: DeviceTile, text: String) {
        val j = try { JSONObject(text) } catch (_: Exception) { return }
        when (j.optString("type")) {
            "status" -> {
                val bat = j.optInt("battery", -1)
                val temp = j.optDouble("temp", -1.0)
                if (bat >= 0) setTileStatus(tile, "🟢 $bat% • ${"%.0f".format(temp)}°C")
            }
            "clip" -> {
                val pulled = j.optString("text", "")
                val dst = tile.relayTargetTile
                tile.relayTargetTile = null
                runOnUiThread {
                    if (pulled.isEmpty()) {
                        Toast.makeText(this, "مفيش نص في حافظة أو شاشة ${tile.name}", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    try {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("FlipGuard", pulled))
                    } catch (_: Exception) {
                    }
                    if (dst != null) {
                        val b64 = Base64.encodeToString(pulled.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                        sendCmd(dst, "rmt:setclip:$b64")
                        sendCmd(dst, "rmt:text:$b64")
                        Toast.makeText(this, "✓ اتسحب من ${tile.name} ← واتبعت لـ ${dst.name}", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, "📋 اتسحب النص واتنسخ للموبايل ده", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            "rf", "note", "rmt_err" -> {
                val msg = j.optString("msg")
                if (msg.isNotEmpty()) runOnUiThread { Toast.makeText(this, "${tile.name}: $msg", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun sendCmd(tile: DeviceTile, cmd: String) {
        val chan = tile.dc ?: return
        try {
            if (chan.state() == DataChannel.State.OPEN) {
                chan.send(DataChannel.Buffer(ByteBuffer.wrap(cmd.toByteArray(Charsets.UTF_8)), false))
            }
        } catch (_: Exception) {
        }
    }

    private fun setTileStatus(tile: DeviceTile, msg: String) {
        runOnUiThread { tile.statusTv.text = msg }
    }

    override fun onDestroy() {
        alive = false
        for (tile in tiles) {
            sendCmd(tile, "screen:0")
            sendCmd(tile, "bye")
            try { tile.listenConn?.disconnect() } catch (_: Exception) {}
        }
        rtcExec.execute {
            for (tile in tiles) {
                try { tile.dc?.close(); tile.dc?.dispose() } catch (_: Exception) {}
                try { tile.pc?.dispose() } catch (_: Exception) {}
            }
            try { factory?.dispose() } catch (_: Exception) {}
        }
        ioExec.shutdownNow()
        rtcExec.shutdown()
        super.onDestroy()
    }
}
