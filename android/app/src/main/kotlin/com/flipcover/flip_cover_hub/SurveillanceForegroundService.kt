package com.flipcover.flip_cover_hub

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CaptureRequest
import android.provider.Settings
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Range
import android.util.Rational
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Environment
import android.os.StatFs
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import org.json.JSONObject
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

// On-device AI timing (v1.10)
private const val PERSON_WATCH_MS = 4_000L   // look for people this long after motion
private const val VISIT_GAP_MS = 20_000L     // no person this long = the visit is over
private const val ADAPTIVE_HOLD_MS = 150_000L // keep the boosted quality this long after people leave
private const val MAX_SHOTS = 6              // face photos per visit
private const val SHOT_EVERY_MS = 2_500L
private const val MAX_SHOTS_FRONTAL = 14     // keep trying until the face is turned to the camera

class SurveillanceForegroundService : LifecycleService() {

    companion object {
        /** Average frame brightness below this = dark enough for the auto light. */
        private const val DARK_LUMA = 40

        private const val CHANNEL_ID = "flip_cctv_channel"
        private const val QUIET_CHANNEL_ID = "flip_cctv_quiet"
        private const val NOTIF_ID = 7788
        const val ACTION_START = "com.flipcover.flip_cover_hub.START_SURV"
        const val ACTION_STOP = "com.flipcover.flip_cover_hub.STOP_SURV"
        const val EXTRA_FROM_NOTIFICATION = "from_notification"
        const val ACTION_CAMERA_RECORD_PREPARE = "com.flipcover.flip_cover_hub.CAMERA_RECORD_PREPARE"
        const val ACTION_ENGINE_REC_STOP = "com.flipcover.flip_cover_hub.ENGINE_REC_STOP"
        const val ACTION_REFRESH_REMOTE = "com.flipcover.flip_cover_hub.REFRESH_REMOTE"

        /** Re-reads the Telegram / alert settings in a running CCTV service. */
        fun refreshRemote(context: Context) {
            if (!isServiceRunning) return
            try {
                context.startService(
                    Intent(context, SurveillanceForegroundService::class.java).apply { action = ACTION_REFRESH_REMOTE }
                )
            } catch (_: Exception) {
            }
        }

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        var isKeepAliveOnly: Boolean = false
            private set

        @Volatile
        var isEngineRecording: Boolean = false
            private set

        @Volatile
        var currentStatusText: String = "متوقف"
            private set

        @Volatile
        var currentTempC: Double = 0.0
            private set

        @Volatile
        var chunksRecorded: Int = 0
            private set

        @Volatile
        var currentEffectiveQuality: String = "HD"
            private set

        @Volatile
        var currentEffectiveFps: Int = 15
            private set

        @Volatile
        var isAdaptiveBoostedNow: Boolean = false
            private set

        @Volatile
        var fhdBoostUntilMs: Long = 0L
            private set

        fun boostRemainingSec(): Int {
            val left = fhdBoostUntilMs - System.currentTimeMillis()
            return if (left > 0L) ((left + 999L) / 1000L).toInt() else 0
        }

        fun setTimedFhdBoost(context: Context, minutes: Int): Int {
            if (minutes <= 0) {
                fhdBoostUntilMs = 0L
                applyQualitySettings(context)
                return 0
            }
            val clean = minutes.coerceIn(1, 180)
            fhdBoostUntilMs = System.currentTimeMillis() + clean * 60_000L
            applyQualitySettings(context)
            return clean
        }

        @Volatile
        private var instance: SurveillanceForegroundService? = null

        /**
         * A clean (no date stamp) upright photo from the running CCTV camera, for the zone
         * editor's background. Null when CCTV isn't running. Blocks up to ~8 s: worker thread only.
         */
        fun uiSnapshot(): ByteArray? {
            val s = instance ?: return null
            if (!isServiceRunning) return null
            return s.takeSnapshot(flash = false, stamp = false)
        }

        /** Immediately scans a fresh frame for faces and saves the best crop; returns (code, savedJpeg). */
        fun captureFaceNowBytes(context: Context): Pair<Int, ByteArray?> {
            val s = instance ?: return -1 to null
            if (!isServiceRunning) return -1 to null
            val raw = s.takeSnapshot(flash = false, stamp = false) ?: return -1 to null
            val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return 0 to null
            val fc = FaceCollector(context.applicationContext)
            return try {
                fc.offer(bmp)
                val jpeg = fc.finishVisit() ?: return 0 to null
                fc.lastSavedName?.let { n -> try { FaceBook.identifyNew(context, n, jpeg) } catch (_: Throwable) { null } }
                DailyStats.add(context, DailyStats.FACES)
                DailyStats.saveFaceThumb(context, jpeg)
                DailyStats.event(context, "👤", "لقطة وش يدوية")
                if (CctvPrefs.faceToTelegram(context) && CctvPrefs.alertsArmed(context) && CctvPrefs.telegramReady(context)) {
                    val time = SimpleDateFormat("HH:mm", Locale.US).format(Date())
                    val label = CctvPrefs.camLabel(context).ifBlank { "FlipGuard" }
                    TelegramBot.sendPhoto(CctvPrefs.tgToken(context), CctvPrefs.tgChatId(context), jpeg, "👤 لقطة وش فورية $label — $time")
                }
                1 to jpeg
            } finally {
                fc.close()
            }
        }

        /** Immediately scans a fresh frame for faces and saves the best crop if found (1 = saved, 0 = no face, -1 = service stopped). */
        fun captureFaceNow(context: Context): Int = captureFaceNowBytes(context).first

        /** Switches between back and front camera permanently and rebinds the running service if active. Returns true if now front. */
        fun toggleLens(context: Context): Boolean {
            val cur = (CctvPrefs.getConfig(context)["lensKey"] as? String) == "front"
            val nextFront = !cur
            CctvPrefs.saveConfig(context, mapOf("lensKey" to if (nextFront) "front" else "back_main"))
            val s = instance
            if (s != null && isServiceRunning) {
                s.handler.post {
                    s.remoteFront = null
                    s.remoteZoom = null
                    if (nextFront) s.stopLightPattern()
                    DailyStats.event(context, "🔄", if (nextFront) "تم التحويل للكاميرا الأمامية" else "تم التحويل للكاميرا الخلفية")
                    s.startHeadlessCameraAfterStop()
                }
            }
            return nextFront
        }

        /** Turns flash/torch "on", "off", or "toggle" on the running service. Returns true if requested succeeded. */
        fun setRemoteTorch(context: Context, mode: String): Boolean {
            val s = instance ?: return false
            if (!isServiceRunning) return false
            val target = when (mode.lowercase()) {
                "toggle" -> if (s.torchOn) "off" else "on"
                "on" -> "on"
                else -> "off"
            }
            return s.liveHost.setLight(target)
        }

        fun isTorchOn(): Boolean = instance?.torchOn == true
        fun isFrontLens(context: Context): Boolean =
            instance?.effectiveFront() ?: ((CctvPrefs.getConfig(context)["lensKey"] as? String) == "front")

        /** Immediately applies quality / FPS / lockQuality / lens changes to a running surveillance service. */
        fun applyQualitySettings(context: Context) {
            val s = instance ?: return
            if (!isServiceRunning) return
            s.handler.post {
                if (CctvPrefs.lockQuality(context)) {
                    s.thermalLow = false
                    s.isCoolingPause = false
                    s.adaptiveBoosted = false
                    isAdaptiveBoostedNow = false
                }
                s.startHeadlessCameraAfterStop()
            }
        }

        fun setRemoteQuality(context: Context, quality: String, lock: Boolean? = null): String {
            val clean = if (quality in listOf("SD", "HD", "FHD")) quality else "HD"
            val upd = mutableMapOf<String, Any?>("quality" to clean)
            if (lock != null) upd["lockQuality"] = lock
            CctvPrefs.saveConfig(context, upd)
            applyQualitySettings(context)
            return clean
        }

        fun setRemoteCaptureMode(context: Context, mode: String): String {
            val clean = if (mode in listOf("av", "audio", "video")) mode else "av"
            CctvPrefs.saveConfig(context, mapOf("captureMode" to clean))
            return clean
        }

        /** A line to the owner's Telegram, when the bot is running. */
        fun tell(text: String) {
            instance?.bot?.send(text)
        }

        /** Switches a running surveillance to the saved capture mode (sound / picture / both). */
        fun applyCaptureMode(context: Context) {
            val s = instance ?: return
            if (!isServiceRunning) return
            s.handler.post { s.switchCaptureMode() }
        }

        fun start(context: Context) {
            // Remember that CCTV should be running so a system restart (null intent)
            // or an app update can bring it back, but a plain camera recording never does.
            CctvPrefs.setCctvShouldRun(context, true)
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        fun startCameraRecordPrepare(context: Context) {
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = ACTION_CAMERA_RECORD_PREPARE
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        fun stopCameraKeepAliveOnly(context: Context) {
            isEngineRecording = false
            isKeepAliveOnly = false
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = ACTION_ENGINE_REC_STOP
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            CctvPrefs.setCctvShouldRun(context, false)
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null

    /** Sound-only mode: the microphone recorder (the camera is off then). */
    private var audioRec: AudioChunkRecorder? = null
    private val audioRollRunnable = Runnable { rollAudio() }
    private var isStopping = false
    private var isCoolingPause = false

    /** Hot but not too hot: keep recording at 480p / 15 fps instead of pausing. */
    private var thermalLow = false
    private var lastAlertPhotoMs = 0L
    // First heat step (Android "moderate"): no quality boost, slower AI, screen allowed to sleep.
    @Volatile
    private var thermalWarm = false
    private var warmCoolSince = 0L
    /** Adaptive quality (idea #? from the suggestions list): while someone is in frame, the
     *  recording steps up one quality tier (never above FHD) at the next clip restart, then
     *  steps back down [ADAPTIVE_HOLD_MS] after they leave. Off while heat already lowered it. */
    private var adaptiveBoosted = false
    private var rebindOnResume = false
    private var isLowBatteryPause = false
    private var pausedByPhoneCall = false
    private var lastMotionMs = 0L
    private var prevMotionGrid: IntArray? = null
    private var lastMotionAnalysisMs = 0L
    private var recoveryAttempts = 0
    private var stampOverlay: TimestampOverlay? = null
    private var telephonyCallbackRef: Any? = null

    // Remote control (Telegram) + photo alerts
    private var imageCapture: ImageCapture? = null
    private var boundCamera: Camera? = null
    private var bot: TelegramBot? = null
    private var isRemotePause = false
    // Nobody around for a while: no clip, camera kept at its lowest just to notice motion.
    private var isIdleSaver = false
    private var lastSaverMsgMs = 0L
    private var saverWakeUntil = 0L
    private var lastAlertMs = 0L
    private var cameraReadyMs = 0L
    private var lastCharging: Boolean? = null
    private var torchOn = false

    // Live view from a web link (WebRTC)
    @Volatile
    private var live: LiveStreamer? = null
    private var analysisForLive = false

    @Volatile
    private var viewerWatching = false
    private var liveSig: String? = null

    // v2.4: camera controls from the viewer. Changes made while watching are temporary: a minute
    // after the last viewer leaves the camera goes back to its saved lens and zoom ("خليه الأساسي"
    // saves them). The auto light switches the torch on in the dark while someone watches or
    // something moves.
    @Volatile private var remoteFront: Boolean? = null
    @Volatile private var remoteZoom: Float? = null
    @Volatile private var sceneLuma = -1
    private var lastLumaMs = 0L
    @Volatile private var autoTorchOn = false
    private var torchByViewer = false
    private var torchChangedMs = 0L
    private var autoLightOffUntil = 0L
    private val camRevert = Runnable { revertCameraIfIdle() }

    // v2.5: light patterns from the viewer (main thread only).
    @Volatile private var lightMode = "off"
    private var lightStep = 0
    private var lightUntil = 0L
    private var holdUntil = 0L
    private val lightTick = Runnable { lightPatternStep() }

    // On-device AI (v1.10). Detector state lives on the analysis thread; face work on aiExecutor.
    private var personDetector: PersonDetector? = null
    private var personDetectorFailed = false
    private var faces: FaceCollector? = null
    private var personCheckUntil = 0L
    private var lastPersonRunMs = 0L
    private var lastPersonMs = 0L
    private var visitActive = false
    private var visitStartMs = 0L
    private var lastFaceFlushMs = 0L
    private var visitMaxPeople = 0
    private var visitShots = 0
    private var lastShotMs = 0L
    private var lastCrowdAlertMs = 0L
    private var maxCountThisHour = 0
    private var lastCountReportHour = -1

    @Volatile
    private var shotBusy = false
    @Volatile
    private var shotBusyAt = 0L
    private var zoneKey: String? = null
    private var zoneMask: BooleanArray? = null

    private val handler = Handler(Looper.getMainLooper())
    private val serviceExecutor by lazy { ContextCompat.getMainExecutor(this) }
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val faceOfferPool = Executors.newCachedThreadPool { r -> Thread(r, "fg-face").apply { isDaemon = true } }

    override fun onCreate() {
        super.onCreate()
        CrashGuard.install()
        instance = this
        OfflineQueue.init(this)
        // Owner's orders, open/close plan and shared faces (only does anything on a paired branch).
        NodeLink.start(this, object : NodeLink.Actions {
            override fun snap(): ByteArray? = remoteHandler.snap(false)
            override fun clip(sec: Int): java.io.File? = remoteHandler.clip(sec)
            override fun setPause(paused: Boolean) {
                if (paused != isRemotePause) remoteHandler.setRemotePause(paused)
            }
            override fun recording(): Boolean = remoteHandler.recording()
            override fun armedChanged() = remoteHandler.onArmedChanged(CctvPrefs.alertsArmed(this@SurveillanceForegroundService))
            override fun toggleLens(): Boolean = toggleLens(this@SurveillanceForegroundService)
            override fun setTorch(on: Boolean): Boolean = setRemoteTorch(this@SurveillanceForegroundService, if (on) "on" else "off")
            override fun faceSnap(): Int = captureFaceNow(this@SurveillanceForegroundService)
            override fun rename(newName: String) {
                val clean = newName.trim().take(40)
                if (clean.isEmpty()) return
                CctvPrefs.saveConfig(this@SurveillanceForegroundService, mapOf("camLabel" to clean))
                CloudLink.beatSoon()
            }
            override fun setQuality(q: String, lock: Boolean) {
                setRemoteQuality(this@SurveillanceForegroundService, q, lock)
            }
            override fun setCaptureMode(m: String) {
                setRemoteCaptureMode(this@SurveillanceForegroundService, m)
            }
        })
        // Samsung's camera refuses the flash while the Flip stands half open: watch the hinge
        // so the viewer can say why the light stays dark. On-change sensor: no battery cost.
        try {
            val sm = getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                sm.getDefaultSensor(android.hardware.Sensor.TYPE_HINGE_ANGLE)?.let {
                    sm.registerListener(hingeListener, it, android.hardware.SensorManager.SENSOR_DELAY_NORMAL)
                }
            }
        } catch (_: Exception) {
        }
    }

    @Volatile private var hingeDeg = -1f
    private val hingeListener = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            hingeDeg = e.values.firstOrNull() ?: -1f
        }

        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    }

    /**
     * Not fully open (closed or standing half open): Samsung's camera skips the flash then
     * ("skip flash mode when folding state" in the camera log, checked on the Flip 5).
     */
    private fun halfOpen() = hingeDeg >= 0f && hingeDeg < 160f

    private val chunkRollRunnable = Runnable { rotateChunk() }
    private val recoveryRunnable = Runnable { startHeadlessCamera() }
    private var adbTick = 0
    private val thermalMonitorRunnable = object : Runnable {
        override fun run() {
            if (isStopping) return
            checkThermalAndMotion()
            if (++adbTick % 4 == 0) AdbWifi.keepAlive(this@SurveillanceForegroundService)
            handler.postDelayed(this, 15_000L)
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val act = intent?.action
        if (act == ACTION_STOP && intent?.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false) == true && CloudLink.isLocked(this)) {
            // An old notification's stop button on a locked branch: ignored.
            return START_STICKY
        }
        if (act == ACTION_STOP) {
            isKeepAliveOnly = false
            isEngineRecording = false
            CameraEngine.stopRecording()
            shutdownService()
            return START_NOT_STICKY
        }

        if (act == ACTION_CAMERA_RECORD_PREPARE) {
            isStopping = false
            isKeepAliveOnly = true
            isEngineRecording = true
            createChannel()
            val text = "يسجل فيديو متواصل (إيقاف يدوي فقط)"
            if (!enterForeground(text)) fallbackForeground(buildNotification(text))
            acquireWakeLock()
            registerCallStateWatcher()
            CameraEngine.onForegroundServiceReady(this)
            return START_STICKY
        }

        if (act == ACTION_REFRESH_REMOTE) {
            if (isServiceRunning) {
                restartBot()
                // Only when the live link itself changed: a Telegram or alert setting must
                // not cut off someone who is watching right now.
                if (currentLiveSig() != liveSig) restartLive()
                // A new saved angle (wide / normal) applies right away, without a new clip.
                boundCamera?.let { if (remoteZoom == null) applyZoom(it) }
                // Motion alerts and the live view need the analysis stream: rebind if that changed.
                if (wantsAnalysis() != analysisBound || CctvPrefs.liveEnabled(this) != analysisForLive) {
                    startHeadlessCameraAfterStop()
                }
            }
            return START_STICKY
        }

        if (act == ACTION_ENGINE_REC_STOP) {
            isEngineRecording = false
            isKeepAliveOnly = false
            if (!isServiceRunning) {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_STICKY
        }

        // A null intent means Android restarted us after killing the process (START_STICKY).
        // Only resume when CCTV was actually running; a normal camera recording must not
        // silently turn into a background CCTV session.
        if (act == null && !CctvPrefs.shouldCctvRun(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!isServiceRunning) {
            createChannel()
            // Android 14+ refuses the camera to a service started from the background (a
            // scheduled start with the screen off, a restart after the system killed us).
            // That used to crash the app; now we wait for the owner instead.
            if (!enterForeground("جاري تشغيل كاميرا المراقبة الخلفية...")) {
                waitForUser()
                return START_STICKY
            }
            stopWaitingForUser()
            isStopping = false
            isKeepAliveOnly = false
            isServiceRunning = true
            chunksRecorded = 0
            // Already hot (a restart after an update, a scheduled start after a warm day):
            // begin at 480p instead of starting at full quality and rebinding 15 s later.
            thermalLow = startsHot()
            setScreenStayOn(true) // a screen setting left off by a crash while warm comes back
            if (TurnCreds.mode(this) != "off") Thread { try { TurnCreds.iceJson(applicationContext) } catch (_: Exception) {} }.start()
            isCoolingPause = false
            rebindOnResume = false
            log("start: quality=${effectiveQuality()} temp=${"%.1f".format(currentTempC)} hot=$thermalLow mic=$micInForeground")
            if (thermalLow) DailyStats.event(this, "🌡️", "بدأ والموبايل سخن (${"%.1f".format(currentTempC)}°C): بيسجل بجودة 480")
            CameraEngine.releaseForBackgroundService()
            acquireWakeLock()
            registerCallStateWatcher()
            handler.postDelayed({ startHeadlessCamera() }, 350L)
            handler.removeCallbacks(thermalMonitorRunnable)
            handler.postDelayed(thermalMonitorRunnable, 15_000L)
            restartBot()
            restartLive()
            // The PC archiver fetches each day over Wi-Fi: keep the little server up.
            if (CctvPrefs.pcArchive(this)) LocalFileServer.shared(this).start()
            DailyPackJobService.schedule(this)
            ShopAnnouncer.start(this)
            DailyStats.event(this, "🎥", "المراقبة اشتغلت")
            bot?.send("🎥 المراقبة اشتغلت على ${CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }}", keyboard = true)
                ?: sendTelegramAlert("🎥 بدأت خدمة المراقبة الخلفية على FlipGuard")
        }
        return START_STICKY
    }

    // ───────────────────────── foreground start (camera / microphone) ─────────────────────────

    /** False when Android gave the service the camera but not the microphone: record video only. */
    @Volatile
    private var micInForeground = true
    private var waitingForUser = false
    private var userPresentReceiver: android.content.BroadcastReceiver? = null

    /**
     * Becomes a camera (+ microphone) foreground service. Returns false when Android refuses
     * the camera, which happens on Android 14+ when we were started from the background.
     */
    private fun enterForeground(text: String): Boolean {
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n)
            micInForeground = true
            return true
        }
        val cam = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        val mic = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        for (type in if (hasMic) listOf(cam or mic, cam) else listOf(cam)) {
            try {
                startForeground(NOTIF_ID, n, type)
                micInForeground = type and mic != 0
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    /** A foreground start that never needs the camera, so the system doesn't kill the app. */
    private fun fallbackForeground(n: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        true
    } catch (_: Exception) {
        false
    }

    /**
     * The camera was refused: keep a small "waiting" notification, tell the owner, and
     * start for real the moment the phone is unlocked (or the notification is tapped).
     */
    private fun waitForUser() {
        val first = !waitingForUser
        if (first) log("camera refused in background: waiting for unlock")
        waitingForUser = true
        currentStatusText = "مستني تفتح الموبايل عشان المراقبة تبدأ"
        val tap = PendingIntent.getActivity(
            this, 2,
            Intent(this, CctvLaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FlipGuard — المراقبة مستنياك")
            .setContentText("أندرويد مش سامح بفتح الكاميرا والموبايل مقفول. افتح الموبايل أو دوس هنا وهتبدأ لوحدها.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("أندرويد مش سامح بفتح الكاميرا والموبايل مقفول. افتح الموبايل أو دوس هنا وهتبدأ لوحدها."))
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setColor(0xFFE53935.toInt())
            .setContentIntent(tap)
            .setOngoing(true)
            .build()
        if (!fallbackForeground(n)) {
            stopSelf()
            return
        }
        if (userPresentReceiver == null) {
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    if (waitingForUser && !isServiceRunning) ScheduleAlarmReceiver.startCctvReliably(applicationContext)
                }
            }
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            try {
                ContextCompat.registerReceiver(this, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
                userPresentReceiver = r
            } catch (_: Exception) {
            }
        }
        if (first) {
            sendTelegramAlert(
                "⚠️ المراقبة على ${CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }} ما قدرتش تبدأ لوحدها: " +
                    "أندرويد مش سامح بفتح الكاميرا والموبايل مقفول. هتبدأ أول ما حد يفتح الموبايل."
            )
        }
    }

    private fun stopWaitingForUser() {
        waitingForUser = false
        userPresentReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        userPresentReceiver = null
    }

    private var analysisBound = false
    private var isRebinding = false

    private fun wantsMotion(): Boolean {
        val motionOnly = CctvPrefs.getConfig(this)["motionOnly"] as? Boolean ?: false
        return motionOnly || (CctvPrefs.motionAlert(this) && CctvPrefs.telegramReady(this)) || CctvPrefs.faceShots(this) ||
            CctvPrefs.idleSaver(this) != "off"
    }

    private fun wantsAnalysis(): Boolean = wantsMotion() || CctvPrefs.liveEnabled(this)

    private fun currentLiveSig(): String =
        if (CctvPrefs.liveEnabled(this)) "on|" + CctvPrefs.liveSecrets(this).first else "off"

    private fun restartLive() {
        FlipRemoteAccessibility.pauseStandby()
        LanRemoteServer.ensureStarted(applicationContext)
        live?.stop()
        live = null
        liveSig = currentLiveSig()
        if (viewerWatching) {
            viewerWatching = false
            updateNotification(currentStatusText)
        }
        if (!CctvPrefs.liveEnabled(this)) return
        live = LiveStreamer(applicationContext, liveHost).also { it.start() }
    }

    private val viewerSeen = HashMap<String, Long>()

    private val liveHost = object : LiveStreamer.Host {
        override fun setTorch(on: Boolean): Boolean = setLight(if (on) "on" else "off")

        override fun setLight(mode: String): Boolean {
            val cam = boundCamera ?: return false
            val latch = CountDownLatch(1)
            var ok = false
            handler.post {
                ok = startLight(cam, mode)
                latch.countDown()
            }
            latch.await(3, TimeUnit.SECONDS)
            return ok
        }

        override fun temperatureC(): Float = currentTempC.toFloat()

        override fun status(): JSONObject {
            val ctx = this@SurveillanceForegroundService
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val cam = boundCamera
            val zs = try {
                cam?.cameraInfo?.zoomState?.value
            } catch (_: Exception) {
                null
            }
            return JSONObject()
                .put("label", CctvPrefs.camLabel(ctx).ifBlank { "FlipGuard" })
                .put("battery", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                .put("charging", PowerState.plugged(ctx))
                .put("temp", Math.round(currentTempC * 10) / 10.0)
                .put("rec", activeRecording != null && !isRemotePause)
                .put("torch", torchOn)
                // Camera controls (v2.4)
                .put("zoom", ((zs?.zoomRatio ?: 1f) * 10).roundToInt() / 10.0)
                .put("minZoom", (zs?.minZoomRatio ?: 1f).toDouble())
                .put("maxZoom", (zs?.maxZoomRatio ?: 1f).toDouble())
                .put("front", effectiveFront())
                .put("flashUnit", try { cam?.cameraInfo?.hasFlashUnit() == true } catch (_: Exception) { false })
                .put("autoLight", CctvPrefs.autoLight(ctx))
                .put("autoOn", autoTorchOn)
                .put("dark", sceneLuma in 0 until DARK_LUMA)
                .put("camTemp", remoteFront != null || remoteZoom != null)
                .put("light", lightMode)
                .put("halfOpen", halfOpen())
                .put("hinge", hingeDeg.roundToInt())
        }

        override fun setZoom(z: Float): Boolean {
            if (boundCamera == null) return false
            handler.post {
                remoteZoom = z
                boundCamera?.let { applyZoom(it) }
            }
            return true
        }

        override fun setFront(front: Boolean): Boolean {
            if (boundCamera == null) return false
            handler.post {
                if (effectiveFront() == front) return@post
                remoteFront = front
                remoteZoom = null
                // The front camera has no light.
                if (front) {
                    stopLightPattern()
                    torchOn = false
                    autoTorchOn = false
                }
                log("camera: switching to ${if (front) "front" else "back"} from the viewer")
                startHeadlessCameraAfterStop()
            }
            return true
        }

        override fun saveCamera(): Boolean {
            val ctx = this@SurveillanceForegroundService
            val z = try {
                boundCamera?.cameraInfo?.zoomState?.value?.zoomRatio
            } catch (_: Exception) {
                null
            } ?: return false
            CctvPrefs.setCamDefaults(ctx, (z * 10).roundToInt() / 10f, effectiveFront())
            remoteFront = null
            remoteZoom = null
            DailyStats.event(ctx, "📷", "اتحفظ شكل الكاميرا الأساسي من البث (زوم ${"%.1f".format(Locale.US, z)}×)")
            return true
        }

        override fun setAutoLight(on: Boolean) {
            CctvPrefs.setAutoLight(this@SurveillanceForegroundService, on)
            autoLightOffUntil = 0L
            handler.post { autoLightStep() }
        }

        override fun snapshot(): ByteArray? = takeSnapshot(false, stamp = true)

        override fun dash(): JSONObject {
            val ctx = this@SurveillanceForegroundService
            val st = LoopStorageManager.getStats(ctx)
            return DailyStats.dash(ctx)
                .put("freeGb", Math.round(st.freeGb * 10) / 10.0)
                .put("personOnly", personAlertsActive())
                .put("telegram", CctvPrefs.telegramReady(ctx))
                .put("gemini", CctvPrefs.geminiDescribe(ctx) && GeminiClient.key(ctx).isNotEmpty())
                .put("hotNow", thermalLow)
                .put("cooling", isCoolingPause)
        }

        override fun faceThumbs(): List<Pair<Long, ByteArray>> = DailyStats.faceThumbs(this@SurveillanceForegroundService)

        override fun setArmed(on: Boolean) {
            val ctx = this@SurveillanceForegroundService
            CctvPrefs.setAlertsArmed(ctx, on)
            lastAlertMs = 0L
            DailyStats.event(ctx, if (on) "🛡️" else "🙋", if (on) "الإنذارات اشتغلت من المتصفح" else "الإنذارات اتقفلت من المتصفح")
            bot?.send(if (on) "🛡️ الإنذارات اشتغلت من صفحة البث" else "🙋 الإنذارات اتقفلت من صفحة البث (التسجيل مكمّل)")
        }

        override fun onViewerChanged(watching: Boolean) {
            handler.post {
                viewerWatching = watching
                if (watching) exitIdleSaver("حد فتح البث")
                if (isServiceRunning) updateNotification(currentStatusText)
                handler.removeCallbacks(camRevert)
                if (!watching) {
                    handler.postDelayed(camRevert, 60_000L)
                    // Blinking with nobody watching only drains the battery: stop it. A steady
                    // light stays until the camera goes back to normal a minute later.
                    if (lightMode != "off" && lightMode != "on") boundCamera?.let { startLight(it, "off", quiet = true) }
                }
                autoLightStep()
            }
        }

        // The owner should know whenever someone opens the live view, and who.
        override fun onViewerJoined(who: String) {
            val ctx = this@SurveillanceForegroundService
            // Viewers reconnect by themselves after a drop: tell the owner once per half hour per phone.
            val now = System.currentTimeMillis()
            synchronized(viewerSeen) {
                if (now - (viewerSeen[who] ?: 0L) < 30 * 60_000L) {
                    viewerSeen[who] = now
                    return
                }
                viewerSeen[who] = now
            }
            DailyStats.add(ctx, DailyStats.VIEWERS)
            DailyStats.event(ctx, "👁️", "$who فتح البث المباشر")
            bot?.send("👁️ $who فتح البث المباشر دلوقتي. لو مش إنت، افصله من \"مشاهدة\" ← \"الموبايل ده هو الكاميرا؟\".")
        }
    }

    // ───── v2.4 camera controls: lens, zoom, auto light ─────

    private fun effectiveFront(): Boolean =
        remoteFront ?: ((CctvPrefs.getConfig(this)["lensKey"] as? String) == "front")

    /** The viewer's zoom while watching, else the saved one (0.5 = the wide lens). */
    private fun applyZoom(cam: Camera) {
        val want = remoteZoom ?: CctvPrefs.camZoom(this)
        try {
            val zs = cam.cameraInfo.zoomState.value
            val z = if (zs != null) want.coerceIn(zs.minZoomRatio, zs.maxZoomRatio) else want.coerceAtLeast(1f)
            cam.cameraControl.setZoomRatio(z)
        } catch (_: Exception) {
        }
    }

    /** A minute after the last viewer left: back to the saved lens and zoom, viewer's torch off. */
    private fun revertCameraIfIdle() {
        if (viewerWatching || !isServiceRunning) return
        stopLightPattern()
        lightMode = "off"
        if (torchByViewer && torchOn && !autoTorchOn) {
            try {
                boundCamera?.cameraControl?.enableTorch(false)
            } catch (_: Exception) {
            }
            torchOn = false
        }
        torchByViewer = false
        val lensChanged = remoteFront != null && remoteFront != ((CctvPrefs.getConfig(this)["lensKey"] as? String) == "front")
        val zoomChanged = remoteZoom != null
        remoteFront = null
        remoteZoom = null
        if (lensChanged) {
            log("camera: back to the saved lens")
            startHeadlessCameraAfterStop()
        } else if (zoomChanged) {
            boundCamera?.let { applyZoom(it) }
        }
    }

    /** Average brightness of a frame (0-255), sampled sparsely: cheap enough every 2 s. */
    private fun meanLuma(img: ImageProxy): Int {
        val plane = img.planes[0]
        val buf = plane.buffer
        val stride = plane.rowStride
        val limit = buf.limit()
        var sum = 0L
        var n = 0
        var y = 0
        while (y < img.height) {
            var x = 0
            while (x < img.width) {
                val i = y * stride + x
                if (i < limit) {
                    sum += buf.get(i).toInt() and 0xFF
                    n++
                }
                x += 16
            }
            y += 16
        }
        return if (n == 0) -1 else (sum / n).toInt()
    }

    /**
     * Auto light: in the dark, torch on while someone watches or for a minute after something
     * moved. Motion right after the torch itself switched (the camera adjusting) doesn't count,
     * or it would keep switching itself on and off.
     */
    private fun autoLightStep() {
        val cam = boundCamera ?: return
        // The owner is driving the light by hand: leave it alone.
        if (lightMode != "off") return
        val now = System.currentTimeMillis()
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryOk = PowerState.plugged(this) || bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) >= 30
        val recentMotion = lastMotionMs > torchChangedMs + 4_000L && now - lastMotionMs < 60_000L
        val want = CctvPrefs.autoLight(this) && CctvPrefs.allowFlash(this) && isServiceRunning &&
            !isCoolingPause && batteryOk && now >= autoLightOffUntil && (viewerWatching || recentMotion)
        try {
            if (autoTorchOn) {
                if (!want) {
                    cam.cameraControl.enableTorch(false)
                    torchOn = false
                    autoTorchOn = false
                    torchChangedMs = now
                    log("auto light off")
                }
            } else if (want && !torchOn && sceneLuma in 0 until DARK_LUMA && cam.cameraInfo.hasFlashUnit()) {
                cam.cameraControl.enableTorch(true)
                torchOn = true
                autoTorchOn = true
                torchChangedMs = now
                log("auto light on: luma=$sceneLuma watching=$viewerWatching")
            }
        } catch (_: Exception) {
        }
    }

    // ───── v2.5 light patterns ─────
    // Even entries: light on for that many ms; odd entries: off.
    private val lightPatterns = mapOf(
        "traffic" to longArrayOf(1000, 1000),
        "fast" to longArrayOf(250, 250),
        "strobe" to longArrayOf(60, 110),
        "once" to longArrayOf(1500),
        "double" to longArrayOf(180, 180, 180, 1500),
        "sos" to longArrayOf(
            200, 200, 200, 200, 200, 600,
            650, 200, 650, 200, 650, 600,
            200, 200, 200, 200, 200, 1800
        ),
    )

    private fun torchRaw(cam: Camera, on: Boolean) {
        if (torchOn == on) return
        try {
            cam.cameraControl.enableTorch(on)
            torchOn = on
        } catch (_: Exception) {
        }
    }

    private fun stopLightPattern() {
        handler.removeCallbacks(lightTick)
    }

    /** Main thread. Starts [mode]; false when this camera has no light. */
    private fun startLight(cam: Camera, mode: String, quiet: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (mode != "off" && !(try { cam.cameraInfo.hasFlashUnit() } catch (_: Exception) { false })) return false
        // The owner's own choice wins over the auto light; "off" keeps it off for 10 minutes.
        autoTorchOn = false
        torchChangedMs = now
        if (mode == "hold" && lightMode == "hold") {
            holdUntil = now + 1_200L
            return true
        }
        stopLightPattern()
        lightMode = mode
        when (mode) {
            "off" -> {
                torchRaw(cam, false)
                torchByViewer = false
                if (!quiet) autoLightOffUntil = now + 10 * 60_000L
            }
            "on" -> {
                torchRaw(cam, true)
                torchByViewer = true
            }
            "hold" -> {
                // On while the viewer keeps saying "still pressed"; off by itself if they vanish.
                holdUntil = now + 1_200L
                torchRaw(cam, true)
                torchByViewer = true
                handler.postDelayed(lightTick, 300L)
            }
            else -> {
                lightStep = 0
                lightUntil = now + if (mode == "strobe") 60_000L else 120_000L
                torchByViewer = true
                lightPatternStep()
            }
        }
        if (!quiet) log("light: $mode from the viewer")
        return true
    }

    private fun lightPatternStep() {
        val cam = boundCamera
        val now = System.currentTimeMillis()
        if (cam == null || !isServiceRunning) {
            lightMode = "off"
            return
        }
        if (lightMode == "hold") {
            if (now > holdUntil) {
                torchRaw(cam, false)
                torchByViewer = false
                lightMode = "off"
            } else {
                handler.postDelayed(lightTick, 300L)
            }
            return
        }
        val p = lightPatterns[lightMode] ?: return
        if (now > lightUntil || (lightMode == "once" && lightStep >= p.size)) {
            torchRaw(cam, false)
            torchByViewer = false
            lightMode = "off"
            return
        }
        if (lightStep >= p.size) lightStep = 0
        torchRaw(cam, lightStep % 2 == 0)
        val wait = p[lightStep]
        lightStep++
        handler.postDelayed(lightTick, wait)
    }

    /** Stops the current clip cleanly, then rebinds the camera with the new use cases. */
    private fun startHeadlessCameraAfterStop() {
        val rec = activeRecording
        if (rec == null) {
            startHeadlessCamera()
            return
        }
        // The Finalize callback would start the next chunk on the old binding; hold it.
        isRebinding = true
        try {
            rec.stop()
        } catch (_: Exception) {
        }
        handler.postDelayed({
            isRebinding = false
            startHeadlessCamera()
        }, 1500L)
    }

    private fun restartBot() {
        bot?.stop()
        bot = null
        if (!CctvPrefs.telegramReady(this) || !CctvPrefs.remoteEnabled(this)) return
        bot = TelegramBot(applicationContext, remoteHandler).also { it.start() }
    }

    private val remoteHandler = object : TelegramBot.Handler {
        override fun snap(flash: Boolean): ByteArray? = takeSnapshot(flash, stamp = true)

        // Same path as the live page: "off" also stops a blinking pattern from the bot's panel.
        override fun setTorch(on: Boolean): Boolean = liveHost.setLight(if (on) "on" else "off")

        override fun statusText(): String = buildStatusText()

        override fun reportText(): String = this@SurveillanceForegroundService.reportText()

        override fun setRemotePause(paused: Boolean) {
            handler.post {
                isRemotePause = paused
                if (paused) {
                    updateNotification("التسجيل متوقف مؤقتاً من تليجرام")
                    try {
                        stopAudioPiece(); activeRecording?.stop()
                    } catch (_: Exception) {
                    }
                } else {
                    startNewChunk()
                }
            }
        }

        override fun onArmedChanged(armed: Boolean) {
            lastAlertMs = 0L
        }

        override fun liveLink(): String? =
            if (CctvPrefs.liveEnabled(this@SurveillanceForegroundService)) CctvPrefs.liveUrl(this@SurveillanceForegroundService) else null

        override fun clip(sec: Int): java.io.File? = cutRecentClip(sec)

        override fun setLight(mode: String): Boolean = liveHost.setLight(mode)

        override fun recording(): Boolean = activeRecording != null && !isRemotePause
    }

    @Volatile
    private var finalizeWaiter: ((android.net.Uri, Long) -> Unit)? = null

    /**
     * The bot's "🎥 فيديو": closes the clip being recorded (a new one starts right after,
     * ~1 s gap), then cuts its last [sec] seconds into a small MP4. Worker thread; null = not possible.
     */
    private fun cutRecentClip(sec: Int): java.io.File? {
        if (audioMode() || activeRecording == null || isRemotePause) return null
        val latch = CountDownLatch(1)
        var uri: android.net.Uri? = null
        var durMs = 0L
        finalizeWaiter = { u, d -> uri = u; durMs = d; latch.countDown() }
        handler.post { rotateChunk() }
        if (!latch.await(20, TimeUnit.SECONDS)) {
            finalizeWaiter = null
            return null
        }
        val u = uri ?: return null
        if (durMs < 1_000L) return null
        val out = java.io.File(cacheDir, "tg_clip_${System.currentTimeMillis()}.mp4")
        val err = ClipCutter.cut(applicationContext, u, (durMs - sec * 1000L).coerceAtLeast(0L), durMs, out)
        if (err != null || out.length() < 1000) {
            log("bot clip failed: $err")
            out.delete()
            return null
        }
        return out
    }

    /**
     * Takes a still photo (full resolution when ImageCapture could be bound), rotates it
     * upright, shrinks it for Telegram and stamps the date/time on it, like the video.
     * Blocks the calling worker thread for up to ~8 seconds.
     */
    private fun takeSnapshot(flash: Boolean, stamp: Boolean): ByteArray? {
        val (jpeg, rotation) = captureStill(flash) ?: return null
        return try {
            finishSnapshot(jpeg, rotation, stamp)
        } catch (_: Throwable) {
            null
        }
    }

    /** Upright full-resolution photo (at most ~2000 px) for the face finder. */
    private fun captureStillBitmap(): Bitmap? {
        val (jpeg, rotation) = captureStill(false) ?: return null
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
            var sample = 1
            while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= 2000) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            if (rotation == 0) decoded
            else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
                .also { if (it !== decoded) decoded.recycle() }
        } catch (_: Throwable) {
            null
        }
    }

    /** Raw JPEG + rotation from the still camera. Must not be called on the analysis thread. */
    private fun captureStill(flash: Boolean): Pair<ByteArray, Int>? {
        val ic = imageCapture ?: return null
        val latch = CountDownLatch(1)
        var result: Pair<ByteArray, Int>? = null
        handler.post {
            try {
                ic.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
                ic.takePicture(analysisExecutor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        try {
                            val buf = image.planes[0].buffer
                            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                            result = bytes to image.imageInfo.rotationDegrees
                        } catch (_: Exception) {
                        } finally {
                            image.close()
                            latch.countDown()
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        latch.countDown()
                    }
                })
            } catch (_: Exception) {
                latch.countDown()
            }
        }
        latch.await(8, TimeUnit.SECONDS)
        return result
    }

    private fun finishSnapshot(jpeg: ByteArray, rotation: Int, stamp: Boolean): ByteArray {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= 1600) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return jpeg
        val upright = if (rotation != 0) {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
                .also { if (it !== decoded) decoded.recycle() }
        } else decoded
        val bmp = if (upright.isMutable) upright else upright.copy(Bitmap.Config.ARGB_8888, true).also { upright.recycle() }
        if (stamp && CctvPrefs.isStampEnabled(this)) {
            val c = Canvas(bmp)
            val size = bmp.width / 34f
            val text = SimpleDateFormat("yyyy-MM-dd EEE HH:mm:ss", Locale.US).format(Date()) +
                CctvPrefs.camLabel(this).let { if (it.isBlank()) "" else "  $it" }
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = Color.WHITE; isFakeBoldText = true }
            val bg = Paint().apply { color = 0x99000000.toInt() }
            val w = p.measureText(text)
            c.drawRect(size * 0.4f, size * 0.4f, size * 1.4f + w, size * 1.9f, bg)
            c.drawText(text, size * 0.9f, size * 1.5f, p)
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun buildStatusText(): String {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = PowerState.plugged(this)
        val freeGb = try {
            val st = StatFs(Environment.getExternalStorageDirectory().path)
            st.availableBytes / 1_073_741_824.0
        } catch (_: Exception) {
            -1.0
        }
        val state = when {
            isRemotePause -> "⏸️ متوقف مؤقتاً من تليجرام"
            isCoolingPause -> "🌡️ وقفة تبريد"
            thermalLow && activeRecording != null -> "🔴 بيسجل بجودة أقل عشان سخن (مقطع #$chunksRecorded)"
            isLowBatteryPause -> "🔋 وقفة بطارية ضعيفة"
            isIdleSaver -> "😴 توفير: مفيش حركة، هيسجل أول ما حد يتحرك"
            activeRecording != null -> "🔴 بيسجل (مقطع #$chunksRecorded)"
            else -> "👀 مستني حركة"
        }
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }
        return buildString {
            appendLine("📊 ${CctvPrefs.camLabel(this@SurveillanceForegroundService).ifBlank { "FlipGuard" }}")
            appendLine(state)
            appendLine("🔋 البطارية: $level%${if (charging) " ⚡ على الشاحن" else " (مش على الشاحن)"}")
            appendLine("🌡️ الحرارة: ${"%.1f".format(currentTempC)}°C")
            if (freeGb >= 0) appendLine("💾 مساحة فاضية: ${"%.1f".format(freeGb)} GB")
            appendLine("🛡️ إنذار الحركة: ${if (CctvPrefs.alertsArmed(this@SurveillanceForegroundService) && CctvPrefs.motionAlert(this@SurveillanceForegroundService)) "شغال" else "مقفول"}")
            if (personAlertsActive()) appendLine("🧍 الإنذار بيجي لما يظهر شخص بس")
            if (CctvPrefs.zones(this@SurveillanceForegroundService).isNotEmpty()) appendLine("🟩 مراقبة مناطق محددة بس")
            if (torchOn) appendLine("💡 النور شغال")
            append("FlipGuard v$version")
        }
    }

    /** True when alerts wait for a person (the detector loaded and the setting is on). */
    private fun personAlertsActive(): Boolean = CctvPrefs.personOnly(this) && !personDetectorFailed

    /** Could an alert be sent right now (armed, Telegram ready, not in the cooldown)? */
    private fun alertPossible(now: Long): Boolean =
        CctvPrefs.motionAlert(this) && CctvPrefs.alertsArmed(this) && CctvPrefs.telegramReady(this) &&
            now - cameraReadyMs >= 20_000L && now - lastAlertMs >= CctvPrefs.alertCooldownMs(this)

    /** Sends a photo to Telegram when motion (or a person) shows up, at most once per cooldown. */
    private fun maybeSendMotionAlert(person: Boolean) {
        val now = System.currentTimeMillis()
        // ignore the exposure settling right after start, and respect the cooldown
        if (!alertPossible(now)) return
        lastAlertMs = now
        val token = CctvPrefs.tgToken(this)
        val chat = CctvPrefs.tgChatId(this)
        // Fewer photos: one when it starts, then words only for N minutes (the 📸 button gets one any time).
        val gapMs = CctvPrefs.alertPhotoGapMin(this) * 60_000L
        val withPhoto = gapMs == 0L || now - lastAlertPhotoMs >= gapMs
        if (withPhoto) lastAlertPhotoMs = now
        networkExecutor.execute {
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
            val what = if (person) "🚶 فيه شخص في $label" else "🚨 حركة في $label"
            DailyStats.add(this, DailyStats.ALERTS)
            if (!person) DailyStats.event(this, "🚨", "إنذار حركة اتبعت على تليجرام")
            if (!withPhoto) {
                TelegramBot.sendText(token, chat, "$what تاني — $time (📸 صورة لو عايز تشوف)")
                return@execute
            }
            var jpeg = takeSnapshot(flash = false, stamp = true)
            // Boxes on the people and their faces, from the detector's latest look.
            val boxes = lastPeople
            if (jpeg != null && person && boxes.isNotEmpty() && System.currentTimeMillis() - lastPeopleMs < 4_000L && CctvPrefs.alertBoxes(this)) {
                val m = boxMarker ?: FaceCollector(applicationContext).also { boxMarker = it }
                jpeg = m.markJpeg(jpeg, boxes, lastPeopleAspect)
            }
            val caption = "$what — $time\nابعت 🔔 جرس أو رسالة صوتية تتسمع في المكان"
            val msgId = if (jpeg != null) TelegramBot.sendPhotoId(token, chat, jpeg, caption) else 0L
            if (msgId == 0L) TelegramBot.sendText(token, chat, caption)
            if (jpeg != null) MyCloudUploader.uploadEmergencySnapshotAsync(applicationContext, jpeg, what)
            var aiDesc: String? = null
            // Gemini (owner's key): what's in the photo, in words, written under the same photo.
            if (jpeg != null && CctvPrefs.geminiDescribe(this) && GeminiClient.key(this).isNotEmpty()) {
                GeminiClient.describe(this, jpeg)?.let {
                    aiDesc = it
                    if (msgId > 1L) TelegramBot.editCaption(token, chat, msgId, "$what — $time\n🤖 $it")
                    else TelegramBot.sendText(token, chat, "🤖 $it")
                    DailyStats.event(this, "🤖", it)
                }
            }
            MyCloudUploader.recordTimelineEvent(applicationContext, "alert", what, System.currentTimeMillis(), aiDesc)
        }
    }

    /** Sends a Telegram alert when the shop gets crowded (at most once per cooldown). */
    private fun maybeSendCrowdAlert(seen: Int, now: Long) {
        if (!CctvPrefs.crowdAlert(this) || !CctvPrefs.alertsArmed(this) || !CctvPrefs.telegramReady(this)) return
        if (seen < CctvPrefs.crowdThreshold(this)) return
        if (now - lastCrowdAlertMs < CctvPrefs.crowdCooldownMs(this)) return
        lastCrowdAlertMs = now
        val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        sendTelegramAlert("👥 زحمة في $label: $seen شخص دلوقتي — $time")
        DailyStats.event(this, "👥", "زحمة: $seen شخص")
    }

    /** Sends the peak person-count seen in the hour that just ended (checked every 15 s). */
    private fun maybeSendHourlyCount() {
        if (!CctvPrefs.countReport(this) || !CctvPrefs.telegramReady(this)) return
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        if (hour == lastCountReportHour) return
        val wasTracking = lastCountReportHour != -1
        val peak = maxCountThisHour
        lastCountReportHour = hour
        maxCountThisHour = 0
        if (!wasTracking) return // don't fire on the very first check after a (re)start
        val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
        sendTelegramAlert(
            if (peak > 0) "👥 أقصى عدد أشخاص في $label الساعة اللي فاتت: $peak"
            else "👥 $label: محدش اتشاف الساعة اللي فاتت"
        )
    }

    /** Today's summary for Telegram (daily at the chosen hour, or /report). */
    private fun reportText(): String {
        val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
        val day = SimpleDateFormat("EEEE d/M", Locale("ar")).format(Date())
        val alerts = DailyStats.get(this, DailyStats.ALERTS)
        val visits = DailyStats.get(this, DailyStats.VISITS)
        val faces = DailyStats.get(this, DailyStats.FACES)
        val clips = DailyStats.get(this, DailyStats.CLIPS)
        val hot = DailyStats.get(this, DailyStats.HOT)
        val pauses = DailyStats.get(this, DailyStats.PAUSES)
        val viewers = DailyStats.get(this, DailyStats.VIEWERS)
        val maxT = DailyStats.maxTemp(this)
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val freeGb = try {
            StatFs(Environment.getExternalStorageDirectory().path).availableBytes / 1_073_741_824.0
        } catch (_: Exception) {
            -1.0
        }
        return buildString {
            appendLine("📋 تقرير النهارده — $label")
            appendLine("📅 $day")
            appendLine()
            appendLine("🚶 زيارات (ناس دخلت): $visits")
            if (CctvPrefs.lineMode(this@SurveillanceForegroundService) != 0) {
                appendLine("🚪 عدّاد الباب: دخل ${DailyStats.get(this@SurveillanceForegroundService, DailyStats.LINE_IN)} — خرج ${DailyStats.get(this@SurveillanceForegroundService, DailyStats.LINE_OUT)}")
            }
            appendLine("🚨 إنذارات اتبعتت: $alerts")
            appendLine("👤 لقطات وشوش اتحفظت: $faces")
            val staff = FaceBook.staffAttendanceToday(this@SurveillanceForegroundService)
            if (staff.isNotEmpty()) {
                val tf = SimpleDateFormat("HH:mm", Locale.US)
                appendLine("👷 حضور الموظفين:")
                for (m in staff) {
                    appendLine("  • ${m["name"]}: ${tf.format(Date(m["firstMs"] as Long))} ← ${tf.format(Date(m["lastMs"] as Long))}")
                }
            }
            appendLine("🎬 مقاطع اتسجلت: $clips")
            if (viewers > 0) appendLine("👁️ مرات فتح البث المباشر: $viewers")
            appendLine()
            if (maxT > 0) appendLine("🌡️ أعلى حرارة: ${"%.1f".format(maxT)}°C" + if (hot > 0) " (قلّل الجودة $hot مرة)" else "")
            if (pauses > 0) appendLine("⏸️ وقفات تبريد: $pauses")
            appendLine("🔋 البطارية دلوقتي: ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%" + if (PowerState.plugged(this@SurveillanceForegroundService)) " ⚡" else "")
            if (freeGb >= 0) appendLine("💾 مساحة فاضية: ${"%.1f".format(freeGb)} GB")
            if (GeminiClient.key(this@SurveillanceForegroundService).isNotEmpty()) {
                appendLine("🤖 Gemini الشهر ده: ${GeminiClient.used(this@SurveillanceForegroundService)} من ${CctvPrefs.geminiCap(this@SurveillanceForegroundService)}")
            }
            append(if (visits == 0 && alerts == 0) "✅ يوم هادي، مفيش حاجة حصلت." else "شوف ألبوم الوشوش في التطبيق للتفاصيل.")
        }
    }

    /** Sends the daily report once a day, at or after the chosen hour (checked every 15 s). */
    private fun maybeSendDailyReport() {
        if (!CctvPrefs.dailyReport(this) || !CctvPrefs.telegramReady(this)) return
        val now = java.util.Calendar.getInstance()
        if (now.get(java.util.Calendar.HOUR_OF_DAY) < CctvPrefs.reportHour(this)) return
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(now.time)
        if (CctvPrefs.reportLastDay(this) == today) return
        CctvPrefs.setReportLastDay(this, today)
        sendTelegramAlert(reportText())
        sendReportFaces()
    }

    private fun reportFaceDir() = java.io.File(filesDir, "report_faces")

    /** Keeps a visit's best face for the evening album (the newest 30 of the day). */
    private fun keepReportFace(jpeg: ByteArray) {
        try {
            val d = reportFaceDir().apply { mkdirs() }
            java.io.File(d, "${System.currentTimeMillis()}.jpg").writeBytes(jpeg)
            d.listFiles()?.sortedByDescending { it.name }?.drop(30)?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    /** The day's faces as Telegram albums (10 a piece) right after the report, then cleared. */
    private fun sendReportFaces() {
        val files = reportFaceDir().listFiles()?.sortedBy { it.name } ?: return
        if (files.isEmpty()) return
        val token = CctvPrefs.tgToken(this)
        val chat = CctvPrefs.tgChatId(this)
        val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
        networkExecutor.execute {
            val chunks = files.chunked(10)
            chunks.forEachIndexed { i, part ->
                val jpegs = part.mapNotNull { try { it.readBytes() } catch (_: Exception) { null } }
                val cap = "👤 وشوش النهارده في $label (${files.size})" + if (chunks.size > 1) " — ${i + 1}/${chunks.size}" else ""
                TelegramBot.sendAlbum(token, chat, jpegs, cap)
            }
            files.forEach { it.delete() }
        }
    }

    // ───────────────────────── on-device AI (v1.10) ─────────────────────────

    private fun currentZones(): BooleanArray? {
        val z = CctvPrefs.zones(this)
        if (z != zoneKey) {
            zoneKey = z
            zoneMask = if (z.isEmpty()) null else BooleanArray(z.length) { z[it] == '1' }
        }
        return zoneMask
    }

    private fun inZone(mask: BooleanArray, u: Float, v: Float): Boolean {
        val c = (u * CctvPrefs.ZONE_COLS).toInt().coerceIn(0, CctvPrefs.ZONE_COLS - 1)
        val r = (v * CctvPrefs.ZONE_ROWS).toInt().coerceIn(0, CctvPrefs.ZONE_ROWS - 1)
        return mask[r * CctvPrefs.ZONE_COLS + c]
    }

    /** A person counts when their feet, or a fair part of their body, is inside a zone. */
    private fun boxInZone(box: android.graphics.RectF, mask: BooleanArray): Boolean {
        if (inZone(mask, box.centerX(), box.bottom - box.height() * 0.05f)) return true
        var hits = 0
        for (i in 0 until 5) for (j in 0 until 5) {
            if (inZone(mask, box.left + box.width() * (i + 0.5f) / 5f, box.top + box.height() * (j + 0.5f) / 5f)) hits++
        }
        return hits >= 4
    }

    private fun detector(): PersonDetector? {
        if (personDetector == null && !personDetectorFailed) {
            personDetector = PersonDetector.create(applicationContext)
            if (personDetector == null) personDetectorFailed = true
        }
        return personDetector
    }

    /** Runs on the analysis thread after the motion grid, for every analysed frame. */
    private fun aiStep(img: ImageProxy, now: Long) {
        endVisitIfIdle(now)
        // Hot (480p): no full-resolution face stills, they wake the big camera pipeline.
        val wantFaces = CctvPrefs.faceShots(this) && !thermalLow
        val calmScan = wantFaces && (now - lastPersonRunMs >= 4_000L)
        if (now > personCheckUntil && !calmScan) return
        val wantAlert = personAlertsActive() && alertPossible(now)
        // Fast while there's something to gain, slow just to keep a visit alive.
        val every0 = when {
            wantAlert || (wantFaces && visitShots < faceShotCap()) -> 500L
            // Counting line: look often enough to see someone on both sides of it.
            CctvPrefs.lineMode(this) != 0 -> 700L
            visitActive -> 2_000L
            // Nothing to send: still note who was there, slowly, for the day's summary.
            CctvPrefs.dailyPack(this) -> 3_000L
            wantFaces -> 4_000L
            else -> return
        }
        // Heat: the detector looks less often (warm: every 1.5 s, hot: every 3 s), alerts still work.
        val every = when {
            thermalLow -> maxOf(every0, 3_000L)
            thermalWarm -> maxOf(every0, 1_500L)
            else -> every0
        }
        if (now - lastPersonRunMs < every) return
        val det = detector() ?: return
        lastPersonRunMs = now
        val people = try {
            det.detect(img)
        } catch (_: Throwable) {
            return
        }
        lineStep(people.map { it.box }, now)
        val mask = currentZones()
        val seen = people.count { mask == null || boxInZone(it.box, mask) }
        if (seen == 0) return
        if (seen > maxCountThisHour) maxCountThisHour = seen
        maybeSendCrowdAlert(seen, now)
        ActivityLog.person(this, now, seen)
        if (now - lastPersonMs > VISIT_GAP_MS) {
            DailyStats.add(this, DailyStats.VISITS)
            DailyStats.event(this, "🚶", "شخص دخل")
            ActivityLog.visit(this, now)
        }
        lastPersonMs = now
        if (CctvPrefs.adaptiveQuality(this) && !CctvPrefs.lockQuality(this) && !adaptiveBoosted && !thermalLow && !thermalWarm && !isCoolingPause && activeRecording != null) {
            val cfg0 = CctvPrefs.getConfig(this)
            if (bumpQuality(cfg0["quality"] as? String ?: "HD") != (cfg0["quality"] as? String ?: "HD")) {
                adaptiveBoosted = true
                isAdaptiveBoostedNow = true
                handler.post { log("adaptive: person in frame, stepping quality up"); startHeadlessCameraAfterStop() }
            }
        }
        personCheckUntil = now + PERSON_WATCH_MS // keep looking while they're here
        if (personAlertsActive()) maybeSendMotionAlert(person = true)
        val inZone = people.filter { mask == null || boxInZone(it.box, mask) }.map { android.graphics.RectF(it.box) }
        val rot = img.imageInfo.rotationDegrees
        lastPeopleAspect = if (rot == 90 || rot == 270) img.height.toFloat() / img.width else img.width.toFloat() / img.height
        lastPeople = inZone
        lastPeopleMs = now
        loiterStep(inZone, now)
        if (wantFaces) {
            faceStep(img, now, inZone, seen)
            maybeFlushContinuousVisit(now, seen)
        }
    }

    private val ioExecutorForMove = java.util.concurrent.Executors.newSingleThreadExecutor()

    // ── Line crossing: counts people who go across the door line, in and out ──
    private class Track(var x: Float, var y: Float, var side: Int, var seenMs: Long)
    private val lineTracks = ArrayList<Track>()

    private fun lineStep(boxes: List<android.graphics.RectF>, now: Long) {
        val mode = CctvPrefs.lineMode(this)
        if (mode == 0) {
            lineTracks.clear()
            return
        }
        val pos = CctvPrefs.linePos(this)
        lineTracks.removeAll { now - it.seenMs > 3_000L }
        val used = HashSet<Track>()
        for (b in boxes) {
            // Vertical line: the body's middle; horizontal line: the feet.
            val x = b.centerX()
            val y = b.bottom
            val c = if (mode == 1) x else y
            // A band around the line: inside it, the side stays what it was.
            val side = when {
                c < pos - 0.03f -> -1
                c > pos + 0.03f -> 1
                else -> 0
            }
            val t = lineTracks.filter { it !in used }
                .minByOrNull { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) }
                ?.takeIf { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) < 0.25f * 0.25f }
            if (t == null) {
                lineTracks += Track(x, y, side, now).also { used += it }
                continue
            }
            used += t
            t.x = x
            t.y = y
            t.seenMs = now
            if (side == 0) continue
            if (t.side != 0 && t.side != side) {
                val inward = (side > 0) != CctvPrefs.lineFlip(this)
                DailyStats.add(this, if (inward) DailyStats.LINE_IN else DailyStats.LINE_OUT)
                DailyStats.event(this, if (inward) "⬅️" else "➡️", if (inward) "شخص دخل من الباب" else "شخص خرج من الباب")
            }
            t.side = side
        }
    }

    // ── Loitering: someone standing in (almost) the same spot for the chosen time ──
    private var loiterAnchorX = -1f
    private var loiterAnchorY = -1f
    private var loiterSinceMs = 0L
    private var loiterLastSeenMs = 0L
    private var lastLoiterAlertMs = 0L

    private fun loiterStep(boxes: List<android.graphics.RectF>, now: Long) {
        val sec = CctvPrefs.loiterSec(this)
        if (sec <= 0 || boxes.isEmpty()) return
        // Gone for a while (or first look): start over.
        if (now - loiterLastSeenMs > 8_000L) loiterAnchorX = -1f
        loiterLastSeenMs = now
        val near = boxes.firstOrNull {
            loiterAnchorX >= 0f && abs(it.centerX() - loiterAnchorX) < 0.07f && abs(it.centerY() - loiterAnchorY) < 0.07f
        }
        if (near == null) {
            loiterAnchorX = boxes[0].centerX()
            loiterAnchorY = boxes[0].centerY()
            loiterSinceMs = now
            return
        }
        if (now - loiterSinceMs < sec * 1000L) return
        if (now - lastLoiterAlertMs < 5 * 60_000L) return
        if (!CctvPrefs.alertsArmed(this) || !CctvPrefs.telegramReady(this)) return
        lastLoiterAlertMs = now
        val token = CctvPrefs.tgToken(this)
        val chat = CctvPrefs.tgChatId(this)
        val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
        val boxesNow = boxes.map { android.graphics.RectF(it) }
        val stayer = android.graphics.RectF(near)
        val aspect = lastPeopleAspect
        networkExecutor.execute {
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val cap = "🧍 تسكّع في $label: شخص واقف في مكانه من أكتر من $sec ثانية — $time"
            var jpeg = takeSnapshot(flash = false, stamp = true)
            // A worker or family member the owner named (and didn't mark "warn me") may stand still all day.
            val m0 = boxMarker ?: FaceCollector(applicationContext).also { boxMarker = it }
            if (jpeg != null && m0.knownSafe(jpeg, stayer, aspect)) return@execute
            DailyStats.event(this, "🧍", "واحد واقف في مكانه ${sec} ثانية")
            if (jpeg != null && CctvPrefs.alertBoxes(this)) {
                val m = boxMarker ?: FaceCollector(applicationContext).also { boxMarker = it }
                jpeg = m.markJpeg(jpeg, boxesNow, aspect)
            }
            TelegramBot.asAlarm {
                if (jpeg == null || TelegramBot.sendPhotoId(token, chat, jpeg, cap) == 0L) TelegramBot.sendText(token, chat, cap)
            }
        }
    }

    // ── Tampering: lens covered / picture went black / phone moved ──
    private var tamperDarkSinceMs = 0L
    private var tamperMoveHits = 0
    private var lastBrightMs = 0L
    private var lastTamperAlertMs = 0L

    private fun tamperCheck(grid: IntArray, prev: IntArray, now: Long) {
        if (!CctvPrefs.tamperAlert(this)) return
        val mean = grid.average()
        val prevMean = prev.average()
        val spread = (grid.max() - grid.min())
        if (mean >= 30.0) lastBrightMs = now
        // Black / covered: dark and flat, after it was bright a moment ago.
        if (mean < 14.0 && spread < 14 && now - lastBrightMs < 90_000L) {
            if (tamperDarkSinceMs == 0L) tamperDarkSinceMs = now
            if (now - tamperDarkSinceMs >= 4_000L) tamperAlert("📵 العدسة اتغطت أو الصورة اسودّت (أو النور اتقفل)", now)
        } else {
            tamperDarkSinceMs = 0L
        }
        // Moved: most cells changed but the overall brightness stayed about the same
        // (a light switch changes the brightness; a shifted view only shuffles it).
        var changed = 0
        for (i in grid.indices) if (abs(grid[i] - prev[i]) > 22) changed++
        if (changed >= grid.size * 0.6 && abs(mean - prevMean) < 10.0 && mean >= 30.0) tamperMoveHits++ else tamperMoveHits = 0
        if (tamperMoveHits >= 2) {
            tamperMoveHits = 0
            tamperAlert("📱 الموبايل اتحرك أو الكاميرا اتزحزحت فجأة", now)
        }
    }

    private fun tamperAlert(what: String, now: Long) {
        if (now - lastTamperAlertMs < 3 * 60_000L) return
        if (!CctvPrefs.telegramReady(this)) return
        lastTamperAlertMs = now
        val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val token = CctvPrefs.tgToken(this)
        val chat = CctvPrefs.tgChatId(this)
        networkExecutor.execute { TelegramBot.asAlarm { TelegramBot.sendText(token, chat, "⚠️ عبث في $label: $what — $time") } }
        DailyStats.event(this, "⚠️", what)
    }

    // The last person boxes (for the boxes drawn on the alert photo).
    @Volatile private var lastPeople: List<android.graphics.RectF> = emptyList()
    @Volatile private var lastPeopleAspect = 0f
    @Volatile private var lastPeopleMs = 0L
    private var boxMarker: FaceCollector? = null

    /** Face photos per visit: more while the face isn't turned to the camera yet, fewer when hot. */
    private fun faceShotCap(): Int = if (thermalLow || thermalWarm) MAX_SHOTS else MAX_SHOTS_FRONTAL

    private fun faceStep(img: ImageProxy, now: Long, boxes: List<android.graphics.RectF>, seenCount: Int) {
        // Upright width/height of the analysis frame the boxes are in (the still may be cropped to 16:9).
        val r = img.imageInfo.rotationDegrees
        val aspect = if (r == 90 || r == 270) img.height.toFloat() / img.width else img.width.toFloat() / img.height
        if (!visitActive) {
            visitActive = true
            visitStartMs = now
            lastFaceFlushMs = now
            visitMaxPeople = seenCount
            visitShots = 0
            lastShotMs = 0L
            log("face visit started (seen=$seenCount)")
        } else if (seenCount > visitMaxPeople) {
            visitMaxPeople = seenCount
        }
        val fc = faces ?: FaceCollector(applicationContext).also { faces = it }
        // Already a big, sharp face looking at the camera: done until flushed/idle.
        if (fc.goodEnough) return
        // Once some face is in hand, shoot a little faster to catch the moment they look up.
        val every = if (fc.hasFace) 1_500L else SHOT_EVERY_MS
        // Clear stale shotBusy after 10 s so a slow face scan can never permanently block future shots.
        if (shotBusy && now - shotBusyAt > 10_000L) shotBusy = false
        if (visitShots >= faceShotCap() || shotBusy || now - lastShotMs < every) return
        lastShotMs = now
        visitShots++
        shotBusy = true
        shotBusyAt = now
        // Fast upright 960px YUV frame directly from ImageAnalysis: avoids CameraX takePicture stalls while VideoCapture is busy.
        val liveFrame = personDetector?.frameToBitmap(img, 960)
        if (liveFrame == null) {
            shotBusy = false
            return
        }
        try {
            faceOfferPool.execute {
                try {
                    fc.offer(liveFrame, boxes, aspect)
                } finally {
                    shotBusy = false
                }
            }
        } catch (_: Exception) {
            liveFrame.recycle()
            shotBusy = false
        }
    }

    /**
     * In an active shop someone may stay in frame for hours without a 20s empty gap.
     * Flush the collected face/head snapshot periodically so Photos appear immediately in «ملف الوشوش» / Faces.
     */
    private fun maybeFlushContinuousVisit(now: Long, seenCount: Int) {
        if (!visitActive) return
        val fc = faces ?: return
        if (!fc.hasFace) return
        val elapsed = now - visitStartMs
        val sinceFlush = now - lastFaceFlushMs
        val due = when {
            fc.goodEnough && elapsed >= 1_500L && sinceFlush >= 15_000L -> true
            elapsed >= 25_000L && sinceFlush >= 45_000L -> true
            seenCount > visitMaxPeople && sinceFlush >= 15_000L -> true
            else -> false
        }
        if (!due) return
        lastFaceFlushMs = now
        visitMaxPeople = seenCount
        visitShots = 0
        finishVisit(keepAlive = true)
    }

    /** Analysis thread: closes the visit after a quiet minute and saves/sends the best face. */
    private fun endVisitIfIdle(now: Long) {
        if (!visitActive || now - lastPersonMs < VISIT_GAP_MS) return
        finishVisit(keepAlive = false)
    }

    private fun finishVisit(keepAlive: Boolean = false) {
        if (!keepAlive) {
            visitActive = false
            visitMaxPeople = 0
        }
        visitShots = 0
        val fc = faces ?: return
        try {
            aiExecutor.execute {
                val hadFace = fc.hasFace
                if (!hadFace) {
                    fc.finishVisit(requireRealFace = true)
                    log("face finishVisit: skipped (no clear frontal face)")
                    return@execute
                }
                // Upgrade to a full-resolution ImageCapture camera photo whenever possible.
                var jpeg: ByteArray? = null
                var fileName: String? = null
                val still = try { captureStillBitmap() } catch (_: Throwable) { null }
                if (still != null) {
                    val hi = FaceCollector(applicationContext)
                    try {
                        hi.offer(still, lastPeople, lastPeopleAspect)
                        if (hi.hasFace) {
                            jpeg = hi.finishVisit(requireRealFace = true)
                            fileName = hi.lastSavedName
                        }
                    } finally {
                        hi.close()
                    }
                }
                if (jpeg != null) {
                    // Discard the lower-res preview buffer without saving a duplicate file.
                    fc.finishVisit(requireRealFace = true)
                } else {
                    jpeg = fc.finishVisit(requireRealFace = true)
                    fileName = fc.lastSavedName
                }
                if (jpeg == null) {
                    log("face finishVisit: nothing to save")
                    return@execute
                }
                val who = fileName?.let { n -> try { FaceBook.identifyNew(this, n, jpeg) } catch (_: Throwable) { null } }
                val nowMs = System.currentTimeMillis()
                if (who != null) FaceBook.recordVisit(this, who.person.id, nowMs)
                DailyStats.add(this, DailyStats.FACES)
                DailyStats.saveFaceThumb(this, jpeg)
                DailyStats.event(this, "👤", if (who != null) "${who.person.name} دخل" else "اتحفظت لقطة وش")
                MyCloudUploader.recordTimelineEvent(applicationContext, "face", who?.person?.name ?: "مجهول", nowMs, null)
                val time = SimpleDateFormat("HH:mm", Locale.US).format(Date(nowMs))
                val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
                // "Warn me when he comes in": sent right away, even when faces wait for the evening report.
                if (who != null && who.person.alert && CctvPrefs.knownAlerts(this) && CctvPrefs.alertsArmed(this) && CctvPrefs.telegramReady(this)) {
                    TelegramBot.asAlarm {
                        val mid = TelegramBot.sendPhotoId(
                            CctvPrefs.tgToken(this), CctvPrefs.tgChatId(this), jpeg,
                            "⚠️ تحذير: ${who.person.name} دخل $label دلوقتي — $time"
                        )
                        if (fileName != null) TelegramBot.rememberFaceMessage(this, mid, fileName, who.person.id)
                        FaceBook.markNotified(this, who.person.id, nowMs)
                    }
                    return@execute
                }
                if (who?.person?.ignored == true) return@execute
                val cooldownMs = CctvPrefs.faceCooldownMin(this) * 60_000L
                val cooled = who == null || who.person.visitor || (nowMs - who.person.lastNotifiedMs >= cooldownMs)
                if (!cooled) return@execute
                if (who != null && who.person.role == "vip" && CctvPrefs.vipGreet(this) && CctvPrefs.allowTalk(this)) {
                    ShopSpeaker.say(this, "أهلاً وسهلاً يا ${who.person.short.ifBlank { who.person.name }}")
                }
                if (!CctvPrefs.faceToTelegram(this) || !CctvPrefs.alertsArmed(this) || !CctvPrefs.telegramReady(this)) return@execute
                // Daily mode: keep it for the evening report's album instead of a photo per visit.
                if (CctvPrefs.faceTgMode(this) == "daily") {
                    keepReportFace(jpeg)
                    return@execute
                }
                val count = if (who != null) FaceBook.shotCount(this, who.person.id) else 0
                val prevText = if (who != null && who.person.prevSeenMs > 0L) {
                    " • آخر مرة: ${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(who.person.prevSeenMs))}"
                } else ""
                val lowConf = who != null && !who.person.visitor && who.score < 0.72f
                val cap = when {
                    who != null && !who.person.visitor ->
                        "👤 ${who.person.name} دخل $label — $time (الزيارة رقم $count$prevText)" +
                            if (lowConf) "\n❓ متأكد إنه ${who.person.name}؟" else ""
                    who != null && who.person.visitor && count >= 3 ->
                        "🔁 الزائر ده جه $count مرات في $label — $time ومش متسمّي!\n✏️ اعمل Reply على الصورة دي بالاسم عشان يتحفظ في السيرفر"
                    else ->
                        "👤 وش جديد في $label — $time\n✏️ عايز تسمّيه؟ اعمل Reply على الصورة دي بالاسم عشان يتحفظ في السيرفر"
                }
                val markup = fileName?.let { TelegramBot.faceButtonsJson(it, who?.person?.id, lowConf) }
                val mid = TelegramBot.sendPhotoId(CctvPrefs.tgToken(this), CctvPrefs.tgChatId(this), jpeg, cap, replyMarkup = markup)
                if (fileName != null) TelegramBot.rememberFaceMessage(this, mid, fileName, who?.person?.id)
                if (who != null) FaceBook.markNotified(this, who.person.id, nowMs)
            }
        } catch (_: Exception) {
        }
    }

    private fun shutdownService() {
        stopWaitingForUser()
        isStopping = true
        isServiceRunning = false
        currentStatusText = "متوقف"
        handler.removeCallbacksAndMessages(null)
        ActivityLog.flush(this)
        ShopAnnouncer.stop()
        if (thermalWarm) leaveWarm() // give the screen setting back
        DailyStats.event(this, "⏹️", "المراقبة اتقفلت")
        bot?.send("⏹️ المراقبة اتقفلت من الموبايل نفسه")
        bot?.stop()
        bot = null
        live?.stop()
        live = null
        liveSig = null
        viewerWatching = false
        // Keep the best face of a visit that was still going on.
        runOnAnalysis { if (visitActive) finishVisit() }
        try {
            stopAudioPiece(); activeRecording?.stop()
        } catch (_: Exception) {
        }
        activeRecording = null
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        closeStamp()
        RecordingIndicator.setActive(this, "cctv", false)
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        FlipRemoteAccessibility.syncStandby(this)
        handler.postDelayed({ CameraEngine.bindUseCases() }, 400L)
    }

    /** The user's own settings are already 480p / 15 fps: going "low" changes nothing. */
    private fun usingLowestQuality(): Boolean {
        val cfg = CctvPrefs.getConfig(this)
        return cfg["quality"] == "SD" && (cfg["fps"] as? Int ?: 15) <= 15
    }

    /** Quality and fps actually used now: locked user choice when lockQuality=true, else adaptive/thermal. */
    private fun effectiveQuality(): Pair<String, Int> {
        val cfg = CctvPrefs.getConfig(this)
        val base = cfg["quality"] as? String ?: "HD"
        val fps = (cfg["fps"] as? Int ?: 15).coerceIn(15, 30)
        val lockQ = cfg["lockQuality"] as? Boolean ?: false
        val now = System.currentTimeMillis()
        if (fhdBoostUntilMs > now && !isCoolingPause) {
            currentEffectiveQuality = "FHD"
            currentEffectiveFps = fps
            isAdaptiveBoostedNow = true
            return "FHD" to fps
        } else if (fhdBoostUntilMs != 0L && now >= fhdBoostUntilMs) {
            fhdBoostUntilMs = 0L
        }
        if (lockQ) {
            currentEffectiveQuality = base
            currentEffectiveFps = fps
            isAdaptiveBoostedNow = false
            return base to fps
        }
        if (thermalLow) {
            currentEffectiveQuality = "SD"
            currentEffectiveFps = 15
            return "SD" to 15
        }
        val eff = if (adaptiveBoosted) bumpQuality(base) else base
        currentEffectiveQuality = eff
        currentEffectiveFps = fps
        isAdaptiveBoostedNow = adaptiveBoosted
        return eff to fps
    }

    private fun bumpQuality(q: String) = when (q) {
        "SD" -> "HD"
        "HD" -> "FHD"
        else -> "FHD" // FHD stays the ceiling: UHD costs heat and storage the user never asked for
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startHeadlessCamera() {
        // Low-battery pause keeps the camera closed (recovery, heat steps or the viewer
        // would otherwise open it again); resuming clears the flag first.
        if (isStopping || isLowBatteryPause) return
        if (audioMode()) {
            // Sound only: no camera at all (no heat, little battery), just the microphone.
            try { cameraProvider?.unbindAll() } catch (_: Exception) {}
            boundCamera = null
            imageCapture = null
            videoCapture = null
            analysisBound = false
            startAudioPiece()
            return
        }
        if (isIdleSaver) {
            startIdleSaverCamera()
            return
        }
        val cfg = CctvPrefs.getConfig(this)
        // The viewer may have switched to the other camera for now (v2.4).
        val lensKey = remoteFront?.let { if (it) "front" else "back_main" } ?: (cfg["lensKey"] as? String ?: "back_main")
        val (qualityStr, fps) = effectiveQuality()
        val motionOnly = cfg["motionOnly"] as? Boolean ?: false
        // Standing upright, the sensor's long side is vertical: a wide 16:9 picture is cut
        // out of it, so the sensor runs one quality step higher to keep the detail.
        val wide = cfg["frame"] == "wide"

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (isStopping) return@addListener
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                provider.unbindAll()

                val selector = if (lensKey == "front") {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                val targetQuality = when (qualityStr) {
                    "FHD" -> if (wide) Quality.UHD else Quality.FHD
                    "SD" -> if (wide) Quality.HD else Quality.SD
                    else -> if (wide) Quality.FHD else Quality.HD
                }
                val qualitySelector = QualitySelector.fromOrderedList(
                    (if (wide) listOf(targetQuality, Quality.FHD, Quality.HD, Quality.SD)
                    else listOf(targetQuality, Quality.HD, Quality.SD)).distinct(),
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                )

                val recorderBuilder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                    .setAspectRatio(AspectRatio.RATIO_16_9)
                if (qualityStr == "SD" || fps <= 15) {
                    recorderBuilder.setTargetVideoEncodingBitRate(1_500_000)
                }

                // Actually run the sensor at the chosen FPS. Before, "15 FPS" only lowered
                // the bitrate while the camera kept processing 30 frames/s (extra heat).
                val vidBuilder = VideoCapture.Builder(recorderBuilder.build())
                if (wide) vidBuilder.setTargetRotation(android.view.Surface.ROTATION_0)
                pickFrameRate(provider, selector, fps)?.let { vidBuilder.setTargetFrameRate(it) }
                val vidCap = vidBuilder.build()
                videoCapture = vidCap

                closeStamp()
                val stamp = if (CctvPrefs.isStampEnabled(this)) TimestampOverlay(CctvPrefs.camLabel(this)) else null
                stampOverlay = stamp

                // Still photos for Telegram (/snap and motion alerts), at a sensible size.
                val still = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                            )
                            .build()
                    )
                    .build()

                var analysis: ImageAnalysis? = null
                val liveOn = CctvPrefs.liveEnabled(this)
                val motionOn = wantsMotion()
                if (motionOn || liveOn) {
                    // Small frames are enough for motion detection and keep the CPU (and heat) low;
                    // the live view needs a watchable 640x480.
                    val analysisSize = if (liveOn) Size(640, 480) else Size(320, 240)
                    analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setResolutionSelector(
                            ResolutionSelector.Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(
                                        analysisSize,
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                    )
                                )
                                .build()
                        )
                        .build()
                        .also {
                            it.setAnalyzer(analysisExecutor) { img ->
                                try {
                                    live?.onFrame(img)
                                } catch (_: Throwable) {
                                }
                                // Brightness for the auto light, every 2 s (only while the torch is
                                // off: with the torch on the picture is bright by definition).
                                val nowMs = System.currentTimeMillis()
                                if (nowMs - lastLumaMs > 2_000L) {
                                    lastLumaMs = nowMs
                                    try {
                                        if (!torchOn) sceneLuma = meanLuma(img)
                                    } catch (_: Throwable) {
                                    }
                                    handler.post { autoLightStep() }
                                }
                                try {
                                    if (motionOn) analyzeMotion(img)
                                } catch (_: Throwable) {
                                } finally {
                                    img.close()
                                }
                            }
                        }
                    lastMotionMs = System.currentTimeMillis()
                }

                var useWide = wide
                fun group(withStamp: Boolean, withStill: Boolean): UseCaseGroup {
                    val b = UseCaseGroup.Builder().addUseCase(vidCap)
                    // Upright phone, wide 16:9 cut: the video (and its timestamp) come out
                    // like a phone held sideways, not a tall picture or one lying on its side.
                    if (useWide) b.setViewPort(ViewPort.Builder(Rational(16, 9), android.view.Surface.ROTATION_0).build())
                    analysis?.let { b.addUseCase(it) }
                    if (withStill) b.addUseCase(still)
                    if (withStamp && stamp != null) b.addEffect(stamp.effect)
                    return b.build()
                }
                // Try the full set first, then drop extras one by one: the recording itself
                // must never fail because a device can't combine every stream.
                val attempts = listOf(true to true, true to false, false to true, false to false)
                    .filter { stamp != null || !it.first }
                var cam: Camera? = null
                var lastError: Exception? = null
                var stillBound = false
                for ((withStamp, withStill) in attempts) {
                    try {
                        provider.unbindAll()
                        cam = provider.bindToLifecycle(this, selector, group(withStamp, withStill))
                        stillBound = withStill
                        if (!withStamp) closeStamp()
                        break
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
                // Last resort: give up the analysis stream (live view / motion alerts) rather
                // than the recording. Not in motion-only mode, which can't record without it.
                if (cam == null && analysis != null && !motionOnly) {
                    analysis = null
                    for ((withStamp, withStill) in attempts.filter { !it.second }) {
                        try {
                            provider.unbindAll()
                            cam = provider.bindToLifecycle(this, selector, group(withStamp, false))
                            stillBound = false
                            if (!withStamp) closeStamp()
                            break
                        } catch (e: Exception) {
                            lastError = e
                        }
                    }
                }
                // The wide cut is a nicety: if the camera can't do it, record the normal way.
                if (cam == null && useWide) {
                    useWide = false
                    for ((withStamp, withStill) in attempts) {
                        try {
                            provider.unbindAll()
                            cam = provider.bindToLifecycle(this, selector, group(withStamp, withStill))
                            stillBound = withStill
                            if (!withStamp) closeStamp()
                            break
                        } catch (e: Exception) {
                            lastError = e
                        }
                    }
                }
                if (cam == null) throw lastError ?: IllegalStateException("bind failed")
                boundCamera = cam
                imageCapture = if (stillBound) still else null
                analysisBound = analysis != null
                analysisForLive = analysis != null && liveOn
                cameraReadyMs = System.currentTimeMillis()
                if (torchOn) try { cam.cameraControl.enableTorch(true) } catch (_: Exception) {}
                // Saved zoom (0.5 = wide lens) or the viewer's; again once the zoom range is known.
                applyZoom(cam)
                handler.postDelayed({ if (boundCamera === cam) applyZoom(cam) }, 1_500L)
                if (motionOnly) updateNotification("وضع كشف الحركة نشط ($qualityStr • ${fps}fps)")

                startNewChunk()
            } catch (e: Exception) {
                scheduleAutoRecovery("تعذر تشغيل الكاميرا (${e.message})")
            }
        }, serviceExecutor)
    }

    /** Picks a supported AE frame-rate range for [fps], preferring a fixed [fps, fps]. */
    private fun pickFrameRate(provider: ProcessCameraProvider, selector: CameraSelector, fps: Int): Range<Int>? {
        return try {
            val ranges = provider.getCameraInfo(selector).supportedFrameRateRanges
            ranges.firstOrNull { it.lower == fps && it.upper == fps }
                ?: ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
        } catch (_: Exception) {
            null
        }
    }

    private fun closeStamp() {
        stampOverlay?.close()
        stampOverlay = null
    }

    // ---- idle saver -----------------------------------------------------------------

    private fun idleSaverWanted(plugged: Boolean): Boolean = when (CctvPrefs.idleSaver(this)) {
        "always" -> true
        "battery" -> !plugged
        else -> false
    }

    /** Called every tick: no motion for the set minutes -> stop recording; charger/setting change -> back. */
    private fun maybeIdleSaver(plugged: Boolean, now: Long) {
        if (plugged) setBatterySaver(false)
        if (isStopping || audioMode()) return
        // Outside the schedule in "watch" mode: record only while someone moves, whatever the charger.
        val offHours = CctvPrefs.offHoursWatch(this)
        val wanted = offHours || idleSaverWanted(plugged)
        if (isIdleSaver) {
            if (!wanted) exitIdleSaver(if (plugged) "الشاحن اتوصل" else "وقت التسجيل الكامل")
            return
        }
        if (!wanted || !analysisBound || boundCamera == null || viewerWatching) return
        if (isCoolingPause || isLowBatteryPause || isRemotePause || isRebinding) return
        val idleMs = if (offHours) 60_000L else TimeUnit.MINUTES.toMillis(CctvPrefs.idleSaverMin(this).toLong())
        if (now - lastMotionMs < idleMs || now - cameraReadyMs < idleMs) return
        enterIdleSaver(plugged, offHours)
    }

    /** Android's own battery saver (we hold WRITE_SECURE_SETTINGS); switched off again only if we switched it on. */
    private fun setBatterySaver(on: Boolean) {
        try {
            val cr = contentResolver
            if (on) {
                if (!CctvPrefs.nightPowerSave(this) || Settings.Global.getInt(cr, "low_power", 0) == 1) return
                Settings.Global.putInt(cr, "low_power", 1)
                CctvPrefs.setPsmByUs(this, true)
                log("battery saver on")
                DailyStats.event(this, "🔋", "شغّلت توفير الطاقة (مش على الشاحن)")
            } else if (CctvPrefs.psmByUs(this)) {
                CctvPrefs.setPsmByUs(this, false)
                if (Settings.Global.getInt(cr, "low_power", 0) == 1) Settings.Global.putInt(cr, "low_power", 0)
                log("battery saver off")
            }
        } catch (_: Exception) {
        }
    }

    private fun enterIdleSaver(plugged: Boolean, offHours: Boolean) {
        isIdleSaver = true
        if (!plugged) setBatterySaver(true)
        val min = if (offHours) 1 else CctvPrefs.idleSaverMin(this)
        log("idle saver on: no motion for ${min}m offHours=$offHours")
        DailyStats.event(this, "😴", "توفير: مفيش حركة من $min دقيقة")
        val now = System.currentTimeMillis()
        if (CctvPrefs.alertPower(this) && !offHours && now - lastSaverMsgMs > 2 * 3_600_000L) {
            lastSaverMsgMs = now
            val level = (getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            sendTelegramAlert(
                "😴 مفيش حركة من $min دقيقة في ${CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }}: " +
                    "وقفت التسجيل ${if (plugged) "عشان الحرارة والبطارية" else "عشان البطارية ($level% ومش على الشاحن)"}. " +
                    "الكاميرا لسه بتراقب، وأول ما حد يتحرك هيرجع يسجل على طول."
            )
        }
        startHeadlessCameraAfterStop()
    }

    private fun exitIdleSaver(why: String) {
        if (!isIdleSaver) return
        isIdleSaver = false
        saverWakeUntil = System.currentTimeMillis() + 8_000L
        log("idle saver off: $why")
        DailyStats.event(this, "🎬", "رجع يسجل: $why")
        startHeadlessCamera()
    }

    /** Lowest-power watch: small analysis frames at the slowest frame rate, plus stills for /snap. */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun startIdleSaverCamera() {
        val cfg = CctvPrefs.getConfig(this)
        val lensKey = remoteFront?.let { if (it) "front" else "back_main" } ?: (cfg["lensKey"] as? String ?: "back_main")
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (isStopping || !isIdleSaver) return@addListener
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                provider.unbindAll()
                closeStamp()
                videoCapture = null
                val selector = if (lensKey == "front") CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                val ab = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                            )
                            .build()
                    )
                slowestFrameRate(provider, selector)?.let {
                    Camera2Interop.Extender(ab).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
                }
                val analysis = ab.build().also {
                    it.setAnalyzer(analysisExecutor) { img ->
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastLumaMs > 2_000L) {
                            lastLumaMs = nowMs
                            try {
                                if (!torchOn) sceneLuma = meanLuma(img)
                            } catch (_: Throwable) {
                            }
                            handler.post { autoLightStep() }
                        }
                        try {
                            analyzeMotion(img)
                        } catch (_: Throwable) {
                        } finally {
                            img.close()
                        }
                    }
                }
                val still = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                prevMotionGrid = null
                val cam = try {
                    provider.bindToLifecycle(this, selector, analysis, still).also { imageCapture = still }
                } catch (_: Exception) {
                    imageCapture = null
                    provider.unbindAll()
                    provider.bindToLifecycle(this, selector, analysis)
                }
                boundCamera = cam
                analysisBound = true
                analysisForLive = false
                cameraReadyMs = System.currentTimeMillis()
                if (torchOn) try { cam.cameraControl.enableTorch(true) } catch (_: Exception) {}
                applyZoom(cam)
                RecordingIndicator.setActive(this, "cctv", false)
                updateNotification("😴 توفير: مفيش حركة — بيراقب من غير تسجيل، وأول حركة يرجع يسجل")
            } catch (e: Exception) {
                scheduleAutoRecovery("تعذر تشغيل كاميرا التوفير (${e.message})")
            }
        }, serviceExecutor)
    }

    private fun slowestFrameRate(provider: ProcessCameraProvider, selector: CameraSelector): Range<Int>? {
        return try {
            provider.getCameraInfo(selector).supportedFrameRateRanges
                .minWithOrNull(compareBy<Range<Int>>({ it.upper }, { it.lower }))
        } catch (_: Exception) {
            null
        }
    }

    // ---- sound-only mode ------------------------------------------------------------

    private fun audioMode() = CctvPrefs.captureMode(this) == "audio"

    private fun startAudioPiece() {
        if (isStopping || isCoolingPause || isLowBatteryPause || isRemotePause || isRebinding) return
        val r = audioRec ?: AudioChunkRecorder(applicationContext).also { audioRec = it }
        if (r.active) return
        val cfg = CctvPrefs.getConfig(this)
        LoopStorageManager.enforceQuota(this, cfg["maxGb"] as? Double ?: 350.0, cfg["minFreeGb"] as? Double ?: 20.0)
        if (!r.start()) {
            scheduleAutoRecovery("تعذر تشغيل المايك")
            return
        }
        chunksRecorded++
        recoveryAttempts = 0
        RecordingIndicator.setActive(this, "cctv", true)
        updateNotification("🎧 بيسجل صوت بس (الكاميرا مقفولة) | مقطع #$chunksRecorded | ${"%.1f".format(currentTempC)}°C")
        val chunkMin = (cfg["chunkMinutes"] as? Int ?: 30).coerceIn(1, 60)
        handler.removeCallbacks(audioRollRunnable)
        handler.postDelayed(audioRollRunnable, TimeUnit.MINUTES.toMillis(chunkMin.toLong()))
    }

    private fun stopAudioPiece() {
        handler.removeCallbacks(audioRollRunnable)
        val r = audioRec ?: return
        if (!r.active) return
        r.stop()
        RecordingIndicator.setActive(this, "cctv", false)
    }

    private fun rollAudio() {
        if (isStopping) return
        stopAudioPiece()
        startAudioPiece()
    }

    /** Sound / picture / both changed while running: stop what runs and start the new way. */
    private fun switchCaptureMode() {
        if (isStopping) return
        val mode = CctvPrefs.captureMode(this)
        log("capture mode -> $mode")
        DailyStats.event(this, "🎚️", "الوضع: ${CctvPrefs.captureModeLabel(mode)}")
        stopAudioPiece()
        // startHeadlessCamera() opens the camera (picture modes) or the microphone only.
        startHeadlessCameraAfterStop()
        live?.refreshTracks()
    }

    @SuppressLint("MissingPermission")
    private fun startNewChunk() {
        if (isStopping || isCoolingPause || isLowBatteryPause || isRemotePause || isRebinding) return
        if (isIdleSaver) {
            // Motion while saving: switch back to full recording (ignore exposure settling just after binding).
            if (System.currentTimeMillis() - cameraReadyMs > 3_000L) exitIdleSaver("حركة")
            return
        }
        if (audioMode()) {
            startAudioPiece()
            return
        }
        val vid = videoCapture ?: run {
            // More motion frames while the full camera is still being bound after the saver: not an error.
            if (System.currentTimeMillis() < saverWakeUntil) return
            scheduleAutoRecovery("الكاميرا غير مهيأة")
            return
        }
        if (activeRecording != null) return

        val cfg = CctvPrefs.getConfig(this)
        val maxGb = cfg["maxGb"] as? Double ?: 350.0
        val minFreeGb = cfg["minFreeGb"] as? Double ?: 20.0
        val chunkMin = (cfg["chunkMinutes"] as? Int ?: 30).coerceIn(1, 60)
        val (qualityStr, fps) = effectiveQuality()

        // Loop Recording cleanup before every chunk
        LoopStorageManager.enforceQuota(this, maxGb, minFreeGb)

        val dateFolder = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val name = "FLIP_SURV_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            UploadFolders.putPath(this, "Movies/FlipSurveillance/$dateFolder", "$name.mp4")
        }
        val output = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        try {
            var pending = vid.output.prepareRecording(this, output)
            // Without the mic permission withAudioEnabled() throws, which used to trap the
            // service in an endless recovery loop. Record video-only instead.
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            // ...and without the microphone foreground type the audio would be silent anyway.
            // "Picture only" mode leaves the microphone out.
            if (hasMic && micInForeground && CctvPrefs.captureMode(this) != "video") pending = pending.withAudioEnabled()
            activeRecording = pending
                .start(serviceExecutor) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            chunksRecorded++
                            log("clip #$chunksRecorded started: $qualityStr ${fps}fps $name")
                            DailyStats.add(this, DailyStats.CLIPS)
                            recoveryAttempts = 0
                            RecordingIndicator.setActive(this, "cctv", true)
                            val qLabel = when (qualityStr) {
                                "FHD" -> "1080p"
                                "SD" -> "480p"
                                else -> "720p"
                            }
                            updateNotification(
                                (if (thermalLow) "🌡️ سخن: 480p" else if (CctvPrefs.lockQuality(this)) "🔒 $qLabel" else "يسجل محلياً") +
                                    " ${CctvPrefs.captureModeLabel(CctvPrefs.captureMode(this))}" +
                                    " ($qLabel • ${fps}fps) | #$chunksRecorded | ${"%.1f".format(currentTempC)}°C"
                            )
                            handler.removeCallbacks(chunkRollRunnable)
                            handler.postDelayed(chunkRollRunnable, TimeUnit.MINUTES.toMillis(chunkMin.toLong()))
                        }
                        is VideoRecordEvent.Finalize -> {
                            activeRecording = null
                            handler.removeCallbacks(chunkRollRunnable)
                            // The bot asked for "the last N seconds": hand over the finished file.
                            finalizeWaiter?.let { w ->
                                finalizeWaiter = null
                                try {
                                    w(event.outputResults.outputUri, event.recordingStats.recordedDurationNanos / 1_000_000L)
                                } catch (_: Exception) {
                                }
                            }
                            // Someone was seen while it recorded: it goes to the "important" folder for quick upload.
                            var hadPersonClip = false
                            var recordedDurMs = 0L
                            try {
                                val durMs = event.recordingStats.recordedDurationNanos / 1_000_000L
                                recordedDurMs = durMs
                                val endMs = System.currentTimeMillis()
                                if (durMs > 0L && lastPersonMs >= endMs - durMs - 5_000L) {
                                    hadPersonClip = true
                                    val u = event.outputResults.outputUri
                                    val startMs = endMs - durMs
                                    if (u != android.net.Uri.EMPTY) ioExecutorForMove.execute { UploadFolders.markImportant(applicationContext, u, startMs) }
                                }
                            } catch (_: Exception) {
                            }
                            // A finished clip is ready: let the Drive & My Cloud Home uploaders pick it up.
                            DriveUploader.onRecordingFinished(this)
                            MyCloudUploader.onRecordingFinished(applicationContext, event.outputResults.outputUri, recordedDurMs, hadPersonClip)
                            if (isStopping) {
                                RecordingIndicator.setActive(this, "cctv", false)
                                return@start
                            }
                            var continuing = false
                            if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_NONE) {
                                log("clip error ${event.error}: ${event.cause?.message}")
                                scheduleAutoRecovery("خطأ تسجيل (${event.error}) — استعادة تلقائية")
                            } else if (!isCoolingPause && !isLowBatteryPause && !isRemotePause && !isRebinding) {
                                val motionOnly = CctvPrefs.getConfig(this)["motionOnly"] as? Boolean ?: false
                                if (!motionOnly || (System.currentTimeMillis() - lastMotionMs) < 45_000L) {
                                    continuing = true
                                    handler.postDelayed({ startNewChunk() }, 600L)
                                }
                            }
                            if (!continuing) RecordingIndicator.setActive(this, "cctv", false)
                        }
                    }
                }
        } catch (e: Exception) {
            activeRecording = null
            scheduleAutoRecovery("تعذر بدء التسجيل (${e.message})")
        }
    }

    private fun rotateChunk() {
        if (isStopping) return
        try {
            stopAudioPiece(); activeRecording?.stop()
        } catch (_: Exception) {
            activeRecording = null
            startNewChunk()
        }
    }

    private fun scheduleAutoRecovery(reason: String) {
        if (isStopping) return
        // Exponential backoff (5s, 10s, 20s ... max 5 min) so a permanently blocked camera
        // does not keep the CPU awake retrying every 5 seconds all night.
        val delayMs = (5_000L shl recoveryAttempts.coerceAtMost(6)).coerceAtMost(300_000L)
        recoveryAttempts++
        log("recovery #$recoveryAttempts in ${delayMs / 1000}s: $reason")
        updateNotification("$reason — إعادة المحاولة بعد ${delayMs / 1000} ث")
        try {
            stopAudioPiece(); activeRecording?.stop()
        } catch (_: Exception) {
        }
        activeRecording = null
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        handler.removeCallbacks(recoveryRunnable)
        handler.postDelayed(recoveryRunnable, delayMs)
    }

    /** One line in logcat (tag FlipGuard) so a phone's history can be read over ADB. */
    // Arabic-locale phones format numbers as ٤٢٫٢: keep the log readable with 0-9.
    private fun log(msg: String) {
        val ascii = msg.map { c -> if (c in '٠'..'٩') '0' + (c - '٠') else if (c == '٫') '.' else c }.joinToString("")
        android.util.Log.i("FlipGuard", ascii)
    }

    /** True when the phone is already at the heat limit as a session starts. */
    private fun startsHot(): Boolean {
        val tenths = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        currentTempC = tenths / 10.0
        val cfg = CctvPrefs.getConfig(this)
        if (cfg["thermalGuard"] as? Boolean == false) return false
        return currentTempC >= CctvPrefs.thermalLimit(this) ||
            systemThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE
    }

    /** Android's own thermal verdict (API 29+): 0 = none ... 3 = severe, 4+ = critical. */
    private fun systemThermalStatus(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        return try {
            (getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
        } catch (_: Exception) {
            0
        }
    }

    private fun runOnAnalysis(r: () -> Unit) {
        try {
            analysisExecutor.execute { r() }
        } catch (_: Exception) {
        }
    }

    /**
     * The first heat step, well before 480p: as soon as Android calls the phone "moderate"
     * (the body is ~41°C) or the battery is 4° under the limit, stop the 4K/FHD boost, slow the
     * person detector and let the screen sleep. Back to normal after 5 cool minutes.
     */
    private fun updateWarm(thermalStatus: Int, now: Long) {
        val limitC = CctvPrefs.thermalLimit(this).toDouble()
        val q = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val hot = (q && thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) || currentTempC >= limitC - 4.0
        val cool = (!q || thermalStatus < PowerManager.THERMAL_STATUS_MODERATE) && currentTempC <= limitC - 5.5
        if (!thermalWarm && hot) {
            thermalWarm = true
            warmCoolSince = 0L
            log("warm: temp=${"%.1f".format(currentTempC)} status=$thermalStatus")
            DailyStats.event(this, "🌡️", "دافي (${"%.1f".format(currentTempC)}°C): من غير جودة عالية والشاشة تطفي")
            setScreenStayOn(false)
        } else if (thermalWarm) {
            if (!cool) warmCoolSince = 0L
            else if (warmCoolSince == 0L) warmCoolSince = now
            else if (now - warmCoolSince >= 5 * 60_000L) leaveWarm()
        }
    }

    private fun leaveWarm() {
        thermalWarm = false
        warmCoolSince = 0L
        log("warm over: temp=${"%.1f".format(currentTempC)}")
        setScreenStayOn(true)
    }

    /**
     * "Stay awake while charging" keeps the screen (and its compositor) running all day. While
     * warm it is turned off; the value the user had is put back afterwards.
     */
    private fun setScreenStayOn(on: Boolean) {
        if (!CctvPrefs.heatScreenOff(this)) return
        try {
            val key = Settings.Global.STAY_ON_WHILE_PLUGGED_IN
            if (!on) {
                val cur = Settings.Global.getInt(contentResolver, key, 0)
                if (cur == 0) return
                CctvPrefs.setSavedStayOn(this, cur)
                Settings.Global.putInt(contentResolver, key, 0)
            } else {
                val saved = CctvPrefs.savedStayOn(this)
                if (saved <= 0) return
                Settings.Global.putInt(contentResolver, key, saved)
                CctvPrefs.setSavedStayOn(this, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun checkThermalAndMotion() {
        // Renew the wake lock: a single 24h acquire used to expire silently on long sessions.
        acquireWakeLock()
        // Close a finished visit even when no frames arrive (cooling pause, camera retrying).
        val nowMs = System.currentTimeMillis()
        runOnAnalysis { endVisitIfIdle(nowMs) }

        val battIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = battIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        currentTempC = tenths / 10.0
        DailyStats.temp(this, currentTempC)
        maybeSendDailyReport()
        maybeSendHourlyCount()
        // Owner + branches: this phone's card on the owner's screen (once a minute).
        val recNow = activeRecording != null && !isRemotePause && !isCoolingPause
        val act = when {
            isCoolingPause -> "وقفة تبريد"
            isRemotePause -> "متوقف من بعيد"
            lastPersonMs > 0L && nowMs - lastPersonMs < 120_000L -> "فيه شخص"
            lastMotionMs > 0L && nowMs - lastMotionMs < 120_000L -> "حركة"
            recNow -> "بيسجل"
            else -> "مستني حركة"
        }
        CloudLink.maybeHeartbeat(this, recNow, act, maxOf(lastPersonMs, lastMotionMs))
        val thermalStatus = systemThermalStatus()

        val cfg = CctvPrefs.getConfig(this)
        val lockQ = cfg["lockQuality"] as? Boolean ?: false
        val thermalGuard = (cfg["thermalGuard"] as? Boolean ?: true) && !lockQ
        val motionOnly = cfg["motionOnly"] as? Boolean ?: false

        // Low-battery protection: pause (not stop) when the battery is low and not charging,
        // resume once it is charging or back above the limit + 10%.
        if (CctvPrefs.lowBatteryStop(this)) {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = bm.isCharging || PowerState.plugged(this)
            val limit = CctvPrefs.lowBatteryPct(this)
            if (!isLowBatteryPause && !charging && level in 0 until limit) {
                isLowBatteryPause = true
                setBatterySaver(true)
                updateNotification("إيقاف مؤقت: البطارية $level% — وصّل الشاحن وهيكمّل لوحده")
                sendTelegramAlert("🔋 المراقبة اتوقفت مؤقتاً: البطارية $level% ومش على الشاحن")
                try {
                    stopAudioPiece(); activeRecording?.stop()
                } catch (_: Exception) {
                }
                // Stopping the clip alone left the camera and motion analysis running: the Flip
                // still drew ~600 mA and went from 14% to empty in 40 min (2026-12-06). Close
                // the camera once the clip is finalized; it comes back with the charger.
                handler.removeCallbacks(recoveryRunnable)
                handler.postDelayed({
                    if (isLowBatteryPause) try { cameraProvider?.unbindAll() } catch (_: Exception) {}
                }, 1500L)
            } else if (isLowBatteryPause && (charging || level >= limit + 10)) {
                isLowBatteryPause = false
                updateNotification("استئناف التسجيل (البطارية $level%)")
                startHeadlessCamera()
            }
        } else if (isLowBatteryPause) {
            isLowBatteryPause = false
            startHeadlessCamera()
        }

        // Charger plugged / unplugged: someone may be tampering with the camera.
        val chargingNow = (battIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val prevCharging = lastCharging
        lastCharging = chargingNow
        if (prevCharging != null && prevCharging != chargingNow && CctvPrefs.alertPower(this)) {
            sendTelegramAlert(
                if (chargingNow) "⚡ الشاحن اتوصل في ${CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }}"
                else "🔌 الشاحن اتشال من ${CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }}! اتأكد إن محدش بيلعب في الكاميرا"
            )
        }

        // EXTRA_PLUGGED, not isCharging: battery protection stops charging at its limit while still plugged in.
        maybeIdleSaver((battIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0, nowMs)

        if (thermalGuard) {
            // Two steps, like easing off the accelerator instead of parking the car:
            //  1. at the user's limit: keep recording, but at 480p / 15 fps (much less heat);
            //  2. only when really hot (limit + 3, at least 45°C) or Android says critical: pause.
            val limitC = CctvPrefs.thermalLimit(this).toDouble()
            val hardC = maxOf(limitC + 3.0, 45.0)
            val q = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val t = "%.1f".format(currentTempC)
            val label = CctvPrefs.camLabel(this).ifBlank { "FlipGuard" }
            if (!isCoolingPause && (currentTempC >= hardC || (q && thermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL))) {
                isCoolingPause = true
                log("cooling pause: temp=$t status=$thermalStatus hard=$hardC")
                DailyStats.add(this, DailyStats.PAUSES)
                DailyStats.event(this, "⏸️", "وقفة تبريد ($t°C)")
                // Come back at the low quality, not straight back to full heat.
                if (!thermalLow) {
                    thermalLow = true
                    rebindOnResume = !usingLowestQuality()
                }
                updateNotification("وقفة تبريد (حرارة $t°C) — هيرجع يسجل لوحده")
                sendTelegramAlert("🌡️ $label سخن جامد ($t°C): وقفة قصيرة لحد ما يبرد، وهيرجع يسجل لوحده")
                try {
                    stopAudioPiece(); activeRecording?.stop()
                } catch (_: Exception) {
                }
            } else if (isCoolingPause && currentTempC <= hardC - 3.0 && (!q || thermalStatus < PowerManager.THERMAL_STATUS_SEVERE)) {
                isCoolingPause = false
                log("cooling resume: temp=$t status=$thermalStatus")
                updateNotification("رجع يسجل بعد التبريد ($t°C)")
                sendTelegramAlert("✅ $label برد ($t°C) ورجع يسجل")
                if (rebindOnResume) {
                    rebindOnResume = false
                    startHeadlessCameraAfterStop()
                } else {
                    startNewChunk()
                }
            } else if (!thermalLow && (currentTempC >= limitC || (q && thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE))) {
                thermalLow = true
                log("hot -> 480p: temp=$t status=$thermalStatus limit=$limitC")
                DailyStats.add(this, DailyStats.HOT)
                DailyStats.event(this, "🌡️", "سخن ($t°C): بيسجل بجودة 480")
                if (CctvPrefs.alertHeat(this)) sendTelegramAlert("🌡️ $label سخن ($t°C): كمّل تسجيل بجودة أقل (480p) لحد ما يبرد")
                if (!usingLowestQuality()) startHeadlessCameraAfterStop()
            } else if (thermalLow && !isCoolingPause && currentTempC <= limitC - 3.5 &&
                (!q || thermalStatus < PowerManager.THERMAL_STATUS_MODERATE)
            ) {
                thermalLow = false
                log("cool -> normal quality: temp=$t status=$thermalStatus")
                if (CctvPrefs.alertHeat(this)) sendTelegramAlert("✅ $label برد ($t°C): رجع للجودة العادية")
                if (!usingLowestQuality()) startHeadlessCameraAfterStop()
            }
        } else if (thermalLow || isCoolingPause) {
            val wasPaused = isCoolingPause
            isCoolingPause = false
            if (thermalLow) {
                thermalLow = false
                if (!usingLowestQuality()) startHeadlessCameraAfterStop() else if (wasPaused) startNewChunk()
            } else {
                startNewChunk()
            }
        }

        if (thermalGuard) updateWarm(thermalStatus, nowMs) else if (thermalWarm) leaveWarm()

        // Timed 1080p boost: revert smoothly when timer ends.
        if (fhdBoostUntilMs in 1L..System.currentTimeMillis()) {
            fhdBoostUntilMs = 0L
            log("boost: timed 1080p ended, reverting to base quality")
            startHeadlessCameraAfterStop()
        }

        // Adaptive quality: step back down once nobody's been seen for a while, or if heat forced SD meanwhile.
        if (adaptiveBoosted && (CctvPrefs.lockQuality(this) || nowMs - lastPersonMs > ADAPTIVE_HOLD_MS || thermalLow || thermalWarm)) {
            adaptiveBoosted = false
            isAdaptiveBoostedNow = false
            if (!thermalLow && !isCoolingPause) {
                log("adaptive: nobody around, stepping quality back down")
                startHeadlessCameraAfterStop()
            }
        }

        if (motionOnly && !isCoolingPause && activeRecording != null) {
            if (System.currentTimeMillis() - lastMotionMs > 60_000L) {
                updateNotification("بانتظار حركة (${"%.1f".format(currentTempC)}°C)")
                try {
                    stopAudioPiece(); activeRecording?.stop()
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Block-based motion detection: the frame is split into a 12x9 grid and each cell's
     * average brightness is compared with the previous frame. A person walking through a
     * corner changes a few cells strongly, which the old whole-frame average missed.
     * Runs at most ~3 times per second to keep CPU use (and heat) low.
     * Motion then wakes the person detector for a few seconds ([aiStep]).
     * Does not close [image]: the analyzer does.
     */
    private fun analyzeMotion(image: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastMotionAnalysisMs < 350L) return
            lastMotionAnalysisMs = now
            try {
                motionGrid(image, now)
            } finally {
                aiStep(image, now)
            }
        } catch (_: Exception) {
        }
    }

    private fun motionGrid(image: ImageProxy, now: Long) {
        run {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val w = image.width
            val h = image.height
            val cols = 12
            val rows = 9
            val cellW = (w / cols).coerceAtLeast(1)
            val cellH = (h / rows).coerceAtLeast(1)
            val grid = IntArray(cols * rows)
            val limit = buffer.remaining()
            for (cy in 0 until rows) {
                for (cx in 0 until cols) {
                    var sum = 0
                    var n = 0
                    var y = cy * cellH
                    while (y < (cy + 1) * cellH) {
                        var x = cx * cellW
                        while (x < (cx + 1) * cellW) {
                            val idx = y * rowStride + x
                            if (idx < limit) {
                                sum += buffer.get(idx).toInt() and 0xFF
                                n++
                            }
                            x += 4
                        }
                        y += 4
                    }
                    grid[cy * cols + cx] = if (n > 0) sum / n else 0
                }
            }
            val prev = prevMotionGrid
            prevMotionGrid = grid
            if (prev == null) return
            tamperCheck(grid, prev, now)

            val mask = currentZones()
            val rot = image.imageInfo.rotationDegrees
            var changedCells = 0
            var zoneCells = 0
            var globalShift = 0
            for (i in grid.indices) {
                val d = grid[i] - prev[i]
                globalShift += d
                if (abs(d) > 18) {
                    changedCells++
                    if (mask != null) {
                        val (u, v) = PersonDetector.toUpright(((i % cols) + 0.5f) / cols, ((i / cols) + 0.5f) / rows, rot)
                        if (inZone(mask, u, v)) zoneCells++
                    }
                }
            }
            // Ignore lights switching on/off: if (almost) every cell moved the same way,
            // it is an exposure change, not motion.
            val uniformChange = abs(globalShift / grid.size) > 14 && changedCells > grid.size * 0.85
            if (changedCells >= 2 && !uniformChange) {
                lastMotionMs = now
                // Something moved: let the person detector look for a few seconds.
                personCheckUntil = maxOf(personCheckUntil, now + PERSON_WATCH_MS)
                // Plain motion alerts only when not waiting for a person. Zones: motion
                // inside the drawn area only. (Recording itself reacts to any motion.)
                val alertWorthy = if (mask == null) changedCells >= 3 else zoneCells >= 2
                if (alertWorthy && !personAlertsActive()) maybeSendMotionAlert(person = false)
                if (activeRecording == null && !isCoolingPause && !isStopping) {
                    handler.post { startNewChunk() }
                }
            }
        }
    }

    private fun sendTelegramAlert(text: String) {
        val token = CctvPrefs.tgToken(this)
        val chatId = CctvPrefs.tgChatId(this)
        if (token.isEmpty() || chatId.isEmpty()) return
        networkExecutor.execute { TelegramBot.sendText(token, chatId, text) }
    }

    private fun acquireWakeLock() {
        // Non reference-counted: calling acquire(timeout) again simply re-arms the timeout,
        // so the 15s monitor keeps it alive while a crash/leak still expires within 30 min.
        val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FlipCoverHub::CctvWakeLock")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        wl.acquire(30 * 60 * 1000L)
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "كاميرا المراقبة الخلفية",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
            // "Discreet" indicator mode: minimised, no status-bar icon, no sound.
            // (Android still requires the notification and shows its own camera dot.)
            nm.createNotificationChannel(
                NotificationChannel(QUIET_CHANNEL_ID, "مراقبة (وضع هادئ)", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                }
            )
        }
    }

    private fun channelForMode(): String =
        if (CctvPrefs.indicatorMode(this) == CctvPrefs.INDICATOR_HIDDEN) QUIET_CHANNEL_ID else CHANNEL_ID

    private fun updateNotification(text: String) {
        currentStatusText = text
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, SurveillanceForegroundService::class.java).apply {
            action = ACTION_STOP
            putExtra(EXTRA_FROM_NOTIFICATION, true)
        }
        val locked = CloudLink.isLocked(this)
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val quiet = channelForMode() == QUIET_CHANNEL_ID
        val b = NotificationCompat.Builder(this, channelForMode())
            .setContentTitle(if (viewerWatching) "FlipGuard — 👁️ حد بيتفرج دلوقتي" else "FlipGuard — مراقبة")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setColor(0xFFE53935.toInt())
            .setPriority(if (quiet) NotificationCompat.PRIORITY_MIN else NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setContentIntent(openPi)
            .setOngoing(true)
        // A locked branch: no stop button (only the owner's password opens the app's controls).
        if (!locked) b.addAction(android.R.drawable.ic_media_pause, "إيقاف المراقبة", stopPi)
        return b.build()
    }

    private fun registerCallStateWatcher() {
        if (telephonyCallbackRef != null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
                        if (isEngineRecording && !pausedByPhoneCall) {
                            pausedByPhoneCall = true
                            CameraEngine.pauseOrResumeRecording()
                        } else if (isServiceRunning && activeRecording != null && !pausedByPhoneCall) {
                            pausedByPhoneCall = true
                            try { activeRecording?.pause() } catch (_: Exception) {}
                        }
                    } else if (state == TelephonyManager.CALL_STATE_IDLE && pausedByPhoneCall) {
                        pausedByPhoneCall = false
                        if (isEngineRecording) {
                            CameraEngine.pauseOrResumeRecording()
                        } else if (isServiceRunning && activeRecording != null) {
                            try { activeRecording?.resume() } catch (_: Exception) {}
                        }
                    }
                }
            }
            tm.registerTelephonyCallback(serviceExecutor, cb)
            telephonyCallbackRef = cb
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun unregisterCallStateWatcher() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val cb = telephonyCallbackRef as? TelephonyCallback
                if (cb != null) {
                    val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                    tm.unregisterTelephonyCallback(cb)
                }
            } catch (_: Exception) {
            }
        }
        telephonyCallbackRef = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Force-swiping FlipGuard from Recent Apps stops normal Camera recording cleanly;
        // 24/7 CCTV Monitor continues running independently.
        if (isKeepAliveOnly && !isServiceRunning) {
            CameraEngine.stopRecording()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        NodeLink.stop()
        try {
            (getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager).unregisterListener(hingeListener)
        } catch (_: Exception) {
        }
        // Must be set before stopping the recording: the Finalize callback would otherwise
        // schedule a new chunk on a destroyed service and start a retry loop.
        isStopping = true
        stopWaitingForUser()
        unregisterCallStateWatcher()
        bot?.stop()
        bot = null
        live?.stop()
        live = null
        isServiceRunning = false
        handler.removeCallbacksAndMessages(null)
        try {
            stopAudioPiece(); activeRecording?.stop()
        } catch (_: Exception) {
        }
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        closeStamp()
        RecordingIndicator.setActive(this, "cctv", false)
        // The camera is unbound: no more frames. Save a visit in progress, then free the models.
        runOnAnalysis {
            if (visitActive) finishVisit()
            personDetector?.close()
            personDetector = null
            val fc = faces
            faces = null
            try {
                aiExecutor.execute { fc?.close() }
            } catch (_: Exception) {
            }
            aiExecutor.shutdown()
        }
        analysisExecutor.shutdown()
        networkExecutor.shutdownNow()
        releaseWakeLock()
        if (instance === this) instance = null
        super.onDestroy()
    }
}
