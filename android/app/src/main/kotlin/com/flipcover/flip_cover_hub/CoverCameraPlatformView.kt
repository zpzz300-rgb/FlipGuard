package com.flipcover.flip_cover_hub

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import io.flutter.plugin.platform.PlatformView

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

    private var isPinching = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isPinching = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                CameraEngine.multiplyZoom(detector.scaleFactor)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isPinching = false
            }
        }
    )

    private val orientationListener = object : OrientationEventListener(context) {
        override fun onOrientationChanged(orientation: Int) {
            CameraEngine.updateSensorOrientation(orientation)
        }
    }

    init {
        setupTouch()
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
        previewView.post {
            val dispRot = previewView.display?.rotation ?: Surface.ROTATION_0
            CameraEngine.attachUiCamera(context, lifecycleOwner, previewView.surfaceProvider, dispRot)
        }
    }

    override fun getView(): View = previewView

    override fun dispose() {
        orientationListener.disable()
        CameraEngine.detachPreview()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch() {
        previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !isPinching && event.pointerCount == 1) {
                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                CameraEngine.focusAt(point)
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
}
