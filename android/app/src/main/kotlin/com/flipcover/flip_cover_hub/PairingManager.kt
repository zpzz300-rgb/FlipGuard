package com.flipcover.flip_cover_hub

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.math.abs

/**
 * Links a second phone to this camera with a 6-digit code, and keeps the list of cameras
 * this phone can watch.
 *
 * Camera phone ("host"): shows a code for 10 minutes and listens on an ntfy topic derived
 * from it. Watching phone ("join"): types the code, says hello on that topic and gets the
 * live-view link back. Both messages are sealed with a key stretched from the code
 * (PBKDF2), the reply is never cached by the relay, and the code works only while the
 * camera phone shows it, so someone who sees the code later cannot use it.
 *
 * The QR code on the same screen carries the same code (".../live/#pc=123456"): the in-app
 * scanner links with it, and any phone camera opens it in the browser, which links the same
 * way. Every linked phone gets its own key, so the owner sees who watches and can cut one off.
 */
object PairingManager {
    private const val NTFY = "https://ntfy.sh"
    private const val SALT = "FlipGuard-pair-v1"
    private const val WINDOW_MS = 10 * 60_000L
    private val rng = SecureRandom()

    private fun log(msg: String) = android.util.Log.i("FlipGuard", "pair: $msg")

    private class Derived(val topic: String, val key: String)

    private fun derive(code: String): Derived {
        val spec = PBEKeySpec(code.toCharArray(), SALT.toByteArray(), 60_000, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val key = Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val h = MessageDigest.getInstance("SHA-256").digest("$SALT|topic|$code".toByteArray())
        val topic = "fgpair" + h.take(12).joinToString("") { "%02x".format(it) }
        return Derived(topic, key)
    }

    // ───────────────────────── camera phone ─────────────────────────

    @Volatile private var hostCode = ""
    @Volatile private var hostUntil = 0L
    @Volatile private var hostPaired = ""
    @Volatile private var hostThread: Thread? = null
    @Volatile private var hostConn: HttpURLConnection? = null

    /** Starts (or keeps) a code for this camera. Turns the live view on, since that is the point. */
    @Synchronized
    fun startHost(ctx: Context): Map<String, Any?> {
        val app = ctx.applicationContext
        if (!CctvPrefs.liveEnabled(app)) {
            CctvPrefs.saveConfig(app, mapOf("liveEnabled" to true))
            SurveillanceForegroundService.refreshRemote(app)
        }
        val now = System.currentTimeMillis()
        if (hostCode.isEmpty() || now > hostUntil - 60_000L || hostPaired.isNotEmpty()) {
            hostCode = (0 until 6).map { rng.nextInt(10) }.joinToString("")
            hostPaired = ""
            hostUntil = now + WINDOW_MS
            val code = hostCode
            hostThread?.interrupt()
            try {
                hostConn?.disconnect()
            } catch (_: Exception) {
            }
            hostThread = Thread({ hostLoop(app, code) }, "pair-host").apply {
                isDaemon = true
                start()
            }
        }
        return hostStatus(app)
    }

    fun hostStatus(ctx: Context): Map<String, Any?> {
        val left = (hostUntil - System.currentTimeMillis()).coerceAtLeast(0)
        val code = if (left > 0) hostCode else ""
        val name = displayCamName(ctx)
        val watching = LiveStreamer.watchingNow
        return mapOf(
            "code" to code,
            "leftSec" to left / 1000,
            "paired" to hostPaired,
            // The QR carries the code, not a key: it works only while this screen shows it,
            // and the phone that scans it gets its own key (app or browser alike).
            "qr" to if (code.isEmpty()) "" else CctvPrefs.LIVE_VIEWER_URL + "#pc=$code&n=" + Uri.encode(name),
            "url" to CctvPrefs.liveUrl(ctx),
            "name" to name,
            "running" to SurveillanceForegroundService.isServiceRunning,
            "liveEnabled" to CctvPrefs.liveEnabled(ctx),
            "linkWatching" to watching.count { it == "link" },
            "viewers" to CctvPrefs.viewers(ctx).map {
                mapOf(
                    "id" to it.optString("id"),
                    "name" to it.optString("name"),
                    "added" to it.optLong("added"),
                    "last" to it.optLong("last"),
                    "watching" to watching.contains(it.optString("id"))
                )
            }
        )
    }

    /** "…/live/#pc=123456" from the camera's QR → "123456", else null. */
    fun parsePairCode(text: String?): String? =
        Regex("#pc=(\\d{6})").find(text ?: "")?.groupValues?.get(1)?.takeIf { (text ?: "").startsWith(CctvPrefs.LIVE_VIEWER_URL) }

    @Synchronized
    fun stopHost() {
        hostCode = ""
        hostUntil = 0L
        hostThread?.interrupt()
        hostThread = null
        try {
            hostConn?.disconnect()
        } catch (_: Exception) {
        }
    }

    private fun hostLoop(app: Context, code: String) {
        val d = try {
            derive(code)
        } catch (_: Exception) {
            return
        }
        log("host listening")
        val issued = HashMap<String, String>()
        // Several phones can link with the same code while the screen shows it; each one is
        // listed on that screen with a button to take its permission away.
        while (hostCode == code && System.currentTimeMillis() < hostUntil) {
            try {
                val c = URL("$NTFY/${d.topic}/json?since=60s").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 70_000
                c.setRequestProperty("User-Agent", "FlipGuard")
                hostConn = c
                c.inputStream.bufferedReader().use { r ->
                    while (hostCode == code) {
                        val line = r.readLine() ?: break
                        val j = try {
                            JSONObject(line)
                        } catch (_: Exception) {
                            continue
                        }
                        if (j.optString("event") != "message") continue
                        val m = LiveCrypto.open(d.key, j.optString("message")) ?: continue
                        if (m.optString("t") != "hello" || abs(System.currentTimeMillis() - m.optLong("ts")) > 120_000L) continue
                        val dev = m.optString("dev").take(40).ifBlank { "موبايل" }
                        // Each phone gets its own key, so it can be told apart and removed alone.
                        // The same hello repeated (a lost reply) gets the same key, not a second one.
                        val nonce = m.optString("n").take(24)
                        if (nonce.isEmpty() || nonce.startsWith("done:")) continue
                        // One code links a few phones, not an endless stream of them.
                        if (!issued.containsKey(nonce) && issued.keys.count { !it.startsWith("done:") } >= 8) continue
                        val key = issued.getOrPut(nonce) { CctvPrefs.addViewer(app, dev).optString("key") }
                        val reply = JSONObject()
                            .put("t", "pair")
                            .put("ts", System.currentTimeMillis())
                            .put("n", nonce)
                            .put("url", CctvPrefs.viewerUrl(app, key))
                            .put("name", displayCamName(app))
                        val fresh = !issued.containsKey("done:$nonce")
                        if (post("${d.topic}r", LiveCrypto.seal(d.key, reply), cache = false) && fresh) {
                            issued["done:$nonce"] = key
                            hostPaired = dev
                            log("paired with $dev")
                            DailyStats.event(app, "📺", "اتربط موبايل للمشاهدة: $dev")
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    hostConn?.disconnect()
                } catch (_: Exception) {
                }
                hostConn = null
            }
            if (hostCode != code) break
            try {
                Thread.sleep(1_500)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (hostCode == code) {
            hostCode = ""
            hostUntil = 0L
        }
        log("host stopped")
    }

    // ───────────────────────── watching phone ─────────────────────────

    /** Blocking (call off the main thread): asks the camera that shows [code] for its link. */
    fun join(ctx: Context, code: String): Map<String, Any?> {
        val clean = code.filter { it.isDigit() }
        if (clean.length != 6) return mapOf("ok" to false, "msg" to "الكود 6 أرقام")
        val d = try {
            derive(clean)
        } catch (_: Exception) {
            return mapOf("ok" to false, "msg" to "حصلت مشكلة، جرّب تاني")
        }
        val nonce = (1..12).map { "abcdefghijkmnpqrstuvwxyz23456789"[rng.nextInt(32)] }.joinToString("")
        val hello = JSONObject().put("t", "hello").put("n", nonce).put("dev", deviceName(ctx))
        val result = arrayOfNulls<JSONObject>(1)
        val lock = Object()
        var conn: HttpURLConnection? = null
        var connected = false
        var streamOk = false
        val reader = Thread({
            try {
                val c = URL("$NTFY/${d.topic}r/json").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", "FlipGuard")
                conn = c
                c.inputStream.bufferedReader().use { r ->
                    synchronized(lock) {
                        streamOk = true
                        connected = true
                        lock.notifyAll()
                    }
                    while (true) {
                        val line = r.readLine() ?: break
                        val j = try {
                            JSONObject(line)
                        } catch (_: Exception) {
                            continue
                        }
                        if (j.optString("event") != "message") continue
                        val m = LiveCrypto.open(d.key, j.optString("message")) ?: continue
                        if (m.optString("t") == "pair" && m.optString("n") == nonce) {
                            synchronized(lock) {
                                result[0] = m
                                lock.notifyAll()
                            }
                            break
                        }
                    }
                }
            } catch (_: Exception) {
            }
            synchronized(lock) {
                connected = true
                lock.notifyAll()
            }
        }, "pair-join").apply {
            isDaemon = true
            start()
        }
        try {
            synchronized(lock) {
                val until = System.currentTimeMillis() + 15_000L
                while (!connected && System.currentTimeMillis() < until) lock.wait(500)
            }
            if (!streamOk) return mapOf("ok" to false, "msg" to "مفيش إنترنت على الموبايل ده")
            val deadline = System.currentTimeMillis() + 25_000L
            var nextHello = 0L
            while (System.currentTimeMillis() < deadline) {
                synchronized(lock) { result[0] }?.let { m ->
                    val url = m.optString("url")
                    val cam = parseLink(url) ?: return mapOf("ok" to false, "msg" to "الرد من الكاميرا مش سليم")
                    val name = m.optString("name").ifBlank { cam.optString("name") }
                    cam.put("name", name)
                    save(ctx, cam)
                    log("joined $name")
                    return mapOf("ok" to true, "name" to name, "id" to cam.optString("id"))
                }
                if (System.currentTimeMillis() >= nextHello) {
                    post(d.topic, LiveCrypto.seal(d.key, hello.put("ts", System.currentTimeMillis())), cache = true)
                    nextHello = System.currentTimeMillis() + 6_000L
                }
                synchronized(lock) { if (result[0] == null) lock.wait(400) }
            }
            return mapOf(
                "ok" to false,
                "msg" to "الكاميرا ما ردّتش. اتأكد إن الكود لسه ظاهر على موبايل الكاميرا، وإن النت شغال هناك."
            )
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
            reader.interrupt()
        }
    }

    /** Readable name advertised for this camera device (never anonymous "FlipGuard" unless set explicitly). */
    fun displayCamName(ctx: Context): String {
        val label = CctvPrefs.camLabel(ctx).trim()
        if (label.isNotEmpty() && !label.equals("FlipGuard", ignoreCase = true)) return label.take(40)
        return deviceName(ctx)
    }

    /** The phone's own name from its settings ("Galaxy Z Fold6 بتاع أحمد"), else a model name. */
    fun deviceName(ctx: Context): String {
        try {
            android.provider.Settings.Global.getString(ctx.contentResolver, "device_name")
                ?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(40) }
        } catch (_: Exception) {
        }
        val m = Build.MODEL ?: ""
        return when {
            m.startsWith("SM-F956") -> "Galaxy Z Fold6"
            m.startsWith("SM-F9") -> "Galaxy Z Fold"
            m.startsWith("SM-F731") -> "Galaxy Z Flip5"
            m.startsWith("SM-F7") -> "Galaxy Z Flip"
            m.startsWith("SM-G975") -> "Galaxy S10+"
            m.startsWith("SM-G973") -> "Galaxy S10"
            m.startsWith("SM-G935") -> "Galaxy S7 edge"
            m.startsWith("SM-S9") -> "Galaxy S"
            m.startsWith("SM-X") || m.startsWith("SM-T") -> "Galaxy Tab ($m)"
            m.isBlank() -> "موبايل"
            else -> m
        }
    }

    private fun post(topic: String, body: String, cache: Boolean): Boolean = try {
        val c = URL("$NTFY/$topic").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        c.setRequestProperty("Content-Type", "text/plain")
        c.setRequestProperty("User-Agent", "FlipGuard")
        if (!cache) c.setRequestProperty("Cache", "no")
        c.outputStream.use { it.write(body.toByteArray(Charsets.US_ASCII)) }
        val ok = c.responseCode in 200..299
        c.disconnect()
        ok
    } catch (_: Exception) {
        false
    }

    // ───────────────────────── saved cameras ─────────────────────────

    private const val PREFS = "flip_watch"
    private const val KEY_LIST = "cameras"
    private const val KEY_REMOVED = "removed_ids"

    /** A live-view link (from the QR, a shared message or the pairing reply) → camera, or null. */
    fun parseLink(text: String?): JSONObject? {
        val s = text?.trim() ?: return null
        val hashAt = s.indexOf('#')
        if (hashAt < 0 || !s.startsWith("https://")) return null
        val params = s.substring(hashAt + 1).split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to Uri.decode(it.substring(i + 1))
        }.toMap()
        val t = params["t"] ?: return null
        val k = params["k"] ?: return null
        if (!t.matches(Regex("^[A-Za-z0-9_-]{8,64}$")) || !k.matches(Regex("^[A-Za-z0-9_-]{40,48}$"))) return null
        val name = (params["n"] ?: "").ifBlank { "FlipGuard" }.take(40)
        return JSONObject()
            .put("id", t)
            .put("name", name)
            .put("url", CctvPrefs.LIVE_VIEWER_URL + "#t=$t&k=$k&n=" + Uri.encode(name))
            .put("added", System.currentTimeMillis())
    }

    fun list(ctx: Context): List<Map<String, Any?>> {
        val arr = load(ctx)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            mapOf(
                "id" to o.optString("id"),
                "name" to o.optString("name"),
                "url" to o.optString("url"),
                "added" to o.optLong("added"),
                "opened" to o.optLong("opened"),
                "lanIp" to o.optString("lanIp", ""),
                "battery" to o.optInt("battery", -1),
                "temp" to o.optDouble("temp", -1.0),
                "charging" to o.optBoolean("charging", false),
                "survOn" to o.optBoolean("survOn", false),
                "torchOn" to o.optBoolean("torchOn", false),
                "frontLens" to o.optBoolean("frontLens", false),
                "quality" to o.optString("quality", ""),
                "lockQuality" to o.optBoolean("lockQuality", false),
                "captureMode" to o.optString("captureMode", "av"),
                "branchId" to o.optString("branchId", ""),
                "geminiReady" to o.optBoolean("geminiReady", false),
                "lastSeen" to o.optLong("lastSeen", 0L)
            )
        }
    }

    private fun friendlyModel(m: String): String = when {
        m.startsWith("SM-F956") -> "Fold6"
        m.startsWith("SM-F731") -> "Flip5"
        m.startsWith("SM-G973") -> "S10"
        m.startsWith("SM-G975") -> "S10+"
        m.startsWith("SM-G935") -> "S7 edge"
        else -> m.take(16)
    }

    /** Automatically imports active owner branches that published live_url so they appear in WatchTab right away. */
    @Synchronized
    fun syncFromBranches(ctx: Context, branches: List<Map<String, Any?>>) {
        val ownTopic = try { CctvPrefs.liveSecrets(ctx).first } catch (_: Exception) { "" }
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val removed = prefs.getStringSet(KEY_REMOVED, emptySet()) ?: emptySet()
        val placeCounts = branches.groupingBy { "${it["place"] ?: ""}".trim() }.eachCount()
        val arr = load(ctx)
        var changed = false
        for (b in branches) {
            val branchId = "${b["id"] ?: ""}".trim()
            val place = "${b["place"] ?: ""}".trim()
            val model = "${b["model"] ?: ""}".trim()
            val st = b["status"] as? Map<*, *> ?: continue
            val live = "${st["live"] ?: ""}".trim()
            if (live.isEmpty()) continue
            val parsed = parseLink(live) ?: continue
            val id = parsed.optString("id")
            if (id.isEmpty() || id == ownTopic || id in removed) continue
            val defaultLabel = if (place.isNotEmpty() && (placeCounts[place] ?: 0) > 1 && model.isNotEmpty()) {
                "$place (${friendlyModel(model)})"
            } else {
                place.ifEmpty { friendlyModel(model).ifEmpty { "FlipGuard" } }
            }.take(40)

            var existing: JSONObject? = null
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("id") == id) {
                    existing = o
                    break
                }
            }
            if (existing == null) {
                parsed.put("name", defaultLabel)
                parsed.put("url", parsed.optString("url").substringBefore("&n=") + "&n=" + Uri.encode(defaultLabel))
                if (branchId.isNotEmpty()) parsed.put("branchId", branchId)
                (st["battery"] as? Number)?.toInt()?.let { parsed.put("battery", it) }
                (st["temp"] as? Number)?.toDouble()?.let { parsed.put("temp", it) }
                (st["charging"] as? Boolean)?.let { parsed.put("charging", it) }
                (st["recording"] as? Boolean)?.let { parsed.put("survOn", it) }
                arr.put(parsed)
                changed = true
            } else {
                if (branchId.isNotEmpty() && existing.optString("branchId") != branchId) {
                    existing.put("branchId", branchId)
                    changed = true
                }
                if (existing.optString("url") != parsed.optString("url")) {
                    // Refresh key if rotated, keeping current display name
                    val keepName = existing.optString("name").ifBlank { defaultLabel }
                    existing.put("url", parsed.optString("url").substringBefore("&n=") + "&n=" + Uri.encode(keepName))
                    changed = true
                }
                if (existing.optString("name").isBlank() || existing.optString("name") == "FlipGuard") {
                    existing.put("name", defaultLabel)
                    changed = true
                }
                (st["battery"] as? Number)?.toInt()?.let { if (existing.optInt("battery", -1) < 0) { existing.put("battery", it); changed = true } }
                (st["temp"] as? Number)?.toDouble()?.let { if (existing.optDouble("temp", -1.0) <= 0) { existing.put("temp", it); changed = true } }
                (st["charging"] as? Boolean)?.let { existing.put("charging", it); changed = true }
                (st["recording"] as? Boolean)?.let { existing.put("survOn", it); changed = true }
            }
        }
        if (changed) store(ctx, arr)
    }

    fun findByBranchId(ctx: Context, branchId: String): String? {
        if (branchId.isBlank()) return null
        val arr = load(ctx)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("branchId") == branchId) return o.optString("id")
        }
        return null
    }

    fun save(ctx: Context, cam: JSONObject) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = cam.optString("id")
        if (id.isNotEmpty()) {
            val rem = (prefs.getStringSet(KEY_REMOVED, emptySet()) ?: emptySet()).toMutableSet()
            if (rem.remove(id)) prefs.edit().putStringSet(KEY_REMOVED, rem).apply()
        }
        val arr = load(ctx)
        val out = JSONArray()
        var replaced = false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") == id) {
                cam.put("added", o.optLong("added", cam.optLong("added")))
                out.put(cam)
                replaced = true
            } else {
                out.put(o)
            }
        }
        if (!replaced) out.put(cam)
        store(ctx, out)
    }

    fun remove(ctx: Context, id: String) {
        if (id.isNotEmpty()) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val rem = (prefs.getStringSet(KEY_REMOVED, emptySet()) ?: emptySet()).toMutableSet()
            rem.add(id)
            prefs.edit().putStringSet(KEY_REMOVED, rem).apply()
        }
        val arr = load(ctx)
        val out = JSONArray()
        for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (it.optString("id") != id) out.put(it) }
        store(ctx, out)
    }

    fun rename(ctx: Context, id: String, name: String) {
        val clean = name.trim().take(40).ifBlank { return }
        val arr = load(ctx)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") == id) {
                o.put("name", clean)
                val url = o.optString("url")
                o.put("url", url.substringBefore("&n=") + "&n=" + Uri.encode(clean))
            }
        }
        store(ctx, arr)
    }

    fun get(ctx: Context, id: String): JSONObject? {
        val arr = load(ctx)
        for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (it.optString("id") == id) return it }
        return null
    }

    fun markOpened(ctx: Context, id: String) {
        val arr = load(ctx)
        for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (it.optString("id") == id) it.put("opened", System.currentTimeMillis()) }
        store(ctx, arr)
    }

    fun saveLanIp(ctx: Context, id: String, ip: String) {
        if (ip.isBlank()) return
        updateDeviceMeta(ctx, id, lanIp = ip)
    }

    @Synchronized
    fun updateDeviceMeta(
        ctx: Context,
        id: String,
        name: String? = null,
        lanIp: String? = null,
        battery: Int? = null,
        temp: Double? = null,
        charging: Boolean? = null,
        survOn: Boolean? = null,
        torchOn: Boolean? = null,
        frontLens: Boolean? = null,
        quality: String? = null,
        lockQuality: Boolean? = null,
        captureMode: String? = null,
        geminiReady: Boolean? = null
    ) {
        val arr = load(ctx)
        var changed = false
        for (i in 0 until arr.length()) {
            arr.getJSONObject(i).let {
                if (it.optString("id") == id) {
                    if (!lanIp.isNullOrBlank() && it.optString("lanIp") != lanIp) {
                        it.put("lanIp", lanIp)
                        changed = true
                    }
                    // Upgrade generic "FlipGuard" name automatically when real model/device name arrives
                    if (!name.isNullOrBlank() && (it.optString("name").isBlank() || it.optString("name") == "FlipGuard")) {
                        it.put("name", name.take(40))
                        val url = it.optString("url")
                        if (url.contains("&n=")) it.put("url", url.substringBefore("&n=") + "&n=" + Uri.encode(name.take(40)))
                        changed = true
                    }
                    if (battery != null && battery >= 0) { it.put("battery", battery); changed = true }
                    if (temp != null && temp > 0) { it.put("temp", temp); changed = true }
                    if (charging != null) { it.put("charging", charging); changed = true }
                    if (survOn != null) { it.put("survOn", survOn); changed = true }
                    if (torchOn != null) { it.put("torchOn", torchOn); changed = true }
                    if (frontLens != null) { it.put("frontLens", frontLens); changed = true }
                    if (!quality.isNullOrBlank()) { it.put("quality", quality); changed = true }
                    if (lockQuality != null) { it.put("lockQuality", lockQuality); changed = true }
                    if (!captureMode.isNullOrBlank()) { it.put("captureMode", captureMode); changed = true }
                    if (geminiReady != null) { it.put("geminiReady", geminiReady); changed = true }
                    it.put("lastSeen", System.currentTimeMillis())
                    changed = true
                }
            }
        }
        if (changed) store(ctx, arr)
    }

    private fun load(ctx: Context): JSONArray = try {
        JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, "[]"))
    } catch (_: Exception) {
        JSONArray()
    }

    private fun store(ctx: Context, arr: JSONArray) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, arr.toString()).apply()
    }
}
