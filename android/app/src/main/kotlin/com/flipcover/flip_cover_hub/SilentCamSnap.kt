package com.flipcover.flip_cover_hub

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Grabs a single silent rear-camera JPEG frame on demand without opening UI.
 * Reuses SurveillanceForegroundService if it already owns the camera; otherwise opens
 * Camera2 briefly and closes all handles strictly inside finally.
 */
object SilentCamSnap {

    @SuppressLint("MissingPermission")
    fun capture(ctx: Context): ByteArray? {
        try {
            SurveillanceForegroundService.uiSnapshot()?.let { return it }
        } catch (_: Throwable) {
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return null
        }

        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val camId = try {
            cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull()
        } catch (_: Exception) {
            null
        } ?: return null

        val thread = HandlerThread("fg-snap").apply { start() }
        val handler = Handler(thread.looper)
        val latch = CountDownLatch(1)
        val outBytes = AtomicReference<ByteArray?>(null)
        val devRef = AtomicReference<CameraDevice?>(null)
        val sessRef = AtomicReference<CameraCaptureSession?>(null)
        var reader: ImageReader? = null

        try {
            reader = ImageReader.newInstance(960, 720, ImageFormat.JPEG, 2)
            reader.setOnImageAvailableListener({ r ->
                try {
                    val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                    try {
                        val buf = img.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        outBytes.compareAndSet(null, bytes)
                    } finally {
                        img.close()
                    }
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }, handler)

            val surface = reader.surface
            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    devRef.set(camera)
                    try {
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                sessRef.set(session)
                                try {
                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(surface)
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                    }.build()
                                    session.capture(req, null, handler)
                                } catch (_: Throwable) {
                                    latch.countDown()
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                latch.countDown()
                            }
                        }, handler)
                    } catch (_: Throwable) {
                        latch.countDown()
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    try { camera.close() } catch (_: Exception) {}
                    latch.countDown()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    try { camera.close() } catch (_: Exception) {}
                    latch.countDown()
                }
            }, handler)

            latch.await(6500, TimeUnit.MILLISECONDS)
            return outBytes.get()
        } catch (_: Throwable) {
            return null
        } finally {
            try { sessRef.get()?.close() } catch (_: Exception) {}
            try { devRef.get()?.close() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            try { thread.quitSafely() } catch (_: Exception) {}
        }
    }
}
