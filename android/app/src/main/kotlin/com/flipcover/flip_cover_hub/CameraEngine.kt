package com.flipcover.flip_cover_hub

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExposureState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import androidx.camera.core.TorchState
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

object CameraEngine {
    private var appContext: Context? = null
    private var uiLifecycleOwner: LifecycleOwner? = null
    private var serviceLifecycleOwner: LifecycleOwner? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var currentSurfaceProvider: Preview.SurfaceProvider? = null
    private var pendingRecordWithAudio: Boolean = true
    private var pendingRecordSurveillance: Boolean = false
    private var pendingRecordStart: Boolean = false
    private var aiAutoZoomEnabled: Boolean = false
    private var aiTargetsConfig: String = "person, ball"
    private var aiGeminiKeyConfig: String = ""
    private var aiTracker: AiCameraTracker? = null
    private var stampOverlay: TimestampOverlay? = null

    private var isVideoMode: Boolean = false
    private var aspectMode: String = "4:3" // "4:3", "16:9"
    private var videoQualityMode: String = "FHD" // "UHD", "FHD", "HD", "SD"
    private var videoFps: Int = 30
    private var eisEnabled: Boolean = true
    private var wbMode: String = "AUTO"
    private var manualIso: Int = 0
    private var extensionModeName: String = "AUTO"
    private var flashMode: Int = ImageCapture.FLASH_MODE_AUTO
    private var lensKey: String = "back_main"
    private var orientationPolicy: String = "AUTO" // "AUTO", "PORTRAIT", "LANDSCAPE", "FLIP180"
    private var displayRotation: Int = Surface.ROTATION_0
    private var autoRotationSurface: Int = Surface.ROTATION_0
    private var isRecording: Boolean = false
    private var isPaused: Boolean = false
    private var isMuted: Boolean = false
    private var scannerEnabled: Boolean = false
    private var lastBarcodeValue: String = ""
    private var lastBarcodeMs: Long = 0L
    private var recordingSeconds: Long = 0L
    private val barcodeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val zxingReader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.EAN_8,
                    BarcodeFormat.CODE_128,
                    BarcodeFormat.CODE_39,
                    BarcodeFormat.UPC_A,
                    BarcodeFormat.DATA_MATRIX
                ),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    private val listeners = CopyOnWriteArrayList<(Map<String, Any?>) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun addListener(l: (Map<String, Any?>) -> Unit) {
        listeners.addIfAbsent(l)
        emitState()
    }

    fun removeListener(l: (Map<String, Any?>) -> Unit) {
        listeners.remove(l)
    }

    private fun emit(data: Map<String, Any?>) {
        mainHandler.post {
            for (l in listeners) {
                try {
                    l(data)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun attachUiCamera(
        ctx: Context,
        owner: LifecycleOwner,
        provider: Preview.SurfaceProvider,
        dispRotation: Int
    ) {
        appContext = ctx.applicationContext
        uiLifecycleOwner = owner
        currentSurfaceProvider = provider
        displayRotation = dispRotation
        if (SurveillanceForegroundService.isServiceRunning) {
            emit(mapOf("type" to "camera_busy_cctv"))
            return
        }
        // If recording is already running inside SurveillanceForegroundService, simply reattach Preview!
        if (isRecording && preview != null) {
            preview?.targetRotation = dispRotation
            preview?.surfaceProvider = provider
            emitState()
            return
        }
        if (cameraProvider == null) {
            initProvider(ctx.applicationContext)
        } else {
            bindUseCases()
        }
    }

    fun detachPreview() {
        currentSurfaceProvider = null
        preview?.surfaceProvider = null
    }

    fun onActivityBackgrounded(ctx: Context) {
        // When recording is bound to SurveillanceForegroundService, simply detaching preview keeps it alive!
        if (isRecording) {
            detachPreview()
        }
    }

    fun onActivityResumed(ctx: Context) {
        if (!SurveillanceForegroundService.isServiceRunning && uiLifecycleOwner != null && currentSurfaceProvider != null) {
            if (isRecording && preview != null) {
                preview?.surfaceProvider = currentSurfaceProvider
                emitState()
            } else if (camera == null || preview == null) {
                bindUseCases()
            } else {
                // Camera still bound but the old surface may be gone (screen off, cover/main
                // display switch): hand the preview the current surface again.
                preview?.surfaceProvider = currentSurfaceProvider
                emitState()
            }
        } else if (SurveillanceForegroundService.isServiceRunning && currentSurfaceProvider != null) {
            emit(mapOf("type" to "camera_busy_cctv"))
        }
    }

    fun onForegroundServiceReady(owner: LifecycleOwner) {
        serviceLifecycleOwner = owner
        if (pendingRecordStart) {
            pendingRecordStart = false
            // Rebind Preview + VideoCapture onto the Foreground Service LifecycleOwner!
            bindUseCases(useServiceOwner = true)
            val ok = try {
                startRecordingInternal(pendingRecordWithAudio, pendingRecordSurveillance)
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "message" to "تعذر بدء التسجيل: ${e.message}"))
                false
            }
            if (!ok) {
                // Don't leave a "recording" notification/wake lock behind with nothing recording.
                appContext?.let { SurveillanceForegroundService.stopCameraKeepAliveOnly(it) }
                if (uiLifecycleOwner != null) bindUseCases(useServiceOwner = false)
                emitState()
            }
        }
    }

    fun releaseForBackgroundService() {
        try {
            activeRecording?.stop()
        } catch (_: Exception) {
        }
        activeRecording = null
        isRecording = false
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
    }

    fun updateSensorOrientation(orientation: Int) {
        if (orientation < 0) return
        val newRot = when {
            orientation >= 315 || orientation < 45 -> Surface.ROTATION_0
            orientation in 45 until 135 -> Surface.ROTATION_270
            orientation in 135 until 225 -> Surface.ROTATION_180
            else -> Surface.ROTATION_90
        }
        if (newRot != autoRotationSurface) {
            autoRotationSurface = newRot
            if (orientationPolicy == "AUTO") {
                applyTargetRotation()
                emitState()
            }
        }
    }

    private fun initProvider(ctx: Context) {
        val executor = ContextCompat.getMainExecutor(ctx)
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val prov = future.get()
                cameraProvider = prov
                val extFuture = ExtensionsManager.getInstanceAsync(ctx, prov)
                extFuture.addListener({
                    try {
                        extensionsManager = extFuture.get()
                    } catch (_: Exception) {
                        extensionsManager = null
                    }
                    bindUseCases()
                }, executor)
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "message" to (e.message ?: "Camera init error")))
            }
        }, executor)
    }

    private fun effectiveRotation(): Int {
        return when (orientationPolicy) {
            "PORTRAIT" -> displayRotation
            "LANDSCAPE" -> Surface.ROTATION_90
            "FLIP180" -> Surface.ROTATION_180
            else -> autoRotationSurface
        }
    }

    private fun applyTargetRotation() {
        val rot = effectiveRotation()
        imageCapture?.targetRotation = rot
        videoCapture?.targetRotation = rot
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun buildCameraSelector(): CameraSelector {
        val ctx = appContext ?: return CameraSelector.DEFAULT_BACK_CAMERA
        if (lensKey == "front") return CameraSelector.DEFAULT_FRONT_CAMERA
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val backCameras = mutableListOf<Pair<String, Float>>()
        for (id in cm.cameraIdList) {
            val chars = cm.getCameraCharacteristics(id)
            if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.0f
                backCameras.add(id to focal)
            }
        }
        if (backCameras.isEmpty()) return CameraSelector.DEFAULT_BACK_CAMERA
        backCameras.sortBy { it.second }
        val chosenId = if (lensKey == "back_wide" && backCameras.size > 1) {
            backCameras.first().first
        } else {
            backCameras.last().first
        }
        return CameraSelector.Builder()
            .requireLensFacing(CameraSelector.LENS_FACING_BACK)
            .addCameraFilter { cameraInfos ->
                val matched = cameraInfos.filter { info ->
                    try {
                        Camera2CameraInfo.from(info).cameraId == chosenId
                    } catch (_: Exception) {
                        false
                    }
                }
                matched.ifEmpty { cameraInfos }
            }
            .build()
    }

    private fun resolveExtensionSelector(baseSelector: CameraSelector): Pair<CameraSelector, String> {
        if (isVideoMode) return baseSelector to "NONE"
        val extMgr = extensionsManager ?: return baseSelector to "NONE"
        val requestedMode = when (extensionModeName) {
            "HDR" -> ExtensionMode.HDR
            "NIGHT" -> ExtensionMode.NIGHT
            "BOKEH" -> ExtensionMode.BOKEH
            "AUTO" -> ExtensionMode.AUTO
            else -> ExtensionMode.NONE
        }
        if (requestedMode == ExtensionMode.NONE) return baseSelector to "NONE"
        return try {
            if (extMgr.isExtensionAvailable(baseSelector, requestedMode)) {
                extMgr.getExtensionEnabledCameraSelector(baseSelector, requestedMode) to extensionModeName
            } else if (requestedMode != ExtensionMode.AUTO && extMgr.isExtensionAvailable(baseSelector, ExtensionMode.AUTO)) {
                extMgr.getExtensionEnabledCameraSelector(baseSelector, ExtensionMode.AUTO) to "AUTO"
            } else {
                baseSelector to "NONE"
            }
        } catch (_: Exception) {
            baseSelector to "NONE"
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun bindUseCases(useServiceOwner: Boolean = false) {
        val provider = cameraProvider ?: return
        val owner = if (useServiceOwner) (serviceLifecycleOwner ?: uiLifecycleOwner) else (uiLifecycleOwner ?: serviceLifecycleOwner)
        if (owner == null) return
        if (SurveillanceForegroundService.isServiceRunning) return
        if (isRecording) return // Never rebind while actively recording!
        try {
            provider.unbindAll()
            val baseSelector = buildCameraSelector()
            val (finalSelector, activeExt) = resolveExtensionSelector(baseSelector)

            val ratioStrategy = if (aspectMode == "16:9") {
                AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            } else {
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            }
            val resSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(ratioStrategy)
                .build()

            val prev = Preview.Builder()
                .setResolutionSelector(resSelector)
                .setTargetRotation(displayRotation)
                .build()
                .also {
                    currentSurfaceProvider?.let { sp -> it.surfaceProvider = sp }
                }
            preview = prev

            val rot = effectiveRotation()

            if (isVideoMode) {
                val desiredQuality = when (videoQualityMode) {
                    "UHD" -> Quality.UHD
                    "SD" -> Quality.SD
                    "HD" -> Quality.HD
                    else -> Quality.FHD
                }
                val qualitySelector = QualitySelector.fromOrderedList(
                    listOf(desiredQuality, Quality.FHD, Quality.HD, Quality.SD),
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                )
                val recorder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                    .setAspectRatio(AspectRatio.RATIO_16_9)
                    .build()
                val vidBuilder = VideoCapture.Builder(recorder)
                    .setTargetRotation(rot)
                if (eisEnabled) {
                    vidBuilder.setVideoStabilizationEnabled(true)
                }
                if (videoFps != 30) {
                    Camera2Interop.Extender(vidBuilder).setCaptureRequestOption(
                        CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                        Range(videoFps, videoFps)
                    )
                }
                val vid = vidBuilder.build()
                videoCapture = vid
                imageCapture = null
                var analysis: ImageAnalysis? = null
                if (aiAutoZoomEnabled) {
                    val tracker = ensureAiTracker()
                    analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { it.setAnalyzer(barcodeExecutor) { proxy -> tracker.processFrame(proxy) } }
                }
                // Date/time stamp burned into the recorded video (preview stays clean).
                stampOverlay?.close()
                val ctx = appContext
                val stamp = if (ctx != null && CctvPrefs.isStampEnabled(ctx)) TimestampOverlay(CctvPrefs.camLabel(ctx)) else null
                stampOverlay = stamp
                fun group(withStamp: Boolean): UseCaseGroup {
                    val b = UseCaseGroup.Builder().addUseCase(prev).addUseCase(vid)
                    analysis?.let { b.addUseCase(it) }
                    if (withStamp && stamp != null) b.addEffect(stamp.effect)
                    return b.build()
                }
                camera = try {
                    provider.bindToLifecycle(owner, finalSelector, group(withStamp = true))
                } catch (e: Exception) {
                    if (stamp == null) throw e
                    provider.unbindAll()
                    stamp.close()
                    stampOverlay = null
                    provider.bindToLifecycle(owner, finalSelector, group(withStamp = false))
                }
            } else {
                stampOverlay?.close()
                stampOverlay = null
                val img = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setFlashMode(flashMode)
                    .setResolutionSelector(resSelector)
                    .setTargetRotation(rot)
                    .build()
                imageCapture = img
                videoCapture = null
                if (scannerEnabled) {
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(barcodeExecutor) { proxy ->
                        decodeBarcode(proxy)
                    }
                    camera = provider.bindToLifecycle(owner, finalSelector, prev, img, analysis)
                } else {
                    camera = provider.bindToLifecycle(owner, finalSelector, prev, img)
                }
            }

            applyProControls()
            emitState(activeExt)
        } catch (e: Exception) {
            emit(mapOf("type" to "error", "message" to (e.message ?: "Bind failed")))
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyProControls() {
        if (wbMode == "AUTO" && manualIso == 0) return
        val cam = camera ?: return
        try {
            val c2 = Camera2CameraControl.from(cam.cameraControl)
            val awb = when (wbMode) {
                "DAYLIGHT" -> CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT
                "CLOUDY" -> CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
                "TUNGSTEN" -> CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT
                "FLUORESCENT" -> CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
                else -> CaptureRequest.CONTROL_AWB_MODE_AUTO
            }
            val b = CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, awb)
            if (manualIso > 0) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manualIso)
                b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, 16_666_666L)
            } else {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }
            c2.setCaptureRequestOptions(b.build())
        } catch (_: Exception) {
        }
    }

    fun configure(params: Map<String, Any?>) {
        var needsRebind = false
        (params["isVideoMode"] as? Boolean)?.let {
            if (it != isVideoMode && !isRecording) {
                isVideoMode = it
                needsRebind = true
            }
        }
        (params["aspectMode"] as? String)?.let {
            if (it != aspectMode && !isRecording) {
                aspectMode = it
                needsRebind = true
            }
        }
        (params["videoQuality"] as? String)?.let {
            if (it != videoQualityMode && !isRecording) {
                videoQualityMode = it
                needsRebind = true
            }
        }
        (params["videoFps"] as? Number)?.let {
            val f = it.toInt().coerceIn(15, 60)
            if (f != videoFps && !isRecording) {
                videoFps = f
                needsRebind = true
            }
        }
        (params["eisEnabled"] as? Boolean)?.let {
            if (it != eisEnabled && !isRecording) {
                eisEnabled = it
                needsRebind = true
            }
        }
        (params["wbMode"] as? String)?.let {
            wbMode = it
            applyProControls()
            emitState()
        }
        (params["manualIso"] as? Number)?.let {
            manualIso = it.toInt()
            applyProControls()
            emitState()
        }
        (params["extensionMode"] as? String)?.let {
            if (it != extensionModeName && !isRecording) {
                extensionModeName = it
                needsRebind = true
            }
        }
        (params["lensKey"] as? String)?.let {
            if (it != lensKey && !isRecording) {
                lensKey = it
                needsRebind = true
            }
        }
        (params["orientationPolicy"] as? String)?.let {
            orientationPolicy = it
            applyTargetRotation()
            emitState()
        }
        (params["scannerEnabled"] as? Boolean)?.let {
            if (it != scannerEnabled && !isRecording) {
                scannerEnabled = it
                if (it && isVideoMode) isVideoMode = false
                needsRebind = true
            }
        }
        (params["aiAutoZoomEnabled"] as? Boolean)?.let {
            if (it != aiAutoZoomEnabled && !isRecording) {
                aiAutoZoomEnabled = it
                needsRebind = true
            }
        }
        (params["aiTargets"] as? String)?.let {
            aiTargetsConfig = it
            aiTracker?.targetPrompt = it
            emitState()
        }
        (params["geminiApiKey"] as? String)?.let {
            aiGeminiKeyConfig = it
            aiTracker?.geminiApiKey = it
            emitState()
        }
        (params["flashMode"] as? String)?.let { modeStr ->
            when (modeStr) {
                "OFF" -> {
                    flashMode = ImageCapture.FLASH_MODE_OFF
                    camera?.cameraControl?.enableTorch(false)
                }
                "ON" -> {
                    flashMode = ImageCapture.FLASH_MODE_ON
                    camera?.cameraControl?.enableTorch(false)
                }
                "TORCH" -> {
                    flashMode = ImageCapture.FLASH_MODE_OFF
                    camera?.cameraControl?.enableTorch(true)
                }
                else -> {
                    flashMode = ImageCapture.FLASH_MODE_AUTO
                    camera?.cameraControl?.enableTorch(false)
                }
            }
            imageCapture?.flashMode = flashMode
            emitState()
        }
        if (needsRebind) bindUseCases()
    }

    fun setZoomRatio(ratio: Double) {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: 1.0f
        val maxZ = zs?.maxZoomRatio ?: 8.0f
        cam.cameraControl.setZoomRatio(ratio.toFloat().coerceIn(minZ, maxZ))
        emitState()
    }

    fun multiplyZoom(scaleFactor: Float) {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value ?: return
        val next = (zs.zoomRatio * scaleFactor).coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
        cam.cameraControl.setZoomRatio(next)
        emitState()
    }

    fun setExposureIndex(index: Int) {
        val cam = camera ?: return
        val r: Range<Int> = cam.cameraInfo.exposureState.exposureCompensationRange
        cam.cameraControl.setExposureCompensationIndex(index.coerceIn(r.lower, r.upper))
        emitState()
    }

    fun focusAt(point: MeteringPoint) {
        val cam = camera ?: return
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun takePhoto(callback: (Result<Map<String, Any?>>) -> Unit) {
        val ctx = appContext
        val img = imageCapture
        if (ctx == null || img == null) {
            callback(Result.failure(IllegalStateException("Not in photo mode")))
            return
        }
        img.targetRotation = effectiveRotation()
        val name = "FLIP_IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/Camera")
            }
        }
        val opts = ImageCapture.OutputFileOptions.Builder(
            ctx.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            cv
        ).build()
        img.takePicture(
            opts,
            ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    callback(Result.success(mapOf("uri" to output.savedUri?.toString(), "name" to "$name.jpg")))
                }

                override fun onError(exception: ImageCaptureException) {
                    callback(Result.failure(exception))
                }
            }
        )
    }

    private fun ensureAiTracker(): AiCameraTracker {
        var t = aiTracker
        if (t == null) {
            t = AiCameraTracker { zoom, msg ->
                mainHandler.post {
                    setZoomRatio(zoom)
                    emit(mapOf("type" to "ai_status", "text" to msg, "zoom" to zoom))
                }
            }
            t.targetPrompt = aiTargetsConfig
            t.geminiApiKey = aiGeminiKeyConfig
            aiTracker = t
        }
        return t
    }

    @SuppressLint("MissingPermission")
    fun startRecording(withAudio: Boolean = true, surveillance: Boolean = false): Boolean {
        val ctx = appContext ?: return false
        if (isRecording || pendingRecordStart) return false
        pendingRecordWithAudio = withAudio
        pendingRecordSurveillance = surveillance
        pendingRecordStart = true
        SurveillanceForegroundService.startCameraRecordPrepare(ctx)
        return true
    }

    @SuppressLint("MissingPermission")
    private fun startRecordingInternal(withAudio: Boolean, surveillance: Boolean): Boolean {
        val ctx = appContext ?: return false
        val vid = videoCapture ?: return false
        if (isRecording) return false
        vid.targetRotation = effectiveRotation()

        val prefix = if (surveillance) "FLIP_SURV_" else "FLIP_VID_"
        val name = prefix + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, if (surveillance) "Movies/FlipSurveillance" else "DCIM/Camera")
            }
        }
        val outOpts = MediaStoreOutputOptions.Builder(
            ctx.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(cv).build()

        var pending = vid.output.prepareRecording(ctx, outOpts)
        val hasMic = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (withAudio && hasMic) pending = pending.withAudioEnabled()

        isMuted = false
        activeRecording = pending.start(ContextCompat.getMainExecutor(ctx)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    isRecording = true
                    isPaused = false
                    recordingSeconds = 0
                    RecordingIndicator.setActive(ctx, "camera", true)
                    emitState()
                }
                is VideoRecordEvent.Status -> {
                    recordingSeconds = TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos)
                    emit(
                        mapOf(
                            "type" to "record_tick",
                            "seconds" to recordingSeconds,
                            "bytes" to event.recordingStats.numBytesRecorded,
                            "audioAmp" to event.recordingStats.audioStats.audioAmplitude
                        )
                    )
                }
                is VideoRecordEvent.Pause -> {
                    isPaused = true
                    emitState()
                }
                is VideoRecordEvent.Resume -> {
                    isPaused = false
                    emitState()
                }
                is VideoRecordEvent.Finalize -> {
                    isRecording = false
                    isPaused = false
                    isMuted = false
                    activeRecording = null
                    RecordingIndicator.setActive(ctx, "camera", false)
                    DriveUploader.onRecordingFinished(ctx)
                    SurveillanceForegroundService.stopCameraKeepAliveOnly(ctx)
                    emit(
                        mapOf(
                            "type" to "record_saved",
                            "uri" to event.outputResults.outputUri.toString(),
                            "hasError" to event.hasError(),
                            "errorCode" to event.error
                        )
                    )
                    // Smoothly return camera lifecycle to UI if visible
                    if (uiLifecycleOwner != null && currentSurfaceProvider != null) {
                        bindUseCases(useServiceOwner = false)
                    }
                    emitState()
                }
            }
        }
        return true
    }

    fun pauseOrResumeRecording(): Boolean {
        val rec = activeRecording ?: return false
        if (isPaused) rec.resume() else rec.pause()
        return true
    }

    fun toggleMuteRecording(): Boolean {
        val rec = activeRecording ?: return false
        isMuted = !isMuted
        rec.mute(isMuted)
        emitState()
        return isMuted
    }

    fun stopRecording(): Boolean {
        val rec = activeRecording ?: return false
        rec.stop()
        return true
    }

    private var extCache: Pair<String, List<String>>? = null

    /** Cached per lens: emitState() runs on every zoom step and this used to re-query every camera. */
    fun getAvailableExtensions(): List<String> {
        val extMgr = extensionsManager ?: return listOf("NONE")
        extCache?.let { if (it.first == lensKey) return it.second }
        return computeAvailableExtensions(extMgr).also { extCache = lensKey to it }
    }

    private fun computeAvailableExtensions(extMgr: ExtensionsManager): List<String> {
        val sel = buildCameraSelector()
        val list = mutableListOf("NONE")
        val checks = mapOf(
            "AUTO" to ExtensionMode.AUTO,
            "HDR" to ExtensionMode.HDR,
            "NIGHT" to ExtensionMode.NIGHT,
            "BOKEH" to ExtensionMode.BOKEH
        )
        for ((k, m) in checks) {
            try {
                if (extMgr.isExtensionAvailable(sel, m)) list.add(k)
            } catch (_: Exception) {
            }
        }
        return list
    }

    fun emitState(activeExtOverride: String? = null) {
        val cam = camera
        val zs = cam?.cameraInfo?.zoomState?.value
        val es: ExposureState? = cam?.cameraInfo?.exposureState
        val torchOn = cam?.cameraInfo?.torchState?.value == TorchState.ON
        val rotDeg = when (effectiveRotation()) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        emit(
            mapOf(
                "type" to "camera_state",
                "isVideoMode" to isVideoMode,
                "aspectMode" to aspectMode,
                "videoQuality" to videoQualityMode,
                "videoFps" to videoFps,
                "eisEnabled" to eisEnabled,
                "wbMode" to wbMode,
                "manualIso" to manualIso,
                "extensionMode" to (activeExtOverride ?: extensionModeName),
                "availableExtensions" to getAvailableExtensions(),
                "lensKey" to lensKey,
                "orientationPolicy" to orientationPolicy,
                "effectiveRotationDeg" to rotDeg,
                "isRecording" to isRecording,
                "isPaused" to isPaused,
                "isMuted" to isMuted,
                "scannerEnabled" to scannerEnabled,
                "aiAutoZoomEnabled" to aiAutoZoomEnabled,
                "aiTargets" to (aiTracker?.targetPrompt ?: "person, ball"),
                "hasGeminiKey" to ((aiTracker?.geminiApiKey ?: "").isNotBlank()),
                "recordingSeconds" to recordingSeconds,
                "torchOn" to torchOn,
                "minZoom" to (zs?.minZoomRatio ?: 1.0f),
                "maxZoom" to (zs?.maxZoomRatio ?: 8.0f),
                "currentZoom" to (zs?.zoomRatio ?: 1.0f),
                "exposureMin" to (es?.exposureCompensationRange?.lower ?: 0),
                "exposureMax" to (es?.exposureCompensationRange?.upper ?: 0),
                "exposureIndex" to (es?.exposureCompensationIndex ?: 0)
            )
        )
    }

    private fun decodeBarcode(proxy: ImageProxy) {
        try {
            val plane = proxy.planes[0]
            val buf = plane.buffer
            val data = ByteArray(buf.remaining())
            buf.get(data)
            val source = PlanarYUVLuminanceSource(
                data,
                plane.rowStride,
                proxy.height,
                0,
                0,
                proxy.width,
                proxy.height,
                false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val res = zxingReader.decodeWithState(bitmap)
            val text = res.text ?: ""
            val now = System.currentTimeMillis()
            if (text.isNotEmpty() && (text != lastBarcodeValue || now - lastBarcodeMs > 2500L)) {
                lastBarcodeValue = text
                lastBarcodeMs = now
                emit(
                    mapOf(
                        "type" to "barcode",
                        "value" to text,
                        "format" to res.barcodeFormat.name
                    )
                )
            }
        } catch (_: Exception) {
        } finally {
            zxingReader.reset()
            proxy.close()
        }
    }

    fun shutdown() {
        try {
            activeRecording?.stop()
        } catch (_: Exception) {
        }
        activeRecording = null
        isRecording = false
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        stampOverlay?.close()
        stampOverlay = null
        uiLifecycleOwner = null
        serviceLifecycleOwner = null
        aiTracker?.close()
        aiTracker = null
    }
}
