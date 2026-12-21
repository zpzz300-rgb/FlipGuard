package com.flipcover.flip_cover_hub

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Owner + branches over Supabase (text and numbers ONLY: never a photo or a video).
 *
 *  - Owner phone: signs in (Supabase Auth), makes a QR per place, sees every branch's card.
 *  - Branch phone (camera node): scans the QR once (gets its own id + secret), then sends a
 *    heartbeat every minute (battery, charger, heat, recording, free space, last activity),
 *    and can be locked: a black clock screen that opens only with the owner's password.
 *
 * Server side: supabase/phase1.sql (RLS + RPCs). The anon key is public by design: the tables
 * are closed to it, a branch only calls the RPCs and proves itself with its secret.
 */
object CloudLink {
    const val URL_BASE = "https://avsflapajqenqfihgtqw.supabase.co"
    private const val ANON =
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF2c2ZsYXBhanFlbnFmaWhndHF3Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTY5Njc4NzYsImV4cCI6MjExMjU0Mzg3Nn0.3aXBFDey_YbFiHFz6948AymWjib-KUg5ML6Bvji1s8Y"

    /** QR text a branch scans: flipguard://branch?c=<code>&p=<place>. */
    private const val QR_PREFIX = "flipguard://branch?"
    private const val HEARTBEAT_MS = 60_000L
    private const val PREFS = "flip_cloud"

    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var lastBeatMs = 0L

    internal fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal fun nodeId(ctx: Context) = prefs(ctx).getString("node_id", "") ?: ""
    internal fun nodeSecret(ctx: Context) = prefs(ctx).getString("secret", "") ?: ""

    /** The next heartbeat goes out on the next service tick (owner asked "update the status"). */
    fun beatSoon() {
        lastBeatMs = 0L
    }

    class HttpResult(val code: Int, val body: String) {
        val ok get() = code in 200..299
        /** Supabase's message ("كود الربط غلط أو منتهي", "Invalid login credentials" ...). */
        fun message(): String = try {
            val j = JSONObject(body)
            j.optString("message").ifBlank { j.optString("msg") }.ifBlank { j.optString("error_description") }.ifBlank { body.take(120) }
        } catch (_: Exception) {
            body.take(120)
        }
    }

    /** One HTTP call; code -1 = no network. */
    internal fun http(method: String, path: String, body: String?, bearer: String? = null, prefer: String? = null): HttpResult {
        return try {
            val c = URL(URL_BASE + path).openConnection() as HttpURLConnection
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("apikey", ANON)
            c.setRequestProperty("Authorization", "Bearer " + (bearer ?: ANON))
            c.setRequestProperty("Content-Type", "application/json")
            if (prefer != null) c.setRequestProperty("Prefer", prefer)
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            c.disconnect()
            HttpResult(code, text)
        } catch (_: java.io.IOException) {
            HttpResult(-1, "")
        } catch (e: Exception) {
            HttpResult(-2, e.message ?: "")
        }
    }

    private fun fail(r: HttpResult): Map<String, Any?> =
        mapOf("ok" to false, "msg" to if (r.code == -1) "مفيش إنترنت" else r.message())

    // ───────────────────────── state ─────────────────────────

    fun role(ctx: Context): String = prefs(ctx).getString("role", "") ?: ""
    fun isNode(ctx: Context) = role(ctx) == "node" && (prefs(ctx).getString("node_id", "") ?: "").isNotEmpty()
    fun isLocked(ctx: Context) = isNode(ctx) && prefs(ctx).getBoolean("locked", false)

    fun state(ctx: Context): Map<String, Any?> {
        val p = prefs(ctx)
        return mapOf(
            "role" to role(ctx),
            "paired" to isNode(ctx),
            "place" to (p.getString("place", "") ?: ""),
            "locked" to isLocked(ctx),
            "email" to (p.getString("email", "") ?: ""),
            "signedIn" to (p.getString("refresh", "") ?: "").isNotEmpty(),
            "lastBeatMs" to p.getLong("beat_ms", 0L),
            "lastBeatOk" to p.getBoolean("beat_ok", false),
            "lastBeatMsg" to (p.getString("beat_msg", "") ?: ""),
        )
    }

    /** Chooses what this phone is: "owner", "node" or "" (nothing). Leaving a role forgets it. */
    fun setRole(ctx: Context, role: String): Boolean {
        if (isLocked(ctx)) return false
        val ed = prefs(ctx).edit()
        if (role != role(ctx)) {
            listOf("node_id", "secret", "place", "account", "locked", "lock_hash", "lock_salt",
                "email", "access", "refresh", "exp_ms", "beat_ms", "beat_ok", "beat_msg",
                "plan", "plan_at", "plan_applied", "face_seq", "face_sync_ms", "live_sent").forEach { ed.remove(it) }
        }
        ed.putString("role", role).apply()
        return true
    }

    // ───────────────────────── owner ─────────────────────────

    private fun saveSession(ctx: Context, j: JSONObject, email: String? = null) {
        val ed = prefs(ctx).edit()
        ed.putString("access", j.optString("access_token"))
        ed.putString("refresh", j.optString("refresh_token"))
        ed.putLong("exp_ms", System.currentTimeMillis() + j.optLong("expires_in", 3600L) * 1000L)
        if (email != null) ed.putString("email", email)
        ed.putString("role", "owner")
        ed.apply()
    }

    /** New owner account (email confirmation is off on this project) or sign-in to an existing one. */
    fun ownerSignIn(ctx: Context, email: String, pass: String, create: Boolean): Map<String, Any?> {
        val body = JSONObject().put("email", email.trim()).put("password", pass).toString()
        val r = if (create) http("POST", "/auth/v1/signup", body) else http("POST", "/auth/v1/token?grant_type=password", body)
        if (!r.ok) {
            val m = r.message()
            val ar = when {
                r.code == -1 -> "مفيش إنترنت"
                m.contains("Invalid login", true) -> "الإيميل أو الباسورد غلط"
                m.contains("already registered", true) -> "الإيميل ده عليه حساب: اختار «ادخل»"
                m.contains("Password should", true) -> "الباسورد لازم 6 حروف أو أكتر"
                m.contains("Signups not allowed", true) -> "التسجيل مقفول: ادخل بالحساب اللي عندك"
                else -> m
            }
            return mapOf("ok" to false, "msg" to ar)
        }
        val j = JSONObject(r.body)
        if (j.optString("access_token").isEmpty()) return mapOf("ok" to false, "msg" to "الحساب اتعمل بس محتاج تأكيد الإيميل")
        saveSession(ctx, j, email.trim())
        io.execute { pullOwnerProfile(ctx) }
        return mapOf("ok" to true)
    }

    /** Derives a shared AES-256 key identical to ShabhControl's CloudProfile using Supabase user UUID + email. */
    private fun syncKey(userId: String, email: String): javax.crypto.spec.SecretKeySpec {
        val secret = (userId.trim() + "|" + email.trim().lowercase()).toCharArray()
        val salt = "fg_sync_2026".toByteArray(Charsets.UTF_8)
        val spec = PBEKeySpec(secret, salt, 10_000, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
        return javax.crypto.spec.SecretKeySpec(raw, "AES")
    }

    private fun decryptProfile(enc: String, userId: String, email: String): JSONObject? {
        if (!enc.startsWith("v1:")) return null
        val parts = enc.split(':')
        if (parts.size != 3) return null
        val iv = android.util.Base64.decode(parts[1], android.util.Base64.DEFAULT)
        val ct = android.util.Base64.decode(parts[2], android.util.Base64.DEFAULT)
        val c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, syncKey(userId, email), javax.crypto.spec.IvParameterSpec(iv))
        val plain = String(c.doFinal(ct), Charsets.UTF_8)
        return JSONObject(plain)
    }

    /** Pulls Telegram Bot & Gemini Key stored in the Owner's Supabase user_metadata (fg_profile). */
    fun pullOwnerProfile(ctx: Context): Boolean {
        val tok = ownerToken(ctx) ?: return false
        val r = http("GET", "/auth/v1/user", null, tok)
        if (!r.ok) return false
        return try {
            val u = JSONObject(r.body)
            val uid = u.optString("id")
            val em = u.optString("email")
            val meta = u.optJSONObject("user_metadata") ?: return false
            val enc = meta.optString("fg_profile")
            val p = decryptProfile(enc, uid, em) ?: return false
            val cfg = mutableMapOf<String, Any?>()
            p.optString("tgToken").trim().takeIf { it.isNotEmpty() }?.let { cfg["tgToken"] = it }
            p.optString("tgChatId").trim().takeIf { it.isNotEmpty() }?.let { cfg["tgChatId"] = it }
            if (cfg.isNotEmpty()) CctvPrefs.saveConfig(ctx, cfg)
            p.optString("geminiKey").trim().takeIf { it.isNotEmpty() }?.let { GeminiClient.setKey(ctx, it) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun ownerSignOut(ctx: Context) {
        val tok = prefs(ctx).getString("access", null)
        if (tok != null) io.execute { http("POST", "/auth/v1/logout", "{}", tok) }
        prefs(ctx).edit().remove("access").remove("refresh").remove("exp_ms").apply()
    }

    /** A valid owner token (refreshed when about to expire), or null = sign in again. */
    @Synchronized
    private fun ownerToken(ctx: Context): String? {
        val p = prefs(ctx)
        val access = p.getString("access", "") ?: ""
        val refresh = p.getString("refresh", "") ?: ""
        if (refresh.isEmpty()) return null
        if (access.isNotEmpty() && System.currentTimeMillis() < p.getLong("exp_ms", 0L) - 60_000L) return access
        val r = http("POST", "/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh).toString())
        if (!r.ok) {
            // Offline: try the old token; refused: the session is over.
            if (r.code == -1) return access.ifEmpty { null }
            p.edit().remove("access").remove("refresh").apply()
            return null
        }
        saveSession(ctx, JSONObject(r.body))
        return prefs(ctx).getString("access", null)
    }

    private fun needLogin(): Map<String, Any?> = mapOf("ok" to false, "login" to true, "msg" to "سجّل دخول تاني")

    /** QR for a new branch at [place]: {ok, code, qr}. Mode: "safe" (shop defaults) or "copy" (owner phone's config). */
    fun createPairing(ctx: Context, place: String, mode: String = "safe"): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("POST", "/rest/v1/rpc/create_pairing", JSONObject().put("p_place", place.trim().take(40)).toString(), tok)
        if (!r.ok) return fail(r)
        val code = r.body.trim().trim('"')
        val cfgB64 = encodeBranchTemplate(ctx, copyOwner = (mode == "copy"))
        val qr = QR_PREFIX + "c=" + URLEncoder.encode(code, "UTF-8") +
            "&p=" + URLEncoder.encode(place.trim(), "UTF-8") +
            "&cfg=" + cfgB64
        return mapOf("ok" to true, "code" to code, "qr" to qr)
    }

    /** Packs battery, heat, quality, live & schedule settings into a tiny base64url deflated JSON token for the branch QR. */
    fun encodeBranchTemplate(ctx: Context, copyOwner: Boolean): String {
        val j = JSONObject()
        if (copyOwner) {
            val c = CctvPrefs.getConfig(ctx)
            j.put("q", c["quality"] ?: "HD")
                .put("f", (c["fps"] as? Int) ?: 15)
                .put("cm", (c["chunkMinutes"] as? Int) ?: 30)
                .put("ad", (c["autoDimMin"] as? Int) ?: 2)
                .put("so", c["screenOffAfterDim"] != false)
                .put("tg", c["thermalGuard"] != false)
                .put("tl", (c["thermalLimit"] as? Int) ?: 42)
                .put("hs", c["heatScreenOff"] != false)
                .put("lb", c["lowBatteryStop"] != false)
                .put("lp", (c["lowBatteryPct"] as? Int) ?: 15)
                .put("is", c["idleSaver"] ?: "battery")
                .put("im", (c["idleSaverMin"] as? Int) ?: 10)
                .put("np", c["nightPowerSave"] != false)
                .put("oh", c["offHoursMode"] ?: "off")
                .put("se", c["schedulerEnabled"] == true)
                .put("le", true)
                .put("st", c["stampEnabled"] != false)
                .put("po", c["personOnly"] != false)
                .put("ma", c["motionAlert"] != false)
                .put("ap", c["alertPower"] != false)
                .put("ah", c["alertHeat"] != false)
                .put("fs", true)
            (c["tgToken"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { j.put("tt", it) }
            (c["tgChatId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { j.put("tc", it) }
            GeminiClient.key(ctx).trim().takeIf { it.isNotEmpty() }?.let { j.put("gk", it) }
            TurnCreds.exportBundle(ctx)?.let { j.put("tn", it) }
            MyCloudUploader.exportAuthBundle(ctx)?.let { j.put("mc", it) }
            val ws = CctvPrefs.getWindows(ctx)
            val arr = JSONArray()
            ws.forEach { w ->
                arr.put(JSONArray().put(w.id).put(w.startHour).put(w.startMin).put(w.endHour).put(w.endMin).put(if (w.enabled) 1 else 0))
            }
            j.put("w", arr)
        } else {
            j.put("q", "HD").put("f", 15).put("cm", 30)
                .put("ad", 2).put("so", true)
                .put("tg", true).put("tl", 42).put("hs", true)
                .put("lb", true).put("lp", 15)
                .put("is", "battery").put("im", 10).put("np", true).put("oh", "off")
                .put("se", true).put("le", true).put("st", true)
                .put("po", true).put("ma", true).put("ap", true).put("ah", true).put("fs", true)
            val ws = CctvPrefs.defaultCoolingWindows()
            val arr = JSONArray()
            ws.forEach { w ->
                arr.put(JSONArray().put(w.id).put(w.startHour).put(w.startMin).put(w.endHour).put(w.endMin).put(if (w.enabled) 1 else 0))
            }
            j.put("w", arr)
        }
        val raw = j.toString().toByteArray(Charsets.UTF_8)
        val d = Deflater(Deflater.BEST_COMPRESSION, true)
        d.setInput(raw)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return Base64.encodeToString(out.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun decodeTemplateJson(cfgB64: String?): JSONObject? {
        if (cfgB64.isNullOrBlank()) return null
        return try {
            val packed = Base64.decode(cfgB64.trim(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val inf = Inflater(true)
            inf.setInput(packed + 0.toByte())
            val out = ByteArrayOutputStream()
            val buf = ByteArray(2048)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > 64 * 1024) break
            }
            inf.end()
            JSONObject(String(out.toByteArray(), Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /** Applies owner settings from QR [cfgB64] (or safe branch defaults when null) and returns a short Arabic summary. */
    fun applyBranchTemplate(ctx: Context, cfgB64: String?, place: String): String {
        val j = decodeTemplateJson(cfgB64)
        val q = j?.optString("q", "HD")?.ifBlank { "HD" } ?: "HD"
        val fps = j?.optInt("f", 15)?.coerceIn(5, 60) ?: 15
        val chunkMin = j?.optInt("cm", 30)?.coerceIn(5, 120) ?: 30
        val autoDim = j?.optInt("ad", 2)?.coerceIn(0, 30) ?: 2
        val screenOff = j?.optBoolean("so", true) ?: true
        val thermalGuard = j?.optBoolean("tg", true) ?: true
        val thermalLimit = j?.optInt("tl", 42)?.coerceIn(38, 46) ?: 42
        val heatScreenOff = j?.optBoolean("hs", true) ?: true
        val lowBattStop = j?.optBoolean("lb", true) ?: true
        val lowBattPct = j?.optInt("lp", 15)?.coerceIn(5, 50) ?: 15
        val idleSaver = j?.optString("is", "battery")?.takeIf { it in listOf("battery", "always", "off") } ?: "battery"
        val idleSaverMin = j?.optInt("im", 10)?.coerceIn(2, 60) ?: 10
        val nightPsm = j?.optBoolean("np", true) ?: true
        val offHours = j?.optString("oh", "off")?.takeIf { it == "off" || it == "watch" } ?: "off"
        val schedOn = j?.optBoolean("se", true) ?: true
        val liveOn = j?.optBoolean("le", true) ?: true

        val cfg = mutableMapOf<String, Any?>(
            "quality" to q,
            "fps" to fps,
            "chunkMinutes" to chunkMin,
            "autoDimMin" to autoDim,
            "screenOffAfterDim" to screenOff,
            "thermalGuard" to thermalGuard,
            "thermalLimit" to thermalLimit,
            "heatScreenOff" to heatScreenOff,
            "lowBatteryStop" to lowBattStop,
            "lowBatteryPct" to lowBattPct,
            "idleSaver" to idleSaver,
            "idleSaverMin" to idleSaverMin,
            "nightPowerSave" to nightPsm,
            "offHoursMode" to offHours,
            "schedulerEnabled" to schedOn,
            "liveEnabled" to liveOn,
            "stampEnabled" to (j?.optBoolean("st", true) ?: true),
            "personOnly" to (j?.optBoolean("po", true) ?: true),
            "motionAlert" to (j?.optBoolean("ma", true) ?: true),
            "alertPower" to (j?.optBoolean("ap", true) ?: true),
            "alertHeat" to (j?.optBoolean("ah", true) ?: true),
            "faceShots" to (j?.optBoolean("fs", true) ?: true)
        )
        if (place.isNotBlank()) cfg["camLabel"] = place.take(40)
        j?.optString("gk")?.trim()?.takeIf { it.isNotEmpty() }?.let { GeminiClient.setKey(ctx, it) }
        j?.optJSONObject("tn")?.let { try { TurnCreds.importBundle(ctx, it) } catch (_: Exception) {} }
        j?.optJSONObject("mc")?.let { try { MyCloudUploader.importAuthBundle(ctx, it) } catch (_: Exception) {} }

        val windows = ArrayList<CctvScheduleWindow>()
        val wArr = j?.optJSONArray("w")
        if (wArr != null) {
            for (i in 0 until wArr.length()) {
                val item = wArr.optJSONArray(i) ?: continue
                if (item.length() < 6) continue
                windows += CctvScheduleWindow(
                    id = item.optInt(0, i + 1),
                    startHour = item.optInt(1, 12),
                    startMin = item.optInt(2, 0),
                    endHour = item.optInt(3, 15),
                    endMin = item.optInt(4, 0),
                    enabled = item.optInt(5, 1) == 1
                )
            }
        }
        val finalWindows = if (windows.isNotEmpty()) windows else CctvPrefs.defaultCoolingWindows()
        try {
            CctvPrefs.saveWindows(ctx, finalWindows)
            CctvPrefs.saveConfig(ctx, cfg)
            CctvPrefs.rescheduleAllAlarms(ctx)
        } catch (_: Exception) {
        }
        val qLabel = when (q) { "FHD" -> "1080p"; "SD" -> "480p"; else -> "720p HD" }
        return "$qLabel • ${fps}fps • تبريد $thermalLimit°C • بطارية $lowBattPct% • ${finalWindows.count { it.enabled }} فترات جدول • بث مباشر"
    }

    /** All branches with their latest status: {ok, list:[{id, place, model, created, status:{...}|null}], now}. */
    fun branches(ctx: Context): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("GET", "/rest/v1/nodes?select=id,place_name,device_model,created_at,node_status(*)&order=created_at.asc", null, tok)
        if (!r.ok) return fail(r)
        val arr = JSONArray(r.body)
        val list = ArrayList<Map<String, Any?>>()
        for (i in 0 until arr.length()) {
            val n = arr.getJSONObject(i)
            // One-to-one embed: an object (or null); older PostgREST gives a one-item array.
            val st = n.optJSONObject("node_status") ?: n.optJSONArray("node_status")?.optJSONObject(0)
            list += mapOf(
                "id" to n.optString("id"),
                "place" to n.optString("place_name"),
                "model" to n.optString("device_model"),
                "created" to n.optString("created_at"),
                "status" to st?.let {
                    mapOf(
                        "battery" to (if (it.isNull("battery")) null else it.optInt("battery")),
                        "charging" to (if (it.isNull("charging")) null else it.optBoolean("charging")),
                        "temp" to (if (it.isNull("temp_c")) null else it.optDouble("temp_c")),
                        "recording" to (if (it.isNull("recording")) null else it.optBoolean("recording")),
                        "freeMb" to (if (it.isNull("free_mb")) null else it.optInt("free_mb")),
                        "activity" to it.optString("last_activity"),
                        "activityAt" to it.optString("last_activity_at"),
                        "version" to it.optString("app_version"),
                        "updated" to it.optString("updated_at"),
                        "live" to (if (it.isNull("live_url")) "" else it.optString("live_url")),
                    )
                }
            )
        }
        // Sync active branches with live links straight into WatchTab so no device is missing.
        try { PairingManager.syncFromBranches(ctx, list) } catch (_: Throwable) {}
        // The server's clock, so the "silent for N minutes" check doesn't depend on this phone's clock.
        return mapOf("ok" to true, "list" to list)
    }

    /** Renames a branch in Supabase AND updates its phone label / WatchTab entry on LAN if reachable. */
    fun renameBranch(ctx: Context, id: String, newPlace: String): Map<String, Any?> {
        val clean = newPlace.trim().take(40)
        if (clean.isEmpty()) return mapOf("ok" to false, "msg" to "اكتب الاسم الجديد")
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("PATCH", "/rest/v1/nodes?id=eq." + URLEncoder.encode(id, "UTF-8"),
            JSONObject().put("place_name", clean).toString(), tok)
        if (!r.ok) return fail(r)
        val watchId = PairingManager.findByBranchId(ctx, id)
        if (watchId != null) {
            PairingManager.rename(ctx, watchId, clean)
            io.execute {
                try {
                    val b64 = android.util.Base64.encodeToString(clean.toByteArray(Charsets.UTF_8), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
                    RemoteLanHub.runOneTap(ctx, watchId, "rmt:rename:$b64", 4500L)
                } catch (_: Throwable) {}
            }
        }
        return mapOf("ok" to true, "place" to clean)
    }

    fun removeBranch(ctx: Context, id: String): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("DELETE", "/rest/v1/nodes?id=eq." + URLEncoder.encode(id, "UTF-8"), null, tok)
        return if (r.ok) mapOf("ok" to true) else fail(r)
    }

    /** Owner → branch order (snap, clip, rec_on, rec_off, siren, siren_off, status, preset): {ok, id}. */
    fun sendCommand(ctx: Context, node: String, cmd: String, arg: String): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("POST", "/rest/v1/rpc/send_command",
            JSONObject().put("p_node", node).put("p_cmd", cmd).put("p_arg", arg).toString(), tok)
        return if (r.ok) mapOf("ok" to true, "id" to (r.body.trim().toLongOrNull() ?: 0L)) else fail(r)
    }

    /** The branch's last 8 orders with their results: {ok, list:[{id, cmd, arg, status, result, at, doneAt}]}. */
    fun commands(ctx: Context, node: String): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("GET", "/rest/v1/node_commands?select=id,cmd,arg,status,result,created_at,done_at&node_id=eq." +
            URLEncoder.encode(node, "UTF-8") + "&order=id.desc&limit=8", null, tok)
        if (!r.ok) return fail(r)
        val arr = JSONArray(r.body)
        val list = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            mapOf(
                "id" to o.optLong("id"), "cmd" to o.optString("cmd"), "arg" to o.optString("arg"),
                "status" to o.optString("status"), "result" to (if (o.isNull("result")) "" else o.optString("result")),
                "at" to o.optString("created_at"), "doneAt" to (if (o.isNull("done_at")) "" else o.optString("done_at")),
            )
        }
        return mapOf("ok" to true, "list" to list)
    }

    /** The branch's open/close plan as JSON text ({"on":..,"items":[{"t":"09:00","p":"open"}]}), "" = none yet. */
    fun schedule(ctx: Context, node: String): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("GET", "/rest/v1/node_schedules?select=plan&node_id=eq." + URLEncoder.encode(node, "UTF-8"), null, tok)
        if (!r.ok) return fail(r)
        val o = JSONArray(r.body).optJSONObject(0)
        return mapOf("ok" to true, "plan" to (o?.optJSONObject("plan")?.toString() ?: ""))
    }

    fun setSchedule(ctx: Context, node: String, planJson: String): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val plan = try { JSONObject(planJson) } catch (_: Exception) { return mapOf("ok" to false, "msg" to "الجدول مش مظبوط") }
        val r = http("POST", "/rest/v1/rpc/set_schedule", JSONObject().put("p_node", node).put("p_plan", plan).toString(), tok)
        return if (r.ok) mapOf("ok" to true) else fail(r)
    }

    fun setLockPassword(ctx: Context, pass: String): Map<String, Any?> {
        val tok = ownerToken(ctx) ?: return needLogin()
        val r = http("POST", "/rest/v1/rpc/set_lock_password", JSONObject().put("p_pass", pass).toString(), tok)
        return if (r.ok) mapOf("ok" to true) else fail(r)
    }

    // ───────────────────────── branch (camera node) ─────────────────────────

    /** "flipguard://branch?c=CODE&p=PLACE[&cfg=...]" → (code, place, cfg), else null. */
    fun parseQrFull(text: String?): Triple<String, String, String?>? {
        val t = text?.trim() ?: return null
        if (!t.startsWith(QR_PREFIX)) return null
        val q = t.removePrefix(QR_PREFIX).split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to URLDecoder.decode(it.substring(i + 1), "UTF-8")
        }.toMap()
        val code = q["c"]?.trim().orEmpty()
        return if (code.isEmpty()) null else Triple(code, q["p"].orEmpty(), q["cfg"])
    }

    /** "flipguard://branch?c=CODE&p=PLACE" → (code, place), else null. */
    fun parseQr(text: String?): Pair<String, String>? {
        val t = parseQrFull(text) ?: return null
        return t.first to t.second
    }

    /** Links this phone as a branch with a code (or full flipguard://branch QR) and applies owner settings automatically. */
    fun pairNode(ctx: Context, codeOrQr: String, cfgB64: String? = null): Map<String, Any?> {
        if (isLocked(ctx)) return mapOf("ok" to false, "msg" to "الجهاز مقفول")
        val parsed = parseQrFull(codeOrQr)
        val code = (parsed?.first ?: codeOrQr).trim()
        val effectiveCfg = cfgB64 ?: parsed?.third
        val r = http("POST", "/rest/v1/rpc/pair_node",
            JSONObject().put("p_code", code).put("p_model", Build.MODEL ?: "").toString())
        if (!r.ok) return fail(r)
        val arr = try { JSONArray(r.body) } catch (_: Exception) { JSONArray() }
        val o = arr.optJSONObject(0) ?: return mapOf("ok" to false, "msg" to "رد غريب من السيرفر")
        val place = o.optString("place")
        prefs(ctx).edit()
            .putString("role", "node")
            .putString("node_id", o.optString("node_id"))
            .putString("secret", o.optString("secret"))
            .putString("place", place)
            .putString("account", o.optString("account"))
            .putBoolean("auto_configured", true)
            .remove("plan").remove("plan_at").remove("plan_applied").remove("face_seq").remove("face_sync_ms").remove("live_sent")
            .apply()
        val summary = applyBranchTemplate(ctx, effectiveCfg, place)
        // If QR template carried encrypted/encoded telegram or gemini settings, apply them cleanly.
        val rawCfg = decodeTemplateJson(effectiveCfg)
        rawCfg?.let { j ->
            val extra = mutableMapOf<String, Any?>()
            j.optString("tt").trim().takeIf { it.isNotEmpty() }?.let { extra["tgToken"] = it }
            j.optString("tc").trim().takeIf { it.isNotEmpty() }?.let { extra["tgChatId"] = it }
            if (extra.isNotEmpty()) CctvPrefs.saveConfig(ctx, extra)
            j.optString("gk").trim().takeIf { it.isNotEmpty() }?.let { GeminiClient.setKey(ctx, it) }
        }
        lastBeatMs = 0L
        return mapOf("ok" to true, "place" to place, "autoConfigured" to true, "summary" to summary)
    }

    /** Leaves the owner's account (only while unlocked). */
    fun unpair(ctx: Context): Boolean = setRole(ctx, "")

    /**
     * Called by the camera service every ~15 s: sends a heartbeat at most once a minute,
     * on its own thread. [recording]/[activity] describe what the service is doing.
     */
    fun maybeHeartbeat(ctx: Context, recording: Boolean, activity: String, activityAtMs: Long) {
        if (!isNode(ctx)) return
        val now = System.currentTimeMillis()
        if (now - lastBeatMs < HEARTBEAT_MS - 2_000L) return
        lastBeatMs = now
        val app = ctx.applicationContext
        io.execute { heartbeat(app, recording, activity, activityAtMs) }
    }

    private fun heartbeat(ctx: Context, recording: Boolean, activity: String, activityAtMs: Long) {
        val p = prefs(ctx)
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batt = try { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } catch (_: Exception) { -1 }
        val tenths = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val freeMb = try { (StatFs(Environment.getDataDirectory().path).availableBytes / 1_048_576L).toInt() } catch (_: Exception) { -1 }
        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        val body = JSONObject()
            .put("p_node", p.getString("node_id", ""))
            .put("p_secret", p.getString("secret", ""))
            .put("p_battery", batt)
            .put("p_charging", PowerState.plugged(ctx))
            .put("p_temp", tenths / 10.0)
            .put("p_recording", recording)
            .put("p_free_mb", freeMb)
            .put("p_activity", activity.take(200))
            .put("p_activity_at", if (activityAtMs > 0L) iso(activityAtMs) else JSONObject.NULL)
            .put("p_ver", ver)
            .toString()
        val r = http("POST", "/rest/v1/rpc/node_heartbeat", body)
        // The live-view link (when live view is on), so the owner's phone/PC can open this camera.
        if (r.ok) {
            val live = try { if (CctvPrefs.liveEnabled(ctx)) CctvPrefs.liveUrl(ctx) else "" } catch (_: Exception) { "" }
            if (live != (p.getString("live_sent", null) ?: "\u0000")) {
                val lr = http("POST", "/rest/v1/rpc/node_set_live", JSONObject()
                    .put("p_node", p.getString("node_id", "")).put("p_secret", p.getString("secret", ""))
                    .put("p_url", live).toString())
                if (lr.ok) p.edit().putString("live_sent", live).apply()
            }
        }
        p.edit()
            .putLong("beat_ms", System.currentTimeMillis())
            .putBoolean("beat_ok", r.ok)
            .putString("beat_msg", if (r.ok) "" else if (r.code == -1) "مفيش إنترنت" else r.message())
            .apply()
    }

    private fun iso(ms: Long): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.US)
        return f.format(java.util.Date(ms))
    }

    // ───────────────────────── branch lock ─────────────────────────

    private fun pbkdf2(pass: String, salt: ByteArray): String {
        val spec = PBEKeySpec(pass.toCharArray(), salt, 20_000, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return key.joinToString("") { "%02x".format(it) }
    }

    /**
     * Checks the owner's password: online with the server (and then remembered here, hashed,
     * so the shop's internet being down doesn't keep the phone locked); offline with that copy.
     * Returns {ok} or {ok:false, msg}.
     */
    fun checkOwnerPassword(ctx: Context, pass: String): Map<String, Any?> {
        val p = prefs(ctx)
        val body = JSONObject().put("p_node", p.getString("node_id", "")).put("p_secret", p.getString("secret", "")).put("p_pass", pass).toString()
        val r = http("POST", "/rest/v1/rpc/verify_lock", body)
        if (r.ok) {
            val good = r.body.trim() == "true"
            if (!good) return mapOf("ok" to false, "msg" to "الباسورد غلط (أو المالك لسه ما حطش باسورد القفل)")
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            p.edit().putString("lock_salt", salt.joinToString("") { "%02x".format(it) }).putString("lock_hash", pbkdf2(pass, salt)).apply()
            return mapOf("ok" to true)
        }
        if (r.code != -1) return fail(r)
        val saltHex = p.getString("lock_salt", "") ?: ""
        val hash = p.getString("lock_hash", "") ?: ""
        if (saltHex.isEmpty() || hash.isEmpty()) return mapOf("ok" to false, "msg" to "مفيش إنترنت، ولسه الباسورد ما اتجربش هنا قبل كده")
        val salt = ByteArray(saltHex.length / 2) { saltHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return if (MessageDigest.isEqual(pbkdf2(pass, salt).toByteArray(), hash.toByteArray())) mapOf("ok" to true)
        else mapOf("ok" to false, "msg" to "الباسورد غلط")
    }

    /** Turns the lock on (needs the owner's password once, so it can always be opened) or off. */
    fun setLocked(ctx: Context, on: Boolean, pass: String): Map<String, Any?> {
        if (!isNode(ctx)) return mapOf("ok" to false, "msg" to "الموبايل ده مش مربوط كفرع")
        val c = checkOwnerPassword(ctx, pass)
        if (c["ok"] != true) return c
        prefs(ctx).edit().putBoolean("locked", on).apply()
        return mapOf("ok" to true)
    }
}
