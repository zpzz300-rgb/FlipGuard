package com.flipcover.flip_cover_hub

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Path
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Enables full remote phone viewing and control inside FlipGuard (Android 11+ screenshot API
 * without MediaProjection popups + Accessibility touch/swipe/navigation/text injection).
 *
 * When the CCTV foreground service is not running, this service can also host a lightweight
 * standby WebRTC signaling listener so any linked phone can view & control this phone anytime.
 */
class FlipRemoteAccessibility : AccessibilityService() {

    companion object {
        @Volatile
        var instance: FlipRemoteAccessibility? = null
            private set

        fun isEnabled(ctx: Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(ctx, FlipRemoteAccessibility::class.java).flattenToString()
            val expectedShort = "${ctx.packageName}/.FlipRemoteAccessibility"
            val enabled = try {
                Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            } catch (_: Exception) {
                ""
            }
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true) }
        }

        fun openSettings(ctx: Context) {
            try {
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: Exception) {
            }
        }

        fun pauseStandby() {
            instance?.stopStandbyLive()
        }

        fun syncStandby(ctx: Context) {
            instance?.refreshStandbyLive(ctx)
        }

        private const val WATCHDOG_INTERVAL_MS = 120_000L
        private const val WATCHDOG_RECHECK_MS = 10_000L
    }

    private val capExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fg-a11y-cap").apply { isDaemon = true }
    }

    @Volatile
    private var standbyLive: LiveStreamer? = null
    private var standbySig: String? = null

    private val watchdogHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            checkCctvWatchdog()
            watchdogHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        LanRemoteServer.ensureStarted(this)
        refreshStandbyLive(this)
        watchdogHandler.removeCallbacks(watchdogRunnable)
        watchdogHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)
    }

    /**
     * The process can die silently (e.g. the system reclaiming memory) with no crash log and
     * no heat-protection pause. Android's own sticky-service restart often can't bring a
     * foreground camera service back from the background, so recording just stays off. This
     * service restarts quickly after a process death (bound accessibility services are
     * re-bound promptly), so it periodically checks CCTV is actually alive when it should be.
     */
    private fun checkCctvWatchdog() {
        if (!CctvPrefs.shouldCctvRun(this)) return
        if (SurveillanceForegroundService.isServiceRunning) return
        android.util.Log.w("FlipGuard", "watchdog: CCTV should be running but isn't — restarting")
        sendWatchdogAlert("⚠️ التسجيل وقف من غير سبب واضح (مش سخونة) — بحاول أرجّعه تاني…")
        ScheduleAlarmReceiver.startCctvReliably(this)
        watchdogHandler.postDelayed({
            sendWatchdogAlert(
                if (SurveillanceForegroundService.isServiceRunning) "✅ رجع يسجل تاني"
                else "❌ مقدرتش أرجّع التسجيل لوحدي، لازم تتأكد من الموبايل بنفسك"
            )
        }, WATCHDOG_RECHECK_MS)
    }

    private fun sendWatchdogAlert(text: String) {
        val token = CctvPrefs.tgToken(this)
        val chatId = CctvPrefs.tgChatId(this)
        if (token.isEmpty() || chatId.isEmpty()) return
        try {
            capExec.execute { TelegramBot.sendText(token, chatId, text) }
        } catch (_: Exception) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Passive listener for active window focus lookups during text injection.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        stopStandbyLive()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        watchdogHandler.removeCallbacksAndMessages(null)
        stopStandbyLive()
        if (instance === this) instance = null
        try {
            capExec.shutdownNow()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    fun stopStandbyLive() {
        standbyLive?.stop()
        standbyLive = null
        standbySig = null
    }

    fun refreshStandbyLive(ctx: Context = this) {
        if (SurveillanceForegroundService.isServiceRunning || !CctvPrefs.liveEnabled(ctx)) {
            stopStandbyLive()
            return
        }
        val sig = CctvPrefs.liveSecrets(ctx).first
        if (standbyLive != null && standbySig == sig) return
        stopStandbyLive()
        standbySig = sig
        standbyLive = LiveStreamer(applicationContext, standbyHost, standbyOnly = true).also { it.start() }
    }

    private val standbyHost = object : LiveStreamer.Host {
        override fun setTorch(on: Boolean): Boolean = false

        override fun temperatureC(): Float = try {
            val i = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300) / 10f
        } catch (_: Exception) {
            30f
        }

        override fun status(): JSONObject {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val b = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            return JSONObject()
                .put("label", CctvPrefs.camLabel(applicationContext).ifBlank { PairingManager.deviceName(applicationContext) })
                .put("battery", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                .put("charging", plugged)
                .put("temp", temperatureC().toDouble())
                .put("recording", false)
                .put("standby", true)
                .put("remoteControl", true)
        }

        override fun onViewerChanged(watching: Boolean) {}
    }

    private fun screenSize(): Pair<Int, Int> {
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                b.width().coerceAtLeast(100) to b.height().coerceAtLeast(100)
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels.coerceAtLeast(100) to dm.heightPixels.coerceAtLeast(100)
            }
        } catch (_: Exception) {
            1080 to 2340
        }
    }

    data class ScreenFrame(val jpeg: ByteArray, val width: Int, val height: Int)

    /** Captures the live screen via Android 11+ AccessibilityService.takeScreenshot. */
    fun captureScreenJpeg(maxDim: Int = 560, quality: Int = 62): ScreenFrame? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        // Pick active display so Fold/Flip works whether unfolded (0) or folded shut (cover 1).
        var displayId = Display.DEFAULT_DISPLAY
        try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val active = dm.displays.firstOrNull { it.state == Display.STATE_ON }
            if (active != null) displayId = active.displayId
        } catch (_: Exception) {
        }
        val latch = CountDownLatch(1)
        var outFrame: ScreenFrame? = null
        try {
            takeScreenshot(displayId, capExec, object : TakeScreenshotCallback {
                override fun onSuccess(res: ScreenshotResult) {
                    try {
                        val hb = res.hardwareBuffer
                        val cs: ColorSpace? = res.colorSpace
                        val hwBmp = Bitmap.wrapHardwareBuffer(hb, cs)
                        hb.close()
                        if (hwBmp != null) {
                            val srcW = hwBmp.width
                            val srcH = hwBmp.height
                            val soft = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                            hwBmp.recycle()
                            if (soft != null) {
                                val scale = minOf(1f, maxDim.toFloat() / maxOf(srcW, srcH).toFloat())
                                val dstW = (srcW * scale).toInt().coerceAtLeast(64)
                                val dstH = (srcH * scale).toInt().coerceAtLeast(64)
                                val scaled = if (dstW != srcW || dstH != srcH) {
                                    Bitmap.createScaledBitmap(soft, dstW, dstH, true).also { soft.recycle() }
                                } else soft
                                val baos = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 90), baos)
                                scaled.recycle()
                                outFrame = ScreenFrame(baos.toByteArray(), dstW, dstH)
                            }
                        }
                    } catch (e: Throwable) {
                        android.util.Log.w("FlipGuard", "a11y screenshot decode err: ${e.message}")
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    android.util.Log.w("FlipGuard", "a11y takeScreenshot failed code=$errorCode disp=$displayId")
                    latch.countDown()
                }
            })
            latch.await(1500, TimeUnit.MILLISECONDS)
        } catch (e: Throwable) {
            android.util.Log.w("FlipGuard", "a11y takeScreenshot exc: ${e.message}")
        }
        return outFrame
    }

    fun tapNorm(nx: Float, ny: Float): Boolean {
        val (w, h) = screenSize()
        val x = (nx.coerceIn(0f, 1f) * w).coerceIn(1f, (w - 1).toFloat())
        val y = (ny.coerceIn(0f, 1f) * h).coerceIn(1f, (h - 1).toFloat())
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 55L)
        return try {
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Exception) {
            false
        }
    }

    fun swipeNorm(nx1: Float, ny1: Float, nx2: Float, ny2: Float, durationMs: Long = 260L): Boolean {
        val (w, h) = screenSize()
        val x1 = (nx1.coerceIn(0f, 1f) * w).coerceIn(1f, (w - 1).toFloat())
        val y1 = (ny1.coerceIn(0f, 1f) * h).coerceIn(1f, (h - 1).toFloat())
        val x2 = (nx2.coerceIn(0f, 1f) * w).coerceIn(1f, (w - 1).toFloat())
        val y2 = (ny2.coerceIn(0f, 1f) * h).coerceIn(1f, (h - 1).toFloat())
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1200L))
        return try {
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    fun navAction(action: String): Boolean {
        return when (action) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifs" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false
            "power" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "wake" -> {
                try {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    val wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "FlipGuard:RemoteWake"
                    )
                    wl.acquire(8_000L)
                    true
                } catch (_: Exception) {
                    false
                }
            }
            else -> false
        }
    }

    fun injectText(text: String): Boolean {
        if (text.isEmpty()) return false
        val root = rootInActiveWindow ?: return copyClipboardOnly(text)
        var target: AccessibilityNodeInfo? = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (target == null || !target.isEditable) {
            target?.recycle()
            target = findEditable(root)
        }
        if (target != null) {
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!ok) {
                copyClipboardOnly(text)
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
            target.recycle()
            return true
        }
        return copyClipboardOnly(text)
    }

    private fun copyClipboardOnly(text: String): Boolean {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FlipGuard", text))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun setClipboard(text: String): Boolean = copyClipboardOnly(text)

    /** Reads current clipboard text or visible screen text so another phone can pull it. */
    fun pullClipboardOrVisibleText(): String {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val cs = clip.getItemAt(0).coerceToText(this)?.toString()?.trim()
                if (!cs.isNullOrEmpty()) return cs.take(2000)
            }
        } catch (_: Exception) {
        }
        val sb = StringBuilder()
        try {
            val root = rootInActiveWindow ?: return ""
            collectVisibleText(root, sb, 0)
        } catch (_: Exception) {
        }
        return sb.toString().trim().take(2000)
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 14 || sb.length >= 1800) return
        val t = node.text?.toString()?.trim()
        if (!t.isNullOrEmpty()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(t)
        }
        for (i in 0 until node.childCount) {
            val ch = node.getChild(i) ?: continue
            collectVisibleText(ch, sb, depth + 1)
            ch.recycle()
        }
    }

    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val ch = node.getChild(i) ?: continue
            val found = findEditable(ch)
            ch.recycle()
            if (found != null) return found
        }
        return null
    }
}
