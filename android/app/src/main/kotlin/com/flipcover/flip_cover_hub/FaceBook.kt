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

    /**
     * [gid]/[rev]/[pushed]: sharing with the owner's other branches (Supabase, fingerprints only).
     * gid = the same person on every branch; rev = time of the last change here or there; pushed = rev already sent.
     */
    data class Person(
        val id: String, var name: String, var alert: Boolean, val embs: MutableList<FloatArray>,
        var short: String = "", var visitor: Boolean = false,
        var gid: String = "", var rev: Long = 0L, var pushed: Long = 0L,
        var role: String = "", var ignored: Boolean = false,
        var lastSeenMs: Long = 0L, var prevSeenMs: Long = 0L, var lastNotifiedMs: Long = 0L,
        var firstSeenTodayMs: Long = 0L, var lastSeenTodayMs: Long = 0L, var todayDay: String = "",
    )
    data class Tag(val id: String, val auto: Boolean, val score: Float)
    data class Match(val person: Person, val score: Float)

    private var loaded = false
    private val people = LinkedHashMap<String, Person>()
    private val tags = HashMap<String, Tag>()        // shot file name → person
    private val embCache = HashMap<String, FloatArray>()
    private var nextId = 1
    private var nextVisitor = 1
    private val rejected = HashSet<String>()      // shots the owner said "not him" about: never auto-named again
    private val dead = HashMap<String, Long>()    // gid → time: people deleted here, to delete on the other branches too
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
                nextVisitor = o.optInt("nextV", 1)
                o.optJSONArray("rej")?.let { a -> for (i in 0 until a.length()) rejected += a.getString(i) }
                val arr = o.optJSONArray("people") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    val embs = ArrayList<FloatArray>()
                    val ea = p.optJSONArray("embs") ?: JSONArray()
                    for (j in 0 until ea.length()) embs += toFloats(ea.getJSONArray(j))
                    people[p.getString("id")] = Person(
                        p.getString("id"), p.getString("name"), p.optBoolean("alert", false), embs, p.optString("short", ""),
                        p.optBoolean("visitor", false), p.optString("gid", ""), p.optLong("rev", 0L), p.optLong("pushed", 0L),
                        p.optString("role", ""), p.optBoolean("ignored", false),
                        p.optLong("lastSeenMs", 0L), p.optLong("prevSeenMs", 0L), p.optLong("lastNotifiedMs", 0L),
                        p.optLong("firstSeenTodayMs", 0L), p.optLong("lastSeenTodayMs", 0L), p.optString("todayDay", "")
                    )
                }
                o.optJSONObject("dead")?.let { d -> for (k in d.keys()) dead[k] = d.getLong(k) }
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
                put("id", p.id); put("name", p.name); put("alert", p.alert); put("short", p.short); put("visitor", p.visitor)
                if (p.gid.isNotEmpty()) { put("gid", p.gid); put("rev", p.rev); put("pushed", p.pushed) }
                if (p.role.isNotEmpty()) put("role", p.role)
                if (p.ignored) put("ignored", true)
                if (p.lastSeenMs > 0L) put("lastSeenMs", p.lastSeenMs)
                if (p.prevSeenMs > 0L) put("prevSeenMs", p.prevSeenMs)
                if (p.lastNotifiedMs > 0L) put("lastNotifiedMs", p.lastNotifiedMs)
                if (p.todayDay.isNotEmpty()) {
                    put("todayDay", p.todayDay)
                    put("firstSeenTodayMs", p.firstSeenTodayMs)
                    put("lastSeenTodayMs", p.lastSeenTodayMs)
                }
                put("embs", JSONArray().apply { p.embs.forEach { put(toJson(it)) } })
            })
        }
        val t = JSONObject()
        for ((k, v) in tags) t.put(k, JSONObject().apply { put("id", v.id); put("auto", v.auto); put("s", v.score.toDouble()) })
        writeAtomic(File(dir(ctx), "people.json"), JSONObject().apply { put("next", nextId); put("nextV", nextVisitor); put("people", arr); put("tags", t); put("rej", JSONArray(rejected.toList())); put("dead", JSONObject(dead as Map<*, *>)) }.toString())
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
     * shot, files it into «ملف الوشوش» (the person's folder, "زائر N" for a face that came
     * back without a name, "غير معروف" for a first-time face) and returns the guess
     * (null = nobody known, or no clear face).
     */
    @Synchronized
    fun identifyNew(ctx: Context, fileName: String, jpeg: ByteArray): Match? {
        load(ctx)
        var result: Match? = null
        try {
            result = guess(ctx, fileName, jpeg)
        } catch (_: Throwable) {
        }
        try {
            FaceArchive.place(ctx, fileName, result?.person?.name, jpeg)
        } catch (_: Throwable) {
        }
        return result
    }

    /**
     * Name to write on an alert-photo box: the short name (or name) of the known person whose
     * face is in [img], or null when nobody matches / no clear face. Never saves anything.
     */
    @Synchronized
    fun labelFor(ctx: Context, img: Bitmap): String? {
        load(ctx)
        return try {
            val e = embedBitmap(ctx, img) ?: return null
            val m = best(e)?.takeIf { it.score >= CctvPrefs.faceMatch(ctx) } ?: return null
            m.person.short.ifBlank { m.person.name }.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    /** The face in [img] is a named person without «حذّرني لما يدخل» (not a "زائر N"). */
    @Synchronized
    fun isKnownSafe(ctx: Context, img: Bitmap): Boolean {
        load(ctx)
        return try {
            val e = embedBitmap(ctx, img) ?: return false
            val m = best(e)?.takeIf { it.score >= CctvPrefs.faceMatch(ctx) } ?: return false
            !m.person.alert && !m.person.visitor
        } catch (_: Throwable) {
            false
        }
    }

    private fun guess(ctx: Context, fileName: String, jpeg: ByteArray): Match? {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val e = try {
            embedBitmap(ctx, bmp)
        } finally {
            bmp.recycle()
        } ?: return null
        embCache[fileName] = e
        saveCache(ctx)
        val th = CctvPrefs.faceMatch(ctx)
        val m = best(e)?.takeIf { it.score >= th }
        if (m != null) {
            tags[fileName] = Tag(m.person.id, true, m.score)
            savePeople(ctx)
            return m
        }
        // Nobody named. Has this face been here before without a name? Then it becomes "زائر N"
        // so its visits pile up in one folder (only repeats get a folder: one-off faces stay "غير معروف").
        val strict = (th + 0.04f).coerceAtMost(0.9f)
        val same = ArrayList<Pair<String, Float>>()
        for ((fn, oe) in embCache) {
            if (fn == fileName || tags.containsKey(fn) || fn in rejected) continue
            val s = cos(e, oe)
            if (s >= strict) same += fn to s
        }
        if (same.isEmpty()) return null
        val p = Person("p${nextId++}", "زائر ${nextVisitor++}", false, ArrayList(), "", true)
        people[p.id] = p
        p.embs += e
        same.sortedByDescending { it.second }.take(MAX_SAMPLES - 1).forEach { p.embs += embCache[it.first]!! }
        tags[fileName] = Tag(p.id, true, same.maxOf { it.second })
        for ((fn, s) in same) tags[fn] = Tag(p.id, true, s)
        savePeople(ctx)
        for ((fn, _) in same) try { FaceArchive.place(ctx, fn, p.name) } catch (_: Throwable) {}
        return Match(p, same.maxOf { it.second })
    }

    /** How many shots (visits) this person has. */
    @Synchronized
    fun shotCount(ctx: Context, id: String): Int {
        load(ctx)
        return tags.values.count { it.id == id }
    }

    /** Moves the archive copies of [names] to the folder of whoever they are tagged as now. */
    private fun rearchive(ctx: Context, names: Collection<String>) {
        for (fn in names) {
            val who = tags[fn]?.let { people[it.id]?.name }
            try { FaceArchive.place(ctx, fn, who) } catch (_: Throwable) {}
        }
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
                "id" to p.id, "name" to p.name, "short" to p.short, "alert" to p.alert, "visitor" to p.visitor,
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
        val named = people.values.firstOrNull { !it.visitor && (it.name == clean || (it.short.isNotBlank() && it.short == clean)) }
        val cur = tags[fileName]?.let { people[it.id] }?.takeIf { it.visitor }
        val moved = HashSet<String>()
        val p: Person
        if (named != null) {
            p = named
            if (cur != null && cur.id != p.id) {
                // The owner named a "زائر N": all that visitor's shots belong to this person now.
                p.embs += cur.embs
                for ((k, t) in tags.entries.toList()) if (t.id == cur.id) { tags[k] = t.copy(id = p.id); moved += k }
                people.remove(cur.id)
            }
        } else if (cur != null) {
            p = cur
            p.name = clean
            p.visitor = false
            for ((k, t) in tags) if (t.id == p.id) moved += k
        } else {
            p = Person("p${nextId++}", clean, alert ?: false, ArrayList()).also { people[it.id] = it }
        }
        if (alert != null) p.alert = alert
        rejected.remove(fileName)
        // A shot that was wrongly guessed as someone else stops teaching that person.
        p.embs += e
        while (p.embs.size > MAX_SAMPLES) p.embs.removeAt(0)
        tags[fileName] = Tag(p.id, false, 1f)
        moved += fileName
        // Look for the same face among the other shots that nobody named by hand.
        var found = 0
        val th = CctvPrefs.faceMatch(ctx)
        for ((fn, u) in shots) {
            if (fn == fileName) continue
            val old = tags[fn]
            if (old != null && !old.auto) continue
            if (fn in rejected) continue
            val oe = embedShot(ctx, fn, u) ?: continue
            val s = p.embs.maxOf { cos(it, oe) }
            if (s >= th && (old == null || s > old.score || old.id == p.id)) {
                if (old?.id != p.id) found++
                tags[fn] = Tag(p.id, true, s)
                moved += fn
            }
        }
        touch(p)
        saveCache(ctx)
        savePeople(ctx)
        rearchive(ctx, moved)
        return mapOf("ok" to true, "msg" to "اتحفظ ${p.name}", "found" to found, "id" to p.id)
    }

    /** "This is not him": removes the name from one shot. */
    @Synchronized
    fun clearShot(ctx: Context, fileName: String) {
        load(ctx)
        val t = tags.remove(fileName) ?: return
        rejected += fileName
        // If it was taught by hand, forget that sample too.
        if (!t.auto) embCache[fileName]?.let { e ->
            people[t.id]?.let { p -> if (p.embs.removeAll { cos(it, e) > 0.999f }) touch(p) }
        }
        savePeople(ctx)
        rearchive(ctx, listOf(fileName))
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
                val moved = ArrayList<String>()
                for ((k, t) in tags.entries.toList()) if (t.id == id) { tags[k] = t.copy(id = other.id); moved += k }
                people.remove(id)
                if (p.gid.isNotEmpty() && p.gid != other.gid) dead[p.gid] = System.currentTimeMillis()
                if (alert != null) other.alert = alert
                touch(other)
                savePeople(ctx)
                rearchive(ctx, moved)
                return true
            }
            if (p.name != name.trim()) {
                p.name = name.trim()
                p.visitor = false
                savePeople(ctx)
                rearchive(ctx, tags.filterValues { it.id == id }.keys)
            }
        }
        if (alert != null) p.alert = alert
        touch(p)
        savePeople(ctx)
        return true
    }

    @Synchronized
    fun deletePerson(ctx: Context, id: String): Boolean {
        load(ctx)
        val p = people.remove(id) ?: return false
        if (p.gid.isNotEmpty()) dead[p.gid] = System.currentTimeMillis()
        val gone = tags.filterValues { it.id == id }.keys.toList()
        tags.entries.removeAll { it.value.id == id }
        savePeople(ctx)
        rearchive(ctx, gone)
        return true
    }

    // ---------- sharing with the other branches (fingerprints only, never a photo) ----------

    /** Marks a named person as changed here, so the next sync sends them to the other branches. */
    private fun touch(p: Person) {
        if (p.visitor || p.name.isBlank()) return
        if (p.gid.isEmpty()) p.gid = java.util.UUID.randomUUID().toString()
        p.rev = maxOf(System.currentTimeMillis(), p.rev + 1)
    }

    /** People (and deletions) changed here and not sent yet. */
    @Synchronized
    fun syncOut(ctx: Context): List<JSONObject> {
        load(ctx)
        var changed = false
        val out = ArrayList<JSONObject>()
        for (p in people.values) {
            if (p.visitor || p.name.isBlank()) continue
            if (p.gid.isEmpty()) { touch(p); changed = true }
            if (p.rev <= p.pushed) continue
            out += JSONObject().apply {
                put("gid", p.gid); put("name", p.name); put("short", p.short); put("alert", p.alert); put("rev", p.rev)
                put("embs", JSONArray().apply { p.embs.takeLast(MAX_SAMPLES).forEach { put(toJson(it)) } })
            }
        }
        for ((g, at) in dead) out += JSONObject().put("gid", g).put("deleted", true).put("rev", at)
        if (changed) savePeople(ctx)
        return out
    }

    @Synchronized
    fun markPushed(ctx: Context, sent: List<JSONObject>) {
        load(ctx)
        for (o in sent) {
            val g = o.optString("gid")
            if (o.optBoolean("deleted")) {
                if (dead[g] == o.optLong("rev")) dead.remove(g)
            } else {
                people.values.firstOrNull { it.gid == g }?.let { it.pushed = maxOf(it.pushed, o.optLong("rev")) }
            }
        }
        savePeople(ctx)
    }

    /** Changes from the other branches: the newest change wins. */
    @Synchronized
    fun syncIn(ctx: Context, rows: JSONArray, myNode: String) {
        load(ctx)
        val moved = HashSet<String>()
        for (i in 0 until rows.length()) {
            val o = rows.optJSONObject(i) ?: continue
            val g = o.optString("gid")
            if (g.isEmpty()) continue
            val rev = o.optLong("rev")
            var p = people.values.firstOrNull { it.gid == g }
            if (o.optBoolean("deleted")) {
                if (p != null && p.rev <= rev) {
                    people.remove(p.id)
                    for ((k, t) in tags.entries.toList()) if (t.id == p.id) { tags.remove(k); moved += k }
                }
                continue
            }
            if (p != null && p.rev >= rev) continue
            if (p == null && o.optString("from") == myNode) continue // our own push, deleted here since
            val name = o.optString("name").trim()
            if (name.isEmpty()) continue
            if (p == null) {
                // Same name already known here (named on two branches before they synced): one person.
                val twin = people.values.firstOrNull { !it.visitor && it.name == name }
                if (twin != null && twin.gid.isNotEmpty() && twin.gid != g) {
                    mergeTwin(twin, g, o.optJSONArray("embs"), o.optString("short"), o.optBoolean("alert"))
                    continue
                }
                p = twin ?: Person("p${nextId++}", name, false, ArrayList()).also { people[it.id] = it }
                p.gid = g
            }
            if (p.name != name) for ((k, t) in tags) if (t.id == p.id) moved += k
            p.name = name
            p.short = o.optString("short")
            p.alert = o.optBoolean("alert")
            p.visitor = false
            val ea = o.optJSONArray("embs")
            if (ea != null && ea.length() > 0) {
                p.embs.clear()
                for (j in 0 until ea.length()) ea.optJSONArray(j)?.let { p.embs += toFloats(it) }
            }
            p.rev = rev
            p.pushed = rev
        }
        savePeople(ctx)
        if (moved.isNotEmpty()) rearchive(ctx, moved)
    }

    /**
     * [p] here and remote person [remoteGid] carry the same name: they become one. Every branch
     * keeps the smaller gid (so all of them agree without talking), takes both sets of
     * fingerprints, and announces the other gid as deleted.
     */
    private fun mergeTwin(p: Person, remoteGid: String, remoteEmbs: JSONArray?, short: String, alert: Boolean) {
        val keep = minOf(p.gid, remoteGid)
        val drop = if (keep == p.gid) remoteGid else p.gid
        val incoming = ArrayList<FloatArray>()
        if (remoteEmbs != null) for (j in 0 until remoteEmbs.length()) remoteEmbs.optJSONArray(j)?.let { incoming += toFloats(it) }
        for (e in incoming) if (p.embs.none { cos(it, e) > 0.999f }) p.embs += e
        while (p.embs.size > MAX_SAMPLES) p.embs.removeAt(0)
        if (p.short.isBlank()) p.short = short
        p.alert = p.alert || alert // one branch said "warn me": keep warning
        p.gid = keep
        dead[drop] = System.currentTimeMillis()
        dead.remove(keep)
        touch(p)
    }

    /** A shot file was deleted. */
    @Synchronized
    fun forgetShot(ctx: Context, fileName: String) {
        load(ctx)
        val changed = tags.remove(fileName) != null
        embCache.remove(fileName)
        rejected.remove(fileName)
        if (changed) savePeople(ctx)
        FaceArchive.forget(ctx, fileName)
    }

    // ---------- Telegram interactive & analytics helpers ----------

    private fun todayStr(nowMs: Long = System.currentTimeMillis()): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(nowMs))

    private fun embedByFileName(ctx: Context, fileName: String): FloatArray? {
        embCache[fileName]?.let { return it }
        try {
            val col = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            ctx.contentResolver.query(
                col, arrayOf(android.provider.MediaStore.Images.Media._ID),
                "${android.provider.MediaStore.Images.Media.DISPLAY_NAME} = ?",
                arrayOf(fileName), null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val uri = android.content.ContentUris.withAppendedId(col, c.getLong(0))
                    return embedShot(ctx, fileName, uri.toString())
                }
            }
        } catch (_: Throwable) {
        }
        return null
    }

    /** Records a visit timestamp for attendance & "last seen" display. */
    @Synchronized
    fun recordVisit(ctx: Context, personId: String, nowMs: Long = System.currentTimeMillis()) {
        load(ctx)
        val p = people[personId] ?: return
        val day = todayStr(nowMs)
        if (p.lastSeenMs > 0L && nowMs - p.lastSeenMs > 60_000L) {
            p.prevSeenMs = p.lastSeenMs
        }
        p.lastSeenMs = nowMs
        if (p.todayDay != day) {
            p.todayDay = day
            p.firstSeenTodayMs = nowMs
        }
        p.lastSeenTodayMs = nowMs
        savePeople(ctx)
    }

    @Synchronized
    fun markNotified(ctx: Context, personId: String, nowMs: Long = System.currentTimeMillis()) {
        load(ctx)
        val p = people[personId] ?: return
        p.lastNotifiedMs = nowMs
        savePeople(ctx)
    }

    /** Names a face shot directly from Telegram Reply (using cached or MediaStore embedding) and marks it for server sync. */
    @Synchronized
    fun nameShotByFile(ctx: Context, fileName: String, name: String, role: String = "", alert: Boolean? = null): Map<String, Any?> {
        load(ctx)
        val clean = name.trim()
        if (clean.isEmpty()) return mapOf("ok" to false, "msg" to "اكتب اسم بعد الـ Reply")
        val e = embedByFileName(ctx, fileName)
            ?: return mapOf("ok" to false, "msg" to "الوش في الصورة دي مش واضح كفاية للحفظ")
        val named = people.values.firstOrNull { !it.visitor && (it.name == clean || (it.short.isNotBlank() && it.short == clean)) }
        val cur = tags[fileName]?.let { people[it.id] }?.takeIf { it.visitor }
        val moved = HashSet<String>()
        val p: Person
        if (named != null) {
            p = named
            if (cur != null && cur.id != p.id) {
                p.embs += cur.embs
                for ((k, t) in tags.entries.toList()) if (t.id == cur.id) { tags[k] = t.copy(id = p.id); moved += k }
                people.remove(cur.id)
            }
        } else if (cur != null) {
            p = cur
            p.name = clean
            p.visitor = false
            for ((k, t) in tags) if (t.id == p.id) moved += k
        } else {
            p = Person("p${nextId++}", clean, alert ?: false, ArrayList()).also { people[it.id] = it }
        }
        if (role.isNotEmpty()) p.role = role
        if (alert != null) p.alert = alert
        p.ignored = false
        rejected.remove(fileName)
        if (p.embs.none { cos(it, e) > 0.999f }) p.embs += e
        while (p.embs.size > MAX_SAMPLES) p.embs.removeAt(0)
        tags[fileName] = Tag(p.id, false, 1f)
        moved += fileName
        touch(p)
        saveCache(ctx)
        savePeople(ctx)
        rearchive(ctx, moved)
        return mapOf("ok" to true, "msg" to "اتحفظ باسم «${p.name}»", "id" to p.id, "name" to p.name)
    }

    /** Sets quick role/alert/ignore from Telegram inline buttons under a face shot. */
    @Synchronized
    fun setShotRole(ctx: Context, fileName: String, action: String): Map<String, Any?> {
        load(ctx)
        var p = tags[fileName]?.let { people[it.id] }
        if (p == null) {
            val e = embedByFileName(ctx, fileName)
                ?: return mapOf("ok" to false, "msg" to "الوش في اللقطة دي مش واضح كفاية")
            val autoName = when (action) {
                "staff" -> "موظف ${nextVisitor++}"
                "vip" -> "زبون مهم ${nextVisitor++}"
                "alert" -> "مراقب ${nextVisitor++}"
                else -> "متجاهل ${nextVisitor++}"
            }
            p = Person("p${nextId++}", autoName, action == "alert", ArrayList(), "", false).also { people[it.id] = it }
            p.embs += e
            tags[fileName] = Tag(p.id, false, 1f)
        }
        when (action) {
            "vip" -> { p.role = "vip"; p.ignored = false; p.alert = false }
            "staff" -> { p.role = "staff"; p.ignored = false; p.alert = false }
            "alert" -> { p.alert = true; p.ignored = false }
            "ignore" -> { p.ignored = true; p.alert = false }
        }
        if (!p.visitor) touch(p)
        savePeople(ctx)
        rearchive(ctx, listOf(fileName))
        val label = when (action) {
            "vip" -> "⭐ زبون مهم"
            "staff" -> "👷 موظف"
            "alert" -> "⚠️ تحذير عند الدخول"
            "ignore" -> "🙈 تم التجاهل"
            else -> action
        }
        return mapOf("ok" to true, "msg" to "${p.name}: $label", "name" to p.name)
    }

    /** Confirms a medium-confidence match so the new lighting/angle improves accuracy. */
    @Synchronized
    fun confirmShot(ctx: Context, fileName: String, personId: String): String? {
        load(ctx)
        val p = people[personId] ?: return null
        val e = embedByFileName(ctx, fileName) ?: return p.name
        if (p.embs.none { cos(it, e) > 0.999f }) {
            p.embs += e
            while (p.embs.size > MAX_SAMPLES) p.embs.removeAt(0)
            touch(p)
        }
        tags[fileName] = Tag(p.id, false, 1f)
        rejected.remove(fileName)
        saveCache(ctx)
        savePeople(ctx)
        rearchive(ctx, listOf(fileName))
        return p.name
    }

    /** Searches named people by partial name for Telegram `/search`. */
    @Synchronized
    fun searchByName(ctx: Context, query: String): List<Map<String, Any?>> {
        load(ctx)
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return people.values
            .filter { !it.visitor && (it.name.lowercase().contains(q) || it.short.lowercase().contains(q)) }
            .map { p ->
                val shots = tags.filterValues { it.id == p.id }.keys.sortedDescending()
                mapOf(
                    "id" to p.id,
                    "name" to p.name,
                    "role" to p.role,
                    "alert" to p.alert,
                    "shots" to shots.size,
                    "lastSeenMs" to p.lastSeenMs,
                    "lastShot" to shots.firstOrNull()
                )
            }
    }

    /** Today's staff attendance (first seen & last seen) for `/attendance` & daily report. */
    @Synchronized
    fun staffAttendanceToday(ctx: Context): List<Map<String, Any?>> {
        load(ctx)
        val day = todayStr()
        return people.values
            .filter { it.role == "staff" && it.todayDay == day && it.firstSeenTodayMs > 0L }
            .sortedBy { it.firstSeenTodayMs }
            .map { p ->
                mapOf("name" to p.name, "firstMs" to p.firstSeenTodayMs, "lastMs" to p.lastSeenTodayMs)
            }
    }

    /** Clears all local face people/tags/cache (and marks synced people deleted). */
    @Synchronized
    fun clearAll(ctx: Context) {
        load(ctx)
        val now = System.currentTimeMillis()
        for (p in people.values) if (p.gid.isNotEmpty()) dead[p.gid] = now
        people.clear()
        tags.clear()
        embCache.clear()
        rejected.clear()
        nextId = 1
        nextVisitor = 1
        saveCache(ctx)
        savePeople(ctx)
    }
}
