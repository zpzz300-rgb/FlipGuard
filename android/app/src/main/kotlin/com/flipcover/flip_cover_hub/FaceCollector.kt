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
        private const val CROP_MAX = 720
        /** A head area is enlarged to about this many pixels before the face search. */
        private const val HEAD_SIDE = 800

        /** Today's saved face shots, oldest first: (file name, uri). */
        fun todayShots(ctx: Context): List<Pair<String, android.net.Uri>> {
            val out = ArrayList<Pair<String, android.net.Uri>>()
            val col = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            try {
                ctx.contentResolver.query(
                    col, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
                    else "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?",
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) arrayOf("FACE_$day%", "$RELATIVE_DIR/%") else arrayOf("FACE_$day%"),
                    "${MediaStore.Images.Media.DISPLAY_NAME} ASC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        out += (c.getString(1) ?: "") to android.content.ContentUris.withAppendedId(col, c.getLong(0))
                    }
                }
            } catch (_: Exception) {
            }
            return out
        }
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
    private var bestHead: Bitmap? = null
    private var bestHeadArea = 0f
    private var bestHeadAt = 0L

    /**
     * Looks for faces in [photo] (upright) and keeps the best one so far. Recycles [photo].
     *
     * [people] are the person detector's boxes (normalised, in the analysis frame whose upright
     * width/height is [frameAspect]). With the wide 0.5x frame a face across the shop is only
     * ~30 px of a 1920 px still, under the detector's minimum face size, so no face was ever
     * kept (2026-12-09: Pictures/FlipGuard never existed on the Flip). Each person's head area
     * is cut out and enlarged first; the whole photo is searched only when there are no boxes.
     */
    @Synchronized
    fun offer(photo: Bitmap, people: List<RectF> = emptyList(), frameAspect: Float = 0f) {
        try {
            keepBody(photo, people, frameAspect)
            if (people.isEmpty()) {
                scan(photo, 1f)
            } else {
                // Keep a clean head-and-shoulders fallback crop so distant/angled visits never drop to 0 shots.
                val top = people.maxByOrNull { it.width() * it.height() }
                if (top != null) {
                    val area = top.width() * top.height()
                    if (bestHead == null || area > bestHeadArea * 1.15f) {
                        val hr = headArea(top, photo.width, photo.height, frameAspect)
                            ?: mapArea(top.left, top.top, top.right, top.bottom, photo.width, photo.height, frameAspect)
                        val rawH = if (hr != null) {
                            Bitmap.createBitmap(photo, hr.left, hr.top, hr.width(), hr.height())
                        } else {
                            photo
                        }
                        val sc = min(1f, CROP_MAX.toFloat() / maxOf(rawH.width, rawH.height))
                        val scaled = if (sc < 1f) {
                            Bitmap.createScaledBitmap(rawH, (rawH.width * sc).toInt().coerceAtLeast(1), (rawH.height * sc).toInt().coerceAtLeast(1), true)
                                .also { if (it !== rawH && rawH !== photo) rawH.recycle() }
                        } else {
                            rawH
                        }
                        val cropped = if (scaled === photo) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
                        bestHead?.recycle()
                        bestHead = cropped
                        bestHeadArea = area
                        bestHeadAt = System.currentTimeMillis()
                    }
                }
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
            android.util.Log.i("FlipGuard", "face offer: boxes=${people.size} hasFace=$hasFace hasAny=$hasAny")
        } catch (t: Throwable) {
            android.util.Log.w("FlipGuard", "face offer error: ${t.message}")
        } finally {
            photo.recycle()
        }
    }

    /** Saves a small whole-person photo of the biggest person (for "ask the camera"), at most one per [VisitShots.GAP_MS]. */
    private fun keepBody(photo: Bitmap, people: List<RectF>, frameAspect: Float) {
        if (people.isEmpty() || !VisitShots.due(System.currentTimeMillis())) return
        try {
            val p = people.maxByOrNull { it.width() * it.height() } ?: return
            val r = mapArea(p.left - p.width() * 0.1f, p.top - p.height() * 0.05f, p.right + p.width() * 0.1f, p.bottom + p.height() * 0.05f, photo.width, photo.height, frameAspect) ?: return
            val sub = Bitmap.createBitmap(photo, r.left, r.top, r.width(), r.height())
            val sc = min(1f, 320f / maxOf(sub.width, sub.height))
            val img = if (sc < 1f) Bitmap.createScaledBitmap(sub, (sub.width * sc).toInt().coerceAtLeast(1), (sub.height * sc).toInt().coerceAtLeast(1), true) else sub
            val out = ByteArrayOutputStream()
            img.compress(Bitmap.CompressFormat.JPEG, 72, out)
            if (img !== sub) img.recycle()
            if (sub !== photo) sub.recycle()
            VisitShots.save(ctx, out.toByteArray())
        } catch (_: Throwable) {
        }
    }

    /** Finds faces in [img]; [up] is how much it was enlarged (face size is scored in real pixels). */
    private fun scan(img: Bitmap, up: Float) {
        val faces = try {
            Tasks.await(detector.process(InputImage.fromBitmap(img, 0)), 6, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            android.util.Log.w("FlipGuard", "face scan failed: ${t.message}")
            return
        }
        for (f in faces) {
            val b = f.boundingBox
            val realW = b.width() / up
            if (realW < 34f || b.height() / up < 34f) continue
            // Reject side profiles and heavily tilted heads: only keep clear frontal faces.
            if (abs(f.headEulerAngleY) > 22f || abs(f.headEulerAngleZ) > 25f) continue
            val crop = cropWithMargin(img, b) ?: continue
            val sharp = sharpness(crop)
            if (sharp < 55f) {
                crop.recycle()
                continue
            }
            val turn = abs(f.headEulerAngleY).coerceAtMost(60f)
            val tilt = abs(f.headEulerAngleZ).coerceAtMost(60f)
            val frontal = (1f - turn / 70f) * (1f - tilt / 120f)
            val eyesL = f.leftEyeOpenProbability
            val eyesR = f.rightEyeOpenProbability
            val eyes = if (eyesL != null && eyesR != null) (eyesL + eyesR) / 2f else 0.7f
            val size = min(realW, 360f)
            // A face turned straight to the camera wins clearly over a bigger side view.
            val score = size * (0.4f + 0.6f * min(sharp / 250f, 1f)) * frontal * frontal * (0.6f + 0.4f * eyes)
            if (score > bestScore) {
                best?.recycle()
                best = crop
                bestScore = score
                bestFrontal = frontal
                bestSize = realW
                bestSharp = sharp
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
    private fun headArea(p: RectF, pw: Int, ph: Int, frameAspect: Float): Rect? =
        mapArea(p.left - p.width() * 0.25f, p.top - p.height() * 0.15f, p.right + p.width() * 0.25f, p.top + p.height() * 0.6f, pw, ph, frameAspect)

    /** Normalised analysis-frame rectangle → photo pixels (see [headArea]). */
    private fun mapArea(l0: Float, t0: Float, r0: Float, b0: Float, pw: Int, ph: Int, frameAspect: Float): Rect? {
        var l = l0
        var r = r0
        var t = t0
        var b = b0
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
    val hasAny: Boolean get() = best != null || bestHead != null

    /**
     * The best face so far is already big, sharp and looking straight at the camera: no need
     * for more photos this visit. Until then the service keeps shooting (a bit more often),
     * so the shot is taken once the person turns their face to the camera.
     */
    val goodEnough: Boolean get() = best != null && bestFrontal >= 0.82f && bestSize >= 70f && bestSharp >= 120f

    private var bestFrontal = 0f
    private var bestSize = 0f
    private var bestSharp = 0f

    /**
     * Alert photo with boxes: a green box around each person and a yellow square on each face
     * found in their head area. [people] as in [offer]. Returns the original on any problem.
     */
    /**
     * Is the person in [box] someone the owner named and did NOT mark «حذّرني لما يدخل»
     * (a worker, family)? Used to skip the loitering alert. False when no clear face.
     */
    fun knownSafe(jpeg: ByteArray, box: RectF, frameAspect: Float): Boolean {
        val src = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return false
        try {
            val r = headArea(box, src.width, src.height, frameAspect) ?: return false
            val sub = Bitmap.createBitmap(src, r.left, r.top, r.width(), r.height())
            val up = (HEAD_SIDE.toFloat() / maxOf(sub.width, sub.height)).coerceIn(1f, 3f)
            val img = if (up > 1.05f) Bitmap.createScaledBitmap(sub, (sub.width * up).toInt(), (sub.height * up).toInt(), true) else sub
            return try {
                FaceBook.isKnownSafe(ctx, img)
            } finally {
                if (img !== sub) img.recycle()
                if (sub !== src) sub.recycle()
            }
        } catch (_: Throwable) {
            return false
        } finally {
            src.recycle()
        }
    }

    fun markJpeg(jpeg: ByteArray, people: List<RectF>, frameAspect: Float, label: String = ""): ByteArray {
        if (people.isEmpty()) return jpeg
        val src = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        return try {
            val w = src.width
            val h = src.height
            val faces = ArrayList<RectF>()
            val names = HashMap<Int, String>()
            for ((pi, p) in people.take(6).withIndex()) {
                val r = headArea(p, w, h, frameAspect) ?: continue
                val sub = Bitmap.createBitmap(src, r.left, r.top, r.width(), r.height())
                val up = (HEAD_SIDE.toFloat() / maxOf(sub.width, sub.height)).coerceIn(1f, 3f)
                val img = if (up > 1.05f) Bitmap.createScaledBitmap(sub, (sub.width * up).toInt(), (sub.height * up).toInt(), true) else sub
                try {
                    val found = Tasks.await(detector.process(InputImage.fromBitmap(img, 0)), 5, TimeUnit.SECONDS)
                    for (f in found) {
                        val b = f.boundingBox
                        faces += RectF(r.left + b.left / up, r.top + b.top / up, r.left + b.right / up, r.top + b.bottom / up)
                    }
                    if (found.isNotEmpty()) FaceBook.labelFor(ctx, img)?.let { names[pi] = it }
                } catch (_: Exception) {
                } finally {
                    if (img !== sub) img.recycle()
                    if (sub !== src) sub.recycle()
                }
            }
            val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
            val c = android.graphics.Canvas(bmp)
            val sw = maxOf(3f, w / 300f)
            val green = android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = sw; color = 0xFF22C55E.toInt(); isAntiAlias = true }
            val yellow = android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = sw * 1.4f; color = 0xFFFACC15.toInt(); isAntiAlias = true }
            val clock = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            val barPaint = android.graphics.Paint().apply { color = 0xCC15803D.toInt(); style = android.graphics.Paint.Style.FILL }
            val txt = android.graphics.Paint().apply {
                color = 0xFFFFFFFF.toInt(); isAntiAlias = true; isFakeBoldText = true
                textSize = maxOf(18f, w / 40f)
            }
            for ((pi, p) in people.take(6).withIndex()) {
                val r = mapArea(p.left, p.top, p.right, p.bottom, w, h, frameAspect) ?: continue
                // Longer box: +10% above the head, +15% below, so it covers the whole body.
                val bh = r.height().toFloat()
                val box = RectF(
                    r.left.toFloat(), (r.top - bh * 0.10f).coerceAtLeast(0f),
                    r.right.toFloat(), (r.bottom + bh * 0.15f).coerceAtMost(h.toFloat())
                )
                // Corner brackets instead of a full rectangle.
                val cl = minOf(box.width(), box.height()) * 0.18f
                val br = android.graphics.Paint(green).apply { strokeWidth = sw * 1.6f; strokeCap = android.graphics.Paint.Cap.ROUND }
                for ((cx, dx) in listOf(box.left to 1f, box.right to -1f)) {
                    for ((cy, dy) in listOf(box.top to 1f, box.bottom to -1f)) {
                        c.drawLine(cx, cy, cx + dx * cl, cy, br)
                        c.drawLine(cx, cy, cx, cy + dy * cl, br)
                    }
                }
                // Top bar: who + time.
                val text = (names[pi] ?: label.ifBlank { "غريب" }) + "  " + clock
                val bar = RectF(box.left, box.top - txt.textSize * 1.5f, minOf(box.right, box.left + txt.measureText(text) + txt.textSize), box.top)
                if (bar.top < 0f) { bar.offset(0f, -bar.top) }
                c.drawRect(bar, barPaint)
                c.drawText(text, bar.left + txt.textSize / 2f, bar.bottom - txt.textSize * 0.4f, txt)
            }
            for (f in faces) {
                val pad = f.width() * 0.15f
                c.drawRoundRect(RectF(f.left - pad, f.top - pad, f.right + pad, f.bottom + pad), sw * 2, sw * 2, yellow)
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
            out.toByteArray()
        } catch (_: Throwable) {
            jpeg
        } finally {
            src.recycle()
        }
    }

    /** File name of the last shot [finishVisit] saved (for FaceBook), or null. */
    var lastSavedName: String? = null
        private set
    /** True if the last saved shot had a real ML Kit face (not just a head-and-shoulders fallback). */
    var lastShotWasFace: Boolean = false
        private set
    /** Capture timestamp (ms) of the last saved shot. */
    var lastSavedAtMs: Long = 0L
        private set

    /** Ends the visit: saves the best face (if any) and returns it as JPEG. */
    @Synchronized
    fun finishVisit(requireRealFace: Boolean = true): ByteArray? {
        val bmp = best ?: (if (requireRealFace) null else bestHead) ?: run {
            bestHead?.recycle()
            bestHead = null
            bestHeadArea = 0f
            bestHeadAt = 0L
            return null
        }
        val shotAt = if (best != null) bestAt else bestHeadAt
        val fromHeadFallback = best == null
        best = null
        bestScore = 0f
        bestFrontal = 0f
        bestSize = 0f
        bestSharp = 0f
        if (bmp !== bestHead) bestHead?.recycle()
        bestHead = null
        bestHeadArea = 0f
        bestHeadAt = 0L
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            val jpeg = out.toByteArray()
            val ts = if (shotAt > 0L) shotAt else System.currentTimeMillis()
            lastSavedAtMs = ts
            lastShotWasFace = !fromHeadFallback
            lastSavedName = save(jpeg, ts)
            android.util.Log.i("FlipGuard", "face saved=$lastSavedName (fallback=$fromHeadFallback)")
            jpeg
        } catch (t: Throwable) {
            android.util.Log.w("FlipGuard", "face finishVisit err: ${t.message}")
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
            UploadFolders.putPath(this, "$RELATIVE_DIR/" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date), name)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.MediaColumns.IS_PENDING, 1)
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
        } catch (e: Exception) {
            android.util.Log.w("FlipGuard", "face MediaStore save failed: ${e.message}")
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

    @Synchronized
    fun close() {
        best?.recycle()
        best = null
        bestHead?.recycle()
        bestHead = null
        try {
            detector.close()
        } catch (_: Throwable) {
        }
    }
}
