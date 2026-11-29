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
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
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
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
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
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import io.flutter.plugin.platform.PlatformView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class CoverCameraPlatformView(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onEvent: (Map<String, Any?>) -> Unit
) : PlatformView {

    private val previewView: PreviewView = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
        setBackgroundColor(android.graphics.Color.BLACK)
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null

    private var isVideoMode: Boolean = false
    private var aspectMode: String = "4:3" // "4:3", "16:9"
    private var videoQualityMode: String = "FHD" // "UHD", "FHD", "HD", "SD"
    private var lowBitrateMode: Boolean = false
    private var videoFps: Int = 30 // 15, 30, 60
    private var eisEnabled: Boolean = true
    private var wbMode: String = "AUTO" // AUTO, DAYLIGHT, CLOUDY, TUNGSTEN, FLUORESCENT
    private var manualIso: Int = 0 // 0 = auto
    private var rawEnabled: Boolean = false
    private var extensionModeName: String = "AUTO" // "NONE", "AUTO", "HDR", "NIGHT", "BOKEH"
    private var flashMode: Int = ImageCapture.FLASH_MODE_AUTO
    private var lensKey: String = "back_main" // "back_main", "back_wide", "front"
    private var orientationPolicy: String = "AUTO" // "AUTO", "PORTRAIT", "LANDSCAPE"
    private var autoRotationSurface: Int = Surface.ROTATION_0
    private var isRecording: Boolean = false
    private var isPaused: Boolean = false
    private var recordingSeconds: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    private val orientationListener = object : OrientationEventListener(context) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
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
    }

    init {
        setupTouchToFocus()
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
        initCameraProvider()
    }

    override fun getView(): View = previewView

    override fun dispose() {
        orientationListener.disable()
        try {
            activeRecording?.stop()
        } catch (_: Exception) {
        }
        cameraProvider?.unbindAll()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchToFocus() {
        previewView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val cam = camera ?: return@setOnTouchListener false
                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                    .build()
                cam.cameraControl.startFocusAndMetering(action)
                onEvent(
                    mapOf(
                        "type" to "focus",
                        "x" to (event.x / previewView.width.coerceAtLeast(1)),
                        "y" to (event.y / previewView.height.coerceAtLeast(1))
                    )
                )
            }
            true
        }
    }

    private fun initCameraProvider() {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                val extFuture = ExtensionsManager.getInstanceAsync(context, provider)
                extFuture.addListener({
                    try {
                        extensionsManager = extFuture.get()
                    } catch (_: Exception) {
                        extensionsManager = null
                    }
                    bindUseCases()
                }, mainExecutor)
            } catch (e: Exception) {
                onEvent(mapOf("type" to "error", "message" to (e.message ?: "Camera init error")))
            }
        }, mainExecutor)
    }

    private fun effectiveRotation(): Int {
        return when (orientationPolicy) {
            "PORTRAIT" -> Surface.ROTATION_0
            "LANDSCAPE" -> Surface.ROTATION_90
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
        if (lensKey == "front") {
            return CameraSelector.DEFAULT_FRONT_CAMERA
        }
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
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
            // Standard wide camera is typically the one with higher focal length among main/ultrawide on Flip 5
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

    fun bindUseCases() {
        val provider = cameraProvider ?: return
        try {
            provider.unbindAll()

            val baseSelector = buildCameraSelector()
            val (finalSelector, activeExt) = resolveExtensionSelector(baseSelector)

            val ratioConst = if (aspectMode == "16:9") AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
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
                .build()
                .also { it.surfaceProvider = previewView.surfaceProvider }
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
                val recorderBuilder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                    .setAspectRatio(ratioConst)
                if (lowBitrateMode || videoQualityMode == "SD") {
                    recorderBuilder.setTargetVideoEncodingBitRate(1_200_000)
                }
                val recorder = recorderBuilder.build()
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

                camera = provider.bindToLifecycle(lifecycleOwner, finalSelector, prev, vid)
            } else {
                val imgBuilder = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setFlashMode(flashMode)
                    .setResolutionSelector(resSelector)
                    .setTargetRotation(rot)
                val img = imgBuilder.build()
                imageCapture = img
                videoCapture = null

                camera = provider.bindToLifecycle(lifecycleOwner, finalSelector, prev, img)
            }
            applyProControls()

            emitState(activeExt)
        } catch (e: Exception) {
            onEvent(mapOf("type" to "error", "message" to (e.message ?: "Bind failed")))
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
        (params["lowBitrate"] as? Boolean)?.let {
            if (it != lowBitrateMode && !isRecording) {
                lowBitrateMode = it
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
        (params["rawEnabled"] as? Boolean)?.let {
            rawEnabled = it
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
        if (needsRebind) {
            bindUseCases()
        }
    }

    fun setZoomRatio(ratio: Double) {
        val cam = camera ?: return
        val zoomState = cam.cameraInfo.zoomState.value
        val minZ = zoomState?.minZoomRatio ?: 1.0f
        val maxZ = zoomState?.maxZoomRatio ?: 8.0f
        cam.cameraControl.setZoomRatio(ratio.toFloat().coerceIn(minZ, maxZ))
    }

    fun setExposureIndex(index: Int) {
        val cam = camera ?: return
        val range: Range<Int> = cam.cameraInfo.exposureState.exposureCompensationRange
        val clamped = index.coerceIn(range.lower, range.upper)
        cam.cameraControl.setExposureCompensationIndex(clamped)
    }

    fun takePhoto(callback: (Result<Map<String, Any?>>) -> Unit) {
        val img = imageCapture
        if (img == null) {
            callback(Result.failure(IllegalStateException("Not in photo mode")))
            return
        }
        img.targetRotation = effectiveRotation()

        val name = "FLIP_IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/Camera")
            }
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()

        img.takePicture(
            outputOptions,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    val uri = output.savedUri?.toString()
                    callback(
                        Result.success(
                            mapOf(
                                "uri" to uri,
                                "name" to "$name.jpg",
                                "rotation" to effectiveRotation()
                            )
                        )
                    )
                }

                override fun onError(exception: ImageCaptureException) {
                    callback(Result.failure(exception))
                }
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun startRecording(withAudio: Boolean = true, surveillance: Boolean = false): Boolean {
        val vid = videoCapture ?: return false
        if (isRecording) return false
        vid.targetRotation = effectiveRotation()

        val prefix = if (surveillance) "FLIP_SURV_" else "FLIP_VID_"
        val name = prefix + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    if (surveillance) "Movies/FlipSurveillance" else "DCIM/Camera"
                )
            }
        }
        val outputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        var pending = vid.output.prepareRecording(context, outputOptions)
        if (withAudio) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    isRecording = true
                    isPaused = false
                    recordingSeconds = 0
                    try {
                        SurveillanceForegroundService.startKeepAliveOnly(context)
                    } catch (_: Exception) {
                    }
                    emitState()
                }
                is VideoRecordEvent.Status -> {
                    recordingSeconds = TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos)
                    onEvent(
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
                    activeRecording = null
                    try {
                        if (SurveillanceForegroundService.isKeepAliveOnly) {
                            SurveillanceForegroundService.stop(context)
                        }
                    } catch (_: Exception) {
                    }
                    val uri = event.outputResults.outputUri.toString()
                    onEvent(
                        mapOf(
                            "type" to "record_saved",
                            "uri" to uri,
                            "hasError" to event.hasError(),
                            "errorCode" to event.error
                        )
                    )
                    emitState()
                }
            }
        }
        return true
    }

    fun pauseOrResumeRecording(): Boolean {
        val rec = activeRecording ?: return false
        if (isPaused) {
            rec.resume()
        } else {
            rec.pause()
        }
        return true
    }

    fun stopRecording(): Boolean {
        val rec = activeRecording ?: return false
        rec.stop()
        return true
    }

    fun getAvailableExtensions(): List<String> {
        val extMgr = extensionsManager ?: return listOf("NONE")
        val selector = buildCameraSelector()
        val list = mutableListOf("NONE")
        val checks = mapOf(
            "AUTO" to ExtensionMode.AUTO,
            "HDR" to ExtensionMode.HDR,
            "NIGHT" to ExtensionMode.NIGHT,
            "BOKEH" to ExtensionMode.BOKEH
        )
        for ((key, mode) in checks) {
            try {
                if (extMgr.isExtensionAvailable(selector, mode)) list.add(key)
            } catch (_: Exception) {
            }
        }
        return list
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyProControls() {
        if (wbMode == "AUTO" && manualIso == 0) return
        val cam = camera ?: return
        try {
            val c2Control = Camera2CameraControl.from(cam.cameraControl)
            val awb = when (wbMode) {
                "DAYLIGHT" -> CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT
                "CLOUDY" -> CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
                "TUNGSTEN" -> CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT
                "FLUORESCENT" -> CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
                else -> CaptureRequest.CONTROL_AWB_MODE_AUTO
            }
            val builder = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, awb)
            if (manualIso > 0) {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manualIso)
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, 16_666_666L)
            } else {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }
            c2Control.setCaptureRequestOptions(builder.build())
        } catch (_: Exception) {
        }
    }

    fun emitState(activeExtOverride: String? = null) {
        val cam = camera
        val zoomState = cam?.cameraInfo?.zoomState?.value
        val expState: ExposureState? = cam?.cameraInfo?.exposureState
        val torchOn = cam?.cameraInfo?.torchState?.value == TorchState.ON
        val rotDeg = when (effectiveRotation()) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        onEvent(
            mapOf(
                "type" to "camera_state",
                "isVideoMode" to isVideoMode,
                "aspectMode" to aspectMode,
                "videoQuality" to videoQualityMode,
                "videoFps" to videoFps,
                "eisEnabled" to eisEnabled,
                "wbMode" to wbMode,
                "manualIso" to manualIso,
                "rawEnabled" to rawEnabled,
                "extensionMode" to (activeExtOverride ?: extensionModeName),
                "availableExtensions" to getAvailableExtensions(),
                "lensKey" to lensKey,
                "orientationPolicy" to orientationPolicy,
                "effectiveRotationDeg" to rotDeg,
                "isRecording" to isRecording,
                "isPaused" to isPaused,
                "torchOn" to torchOn,
                "minZoom" to (zoomState?.minZoomRatio ?: 1.0f),
                "maxZoom" to (zoomState?.maxZoomRatio ?: 8.0f),
                "currentZoom" to (zoomState?.zoomRatio ?: 1.0f),
                "exposureMin" to (expState?.exposureCompensationRange?.lower ?: 0),
                "exposureMax" to (expState?.exposureCompensationRange?.upper ?: 0),
                "exposureIndex" to (expState?.exposureCompensationIndex ?: 0)
            )
        )
    }
}
