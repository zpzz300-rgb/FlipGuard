package com.flipcover.flip_cover_hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.camera.core.ImageProxy
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * On-device person detector (EfficientDet-Lite0, COCO, int8: "person" is label 0).
 * Runs only after the cheap motion grid sees something, so it costs almost nothing while
 * the shop is empty. Boxes are returned in upright, normalised (0..1) frame coordinates,
 * the same space as the zones the user draws on the upright snapshot.
 *
 * Not thread-safe: call [detect] from one thread (the camera analysis thread).
 */
class PersonDetector private constructor(private val interpreter: Interpreter) {

    data class Person(val box: RectF, val score: Float)

    companion object {
        private const val MODEL = "models/efficientdet_lite0.tflite"
        private const val SIZE = 320
        const val MIN_SCORE = 0.5f

        /** Null when the model can't be loaded (then the app falls back to plain motion). */
        fun create(ctx: Context): PersonDetector? = try {
            val bytes = ctx.assets.open(MODEL).use { it.readBytes() }
            val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            buf.put(bytes)
            buf.rewind()
            val opts = Interpreter.Options().apply { setNumThreads(2) }
            PersonDetector(Interpreter(buf, opts))
        } catch (_: Throwable) {
            null
        }

        /** Sensor-normalised point → upright-normalised point for a frame rotation. */
        fun toUpright(sx: Float, sy: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
            90 -> (1f - sy) to sx
            180 -> (1f - sx) to (1f - sy)
            270 -> sy to (1f - sx)
            else -> sx to sy
        }
    }

    private val input = ByteBuffer.allocateDirect(SIZE * SIZE * 3).order(ByteOrder.nativeOrder())

    // Output tensors (TFLite_Detection_PostProcess), in the model metadata's order:
    // location [1,N,4], category [1,N], score [1,N], number of detections [1].
    // Their shapes are only known once the tensors are allocated.
    private val n: Int

    init {
        interpreter.allocateTensors()
        require(interpreter.outputTensorCount == 4) { "unexpected detector outputs" }
        val boxes = interpreter.getOutputTensor(0).shape()
        require(boxes.size == 3 && boxes[2] == 4) { "unexpected box tensor" }
        n = boxes[1]
        require(interpreter.getOutputTensor(1).shape().lastOrNull() == n && interpreter.getOutputTensor(2).shape().lastOrNull() == n) {
            "unexpected class/score tensors"
        }
    }

    private val outBoxes = Array(1) { Array(n) { FloatArray(4) } }
    private val outClasses = Array(1) { FloatArray(n) }
    private val outScores = Array(1) { FloatArray(n) }
    private val outCount = FloatArray(1)
    private val outputs = hashMapOf<Int, Any>(0 to outBoxes, 1 to outClasses, 2 to outScores, 3 to outCount)

    private var rgbRow = IntArray(0)

    /** Finds people in a camera frame. Does not close [image]. */
    fun detect(image: ImageProxy): List<Person> {
        fillInput(image)
        interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input), outputs)
        return parse(outClasses[0], outScores[0])
    }

    private fun parse(classes: FloatArray, scores: FloatArray): List<Person> {
        val count = outCount[0].toInt().coerceIn(0, n)
        val out = ArrayList<Person>()
        for (i in 0 until count) {
            if (classes[i].toInt() != 0 || scores[i] < MIN_SCORE) continue
            val b = outBoxes[0][i] // ymin, xmin, ymax, xmax (normalised)
            val r = RectF(
                b[1].coerceIn(0f, 1f), b[0].coerceIn(0f, 1f),
                b[3].coerceIn(0f, 1f), b[2].coerceIn(0f, 1f)
            )
            // Tiny boxes are almost always noise (a poster, a reflection).
            if (r.width() * r.height() < 0.004f) continue
            out += Person(r, scores[i])
        }
        return out
    }

    /** YUV_420_888 → upright 320x320 RGB (nearest pixel), straight into the input buffer. */
    private fun fillInput(image: ImageProxy) {
        val w = image.width
        val h = image.height
        val rot = image.imageInfo.rotationDegrees
        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val yBuf = yP.buffer
        val uBuf = uP.buffer
        val vBuf = vP.buffer
        val yRs = yP.rowStride
        val yPs = yP.pixelStride
        val uvRs = uP.rowStride
        val uvPs = uP.pixelStride
        val yLim = yBuf.limit()
        val uLim = uBuf.limit()
        val vLim = vBuf.limit()
        input.rewind()
        for (oy in 0 until SIZE) {
            val v = (oy + 0.5f) / SIZE
            for (ox in 0 until SIZE) {
                val u = (ox + 0.5f) / SIZE
                // upright (u, v) → sensor (sx, sy)
                val sxN: Float
                val syN: Float
                when (rot) {
                    90 -> { sxN = v; syN = 1f - u }
                    180 -> { sxN = 1f - u; syN = 1f - v }
                    270 -> { sxN = 1f - v; syN = u }
                    else -> { sxN = u; syN = v }
                }
                val sx = (sxN * w).toInt().coerceIn(0, w - 1)
                val sy = (syN * h).toInt().coerceIn(0, h - 1)
                val yi = sy * yRs + sx * yPs
                val ci = (sy shr 1) * uvRs + (sx shr 1) * uvPs
                val yy = if (yi < yLim) (yBuf.get(yi).toInt() and 0xFF) else 0
                val cb = (if (ci < uLim) (uBuf.get(ci).toInt() and 0xFF) else 128) - 128
                val cr = (if (ci < vLim) (vBuf.get(ci).toInt() and 0xFF) else 128) - 128
                val r = yy + (1.402f * cr).toInt()
                val g = yy - (0.344f * cb + 0.714f * cr).toInt()
                val b = yy + (1.772f * cb).toInt()
                input.put(r.coerceIn(0, 255).toByte())
                input.put(g.coerceIn(0, 255).toByte())
                input.put(b.coerceIn(0, 255).toByte())
            }
        }
        input.rewind()
    }

    /**
     * Upright ARGB bitmap of a whole camera frame (at most [maxSide] px), for a face shot
     * when no full-resolution still camera could be bound.
     */
    fun frameToBitmap(image: ImageProxy, maxSide: Int): Bitmap? = try {
        val w = image.width
        val h = image.height
        val rot = image.imageInfo.rotationDegrees
        val upW = if (rot == 90 || rot == 270) h else w
        val upH = if (rot == 90 || rot == 270) w else h
        val scale = minOf(1f, maxSide.toFloat() / maxOf(upW, upH))
        val ow = (upW * scale).toInt().coerceAtLeast(1)
        val oh = (upH * scale).toInt().coerceAtLeast(1)
        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val yBuf = yP.buffer
        val uBuf = uP.buffer
        val vBuf = vP.buffer
        val bmp = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        if (rgbRow.size < ow) rgbRow = IntArray(ow)
        for (oy in 0 until oh) {
            val v = (oy + 0.5f) / oh
            for (ox in 0 until ow) {
                val u = (ox + 0.5f) / ow
                val sxN: Float
                val syN: Float
                when (rot) {
                    90 -> { sxN = v; syN = 1f - u }
                    180 -> { sxN = 1f - u; syN = 1f - v }
                    270 -> { sxN = 1f - v; syN = u }
                    else -> { sxN = u; syN = v }
                }
                val sx = (sxN * w).toInt().coerceIn(0, w - 1)
                val sy = (syN * h).toInt().coerceIn(0, h - 1)
                val yi = sy * yP.rowStride + sx * yP.pixelStride
                val ci = (sy shr 1) * uP.rowStride + (sx shr 1) * uP.pixelStride
                val yy = if (yi < yBuf.limit()) (yBuf.get(yi).toInt() and 0xFF) else 0
                val cb = (if (ci < uBuf.limit()) (uBuf.get(ci).toInt() and 0xFF) else 128) - 128
                val cr = (if (ci < vBuf.limit()) (vBuf.get(ci).toInt() and 0xFF) else 128) - 128
                val r = (yy + (1.402f * cr).toInt()).coerceIn(0, 255)
                val g = (yy - (0.344f * cb + 0.714f * cr).toInt()).coerceIn(0, 255)
                val b = (yy + (1.772f * cb).toInt()).coerceIn(0, 255)
                rgbRow[ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            bmp.setPixels(rgbRow, 0, ow, 0, oy, ow, 1)
        }
        bmp
    } catch (_: Throwable) {
        null
    }

    fun close() {
        try {
            interpreter.close()
        } catch (_: Throwable) {
        }
    }
}
