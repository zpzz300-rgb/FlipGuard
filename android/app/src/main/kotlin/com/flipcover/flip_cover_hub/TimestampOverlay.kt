package com.flipcover.flip_cover_hub

import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.os.Handler
import android.os.HandlerThread
import androidx.camera.core.CameraEffect
import androidx.camera.effects.Frame
import androidx.camera.effects.OverlayEffect
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Burns the date/time (and an optional camera name) into every recorded video frame,
 * like a professional DVR: "2026-12-04 Fri 15:34:12".
 *
 * It is a CameraX OverlayEffect, so the drawing happens on the GPU and only targets the
 * VIDEO_CAPTURE stream (the on-screen preview stays clean). The time is taken from the
 * phone's clock when each frame is produced, so it is as accurate as the phone's clock.
 */
class TimestampOverlay(label: String) : AutoCloseable {

    @Volatile
    var label: String = label.trim()

    private val thread = HandlerThread("flip-timestamp").apply { start() }
    private val handler = Handler(thread.looper)

    // Only touched on [thread].
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd EEE HH:mm:ss", Locale.US)
    private var lastSecond = -1L
    private var cachedText = ""

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val labelFill = Paint(fill).apply { typeface = Typeface.DEFAULT_BOLD }
    private val labelOutline = Paint(outline).apply { typeface = Typeface.DEFAULT_BOLD }
    private val recDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(229, 57, 53) }

    val effect: OverlayEffect = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, handler) { }.apply {
        setOnDrawListener { frame -> draw(frame) }
    }

    private fun draw(frame: Frame): Boolean {
        val canvas = frame.overlayCanvas
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val crop = frame.cropRect
        val rot = frame.rotationDegrees
        val bw = crop.width().toFloat()
        val bh = crop.height().toFloat()
        val sideways = rot == 90 || rot == 270
        val uw = if (sideways) bh else bw // width/height as the viewer will see the video
        val uh = if (sideways) bw else bh

        canvas.save()
        canvas.translate(crop.left.toFloat(), crop.top.toFloat())
        // Pre-rotate so the text is upright after the player applies the video rotation.
        when (rot) {
            90 -> { canvas.translate(0f, bh); canvas.rotate(-90f) }
            180 -> { canvas.translate(bw, bh); canvas.rotate(180f) }
            270 -> { canvas.translate(bw, 0f); canvas.rotate(90f) }
        }
        if (frame.isMirroring) canvas.scale(-1f, 1f, uw / 2f, 0f)

        val now = System.currentTimeMillis()
        val sec = now / 1000L
        if (sec != lastSecond) {
            lastSecond = sec
            cachedText = dateFmt.format(Date(now))
        }

        val size = (minOf(uw, uh) * 0.045f).coerceIn(14f, 72f)
        fill.textSize = size
        outline.textSize = size
        outline.strokeWidth = size * 0.16f
        val pad = size * 0.6f
        val baseline = pad + size

        // Small red "REC" dot before the time, like a DVR.
        val r = size * 0.28f
        canvas.drawCircle(pad + r, baseline - size * 0.36f, r, recDot)
        val x = pad + r * 2f + size * 0.35f
        canvas.drawText(cachedText, x, baseline, outline)
        canvas.drawText(cachedText, x, baseline, fill)

        val lbl = label
        if (lbl.isNotEmpty()) {
            val ls = size * 0.8f
            labelFill.textSize = ls
            labelOutline.textSize = ls
            labelOutline.strokeWidth = ls * 0.16f
            val y = baseline + ls * 1.35f
            canvas.drawText(lbl, pad, y, labelOutline)
            canvas.drawText(lbl, pad, y, labelFill)
        }
        canvas.restore()
        return true
    }

    override fun close() {
        try {
            effect.close()
        } catch (_: Exception) {
        }
        thread.quitSafely()
    }
}
