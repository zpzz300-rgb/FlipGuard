package com.flipcover.flip_cover_hub

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.provider.MediaStore
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min

/**
 * "Best face shot": while a person is in view the camera service hands us a few photos;
 * we find the faces, score each one (big, sharp, looking at the camera, eyes open) and keep
 * only the best crop. When the visit ends the winner is saved to
 * Pictures/FlipGuard/Faces/<date>/ and returned so it can go to Telegram.
 *
 * All methods run on the service's single AI worker thread.
 */
class FaceCollector(private val ctx: Context) {

    companion object {
        const val RELATIVE_DIR = "Pictures/FlipGuard/Faces"
        private const val CROP_MAX = 480
    }

    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.04f)
            .build()
    )

    private var best: Bitmap? = null
    private var bestScore = 0f
    private var bestAt = 0L

    /** Looks for faces in [photo] (upright) and keeps the best one so far. Recycles [photo]. */
    fun offer(photo: Bitmap) {
        try {
            val faces = Tasks.await(detector.process(InputImage.fromBitmap(photo, 0)), 6, TimeUnit.SECONDS)
            for (f in faces) {
                val b = f.boundingBox
                if (b.width() < 24 || b.height() < 24) continue
                val crop = cropWithMargin(photo, b) ?: continue
                val sharp = sharpness(crop)
                val turn = abs(f.headEulerAngleY).coerceAtMost(60f)
                val tilt = abs(f.headEulerAngleZ).coerceAtMost(60f)
                val frontal = (1f - turn / 70f) * (1f - tilt / 120f)
                val eyesL = f.leftEyeOpenProbability
                val eyesR = f.rightEyeOpenProbability
                val eyes = if (eyesL != null && eyesR != null) (eyesL + eyesR) / 2f else 0.7f
                val size = min(b.width(), 360).toFloat()
                val score = size * (0.4f + 0.6f * min(sharp / 250f, 1f)) * frontal * (0.6f + 0.4f * eyes)
                if (score > bestScore) {
                    best?.recycle()
                    best = crop
                    bestScore = score
                    bestAt = System.currentTimeMillis()
                } else {
                    crop.recycle()
                }
            }
        } catch (_: Throwable) {
        } finally {
            photo.recycle()
        }
    }

    val hasFace: Boolean get() = best != null

    /** Ends the visit: saves the best face (if any) and returns it as JPEG. */
    fun finishVisit(): ByteArray? {
        val bmp = best ?: return null
        best = null
        bestScore = 0f
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
            val jpeg = out.toByteArray()
            save(jpeg, bestAt)
            jpeg
        } catch (_: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

    private fun save(jpeg: ByteArray, at: Long) {
        val date = Date(at)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "FACE_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(date) + ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, at)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$RELATIVE_DIR/" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        try {
            resolver.openOutputStream(uri)?.use { it.write(jpeg) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
        } catch (_: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
        }
    }

    /** The face plus some hair/shoulders around it, at most [CROP_MAX] px. */
    private fun cropWithMargin(src: Bitmap, b: Rect): Bitmap? {
        val mx = (b.width() * 0.45f).toInt()
        val myTop = (b.height() * 0.55f).toInt()
        val myBottom = (b.height() * 0.4f).toInt()
        val l = (b.left - mx).coerceAtLeast(0)
        val t = (b.top - myTop).coerceAtLeast(0)
        val r = (b.right + mx).coerceAtMost(src.width)
        val btm = (b.bottom + myBottom).coerceAtMost(src.height)
        if (r - l < 16 || btm - t < 16) return null
        val raw = Bitmap.createBitmap(src, l, t, r - l, btm - t)
        val scale = min(1f, CROP_MAX.toFloat() / maxOf(raw.width, raw.height))
        if (scale >= 1f) return if (raw === src) raw.copy(Bitmap.Config.ARGB_8888, false) else raw
        val scaled = Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt().coerceAtLeast(1), (raw.height * scale).toInt().coerceAtLeast(1), true)
        if (scaled !== raw && raw !== src) raw.recycle()
        return scaled
    }

    /** Variance of the Laplacian on a small grey copy: higher = sharper (less blur). */
    private fun sharpness(face: Bitmap): Float {
        val s = 96
        val small = Bitmap.createScaledBitmap(face, s, s, true)
        val px = IntArray(s * s)
        small.getPixels(px, 0, s, 0, 0, s, s)
        if (small !== face) small.recycle()
        val g = IntArray(s * s) { i ->
            val c = px[i]
            (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (y in 1 until s - 1) {
            for (x in 1 until s - 1) {
                val i = y * s + x
                val lap = (g[i - 1] + g[i + 1] + g[i - s] + g[i + s] - 4 * g[i]).toDouble()
                sum += lap
                sumSq += lap * lap
                n++
            }
        }
        val mean = sum / n
        return (sumSq / n - mean * mean).toFloat()
    }

    fun close() {
        best?.recycle()
        best = null
        try {
            detector.close()
        } catch (_: Throwable) {
        }
    }
}
