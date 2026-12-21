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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import java.util.concurrent.Executors
import kotlin.math.atan2

class MainActivity : FlutterActivity() {
    companion object {
        private const val METHOD_CHANNEL = "flip_cover_hub/methods"
        private const val EVENT_CHANNEL = "flip_cover_hub/events"
        private const val CAMERA_VIEW_TYPE = "flip_cover_hub/camera_preview"
        private const val VIDEO_VIEW_TYPE = "flip_cover_hub/video_player"
        private const val WEB_VIEW_TYPE = "flip_cover_hub/webview"
        private const val PERMISSION_REQUEST_CODE = 5050
    }

    private var eventSink: EventChannel.EventSink? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newCachedThreadPool()
    private lateinit var systemControls: SystemControlsHelper
    private lateinit var voiceRecorder: VoiceRecorderHelper
    private lateinit var fileServer: LocalFileServer
    private var videoPlayers: VideoTexturePlayers? = null
    private var pendingPermissionResult: MethodChannel.Result? = null
    private var volumeShutterEnabled: Boolean = true
    private var sensorManager: SensorManager? = null
    private var lastTiltEmitMs: Long = 0L

    private val engineListener: (Map<String, Any?>) -> Unit = { event ->
        emitEvent(event)
    }

    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null) return
            val now = System.currentTimeMillis()
            if (now - lastTiltEmitMs < 250L) return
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
        bgExecutor.execute { systemControls.cleanupTempFiles() }
        voiceRecorder = VoiceRecorderHelper(this) { event -> emitEvent(event) }
        fileServer = LocalFileServer.shared(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        CameraEngine.addListener(engineListener)
        videoPlayers?.disposeAll()
        videoPlayers = VideoTexturePlayers(
            applicationContext,
            flutterEngine.dartExecutor.binaryMessenger,
            flutterEngine.renderer
        )
        val aiPrefs = getSharedPreferences("flip_ai_prefs", Context.MODE_PRIVATE)
        CameraEngine.configure(
            mapOf(
                "geminiApiKey" to (aiPrefs.getString("gemini_key", "") ?: ""),
                "aiTargets" to (aiPrefs.getString("ai_targets", "person, ball") ?: "person, ball")
            )
        )

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, EVENT_CHANNEL)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                    CameraEngine.emitState()
                }

                override fun onCancel(arguments: Any?) {
                    eventSink = null
                }
            })

        flutterEngine.platformViewsController.registry.registerViewFactory(
            CAMERA_VIEW_TYPE,
            object : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
                override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
                    return CoverCameraPlatformView(this@MainActivity, this@MainActivity) { event ->
                        emitEvent(event)
                    }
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
                    return NativeVideoPlayerView(
                        this@MainActivity,
                        flutterEngine.dartExecutor.binaryMessenger,
                        viewId,
                        map
                    )
                }
            }
        )

        flutterEngine.platformViewsController.registry.registerViewFactory(
            WEB_VIEW_TYPE,
            object : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
                override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
                    val map = (args as? Map<*, *>)?.entries
                        ?.associate { it.key.toString() to it.value }
                        ?: emptyMap()
                    return CoverWebView(
                        this@MainActivity,
                        flutterEngine.dartExecutor.binaryMessenger,
                        viewId,
                        map
                    )
                }
            }
        )

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, METHOD_CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "requestPermissions" -> requestRequiredPermissions(result)
                    "checkPermissions" -> result.success(hasCorePermissions())
                    "getAppVersion" -> result.success(UpdateManager.currentVersion(this))

                    // Updates (GitHub releases)
                    "updateState" -> result.success(UpdateManager.cachedState(this))
                    "checkUpdate" -> bgExecutor.execute {
                        val st = UpdateManager.checkNow(this)
                        if (st["available"] == true) {
                            UpdateManager.notifyAvailable(this, st["latest"].toString(), downloaded = st["downloaded"] == true)
                        } else {
                            UpdateManager.cancelNotification(this)
                        }
                        mainHandler.post { result.success(st) }
                    }
                    "setAutoUpdate" -> {
                        UpdateManager.setAutoUpdate(this, call.argument<Boolean>("enable") ?: true)
                        result.success(true)
                    }
                    "qrPng" -> {
                        val text = call.argument<String>("text") ?: UpdateManager.LATEST_APK_URL
                        bgExecutor.execute {
                            val png = systemControls.generateQrPng(text)
                            mainHandler.post { result.success(png) }
                        }
                    }
                    "shareText" -> result.success(systemControls.shareText(call.argument<String>("text") ?: ""))
                    // Studio "ابعت": the share sheet with the chosen gallery items (Quick Share to a
                    // phone nearby, WhatsApp, Telegram...). MediaStore content:// URIs need no FileProvider.
                    "shareMedia" -> {
                        val uris = (call.argument<List<String>>("uris") ?: emptyList())
                            .filter { it.startsWith("content://") }
                            .map { android.net.Uri.parse(it) }
                        if (uris.isEmpty()) {
                            result.success(false)
                        } else {
                            try {
                                val allVideo = call.argument<Boolean>("video") == true
                                val send = if (uris.size == 1) {
                                    Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                                } else {
                                    Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                }
                                send.type = if (allVideo) "video/*" else "*/*"
                                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                send.clipData = android.content.ClipData.newRawUri("", uris[0]).also { cd ->
                                    uris.drop(1).forEach { cd.addItem(android.content.ClipData.Item(it)) }
                                }
                                startActivity(Intent.createChooser(send, "ابعت لـ"))
                                result.success(true)
                            } catch (e: Exception) {
                                result.success(false)
                            }
                        }
                    }

                    // Google Drive backup
                    "driveStatus" -> result.success(DriveUploader.status(this))
                    "driveConnect" -> DriveUploader.beginConnect(this) { res -> result.success(res) }
                    "driveDisconnect" -> {
                        DriveUploader.disconnect(this)
                        result.success(DriveUploader.status(this))
                    }
                    "driveSaveSettings" -> {
                        val args = call.arguments as? Map<String, Any?> ?: emptyMap()
                        DriveUploader.saveSettings(this, args)
                        result.success(DriveUploader.status(this))
                    }
                    "driveUploadNow" -> {
                        DriveUploader.uploadNow(this)
                        result.success(true)
                    }
                    // My Cloud Home backup (direct API + non-freezing share)
                    "myCloudStatus" -> result.success(MyCloudUploader.status(this))
                    "myCloudConnect" -> {
                        val ip = call.argument<String>("localIp")
                        MyCloudUploader.beginConnect(this, ip) { res -> result.success(res) }
                    }
                    "myCloudDisconnect" -> {
                        MyCloudUploader.disconnect(this)
                        result.success(MyCloudUploader.status(this))
                    }
                    "myCloudSaveSettings" -> {
                        val args = call.arguments as? Map<String, Any?> ?: emptyMap()
                        MyCloudUploader.saveSettings(this, args)
                        result.success(MyCloudUploader.status(this))
                    }
                    "myCloudUploadNow" -> {
                        MyCloudUploader.uploadNow(this)
                        result.success(true)
                    }
                    "myCloudList" -> {
                        val fid = call.argument<String>("folderId")
                        val filter = call.argument<String>("filter") ?: "all"
                        val query = call.argument<String>("query") ?: ""
                        bgExecutor.execute {
                            val res = MyCloudUploader.listCloudFolder(this, fid, filter, query)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "myCloudPinImportant" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        val label = call.argument<String>("label") ?: "مهم"
                        bgExecutor.execute {
                            val res = MyCloudUploader.pinImportantClip(this, uri, label)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "myCloudStreamInfo" -> {
                        val fid = call.argument<String>("fileId") ?: ""
                        bgExecutor.execute {
                            val res = try {
                                MyCloudUploader.getStreamInfo(this, fid)
                            } catch (t: Throwable) {
                                mapOf("ok" to false, "error" to (t.message ?: "خطأ"))
                            }
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "myCloudDownloadPlay" -> {
                        val fid = call.argument<String>("fileId") ?: ""
                        val fname = call.argument<String>("fileName") ?: "video.mp4"
                        bgExecutor.execute {
                            val res = try {
                                val path = MyCloudUploader.downloadCloudToCache(this, fid, fname)
                                mapOf("ok" to true, "path" to path)
                            } catch (t: Throwable) {
                                mapOf("ok" to false, "error" to (t.message ?: "خطأ"))
                            }
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "myCloudTrimShare" -> {
                        val src = call.argument<String>("source") ?: ""
                        val isCloud = call.argument<Boolean>("isCloudId") == true
                        val fname = call.argument<String>("fileName") ?: "clip.mp4"
                        val startMs = (call.argument<Number>("startMs")?.toLong()) ?: 0L
                        val endMs = (call.argument<Number>("endMs")?.toLong()) ?: 30_000L
                        bgExecutor.execute {
                            val res = MyCloudUploader.trimClip30s(this, src, isCloud, fname, startMs, endMs)
                            val path = res["path"] as? String
                            var shared = false
                            if (res["ok"] == true && path != null) {
                                try {
                                    val contentUri = androidx.core.content.FileProvider.getUriForFile(
                                        this, "${packageName}.fileprovider", java.io.File(path)
                                    )
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "video/mp4"
                                        putExtra(Intent.EXTRA_STREAM, contentUri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                        clipData = android.content.ClipData.newRawUri("", contentUri)
                                    }
                                    runOnUiThread {
                                        try {
                                            startActivity(Intent.createChooser(send, "مشاركة مقطع 30 ثانية").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        } catch (_: Throwable) {}
                                    }
                                    shared = true
                                } catch (_: Throwable) {}
                            }
                            runOnUiThread { result.success(res + ("shared" to shared)) }
                        }
                    }
                    "myCloudDelete" -> {
                        val fid = call.argument<String>("fileId") ?: ""
                        val pin = call.argument<String>("pin") ?: ""
                        bgExecutor.execute {
                            val res = MyCloudUploader.deleteCloudItem(this, fid, pin)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "myCloudSetPin" -> {
                        val oldPin = call.argument<String>("oldPin") ?: ""
                        val newPin = call.argument<String>("newPin") ?: ""
                        result.success(MyCloudUploader.setVaultPin(this, oldPin, newPin))
                    }
                    "myCloudAnalyzeGemini" -> {
                        val fid = call.argument<String>("fileId") ?: ""
                        val fname = call.argument<String>("fileName") ?: ""
                        bgExecutor.execute {
                            val res = MyCloudUploader.analyzeCloudFileWithGemini(this, fid, fname)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "myCloudRadarCheck" -> {
                        bgExecutor.execute {
                            val res = MyCloudUploader.checkRadar(this)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "shareToMyCloud" -> {
                        val uris = (call.argument<List<String>>("uris") ?: emptyList())
                            .filter { it.startsWith("content://") }
                            .map { android.net.Uri.parse(it) }
                        val allVideo = call.argument<Boolean>("video") == true
                        if (uris.isEmpty()) {
                            result.success(mapOf("ok" to false, "msg" to "مفيش ملفات محددة"))
                        } else {
                            bgExecutor.execute {
                                // Send safely in small cap so My Cloud app's RN share extension doesn't freeze.
                                val batch = uris.take(4)
                                val send = if (batch.size == 1) {
                                    Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, batch[0])
                                } else {
                                    Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(batch))
                                }
                                send.type = if (allVideo) "video/*" else "*/*"
                                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                send.clipData = android.content.ClipData.newRawUri("", batch[0]).also { cd ->
                                    batch.drop(1).forEach { cd.addItem(android.content.ClipData.Item(it)) }
                                }
                                send.setPackage("com.wdc.mycloud")
                                val started = try {
                                    startActivity(send)
                                    true
                                } catch (_: Exception) {
                                    try {
                                        send.setPackage(null)
                                        startActivity(Intent.createChooser(send, "ابعت لـ My Cloud Home").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        true
                                    } catch (_: Exception) {
                                        false
                                    }
                                }
                                runOnUiThread {
                                    result.success(
                                        mapOf(
                                            "ok" to started,
                                            "sent" to batch.size,
                                            "total" to uris.size,
                                            "msg" to if (!started) "تطبيق My Cloud Home مش مثبّت" else if (uris.size > 4) "اتبعت أول 4 ملفات عشان التطبيق ما يتهنجش" else "اتفتح الإرسال لـ My Cloud Home"
                                        )
                                    )
                                }
                            }
                        }
                    }
                    "quickShareMedia" -> {
                        val uris = (call.argument<List<String>>("uris") ?: emptyList())
                            .filter { it.startsWith("content://") }
                            .map { android.net.Uri.parse(it) }
                        val allVideo = call.argument<Boolean>("video") == true
                        if (uris.isEmpty()) {
                            result.success(false)
                        } else {
                            try {
                                val send = if (uris.size == 1) {
                                    Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                                } else {
                                    Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                }
                                send.type = if (allVideo) "video/*" else "*/*"
                                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                send.clipData = android.content.ClipData.newRawUri("", uris[0]).also { cd ->
                                    uris.drop(1).forEach { cd.addItem(android.content.ClipData.Item(it)) }
                                }
                                val qsPkg = listOf("com.samsung.android.app.sharelive", "com.google.android.gms")
                                    .firstOrNull { pkg ->
                                        send.setPackage(pkg)
                                        packageManager.resolveActivity(send, 0) != null
                                    }
                                if (qsPkg != null) {
                                    send.setPackage(qsPkg)
                                    startActivity(send)
                                } else {
                                    send.setPackage(null)
                                    startActivity(Intent.createChooser(send, "Quick Share"))
                                }
                                result.success(true)
                            } catch (_: Exception) {
                                result.success(false)
                            }
                        }
                    }
                    "openSmartView" -> {
                        val ok = try {
                            val sm = packageManager.getLaunchIntentForPackage("com.samsung.android.smartmirroring")
                                ?: Intent("com.samsung.android.smartmirroring.action.START_CAST")
                            sm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(sm)
                            true
                        } catch (_: Exception) {
                            try {
                                startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                true
                            } catch (_: Exception) {
                                false
                            }
                        }
                        result.success(ok)
                    }
                    "getActiveTasks" -> {
                        val st = systemControls.getStatus()
                        result.success(
                            mapOf(
                                "cameraRecording" to SurveillanceForegroundService.isEngineRecording,
                                "cctvRunning" to SurveillanceForegroundService.isServiceRunning,
                                "voiceRecording" to voiceRecorder.isActive(),
                                "callState" to (st["callState"] ?: "IDLE"),
                                "fileServer" to fileServer.isRunning()
                            )
                        )
                    }
                    "getRunningApps" -> bgExecutor.execute {
                        val list = systemControls.getRunningApps()
                        mainHandler.post { result.success(list) }
                    }
                    "forceStopApp" -> {
                        val pkg = call.argument<String>("package") ?: ""
                        result.success(systemControls.forceStopApp(pkg))
                    }
                    "saveVideoSnapshot" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        val pos = (call.argument<Number>("positionMs")?.toLong()) ?: 0L
                        bgExecutor.execute {
                            val res = systemControls.saveVideoSnapshot(uri, pos)
                            mainHandler.post { result.success(res) }
                        }
                    }
                    "clipVideoSegment" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        val startMs = (call.argument<Number>("startMs")?.toLong()) ?: 0L
                        val endMs = (call.argument<Number>("endMs")?.toLong()) ?: 0L
                        bgExecutor.execute {
                            val res = systemControls.clipVideoSegment(uri, startMs, endMs)
                            mainHandler.post { result.success(res) }
                        }
                    }
                    "saveAiSettings" -> {
                        val key = call.argument<String>("geminiApiKey") ?: ""
                        val targets = call.argument<String>("aiTargets") ?: "person, ball"
                        getSharedPreferences("flip_ai_prefs", Context.MODE_PRIVATE).edit()
                            .putString("gemini_key", key)
                            .putString("ai_targets", targets)
                            .apply()
                        CameraEngine.configure(mapOf("geminiApiKey" to key, "aiTargets" to targets))
                        result.success(true)
                    }
                    "getAiSettings" -> {
                        val p = getSharedPreferences("flip_ai_prefs", Context.MODE_PRIVATE)
                        result.success(
                            mapOf(
                                "geminiApiKey" to (p.getString("gemini_key", "") ?: ""),
                                "aiTargets" to (p.getString("ai_targets", "person, ball") ?: "person, ball")
                            )
                        )
                    }

                    // Camera Engine Controls
                    "cameraConfigure" -> {
                        val args = call.arguments as? Map<String, Any?> ?: emptyMap()
                        CameraEngine.configure(args)
                        result.success(true)
                    }
                    "cameraZoom" -> {
                        CameraEngine.setZoomRatio((call.argument<Double>("ratio")) ?: 1.0)
                        result.success(true)
                    }
                    "cameraExposure" -> {
                        CameraEngine.setExposureIndex((call.argument<Int>("index")) ?: 0)
                        result.success(true)
                    }
                    "cameraTakePhoto" -> {
                        CameraEngine.takePhoto { res ->
                            res.onSuccess { result.success(it) }
                                .onFailure { result.error("PHOTO_ERR", it.message, null) }
                        }
                    }
                    "cameraStartRecording" -> {
                        val withAudio = call.argument<Boolean>("withAudio") ?: true
                        val surveillance = call.argument<Boolean>("surveillance") ?: false
                        result.success(CameraEngine.startRecording(withAudio, surveillance))
                    }
                    "cameraPauseResume" -> result.success(CameraEngine.pauseOrResumeRecording())
                    "cameraToggleMute" -> result.success(CameraEngine.toggleMuteRecording())
                    "cameraStopRecording" -> result.success(CameraEngine.stopRecording())
                    "cameraRefreshState" -> {
                        CameraEngine.emitState()
                        result.success(true)
                    }
                    "cameraBindUi" -> {
                        CameraEngine.bindUseCases()
                        result.success(true)
                    }

                    // Voice recorder controls
                    "voiceStart" -> result.success(voiceRecorder.startRecording())
                    "voiceStop" -> result.success(voiceRecorder.stopRecording())
                    "voiceList" -> bgExecutor.execute {
                        val list = voiceRecorder.getRecordings()
                        mainHandler.post { result.success(list) }
                    }
                    "voicePlayOrStop" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        result.success(voiceRecorder.playOrStop(uri))
                    }

                    // System controls (async on bgExecutor where needed)
                    "systemStatus" -> bgExecutor.execute {
                        val st = systemControls.getStatus()
                        mainHandler.post { result.success(st) }
                    }
                    "setWifi" -> result.success(systemControls.setWifiEnabled(call.argument<Boolean>("enable") ?: true))
                    "setBluetooth" -> result.success(systemControls.setBluetoothEnabled(call.argument<Boolean>("enable") ?: true))
                    "setMobileData" -> result.success(systemControls.setMobileDataEnabled(call.argument<Boolean>("enable") ?: true))
                    "setHotspot" -> result.success(systemControls.setHotspotViaShizuku(call.argument<Boolean>("enable") ?: true))
                    "setPowerSave" -> result.success(systemControls.setPowerSaveMode(call.argument<Boolean>("enable") ?: true))
                    "setRingerMode" -> result.success(systemControls.setRingerMode(call.argument<String>("mode") ?: "normal"))
                    "setDnd" -> result.success(systemControls.setDndEnabled(call.argument<Boolean>("enable") ?: false))
                    "setTorch" -> result.success(systemControls.setTorchEnabled(call.argument<Boolean>("enable") ?: false))
                    "setBrightness" -> result.success(systemControls.setBrightness(call.argument<Double>("value") ?: 0.5, this))
                    "openWriteSettings" -> {
                        systemControls.openWriteSettingsScreen()
                        result.success(true)
                    }
                    "setMediaVolume" -> result.success(systemControls.setMediaVolume(call.argument<Double>("value") ?: 0.5))
                    "setRingVolume" -> result.success(systemControls.setRingVolume(call.argument<Double>("value") ?: 0.5))
                    "requestShizuku" -> result.success(systemControls.requestShizukuPermission())
                    "launchApp" -> result.success(systemControls.launchApp(call.argument<String>("package") ?: ""))
                    "getLaunchableApps" -> bgExecutor.execute {
                        val list = systemControls.getLaunchableApps()
                        mainHandler.post { result.success(list) }
                    }
                    "openUrl" -> result.success(systemControls.openUrl(call.argument<String>("url") ?: ""))
                    "openSettings" -> result.success(systemControls.openSystemSettings(call.argument<String>("action") ?: android.provider.Settings.ACTION_SETTINGS))

                    // Dual SIM, In-App Calls & Contacts
                    "simStatus" -> bgExecutor.execute {
                        val st = systemControls.getSimStatus()
                        mainHandler.post { result.success(st) }
                    }
                    "switchSimData" -> result.success(systemControls.switchSimData(call.argument<Int>("subId") ?: -1))
                    "switchSimVoice" -> result.success(systemControls.switchSimVoice(call.argument<Int>("subId") ?: -1))
                    "openSimManager" -> result.success(systemControls.openSimManager())
                    "dialNumber" -> result.success(systemControls.dialNumber(call.argument<String>("number") ?: "", call.argument<Int>("slot")))
                    "acceptCall" -> result.success(systemControls.acceptIncomingCall())
                    "endCall" -> result.success(systemControls.endActiveCall())
                    "setSpeakerphone" -> result.success(systemControls.setSpeakerphone(call.argument<Boolean>("enable") ?: true))
                    "getContacts" -> {
                        val q = call.argument<String>("query") ?: ""
                        bgExecutor.execute {
                            val list = systemControls.getContacts(q)
                            mainHandler.post { result.success(list) }
                        }
                    }
                    "getRecentCalls" -> bgExecutor.execute {
                        val list = systemControls.getRecentCalls()
                        mainHandler.post { result.success(list) }
                    }

                    // Media Gallery & Thumbnails
                    "recentMedia" -> bgExecutor.execute {
                        val list = systemControls.getRecentMedia(
                            limit = (call.argument<Number>("limit")?.toInt() ?: 20).coerceIn(1, 1000),
                            kind = call.argument<String>("kind") ?: "all"
                        )
                        mainHandler.post { result.success(list) }
                    }
                    "mediaThumb" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        bgExecutor.execute {
                            val bytes = systemControls.getMediaThumbnail(uri)
                            mainHandler.post { result.success(bytes) }
                        }
                    }
                    "mediaBytes" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        bgExecutor.execute {
                            val bytes = systemControls.readMediaBytes(uri)
                            mainHandler.post { result.success(bytes) }
                        }
                    }
                    "openMedia" -> {
                        val uri = call.argument<String>("uri") ?: ""
                        val isVideo = call.argument<Boolean>("isVideo") ?: false
                        result.success(systemControls.openMediaUri(uri, isVideo))
                    }
                    "deleteMedia" -> result.success(systemControls.deleteMediaUri(call.argument<String>("uri") ?: ""))

                    // Updater
                    "downloadAndInstallApk" -> {
                        bgExecutor.execute {
                            val res = systemControls.downloadAndInstallApk { pct ->
                                emitEvent(mapOf("type" to "update_progress", "progress" to pct))
                            }
                            mainHandler.post { result.success(res) }
                        }
                    }

                    // Scheduler, CCTV & Automation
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
                    "storageStats" -> bgExecutor.execute {
                        val st = systemControls.getStorageStats()
                        mainHandler.post { result.success(st) }
                    }
                    "clearAppCache" -> bgExecutor.execute {
                        val freedMb = systemControls.clearAllAppCache()
                        mainHandler.post { result.success(freedMb) }
                    }
                    "enforceQuota" -> {
                        val maxGb = (call.argument<Number>("maxSurvGb")?.toDouble()) ?: 350.0
                        val minFreeGb = (call.argument<Number>("minFreeGb")?.toDouble()) ?: 25.0
                        bgExecutor.execute {
                            val deleted = systemControls.enforceSurveillanceQuota(maxGb, minFreeGb)
                            mainHandler.post { result.success(deleted) }
                        }
                    }
                    // Battery protection: the app no longer forces the screen on forever.
                    // Flutter clears this after the auto-dim period so Android can turn the
                    // display off (recording keeps running in the foreground service).
                    "setKeepScreenOn" -> {
                        if (call.argument<Boolean>("enable") == true) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                        result.success(true)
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
                                "effectiveQuality" to SurveillanceForegroundService.currentEffectiveQuality,
                                "effectiveFps" to SurveillanceForegroundService.currentEffectiveFps,
                                "adaptiveBoosted" to SurveillanceForegroundService.isAdaptiveBoostedNow,
                                "config" to cfg,
                                "windows" to windows,
                                "serverRunning" to fileServer.isRunning(),
                                "serverUrl" to fileServer.getUrl(),
                                // The stamp is only as right as the phone clock: warn if auto time is off.
                                "autoTime" to (android.provider.Settings.Global.getInt(
                                    contentResolver, android.provider.Settings.Global.AUTO_TIME, 1
                                ) == 1),
                                "overlayAllowed" to android.provider.Settings.canDrawOverlays(this)
                            )
                        )
                    }
                    "cctvSaveConfig" -> {
                        val args = call.arguments as? Map<String, Any?> ?: emptyMap()
                        val wasScheduled = CctvPrefs.isSchedulerEnabled(this)
                        val oldStamp = CctvPrefs.isStampEnabled(this) to CctvPrefs.camLabel(this)
                        fun remoteSig(): String {
                            val c = CctvPrefs.getConfig(this)
                            return listOf("tgToken", "tgChatId", "remoteEnabled", "motionAlert", "motionOnly", "liveEnabled", "faceShots", "camZoom")
                                .joinToString("|") { c[it].toString() }
                        }
                        val oldQualSig = listOf("quality", "fps", "lockQuality", "lensKey", "thermalGuard")
                            .joinToString("|") { CctvPrefs.getConfig(this)[it].toString() }
                        val oldRemote = remoteSig()
                        CctvPrefs.saveConfig(this, args)
                        if (oldRemote != remoteSig()) SurveillanceForegroundService.refreshRemote(this)
                        val newQualSig = listOf("quality", "fps", "lockQuality", "lensKey", "thermalGuard")
                            .joinToString("|") { CctvPrefs.getConfig(this)[it].toString() }
                        if (oldQualSig != newQualSig) SurveillanceForegroundService.applyQualitySettings(this)
                        CctvPrefs.rescheduleAllAlarms(this)
                        RecordingIndicator.refreshMode(this)
                        // Apply a changed time-stamp setting to the camera right away (no-op while recording).
                        if (oldStamp != (CctvPrefs.isStampEnabled(this) to CctvPrefs.camLabel(this))) {
                            CameraEngine.bindUseCases()
                        }
                        // Turning the schedule on in the middle of a window used to wait for
                        // the next window start; start right away instead.
                        if (!wasScheduled && CctvPrefs.isSchedulerEnabled(this) &&
                            CctvPrefs.isNowInsideActiveWindow(this) &&
                            !SurveillanceForegroundService.isServiceRunning
                        ) {
                            SurveillanceForegroundService.start(this)
                        }
                        result.success(true)
                    }
                    "tgDetectChat" -> {
                        val token = (call.argument<String>("token") ?: "").trim()
                        bgExecutor.execute {
                            val res = TelegramBot.detectChat(token)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "tgTest" -> {
                        val token = CctvPrefs.tgToken(this)
                        val chat = CctvPrefs.tgChatId(this)
                        bgExecutor.execute {
                            val res = TelegramBot.post(
                                token, "sendMessage",
                                mapOf(
                                    "chat_id" to chat,
                                    "text" to "✅ FlipGuard اتربط بنجاح!\nشغّل المراقبة، وبعدها استخدم الزراير تحت للتحكم من أي مكان.",
                                    "reply_markup" to TelegramBot.keyboardJson()
                                )
                            )
                            val ok = res?.optBoolean("ok") == true
                            runOnUiThread {
                                result.success(mapOf("ok" to ok, "error" to (res?.optString("description") ?: "مفيش إنترنت")))
                            }
                        }
                    }
                    "speakerTest" -> {
                        when (call.argument<String>("kind")) {
                            "say" -> ShopSpeaker.say(this, call.argument<String>("text") ?: "أهلاً بيك")
                            "salawat" -> ShopSpeaker.say(this, CctvPrefs.salawatText(this), chime = false)
                            "adhan" -> ShopAnnouncer.playAdhan(this, "الظهر")
                            else -> ShopSpeaker.ringBell(this, 2)
                        }
                        result.success(true)
                    }
                    "turnTest" -> Thread {
                        val r = try { TurnCreds.test(this) } catch (e: Exception) { e.message ?: "خطأ" }
                        runOnUiThread { result.success(r) }
                    }.start()
                    "prayerTimes" -> result.success(ShopAnnouncer.timesText(this))
                    "liveInfo" -> {
                        result.success(
                            mapOf(
                                "enabled" to CctvPrefs.liveEnabled(this),
                                "url" to CctvPrefs.liveUrl(this),
                                "running" to SurveillanceForegroundService.isServiceRunning
                            )
                        )
                    }
                    "liveReset" -> {
                        CctvPrefs.resetLiveSecrets(this)
                        // The running stream must listen on the new topic with the new key.
                        SurveillanceForegroundService.refreshRemote(this)
                        result.success(CctvPrefs.liveUrl(this))
                    }
                    // ── Owner + branches over Supabase (text/numbers only) ──
                    "cloudState" -> result.success(CloudLink.state(this))
                    "cloudSetRole" -> result.success(CloudLink.setRole(this, call.argument<String>("role") ?: ""))
                    "cloudOwnerSignIn" -> {
                        val email = call.argument<String>("email") ?: ""
                        val pass = call.argument<String>("pass") ?: ""
                        val create = call.argument<Boolean>("create") ?: false
                        bgExecutor.execute {
                            val r = CloudLink.ownerSignIn(this, email, pass, create)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudOwnerSignOut" -> {
                        CloudLink.ownerSignOut(this)
                        result.success(true)
                    }
                    "cloudCreatePairing" -> {
                        val place = call.argument<String>("place") ?: ""
                        val mode = call.argument<String>("mode") ?: "safe"
                        bgExecutor.execute {
                            val r = CloudLink.createPairing(this, place, mode)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudBranches" -> bgExecutor.execute {
                        val r = CloudLink.branches(this)
                        runOnUiThread { result.success(r) }
                    }
                    "cloudRemoveBranch" -> {
                        val id = call.argument<String>("id") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.removeBranch(this, id)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudRenameBranch" -> {
                        val id = call.argument<String>("id") ?: ""
                        val name = call.argument<String>("name") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.renameBranch(this, id, name)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudWatchSync" -> bgExecutor.execute {
                        if (CloudLink.state(this)["role"] == "owner" && CloudLink.state(this)["signedIn"] == true) {
                            CloudLink.branches(this)
                        }
                        val list = PairingManager.list(this)
                        runOnUiThread { result.success(list) }
                    }
                    "cloudSendCommand" -> {
                        val id = call.argument<String>("id") ?: ""
                        val cmd = call.argument<String>("cmd") ?: ""
                        val arg = call.argument<String>("arg") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.sendCommand(this, id, cmd, arg)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudCommands" -> {
                        val id = call.argument<String>("id") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.commands(this, id)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudSchedule" -> {
                        val id = call.argument<String>("id") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.schedule(this, id)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudSetSchedule" -> {
                        val id = call.argument<String>("id") ?: ""
                        val plan = call.argument<String>("plan") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.setSchedule(this, id, plan)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudSetLockPassword" -> {
                        val pass = call.argument<String>("pass") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.setLockPassword(this, pass)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudPair" -> {
                        val code = call.argument<String>("code") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.pairNode(this, code)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudUnpair" -> result.success(CloudLink.unpair(this))
                    "cloudCheckPassword" -> {
                        val pass = call.argument<String>("pass") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.checkOwnerPassword(this, pass)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "cloudSetLocked" -> {
                        val on = call.argument<Boolean>("on") ?: false
                        val pass = call.argument<String>("pass") ?: ""
                        bgExecutor.execute {
                            val r = CloudLink.setLocked(this, on, pass)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "lockTask" -> {
                        // Screen pinning while the branch is locked: leaving the app needs the
                        // phone's unpin gesture (and its PIN when "ask for PIN" is on in Android).
                        val on = call.argument<Boolean>("on") ?: false
                        try {
                            if (on) startLockTask() else stopLockTask()
                            result.success(true)
                        } catch (_: Exception) {
                            result.success(false)
                        }
                    }
                    // ── Watch another camera (v2.3): pairing code, QR, saved cameras ──
                    "pairHostStart" -> bgExecutor.execute {
                        val st = PairingManager.startHost(this)
                        runOnUiThread { result.success(st) }
                    }
                    "pairHostStatus" -> result.success(PairingManager.hostStatus(this))
                    "pairHostStop" -> {
                        PairingManager.stopHost()
                        result.success(true)
                    }
                    "pairJoin" -> {
                        val code = call.argument<String>("code") ?: ""
                        bgExecutor.execute {
                            val r = PairingManager.join(this, code)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "scanQr" -> {
                        pendingScan?.success(mapOf("ok" to false))
                        pendingScan = result
                        try {
                            @Suppress("DEPRECATION")
                            startActivityForResult(Intent(this, ScanActivity::class.java), ScanActivity.REQ)
                        } catch (_: Exception) {
                            pendingScan = null
                            result.success(mapOf("ok" to false, "msg" to "الكاميرا مش متاحة"))
                        }
                    }
                    "watchAddLink" -> {
                        val cam = PairingManager.parseLink(call.argument<String>("text"))
                        if (cam == null) {
                            result.success(mapOf("ok" to false, "msg" to "ده مش لينك بث FlipGuard"))
                        } else {
                            PairingManager.save(this, cam)
                            result.success(mapOf("ok" to true, "name" to cam.optString("name"), "id" to cam.optString("id")))
                        }
                    }
                    "watchList" -> result.success(PairingManager.list(this))
                    "watchRemove" -> {
                        PairingManager.remove(this, call.argument<String>("id") ?: "")
                        result.success(true)
                    }
                    "watchRename" -> {
                        val id = call.argument<String>("id") ?: ""
                        val newName = (call.argument<String>("name") ?: "").trim().take(40)
                        PairingManager.rename(this, id, newName)
                        if (id.isNotEmpty() && newName.isNotEmpty()) {
                            bgExecutor.execute {
                                try {
                                    val b64 = android.util.Base64.encodeToString(
                                        newName.toByteArray(Charsets.UTF_8),
                                        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
                                    )
                                    RemoteLanHub.runOneTap(this, id, "rmt:rename:$b64", 4500L)
                                } catch (_: Throwable) {}
                                val branchId = PairingManager.get(this, id)?.optString("branchId", "") ?: ""
                                if (branchId.isNotEmpty()) {
                                    try { CloudLink.renameBranch(this, branchId, newName) } catch (_: Throwable) {}
                                }
                            }
                        }
                        result.success(true)
                    }
                    "watchOpen" -> result.success(ViewerActivity.open(this, call.argument<String>("id") ?: ""))
                    "remoteOpen" -> result.success(RemoteViewerActivity.open(this, call.argument<String>("id") ?: "", call.argument<Boolean>("audioOnly") ?: false))
                    "remoteOpenAll" -> result.success(MultiRemoteActivity.open(this, call.argument<List<String>>("ids")))
                    "watchProbeLan" -> bgExecutor.execute {
                        val list = RemoteLanHub.probeAllPeers(this)
                        runOnUiThread { result.success(list) }
                    }
                    "remoteOneTap" -> {
                        val id = call.argument<String>("id") ?: ""
                        val cmd = call.argument<String>("cmd") ?: ""
                        val timeoutMs = (call.argument<Number>("timeoutMs")?.toLong() ?: 12_000L).coerceIn(3000L, 140_000L)
                        bgExecutor.execute {
                            val r = RemoteLanHub.runOneTap(this, id, cmd, timeoutMs)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "geminiDistributeAll" -> bgExecutor.execute {
                        val r = RemoteLanHub.distributeGeminiKey(this)
                        runOnUiThread { result.success(r) }
                    }
                    "receivedList" -> bgExecutor.execute {
                        val list = RemoteLanHub.listReceivedMedia(this)
                        runOnUiThread { result.success(list) }
                    }
                    "receivedDelete" -> result.success(RemoteLanHub.deleteReceivedMedia(this, call.argument<String>("path") ?: ""))
                    "receivedPlayAudio" -> result.success(RemoteLanHub.togglePlayAudio(call.argument<String>("path") ?: ""))
                    "receivedAnalyzeGemini" -> {
                        val path = call.argument<String>("path") ?: ""
                        val prompt = call.argument<String>("prompt")
                        bgExecutor.execute {
                            val r = RemoteLanHub.analyzeWithGemini(this, path, prompt)
                            runOnUiThread { result.success(r) }
                        }
                    }
                    "isRemoteAccessibilityOn" -> result.success(FlipRemoteAccessibility.isEnabled(this))
                    "openRemoteAccessibilitySettings" -> {
                        FlipRemoteAccessibility.openSettings(this)
                        result.success(true)
                    }
                    "watchOpenAll" -> result.success(ViewerActivity.openAll(this, call.argument<List<String>>("ids")))
                    // A phone that linked to this camera loses its key: it can't watch any more.
                    "viewerRemove" -> {
                        // The running stream re-reads its keys every few seconds and cuts that phone off.
                        CctvPrefs.removeViewer(this, call.argument<String>("id") ?: "")
                        result.success(true)
                    }
                    "cctvZoneSnapshot" -> {
                        // A fresh photo from the running CCTV camera, else the last one we saw.
                        bgExecutor.execute {
                            val cache = java.io.File(filesDir, "zone_bg.jpg")
                            val fresh = try {
                                SurveillanceForegroundService.uiSnapshot()
                            } catch (_: Throwable) {
                                null
                            }
                            if (fresh != null) {
                                try {
                                    cache.writeBytes(fresh)
                                } catch (_: Exception) {
                                }
                            }
                            val bytes = fresh ?: try {
                                if (cache.exists()) cache.readBytes() else null
                            } catch (_: Exception) {
                                null
                            }
                            runOnUiThread {
                                result.success(
                                    mapOf(
                                        "jpeg" to bytes,
                                        "fresh" to (fresh != null),
                                        "running" to SurveillanceForegroundService.isServiceRunning
                                    )
                                )
                            }
                        }
                    }
                    // First-run wizard: shown once. Phones already set up (Telegram) skip it.
                    "onboardingDone" -> result.success(
                        getSharedPreferences("flip_ui", MODE_PRIVATE).getBoolean("onboarded", false) ||
                            CctvPrefs.telegramReady(this)
                    )
                    "setOnboardingDone" -> {
                        getSharedPreferences("flip_ui", MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
                        result.success(true)
                    }
                    "geminiInfo" -> result.success(
                        mapOf(
                            "hasKey" to GeminiClient.key(this).isNotEmpty(),
                            "used" to GeminiClient.used(this),
                            "cap" to CctvPrefs.geminiCap(this)
                        )
                    )
                    "geminiSaveKey" -> {
                        val key = (call.argument<String>("key") ?: "").trim()
                        bgExecutor.execute {
                            // Empty = remove the key. Otherwise only keep a key that works.
                            val res = if (key.isEmpty()) true to "اتشال المفتاح" else GeminiClient.test(key)
                            if (res.first) {
                                GeminiClient.setKey(this, key)
                                CameraEngine.configure(mapOf("geminiApiKey" to key))
                                bgExecutor.execute { RemoteLanHub.distributeGeminiKey(this) }
                            }
                            runOnUiThread { result.success(mapOf("ok" to res.first, "msg" to res.second)) }
                        }
                    }
                    "facesList" -> bgExecutor.execute {
                        val list = listFaceShots()
                        val tags = try { FaceBook.shotTags(this) } catch (_: Throwable) { emptyMap() }
                        val merged = list.map { m -> tags[m["name"] as? String]?.let { m + it } ?: m }
                        runOnUiThread { result.success(merged) }
                    }
                    "facePeople" -> bgExecutor.execute {
                        val list = try { FaceBook.peopleList(this) } catch (_: Throwable) { emptyList() }
                        runOnUiThread { result.success(list) }
                    }
                    "faceName" -> {
                        val file = call.argument<String>("file") ?: ""
                        val uri = call.argument<String>("uri") ?: ""
                        val name = call.argument<String>("person") ?: ""
                        val alert = call.argument<Boolean>("alert")
                        bgExecutor.execute {
                            // The same person is looked for among the newest 200 shots.
                            val shots = listFaceShots().take(200).associate { (it["name"] as String) to (it["uri"] as String) }
                            val res = try {
                                FaceBook.nameShot(this, file, uri, name, alert, shots)
                            } catch (e: Throwable) {
                                mapOf("ok" to false, "msg" to "حصلت مشكلة: ${e.message}")
                            }
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "faceForget" -> {
                        val file = call.argument<String>("file") ?: ""
                        bgExecutor.execute {
                            FaceBook.forgetShot(this, file)
                            runOnUiThread { result.success(true) }
                        }
                    }
                    "faceClear" -> {
                        val file = call.argument<String>("file") ?: ""
                        bgExecutor.execute {
                            FaceBook.clearShot(this, file)
                            runOnUiThread { result.success(true) }
                        }
                    }
                    "facePersonUpdate" -> {
                        val id = call.argument<String>("id") ?: ""
                        val name = call.argument<String>("person")
                        val alert = call.argument<Boolean>("alert")
                        val short = call.argument<String>("short")
                        bgExecutor.execute {
                            val ok = FaceBook.updatePerson(this, id, name, alert, short)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "facePersonDelete" -> {
                        val id = call.argument<String>("id") ?: ""
                        bgExecutor.execute {
                            val ok = FaceBook.deletePerson(this, id)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "captureFaceNow" -> bgExecutor.execute {
                        val res = SurveillanceForegroundService.captureFaceNow(this)
                        runOnUiThread { result.success(res) }
                    }
                    "openFacesFolder" -> {
                        val sub = call.argument<String>("sub") ?: "Faces"
                        val opened = try {
                            // Ensure target folder exists under Pictures so Samsung My Files / DocumentsUI can open it directly
                            val targetRel = if (sub == "archive") "Pictures/ملف الوشوش" else FaceCollector.RELATIVE_DIR
                            try {
                                @Suppress("DEPRECATION")
                                java.io.File(android.os.Environment.getExternalStorageDirectory(), targetRel).mkdirs()
                            } catch (_: Exception) {}
                            val docUri = android.net.Uri.parse(
                                if (sub == "archive") "content://com.android.externalstorage.documents/document/primary%3APictures%2F%D9%85%D9%84%D9%81%20%D8%A7%D9%84%D9%88%D8%B4%D9%88%D8%B4"
                                else "content://com.android.externalstorage.documents/document/primary%3APictures%2FFlipGuard%2FFaces"
                            )
                            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(docUri, "vnd.android.document/directory")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            try {
                                startActivity(viewIntent)
                                true
                            } catch (_: Exception) {
                                val fallback = Intent(Intent.ACTION_VIEW, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                startActivity(fallback)
                                true
                            }
                        } catch (_: Exception) {
                            false
                        }
                        result.success(opened)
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
                        fileServer.browserOn = enable
                        if (enable) {
                            result.success(fileServer.start())
                        } else {
                            // The PC archiver still needs it.
                            if (!CctvPrefs.pcArchive(this)) fileServer.stop()
                            result.success(null)
                        }
                    }
                    "dayActivity" -> {
                        val dayRaw = (call.argument<String>("day") ?: DailyPack.today()).replace("-", "")
                        val log = ActivityLog.read(this, dayRaw)
                        val arr = log.optJSONArray("seg")
                        val segs = mutableListOf<List<Long>>()
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val s = arr.optJSONArray(i) ?: continue
                                segs.add(listOf(s.optLong(0), s.optLong(1), s.optLong(2, 1L)))
                            }
                        }
                        result.success(mapOf("seg" to segs))
                    }
                    "packToday" -> {
                        DailyPack.makeTodayAsync(this)
                        result.success(true)
                    }
                    "packStatus" -> {
                        val d = DailyPack.today()
                        val st = DailyPack.state(this, d)
                        val log = ActivityLog.read(this, d)
                        var visits = 0
                        log.optJSONArray("visits")?.let { a -> for (i in 0 until a.length()) visits += a.optInt(i) }
                        result.success(
                            mapOf(
                                "making" to DailyPack.status,
                                "todayVisits" to visits,
                                "todayStretches" to (log.optJSONArray("seg")?.length() ?: 0),
                                "todayPackAt" to (st?.optLong("madeAt") ?: 0L),
                                "todayPackMb" to ((st?.optLong("bytes") ?: 0L) / 1048576.0),
                                "todayPackMin" to ((st?.optLong("seconds") ?: 0L) / 60),
                                "todayPackError" to st?.optString("error")?.takeIf { it.isNotEmpty() && it != "null" },
                                "pcUrl" to fileServer.archiveUrl(),
                                "serverOn" to fileServer.isRunning()
                            )
                        )
                    }
                    else -> result.notImplemented()
                }
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashGuard.install()
        // Volume keys (when not the shutter) change the media volume, even with a video paused.
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        UpdateManager.scheduleBackgroundChecks(this)
        handleAutoRecordIntent(intent)
        handleShowUpdateIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAutoRecordIntent(intent)
        handleShowUpdateIntent(intent)
    }

    /** Tapping the "update available" notification opens the update dialog. */
    private fun handleShowUpdateIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(UpdateManager.EXTRA_SHOW_UPDATE, false) == true) {
            intent.removeExtra(UpdateManager.EXTRA_SHOW_UPDATE)
            mainHandler.postDelayed({ emitEvent(mapOf("type" to "show_update")) }, 900L)
        }
    }

    @Deprecated("FlutterActivity still routes activity results through this callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == DriveUploader.REQ_AUTH) DriveUploader.handleAuthResult(this, data)
        if (requestCode == MyCloudUploader.REQ_AUTH) MyCloudUploader.handleAuthResult(this, data)
        if (requestCode == ScanActivity.REQ) {
            val r = pendingScan ?: return
            pendingScan = null
            val text = if (resultCode == RESULT_OK) data?.getStringExtra("text") else null
            // The owner's branch QR: this phone becomes a branch (camera node) of that account + auto-applies settings.
            val branch = CloudLink.parseQrFull(text)
            if (branch != null) {
                android.widget.Toast.makeText(this, "بيربط فرع «${branch.second}» ويظبّط الإعدادات...", android.widget.Toast.LENGTH_LONG).show()
                bgExecutor.execute {
                    val res = CloudLink.pairNode(this, branch.first, branch.third)
                    runOnUiThread { r.success(res + ("branch" to true)) }
                }
                return
            }
            // The camera's pairing QR carries the 6-digit code: link with it like a typed code.
            val code = PairingManager.parsePairCode(text)
            if (code != null) {
                android.widget.Toast.makeText(this, "بيربط بالكاميرا... ثواني", android.widget.Toast.LENGTH_LONG).show()
                bgExecutor.execute {
                    val res = PairingManager.join(this, code)
                    runOnUiThread { r.success(res) }
                }
                return
            }
            val cam = PairingManager.parseLink(text)
            if (cam == null) {
                r.success(mapOf("ok" to false))
            } else {
                PairingManager.save(this, cam)
                r.success(mapOf("ok" to true, "name" to cam.optString("name"), "id" to cam.optString("id")))
            }
        }
    }

    private var pendingScan: MethodChannel.Result? = null

    override fun onPause() {
        CameraEngine.onActivityBackgrounded(this)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        CameraEngine.onActivityResumed(this)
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

    /** The saved best-face crops (newest first): {uri, name, date}. */
    private fun listFaceShots(): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        val col = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            android.provider.MediaStore.Images.Media._ID,
            android.provider.MediaStore.Images.Media.DISPLAY_NAME,
            android.provider.MediaStore.Images.Media.DATE_TAKEN,
            android.provider.MediaStore.Images.Media.DATE_ADDED
        )
        val (sel, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to arrayOf("${FaceCollector.RELATIVE_DIR}/%")
        } else {
            "${android.provider.MediaStore.Images.Media.DISPLAY_NAME} LIKE ?" to arrayOf("FACE_%")
        }
        try {
            contentResolver.query(col, projection, sel, args, "${android.provider.MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
                val idI = c.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media._ID)
                val nameI = c.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.DISPLAY_NAME)
                val takenI = c.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.DATE_TAKEN)
                val addedI = c.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.DATE_ADDED)
                while (c.moveToNext() && out.size < 500) {
                    val uri = android.content.ContentUris.withAppendedId(col, c.getLong(idI))
                    val taken = c.getLong(takenI)
                    out += mapOf(
                        "uri" to uri.toString(),
                        "name" to (c.getString(nameI) ?: ""),
                        "date" to (if (taken > 0) taken else c.getLong(addedI) * 1000L)
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun emitEvent(data: Map<String, Any?>) {
        mainHandler.post {
            eventSink?.success(data)
        }
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG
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
        // Shutter only on the camera tab with no video open; everywhere else the keys
        // change the media volume (before, they were swallowed in the studio player too).
        if (volumeShutterEnabled && videoPlayers?.hasPlayers != true &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            emitEvent(mapOf("type" to "volume_shutter"))
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        CameraEngine.removeListener(engineListener)
        sensorManager?.unregisterListener(tiltListener)
        videoPlayers?.disposeAll()
        videoPlayers = null
        fileServer.browserOn = false
        if (!CctvPrefs.pcArchive(this)) fileServer.stop()
        voiceRecorder.destroy()
        systemControls.destroy()
        bgExecutor.shutdownNow()
        super.onDestroy()
    }
}
