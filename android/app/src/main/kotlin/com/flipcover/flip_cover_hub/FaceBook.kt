package com.flipcover.flip_cover_hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sqrt

/**
 * "The faces you know": the owner writes a name under a face shot, the phone keeps a face
 * fingerprint (MobileFaceNet, 192 numbers, MIT model in assets/models) for that name, and
 * every later visit's best face is compared with them. A match is written on the shot and,
 * for people marked "warn me", sent to Telegram as a warning.
 *
 * Everything stays on the phone: files/facebook/people.json (names, warn flag, fingerprints,
 * which shot is whose) and files/facebook/emb.json (fingerprint cache per shot file name).
 * All public methods are synchronized: the camera service's AI thread and the app both call in.
 */
object FaceBook {

    private const val MODEL = "models/mobilefacenet.tflite"
    private const val SIDE = 112
    private const val MAX_SAMPLES = 24
    const val DEFAULT_MATCH = 0.62f

    data class Person(val id: String, var name: String, var alert: Boolean, val embs: MutableList<FloatArray>, var short: String = "")
    data class Tag(val id: String, val auto: Boolean, val score: Float)
    data class Match(val person: Person, val score: Float)

    private var loaded = false
    private val people = LinkedHashMap<String, Person>()
    private val tags = HashMap<String, Tag>()        // shot file name → person
    private val embCache = HashMap<String, FloatArray>()
    private var nextId = 1
    private var interpreter: Interpreter? = null
    private var modelFailed = false

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setMinFaceSize(0.15f)
                .build()
        )
    }

    // ---------- storage ----------

    private fun dir(ctx: Context) = File(ctx.filesDir, "facebook").apply { mkdirs() }

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = File(dir(ctx), "people.json")
            if (f.exists()) {
                val o = JSONObject(f.readText())
                nextId = o.optInt("next", 1)
                val arr = o.optJSONArray("people") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    val embs = ArrayList<FloatArray>()
                    val ea = p.optJSONArray("embs") ?: JSONArray()
                    for (j in 0 until ea.length()) embs += toFloats(ea.getJSONArray(j))
                    people[p.getString("id")] = Person(p.getString("id"), p.getString("name"), p.optBoolean("alert", false), embs, p.optString("short", ""))
                }
                val t = o.optJSONObject("tags") ?: JSONObject()
                for (k in t.keys()) {
                    val v = t.getJSONObject(k)
                    tags[k] = Tag(v.getString("id"), v.optBoolean("auto"), v.optDouble("s", 1.0).toFloat())
                }
            }
        } catch (_: Exception) {
        }
        try {
            val f = File(dir(ctx), "emb.json")
            if (f.exists()) {
                val o = JSONObject(f.readText())
                for (k in o.keys()) embCache[k] = toFloats(o.getJSONArray(k))
            }
        } catch (_: Exception) {
        }
    }

    private fun savePeople(ctx: Context) {
        val arr = JSONArray()
        for (p in people.values) {
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("alert", p.alert); put("short", p.short)
                put("embs", JSONArray().apply { p.embs.forEach { put(toJson(it)) } })
            })
        }
        val t = JSONObject()
        for ((k, v) in tags) t.put(k, JSONObject().apply { put("id", v.id); put("auto", v.auto); put("s", v.score.toDouble()) })
        writeAtomic(File(dir(ctx), "people.json"), JSONObject().apply { put("next", nextId); put("people", arr); put("tags", t) }.toString())
    }

    private fun saveCache(ctx: Context) {
        // Keep the newest ~600 shots' fingerprints.
        if (embCache.size > 600) {
            embCache.keys.sorted().take(embCache.size - 600).forEach { embCache.remove(it) }
        }
        val o = JSONObject()
        for ((k, v) in embCache) o.put(k, toJson(v))
        writeAtomic(File(dir(ctx), "emb.json"), o.toString())
    }

    private fun writeAtomic(f: File, text: String) {
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.delete(); tmp.renameTo(f)
            }
        } catch (_: Exception) {
        }
    }

    private fun toJson(a: FloatArray) = JSONArray().apply { a.forEach { put(Math.round(it * 10000) / 10000.0) } }
    private fun toFloats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }

    // ---------- fingerprint ----------

    private fun model(ctx: Context): Interpreter? {
        interpreter?.let { return it }
        if (modelFailed) return null
        return try {
            val bytes = ctx.assets.open(MODEL).use { it.readBytes() }
            val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            buf.put(bytes); buf.rewind()
            Interpreter(buf, Interpreter.Options().apply { setNumThreads(2) }).also { interpreter = it }
        } catch (_: Throwable) {
            modelFailed = true
            null
        }
    }

    /** The face fingerprint of the biggest face in [img], or null when there is no clear face. */
    private fun embedBitmap(ctx: Context, img: Bitmap): FloatArray? {
        val net = model(ctx) ?: return null
        val faces = try {
            Tasks.await(detector.process(InputImage.fromBitmap(img, 0)), 6, TimeUnit.SECONDS)
        } catch (_: Exception) {
            return null
        }
        val f = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: return null
        val b = f.boundingBox
        if (b.width() < 24) return null
        // Straighten a tilted head, then cut the face square.
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val side = max(b.width(), b.height()).toFloat()
        val m = Matrix()
        m.postTranslate(-cx, -cy)
        m.postRotate(f.headEulerAngleZ) // ML Kit: positive Z = head tilted counter-clockwise
        m.postScale(SIDE / side, SIDE / side)
        m.postTranslate(SIDE / 2f, SIDE / 2f)
        val face = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(face).drawBitmap(img, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val px = IntArray(SIDE * SIDE)
        face.getPixels(px, 0, SIDE, 0, 0, SIDE, SIDE)
        face.recycle()

        val shape = net.getInputTensor(0).shape()
        val batch = if (shape.isNotEmpty()) shape[0].coerceAtLeast(1) else 1
        val input = ByteBuffer.allocateDirect(batch * SIDE * SIDE * 3 * 4).order(ByteOrder.nativeOrder())
        repeat(batch) {
            for (c in px) {
                input.putFloat(((c shr 16 and 0xFF) - 127.5f) / 128f)
                input.putFloat(((c shr 8 and 0xFF) - 127.5f) / 128f)
                input.putFloat(((c and 0xFF) - 127.5f) / 128f)
            }
        }
        input.rewind()
        val dim = net.getOutputTensor(0).shape().last()
        val out = Array(batch) { FloatArray(dim) }
        return try {
            net.run(input, out)
            normalize(out[0])
        } catch (_: Throwable) {
            null
        }
    }

    private fun normalize(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x * x
        val n = sqrt(s).toFloat().coerceAtLeast(1e-6f)
        return FloatArray(v.size) { v[it] / n }
    }

    private fun cos(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    private fun embedShot(ctx: Context, fileName: String, uri: String): FloatArray? {
        embCache[fileName]?.let { return it }
        val bmp = try {
            ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            embedBitmap(ctx, bmp)?.also { embCache[fileName] = it }
        } finally {
            bmp.recycle()
        }
    }

    private fun best(e: FloatArray): Match? {
        var top: Match? = null
        for (p in people.values) {
            val s = p.embs.maxOfOrNull { cos(it, e) } ?: continue
            if (top == null || s > top.score) top = Match(p, s)
        }
        return top
    }

    // ---------- used by the camera service ----------

    /**
     * A visit's best face was just saved as [fileName]: who is it? Writes the guess on the
     * shot and returns it (null = nobody you named, or no clear face).
     */
    @Synchronized
    fun identifyNew(ctx: Context, fileName: String, jpeg: ByteArray): Match? {
        load(ctx)
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val e = try {
            embedBitmap(ctx, bmp)
        } finally {
            bmp.recycle()
        } ?: return null
        embCache[fileName] = e
        saveCache(ctx)
        val m = best(e)?.takeIf { it.score >= CctvPrefs.faceMatch(ctx) } ?: return null
        tags[fileName] = Tag(m.person.id, true, m.score)
        savePeople(ctx)
        return m
    }

    // ---------- used by the app ----------

    /** Who each shot is (file name → name, id, auto, score). */
    @Synchronized
    fun shotTags(ctx: Context): Map<String, Map<String, Any?>> {
        load(ctx)
        val out = HashMap<String, Map<String, Any?>>()
        for ((k, t) in tags) {
            val p = people[t.id] ?: continue
            out[k] = mapOf("person" to p.name, "short" to p.short.ifBlank { p.name }, "personId" to p.id, "auto" to t.auto, "score" to t.score.toDouble(), "alert" to p.alert)
        }
        return out
    }

    @Synchronized
    fun peopleList(ctx: Context): List<Map<String, Any?>> {
        load(ctx)
        return people.values.map { p ->
            val shots = tags.filterValues { it.id == p.id }.keys.sortedDescending()
            mapOf(
                "id" to p.id, "name" to p.name, "short" to p.short, "alert" to p.alert,
                "samples" to p.embs.size, "shots" to shots.size,
                "lastShot" to shots.firstOrNull()
            )
        }
    }

    /**
     * The owner says shot [fileName] is [name] (a new or known person). Learns that face and
     * then looks through the other recent [shots] (file name → uri) for the same person.
     * Returns {ok, msg, found}.
     */
    @Synchronized
    fun nameShot(ctx: Context, fileName: String, uri: String, name: String, alert: Boolean?, shots: Map<String, String>): Map<String, Any?> {
        load(ctx)
        val clean = name.trim()
        if (clean.isEmpty()) return mapOf("ok" to false, "msg" to "اكتب اسم")
        val e = embedShot(ctx, fileName, uri)
            ?: return mapOf("ok" to false, "msg" to "الوش في الصورة دي مش واضح كفاية، جرّب لقطة تانية")
        val p = people.values.firstOrNull { it.name == clean || (it.short.isNotBlank() && it.short == clean) }
            ?: Person("p${nextId++}", clean, alert ?: false, ArrayList()).also { people[it.id] = it }
        if (alert != null) p.alert = alert
        // A shot that was wrongly guessed as someone else stops teaching that person.
        p.embs += e
        while (p.embs.size > MAX_SAMPLES) p.embs.removeAt(0)
        tags[fileName] = Tag(p.id, false, 1f)
        // Look for the same face among the other shots that nobody named by hand.
        var found = 0
        val th = CctvPrefs.faceMatch(ctx)
        for ((fn, u) in shots) {
            if (fn == fileName) continue
            val old = tags[fn]
            if (old != null && !old.auto) continue
            val oe = embedShot(ctx, fn, u) ?: continue
            val s = p.embs.maxOf { cos(it, oe) }
            if (s >= th && (old == null || s > old.score || old.id == p.id)) {
                if (old?.id != p.id) found++
                tags[fn] = Tag(p.id, true, s)
            }
        }
        saveCache(ctx)
        savePeople(ctx)
        return mapOf("ok" to true, "msg" to "اتحفظ ${p.name}", "found" to found, "id" to p.id)
    }

    /** "This is not him": removes the name from one shot. */
    @Synchronized
    fun clearShot(ctx: Context, fileName: String) {
        load(ctx)
        val t = tags.remove(fileName) ?: return
        // If it was taught by hand, forget that sample too.
        if (!t.auto) embCache[fileName]?.let { e -> people[t.id]?.embs?.removeAll { cos(it, e) > 0.999f } }
        savePeople(ctx)
    }

    @Synchronized
    fun updatePerson(ctx: Context, id: String, name: String?, alert: Boolean?, short: String? = null): Boolean {
        load(ctx)
        val p = people[id] ?: return false
        if (short != null) p.short = short.trim()
        if (!name.isNullOrBlank()) {
            val other = people.values.firstOrNull { it.name == name.trim() && it.id != id }
            if (other != null) {
                // Same name as someone already known: merge the two.
                other.embs += p.embs
                while (other.embs.size > MAX_SAMPLES) other.embs.removeAt(0)
                for ((k, t) in tags.entries.toList()) if (t.id == id) tags[k] = t.copy(id = other.id)
                people.remove(id)
                if (alert != null) other.alert = alert
                savePeople(ctx)
                return true
            }
            p.name = name.trim()
        }
        if (alert != null) p.alert = alert
        savePeople(ctx)
        return true
    }

    @Synchronized
    fun deletePerson(ctx: Context, id: String): Boolean {
        load(ctx)
        people.remove(id) ?: return false
        tags.entries.removeAll { it.value.id == id }
        savePeople(ctx)
        return true
    }

    /** A shot file was deleted. */
    @Synchronized
    fun forgetShot(ctx: Context, fileName: String) {
        load(ctx)
        val changed = tags.remove(fileName) != null
        embCache.remove(fileName)
        if (changed) savePeople(ctx)
    }
}
