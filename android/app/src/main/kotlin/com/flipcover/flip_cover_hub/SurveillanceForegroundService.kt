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
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.UseCaseGroup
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
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class SurveillanceForegroundService : LifecycleService() {

    companion object {
        private const val CHANNEL_ID = "flip_cctv_channel"
        private const val QUIET_CHANNEL_ID = "flip_cctv_quiet"
        private const val NOTIF_ID = 7788
        const val ACTION_START = "com.flipcover.flip_cover_hub.START_SURV"
        const val ACTION_STOP = "com.flipcover.flip_cover_hub.STOP_SURV"
        const val ACTION_CAMERA_RECORD_PREPARE = "com.flipcover.flip_cover_hub.CAMERA_RECORD_PREPARE"
        const val ACTION_ENGINE_REC_STOP = "com.flipcover.flip_cover_hub.ENGINE_REC_STOP"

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
    private var isStopping = false
    private var isCoolingPause = false
    private var isLowBatteryPause = false
    private var pausedByPhoneCall = false
    private var lastMotionMs = 0L
    private var prevMotionGrid: IntArray? = null
    private var lastMotionAnalysisMs = 0L
    private var recoveryAttempts = 0
    private var stampOverlay: TimestampOverlay? = null
    private var telephonyCallbackRef: Any? = null

    private val handler = Handler(Looper.getMainLooper())
    private val serviceExecutor by lazy { ContextCompat.getMainExecutor(this) }
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val networkExecutor = Executors.newSingleThreadExecutor()

    private val chunkRollRunnable = Runnable { rotateChunk() }
    private val recoveryRunnable = Runnable { startHeadlessCamera() }
    private val thermalMonitorRunnable = object : Runnable {
        override fun run() {
            if (isStopping) return
            checkThermalAndMotion()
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
            startForeground(NOTIF_ID, buildNotification("يسجل فيديو متواصل (إيقاف يدوي فقط)"))
            acquireWakeLock()
            registerCallStateWatcher()
            CameraEngine.onForegroundServiceReady(this)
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
            isStopping = false
            isKeepAliveOnly = false
            isServiceRunning = true
            chunksRecorded = 0
            CameraEngine.releaseForBackgroundService()
            createChannel()
            startForeground(NOTIF_ID, buildNotification("جاري تشغيل كاميرا المراقبة الخلفية..."))
            acquireWakeLock()
            registerCallStateWatcher()
            handler.postDelayed({ startHeadlessCamera() }, 350L)
            handler.removeCallbacks(thermalMonitorRunnable)
            handler.postDelayed(thermalMonitorRunnable, 15_000L)
            sendTelegramAlert("🎥 بدأت خدمة المراقبة الخلفية على FlipGuard")
        }
        return START_STICKY
    }

    private fun shutdownService() {
        isStopping = true
        isServiceRunning = false
        currentStatusText = "متوقف"
        handler.removeCallbacksAndMessages(null)
        try {
            activeRecording?.stop()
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
        handler.postDelayed({ CameraEngine.bindUseCases() }, 400L)
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startHeadlessCamera() {
        if (isStopping) return
        val cfg = CctvPrefs.getConfig(this)
        val lensKey = cfg["lensKey"] as? String ?: "back_main"
        val qualityStr = cfg["quality"] as? String ?: "HD"
        val fps = (cfg["fps"] as? Int ?: 15).coerceIn(15, 30)
        val motionOnly = cfg["motionOnly"] as? Boolean ?: false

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
                    "FHD" -> Quality.FHD
                    "SD" -> Quality.SD
                    else -> Quality.HD
                }
                val qualitySelector = QualitySelector.fromOrderedList(
                    listOf(targetQuality, Quality.HD, Quality.SD),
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
                pickFrameRate(provider, selector, fps)?.let { vidBuilder.setTargetFrameRate(it) }
                val vidCap = vidBuilder.build()
                videoCapture = vidCap

                closeStamp()
                val stamp = if (CctvPrefs.isStampEnabled(this)) TimestampOverlay(CctvPrefs.camLabel(this)) else null
                stampOverlay = stamp

                var analysis: ImageAnalysis? = null
                if (motionOnly) {
                    // Small frames are enough for motion detection and keep the CPU (and heat) low.
                    analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setResolutionSelector(
                            ResolutionSelector.Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(
                                        Size(320, 240),
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                    )
                                )
                                .build()
                        )
                        .build()
                        .also { it.setAnalyzer(analysisExecutor) { img -> analyzeMotion(img) } }
                    lastMotionMs = System.currentTimeMillis()
                }

                fun group(withStamp: Boolean): UseCaseGroup {
                    val b = UseCaseGroup.Builder().addUseCase(vidCap)
                    analysis?.let { b.addUseCase(it) }
                    if (withStamp && stamp != null) b.addEffect(stamp.effect)
                    return b.build()
                }
                try {
                    provider.bindToLifecycle(this, selector, group(withStamp = true))
                } catch (e: Exception) {
                    // Never lose the recording because of the overlay: retry without it.
                    if (stamp == null) throw e
                    provider.unbindAll()
                    closeStamp()
                    provider.bindToLifecycle(this, selector, group(withStamp = false))
                }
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

    @SuppressLint("MissingPermission")
    private fun startNewChunk() {
        if (isStopping || isCoolingPause || isLowBatteryPause) return
        val vid = videoCapture ?: run {
            scheduleAutoRecovery("الكاميرا غير مهيأة")
            return
        }
        if (activeRecording != null) return

        val cfg = CctvPrefs.getConfig(this)
        val maxGb = cfg["maxGb"] as? Double ?: 350.0
        val minFreeGb = cfg["minFreeGb"] as? Double ?: 20.0
        val chunkMin = (cfg["chunkMinutes"] as? Int ?: 30).coerceIn(1, 60)
        val qualityStr = cfg["quality"] as? String ?: "HD"
        val fps = cfg["fps"] as? Int ?: 15

        // Loop Recording cleanup before every chunk
        LoopStorageManager.enforceQuota(this, maxGb, minFreeGb)

        val dateFolder = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val name = "FLIP_SURV_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FlipSurveillance/$dateFolder")
            }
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
            if (hasMic) pending = pending.withAudioEnabled()
            activeRecording = pending
                .start(serviceExecutor) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            chunksRecorded++
                            recoveryAttempts = 0
                            RecordingIndicator.setActive(this, "cctv", true)
                            updateNotification("يسجل في الخلفية ($qualityStr • ${fps}fps) | مقطع #$chunksRecorded | ${"%.1f".format(currentTempC)}°C")
                            handler.removeCallbacks(chunkRollRunnable)
                            handler.postDelayed(chunkRollRunnable, TimeUnit.MINUTES.toMillis(chunkMin.toLong()))
                        }
                        is VideoRecordEvent.Finalize -> {
                            activeRecording = null
                            handler.removeCallbacks(chunkRollRunnable)
                            // A finished clip is ready: let the Drive uploader pick it up.
                            DriveUploader.onRecordingFinished(this)
                            if (isStopping) {
                                RecordingIndicator.setActive(this, "cctv", false)
                                return@start
                            }
                            var continuing = false
                            if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_NONE) {
                                scheduleAutoRecovery("خطأ تسجيل (${event.error}) — استعادة تلقائية")
                            } else if (!isCoolingPause && !isLowBatteryPause) {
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
            activeRecording?.stop()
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
        updateNotification("$reason — إعادة المحاولة بعد ${delayMs / 1000} ث")
        try {
            activeRecording?.stop()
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

    /** Android's own thermal verdict (API 29+): 0 = none ... 3 = severe, 4+ = critical. */
    private fun systemThermalStatus(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        return try {
            (getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
        } catch (_: Exception) {
            0
        }
    }

    private fun checkThermalAndMotion() {
        // Renew the wake lock: a single 24h acquire used to expire silently on long sessions.
        acquireWakeLock()

        val battIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = battIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        currentTempC = tenths / 10.0
        val thermalStatus = systemThermalStatus()

        val cfg = CctvPrefs.getConfig(this)
        val thermalGuard = cfg["thermalGuard"] as? Boolean ?: true
        val motionOnly = cfg["motionOnly"] as? Boolean ?: false

        // Low-battery protection: pause (not stop) when the battery is low and not charging,
        // resume once it is charging or back above the limit + 10%.
        if (CctvPrefs.lowBatteryStop(this)) {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = bm.isCharging
            val limit = CctvPrefs.lowBatteryPct(this)
            if (!isLowBatteryPause && !charging && level in 0 until limit) {
                isLowBatteryPause = true
                updateNotification("إيقاف مؤقت: البطارية $level% — وصّل الشاحن وهيكمّل لوحده")
                sendTelegramAlert("🔋 المراقبة اتوقفت مؤقتاً: البطارية $level% ومش على الشاحن")
                try {
                    activeRecording?.stop()
                } catch (_: Exception) {
                }
            } else if (isLowBatteryPause && (charging || level >= limit + 10)) {
                isLowBatteryPause = false
                updateNotification("استئناف التسجيل (البطارية $level%)")
                startNewChunk()
            }
        } else if (isLowBatteryPause) {
            isLowBatteryPause = false
            startNewChunk()
        }

        if (thermalGuard) {
            val limitC = CctvPrefs.thermalLimit(this).toDouble()
            val tooHot = currentTempC >= limitC ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
            val cooledDown = currentTempC <= limitC - 3.5 &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || thermalStatus < PowerManager.THERMAL_STATUS_MODERATE)
            if (!isCoolingPause && tooHot) {
                isCoolingPause = true
                updateNotification("تبريد تلقائي (حرارة ${"%.1f".format(currentTempC)}°C) — سيستأنف تلقائياً")
                sendTelegramAlert("🌡️ توقف مؤقت للتبريد: حرارة الهاتف وصلت ${"%.1f".format(currentTempC)}°C")
                try {
                    activeRecording?.stop()
                } catch (_: Exception) {
                }
            } else if (isCoolingPause && cooledDown) {
                isCoolingPause = false
                updateNotification("استئناف التسجيل بعد التبريد (${"%.1f".format(currentTempC)}°C)")
                startNewChunk()
            }
        }

        if (motionOnly && !isCoolingPause && activeRecording != null) {
            if (System.currentTimeMillis() - lastMotionMs > 60_000L) {
                updateNotification("بانتظار حركة (${"%.1f".format(currentTempC)}°C)")
                try {
                    activeRecording?.stop()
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
     */
    private fun analyzeMotion(image: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastMotionAnalysisMs < 350L) return
            lastMotionAnalysisMs = now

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

            var changedCells = 0
            var globalShift = 0
            for (i in grid.indices) {
                val d = grid[i] - prev[i]
                globalShift += d
                if (abs(d) > 18) changedCells++
            }
            // Ignore lights switching on/off: if (almost) every cell moved the same way,
            // it is an exposure change, not motion.
            val uniformChange = abs(globalShift / grid.size) > 14 && changedCells > grid.size * 0.85
            if (changedCells >= 2 && !uniformChange) {
                lastMotionMs = System.currentTimeMillis()
                if (activeRecording == null && !isCoolingPause && !isStopping) {
                    handler.post { startNewChunk() }
                }
            }
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    private fun sendTelegramAlert(text: String) {
        val cfg = CctvPrefs.getConfig(this)
        val token = (cfg["tgToken"] as? String)?.trim() ?: ""
        val chatId = (cfg["tgChatId"] as? String)?.trim() ?: ""
        if (token.isEmpty() || chatId.isEmpty()) return
        networkExecutor.execute {
            try {
                val url = URL("https://api.telegram.org/bot$token/sendMessage")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                val payload = "chat_id=${URLEncoder.encode(chatId, "UTF-8")}&text=${URLEncoder.encode(text, "UTF-8")}"
                OutputStreamWriter(conn.outputStream).use { it.write(payload) }
                conn.responseCode
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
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
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val quiet = channelForMode() == QUIET_CHANNEL_ID
        return NotificationCompat.Builder(this, channelForMode())
            .setContentTitle("FlipGuard — مراقبة")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setColor(0xFFE53935.toInt())
            .setPriority(if (quiet) NotificationCompat.PRIORITY_MIN else NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "إيقاف المراقبة", stopPi)
            .build()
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
        // Must be set before stopping the recording: the Finalize callback would otherwise
        // schedule a new chunk on a destroyed service and start a retry loop.
        isStopping = true
        unregisterCallStateWatcher()
        isServiceRunning = false
        handler.removeCallbacksAndMessages(null)
        try {
            activeRecording?.stop()
        } catch (_: Exception) {
        }
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        closeStamp()
        RecordingIndicator.setActive(this, "cctv", false)
        analysisExecutor.shutdownNow()
        networkExecutor.shutdownNow()
        releaseWakeLock()
        super.onDestroy()
    }
}
