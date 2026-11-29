package com.flipcover.flip_cover_hub

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.WindowManager
import kotlin.math.atan2
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory

class MainActivity : FlutterActivity() {
    companion object {
        private const val METHOD_CHANNEL = "flip_cover_hub/methods"
        private const val EVENT_CHANNEL = "flip_cover_hub/events"
        private const val CAMERA_VIEW_TYPE = "flip_cover_hub/camera_preview"
        private const val VIDEO_VIEW_TYPE = "flip_cover_hub/video_player"
        private const val PERMISSION_REQUEST_CODE = 5050
    }

    private var eventSink: EventChannel.EventSink? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var systemControls: SystemControlsHelper
    private lateinit var voiceRecorder: VoiceRecorderHelper
    private lateinit var fileServer: LocalFileServer
    private var cameraView: CoverCameraPlatformView? = null
    private var pendingPermissionResult: MethodChannel.Result? = null
    private var volumeShutterEnabled: Boolean = true
    private var sensorManager: SensorManager? = null
    private var lastTiltEmitMs: Long = 0L

    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null) return
            val now = System.currentTimeMillis()
            if (now - lastTiltEmitMs < 200L) return
            lastTiltEmitMs = now
            val x = event.values[0].toDouble()
            val y = event.values[1].toDouble()
            val angleDeg = Math.toDegrees(atan2(x, y))
            emitEvent(mapOf("type" to "horizon_tilt", "angle" to angleDeg))
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        systemControls = SystemControlsHelper(this)
        voiceRecorder = VoiceRecorderHelper(this) { event ->
            emitEvent(event)
        }
        fileServer = LocalFileServer(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, EVENT_CHANNEL)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                    cameraView?.emitState()
                }

                override fun onCancel(arguments: Any?) {
                    eventSink = null
                }
            })

        flutterEngine.platformViewsController.registry.registerViewFactory(
            CAMERA_VIEW_TYPE,
            object : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
                override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
                    val view = CoverCameraPlatformView(this@MainActivity, this@MainActivity) { event ->
                        emitEvent(event)
                    }
                    cameraView = view
                    return view
                }
            }
        )

        flutterEngine.platformViewsController.registry.registerViewFactory(
            VIDEO_VIEW_TYPE,
            object : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
                override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
                    val map = (args as? Map<*, *>)?.entries
                        ?.associate { it.key.toString() to it.value }
                        ?: emptyMap()
                    return NativeVideoPlayerView(this@MainActivity, map)
                }
            }
        )

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, METHOD_CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "requestPermissions" -> requestRequiredPermissions(result)
                    "checkPermissions" -> result.success(hasCorePermissions())

                    // Camera controls
                    "cameraConfigure" -> {
                        val args = call.arguments as? Map<String, Any?> ?: emptyMap()
                        cameraView?.configure(args)
                        result.success(true)
                    }
                    "cameraZoom" -> {
                        val ratio = (call.argument<Double>("ratio")) ?: 1.0
                        cameraView?.setZoomRatio(ratio)
                        result.success(true)
                    }
                    "cameraExposure" -> {
                        val index = (call.argument<Int>("index")) ?: 0
                        cameraView?.setExposureIndex(index)
                        result.success(true)
                    }
                    "cameraTakePhoto" -> {
                        val cam = cameraView
                        if (cam == null) {
                            result.error("NO_CAM", "Camera not initialized", null)
                        } else {
                            cam.takePhoto { res ->
                                res.onSuccess { result.success(it) }
                                    .onFailure { result.error("PHOTO_ERR", it.message, null) }
                            }
                        }
                    }
                    "cameraStartRecording" -> {
                        val withAudio = call.argument<Boolean>("withAudio") ?: true
                        val surveillance = call.argument<Boolean>("surveillance") ?: false
                        result.success(cameraView?.startRecording(withAudio, surveillance) ?: false)
                    }
                    "cameraPauseResume" -> {
                        result.success(cameraView?.pauseOrResumeRecording() ?: false)
                    }
                    "cameraStopRecording" -> {
                        result.success(cameraView?.stopRecording() ?: false)
                    }
                    "cameraRefreshState" -> {
                        cameraView?.emitState()
                        result.success(true)
                    }

                    // Voice recorder controls
                    "voiceStart" -> result.success(voiceRecorder.startRecording())
                    "voiceStop" -> result.success(voiceRecorder.stopRecording())
                    "voiceList" -> result.success(voiceRecorder.getRecordings())
                    "voicePlayOrStop" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        result.success(voiceRecorder.playOrStop(uri))
                    }

                    // System controls
                    "systemStatus" -> result.success(systemControls.getStatus())
                    "setWifi" -> {
                        val enable = call.argument<Boolean>("enable") ?: true
                        result.success(systemControls.setWifiEnabled(enable))
                    }
                    "setBluetooth" -> {
                        val enable = call.argument<Boolean>("enable") ?: true
                        result.success(systemControls.setBluetoothEnabled(enable))
                    }
                    "setMobileData" -> {
                        val enable = call.argument<Boolean>("enable") ?: true
                        result.success(systemControls.setMobileDataEnabled(enable))
                    }
                    "setRingerMode" -> {
                        val mode = call.argument<String>("mode") ?: "normal"
                        result.success(systemControls.setRingerMode(mode))
                    }
                    "setDnd" -> {
                        val enable = call.argument<Boolean>("enable") ?: false
                        result.success(systemControls.setDndEnabled(enable))
                    }
                    "setTorch" -> {
                        val enable = call.argument<Boolean>("enable") ?: false
                        result.success(systemControls.setTorchEnabled(enable))
                    }
                    "setBrightness" -> {
                        val value = call.argument<Double>("value") ?: 0.5
                        result.success(systemControls.setBrightness(value))
                    }
                    "setMediaVolume" -> {
                        val value = call.argument<Double>("value") ?: 0.5
                        result.success(systemControls.setMediaVolume(value))
                    }
                    "requestShizuku" -> result.success(systemControls.requestShizukuPermission())
                    "launchApp" -> {
                        val pkg = call.argument<String>("package") ?: ""
                        result.success(systemControls.launchApp(pkg))
                    }
                    "openSettings" -> {
                        val action = call.argument<String>("action") ?: android.provider.Settings.ACTION_SETTINGS
                        result.success(systemControls.openSystemSettings(action))
                    }
                    "recentMedia" -> result.success(systemControls.getRecentMedia())
                    "openMedia" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        val isVideo = call.argument<Boolean>("isVideo") ?: false
                        result.success(systemControls.openMediaUri(uri, isVideo))
                    }
                    "deleteMedia" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        result.success(systemControls.deleteMediaUri(uri))
                    }
                    "scheduleRecording" -> {
                        val delaySec = (call.argument<Number>("delaySeconds")?.toLong()) ?: 10L
                        val durationMin = call.argument<Int>("durationMin") ?: 30
                        val surv = call.argument<Boolean>("surveillance") ?: false
                        val lowBitrate = call.argument<Boolean>("lowBitrate") ?: false
                        result.success(systemControls.scheduleExactRecording(delaySec, durationMin, surv, lowBitrate))
                    }
                    "cancelSchedule" -> {
                        systemControls.cancelScheduledRecording()
                        result.success(true)
                    }
                    "automationPermissions" -> result.success(systemControls.getAutomationPermissions())
                    "requestOverlay" -> {
                        systemControls.requestOverlayPermission()
                        result.success(true)
                    }
                    "requestIgnoreBattery" -> {
                        systemControls.requestIgnoreBatteryOptimizations()
                        result.success(true)
                    }
                    "storageStats" -> result.success(systemControls.getStorageStats())
                    "enforceQuota" -> {
                        val maxGb = (call.argument<Number>("maxSurvGb")?.toDouble()) ?: 350.0
                        val minFreeGb = (call.argument<Number>("minFreeGb")?.toDouble()) ?: 25.0
                        result.success(systemControls.enforceSurveillanceQuota(maxGb, minFreeGb))
                    }
                    "setWindowBlackout" -> {
                        val enable = call.argument<Boolean>("enable") ?: false
                        val lp = window.attributes
                        lp.screenBrightness = if (enable) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        window.attributes = lp
                        result.success(true)
                    }
                    "setVolumeShutter" -> {
                        volumeShutterEnabled = call.argument<Boolean>("enable") ?: true
                        result.success(true)
                    }
                    "setHorizonEnabled" -> {
                        val enable = call.argument<Boolean>("enable") ?: false
                        if (enable) {
                            sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { acc ->
                                sensorManager?.registerListener(tiltListener, acc, SensorManager.SENSOR_DELAY_UI)
                            }
                        } else {
                            sensorManager?.unregisterListener(tiltListener)
                        }
                        result.success(true)
                    }
                    "openExactAlarmSettings" -> {
                        systemControls.openExactAlarmSettings()
                        result.success(true)
                    }
                    "openAutoStartSettings" -> {
                        systemControls.openAutoStartSettings()
                        result.success(true)
                    }
                    "cctvGetState" -> {
                        val windows = CctvPrefs.getWindows(this).map { it.toMap() }
                        val cfg = CctvPrefs.getConfig(this)
                        result.success(
                            mapOf(
                                "running" to SurveillanceForegroundService.isServiceRunning,
                                "statusText" to SurveillanceForegroundService.currentStatusText,
                                "tempC" to SurveillanceForegroundService.currentTempC,
                                "chunksRecorded" to SurveillanceForegroundService.chunksRecorded,
                                "config" to cfg,
                                "windows" to windows,
                                "serverRunning" to fileServer.isRunning(),
                                "serverUrl" to fileServer.getUrl()
                            )
                        )
                    }
                    "cctvSaveConfig" -> {
                        val args = call.arguments as? Map<String, Any?> ?: emptyMap()
                        CctvPrefs.saveConfig(this, args)
                        CctvPrefs.rescheduleAllAlarms(this)
                        result.success(true)
                    }
                    "cctvSaveWindows" -> {
                        val rawList = call.argument<List<*>>("windows") ?: emptyList<Any>()
                        val parsed = rawList.mapNotNull { item ->
                            val m = item as? Map<*, *> ?: return@mapNotNull null
                            CctvScheduleWindow(
                                id = (m["id"] as? Number)?.toInt() ?: 1,
                                startHour = (m["startHour"] as? Number)?.toInt() ?: 12,
                                startMin = (m["startMin"] as? Number)?.toInt() ?: 0,
                                endHour = (m["endHour"] as? Number)?.toInt() ?: 15,
                                endMin = (m["endMin"] as? Number)?.toInt() ?: 0,
                                enabled = (m["enabled"] as? Boolean) ?: true
                            )
                        }
                        CctvPrefs.saveWindows(this, parsed)
                        CctvPrefs.rescheduleAllAlarms(this)
                        result.success(true)
                    }
                    "cctvStartService" -> {
                        SurveillanceForegroundService.start(this)
                        result.success(true)
                    }
                    "cctvStopService" -> {
                        SurveillanceForegroundService.stop(this)
                        result.success(true)
                    }
                    "toggleFileServer" -> {
                        val enable = call.argument<Boolean>("enable") ?: false
                        if (enable) {
                            result.success(fileServer.start())
                        } else {
                            fileServer.stop()
                            result.success(null)
                        }
                    }
                    else -> result.notImplemented()
                }
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleAutoRecordIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAutoRecordIntent(intent)
    }

    private fun handleAutoRecordIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("auto_record", false) == true) {
            val durationMin = intent.getIntExtra("durationMin", 30)
            val surveillance = intent.getBooleanExtra("surveillance", false)
            val lowBitrate = intent.getBooleanExtra("lowBitrate", false)
            intent.removeExtra("auto_record")
            mainHandler.postDelayed({
                emitEvent(
                    mapOf(
                        "type" to "auto_record_trigger",
                        "durationMin" to durationMin,
                        "surveillance" to surveillance,
                        "lowBitrate" to lowBitrate
                    )
                )
            }, 1200L)
        }
    }

    private fun emitEvent(data: Map<String, Any?>) {
        mainHandler.post {
            eventSink?.success(data)
        }
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
            list.add(Manifest.permission.READ_MEDIA_IMAGES)
            list.add(Manifest.permission.READ_MEDIA_VIDEO)
            list.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        return list.toTypedArray()
    }

    private fun hasCorePermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestRequiredPermissions(result: MethodChannel.Result) {
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            result.success(true)
        } else {
            pendingPermissionResult = result
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), PERMISSION_REQUEST_CODE)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            pendingPermissionResult?.success(hasCorePermissions())
            pendingPermissionResult = null
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (volumeShutterEnabled && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            emitEvent(mapOf("type" to "volume_shutter"))
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        sensorManager?.unregisterListener(tiltListener)
        fileServer.stop()
        voiceRecorder.destroy()
        systemControls.destroy()
        super.onDestroy()
    }
}
