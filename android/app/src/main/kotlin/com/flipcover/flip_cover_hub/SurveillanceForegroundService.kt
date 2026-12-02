package com.flipcover.flip_cover_hub

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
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
        private const val NOTIF_ID = 7788
        const val ACTION_START = "com.flipcover.flip_cover_hub.START_SURV"
        const val ACTION_STOP = "com.flipcover.flip_cover_hub.STOP_SURV"
        const val ACTION_KEEPALIVE_ONLY = "com.flipcover.flip_cover_hub.KEEPALIVE_ONLY"
        const val ACTION_CAMERA_STANDBY = "com.flipcover.flip_cover_hub.CAMERA_STANDBY"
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
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startCameraStandby(context: Context) {
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = ACTION_CAMERA_STANDBY
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun setEngineRecordingActive(context: Context, active: Boolean) {
            isEngineRecording = active
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = if (active) ACTION_KEEPALIVE_ONLY else ACTION_ENGINE_REC_STOP
            }
            try {
                if (active && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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

        fun startKeepAliveOnly(context: Context) {
            val intent = Intent(context, SurveillanceForegroundService::class.java).apply {
                action = ACTION_KEEPALIVE_ONLY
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

        fun stop(context: Context) {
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
    private var pausedByPhoneCall = false
    private var lastMotionMs = 0L
    private var prevLumaAvg: Double? = null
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

                val vidCap = VideoCapture.Builder(recorderBuilder.build()).build()
                videoCapture = vidCap

                if (motionOnly) {
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(analysisExecutor) { img ->
                        analyzeMotion(img)
                    }
                    provider.bindToLifecycle(this, selector, vidCap, analysis)
                    lastMotionMs = System.currentTimeMillis()
                    updateNotification("وضع كشف الحركة نشط ($qualityStr • ${fps}fps)")
                } else {
                    provider.bindToLifecycle(this, selector, vidCap)
                }

                startNewChunk()
            } catch (e: Exception) {
                scheduleAutoRecovery("تعذر تشغيل الكاميرا (${e.message}) — إعادة المحاولة بعد 5 ثوانٍ")
            }
        }, serviceExecutor)
    }

    @SuppressLint("MissingPermission")
    private fun startNewChunk() {
        if (isStopping || isCoolingPause) return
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
            activeRecording = vid.output
                .prepareRecording(this, output)
                .withAudioEnabled()
                .start(serviceExecutor) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            chunksRecorded++
                            updateNotification("يسجل في الخلفية ($qualityStr • ${fps}fps) | مقطع #$chunksRecorded | ${"%.1f".format(currentTempC)}°C")
                            handler.removeCallbacks(chunkRollRunnable)
                            handler.postDelayed(chunkRollRunnable, TimeUnit.MINUTES.toMillis(chunkMin.toLong()))
                        }
                        is VideoRecordEvent.Finalize -> {
                            activeRecording = null
                            handler.removeCallbacks(chunkRollRunnable)
                            if (isStopping) return@start
                            if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_NONE) {
                                scheduleAutoRecovery("خطأ تسجيل (${event.error}) — استعادة تلقائية")
                            } else if (!isCoolingPause) {
                                val motionOnly = CctvPrefs.getConfig(this)["motionOnly"] as? Boolean ?: false
                                if (!motionOnly || (System.currentTimeMillis() - lastMotionMs) < 45_000L) {
                                    handler.postDelayed({ startNewChunk() }, 600L)
                                }
                            }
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
        updateNotification(reason)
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
        handler.postDelayed(recoveryRunnable, 5_000L)
    }

    private fun checkThermalAndMotion() {
        val battIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = battIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        currentTempC = tenths / 10.0

        val cfg = CctvPrefs.getConfig(this)
        val thermalGuard = cfg["thermalGuard"] as? Boolean ?: true
        val motionOnly = cfg["motionOnly"] as? Boolean ?: false

        if (thermalGuard) {
            if (!isCoolingPause && currentTempC >= 43.0) {
                isCoolingPause = true
                updateNotification("تبريد تلقائي (حرارة ${"%.1f".format(currentTempC)}°C) — سيستأنف تلقائياً")
                sendTelegramAlert("🌡️ توقف مؤقت للتبريد: حرارة الهاتف وصلت ${"%.1f".format(currentTempC)}°C")
                try {
                    activeRecording?.stop()
                } catch (_: Exception) {
                }
            } else if (isCoolingPause && currentTempC <= 39.5) {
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

    private fun analyzeMotion(image: ImageProxy) {
        try {
            val buffer = image.planes[0].buffer
            val step = 32
            var sum = 0L
            var count = 0
            val limit = buffer.remaining()
            var idx = 0
            while (idx < limit) {
                sum += (buffer.get(idx).toInt() and 0xFF)
                count++
                idx += step
            }
            val avg = if (count > 0) sum.toDouble() / count else 0.0
            val prev = prevLumaAvg
            prevLumaAvg = avg
            if (prev != null && abs(avg - prev) > 7.5) {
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
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FlipCoverHub::CctvWakeLock").apply {
            acquire(24 * 60 * 60 * 1000L)
        }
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
        }
    }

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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Flip Cover Hub — CCTV")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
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
        analysisExecutor.shutdownNow()
        networkExecutor.shutdownNow()
        releaseWakeLock()
        super.onDestroy()
    }
}
