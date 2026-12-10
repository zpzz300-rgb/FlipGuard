package com.flipcover.flip_cover_hub

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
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
        /** A head area is enlarged to about this many pixels before the face search. */
        private const val HEAD_SIDE = 640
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

    /**
     * Looks for faces in [photo] (upright) and keeps the best one so far. Recycles [photo].
     *
     * [people] are the person detector's boxes (normalised, in the analysis frame whose upright
     * width/height is [frameAspect]). With the wide 0.5x frame a face across the shop is only
     * ~30 px of a 1920 px still, under the detector's minimum face size, so no face was ever
     * kept (2026-12-09: Pictures/FlipGuard never existed on the Flip). Each person's head area
     * is cut out and enlarged first; the whole photo is searched only when there are no boxes.
     */
    fun offer(photo: Bitmap, people: List<RectF> = emptyList(), frameAspect: Float = 0f) {
        try {
            if (people.isEmpty()) {
                scan(photo, 1f)
            } else {
                for (p in people.take(4)) {
                    val r = headArea(p, photo.width, photo.height, frameAspect) ?: continue
                    val sub = Bitmap.createBitmap(photo, r.left, r.top, r.width(), r.height())
                    val up = (HEAD_SIDE.toFloat() / maxOf(sub.width, sub.height)).coerceIn(1f, 3f)
                    val img = if (up > 1.05f) {
                        Bitmap.createScaledBitmap(sub, (sub.width * up).toInt(), (sub.height * up).toInt(), true)
                    } else sub
                    try {
                        scan(img, up)
                    } finally {
                        if (img !== photo) img.recycle()
                        if (sub !== img && sub !== photo) sub.recycle()
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            photo.recycle()
        }
    }

    /** Finds faces in [img]; [up] is how much it was enlarged (face size is scored in real pixels). */
    private fun scan(img: Bitmap, up: Float) {
        val faces = Tasks.await(detector.process(InputImage.fromBitmap(img, 0)), 6, TimeUnit.SECONDS)
        for (f in faces) {
            val b = f.boundingBox
            val realW = b.width() / up
            if (realW < 18f || b.height() / up < 18f) continue
            val crop = cropWithMargin(img, b) ?: continue
            val sharp = sharpness(crop)
            val turn = abs(f.headEulerAngleY).coerceAtMost(60f)
            val tilt = abs(f.headEulerAngleZ).coerceAtMost(60f)
            val frontal = (1f - turn / 70f) * (1f - tilt / 120f)
            val eyesL = f.leftEyeOpenProbability
            val eyesR = f.rightEyeOpenProbability
            val eyes = if (eyesL != null && eyesR != null) (eyesL + eyesR) / 2f else 0.7f
            val size = min(realW, 360f)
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
    }

    /**
     * The upper part of a person box (head and shoulders, with room to spare) in [pw]x[ph]
     * photo pixels. The still may be a centre crop of the analysis frame's view (16:9 vs 4:3):
     * [frameAspect] maps one onto the other.
     */
    private fun headArea(p: RectF, pw: Int, ph: Int, frameAspect: Float): Rect? {
        var l = p.left - p.width() * 0.25f
        var r = p.right + p.width() * 0.25f
        var t = p.top - p.height() * 0.15f
        var b = p.top + p.height() * 0.6f
        if (frameAspect > 0f) {
            val ap = pw.toFloat() / ph
            if (ap > frameAspect * 1.02f) {
                val k = frameAspect / ap
                t = (t - (1f - k) / 2f) / k
                b = (b - (1f - k) / 2f) / k
            } else if (ap < frameAspect / 1.02f) {
                val k = ap / frameAspect
                l = (l - (1f - k) / 2f) / k
                r = (r - (1f - k) / 2f) / k
            }
        }
        val x0 = (l.coerceIn(0f, 1f) * pw).toInt()
        val x1 = (r.coerceIn(0f, 1f) * pw).toInt()
        val y0 = (t.coerceIn(0f, 1f) * ph).toInt()
        val y1 = (b.coerceIn(0f, 1f) * ph).toInt()
        if (x1 - x0 < 32 || y1 - y0 < 32) return null
        return Rect(x0, y0, x1, y1)
    }

    val hasFace: Boolean get() = best != null

    /** File name of the last shot [finishVisit] saved (for FaceBook), or null. */
    var lastSavedName: String? = null
        private set

    /** Ends the visit: saves the best face (if any) and returns it as JPEG. */
    fun finishVisit(): ByteArray? {
        val bmp = best ?: return null
        best = null
        bestScore = 0f
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
            val jpeg = out.toByteArray()
            lastSavedName = save(jpeg, bestAt)
            jpeg
        } catch (_: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

    private fun save(jpeg: ByteArray, at: Long): String? {
        val date = Date(at)
        val name = "FACE_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(date) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, at)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$RELATIVE_DIR/" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { it.write(jpeg) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            // MediaStore may rename a clash ("FACE_x (1).jpg"): read back the real name.
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: name
        } catch (_: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            null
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
