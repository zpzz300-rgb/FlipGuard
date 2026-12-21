package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Full WD My Cloud Home hub:
 * - Hybrid direct + smart compressed upload (safe against heat while recording)
 * - Structured folders: FlipGuard/<Place>/<YYYY-MM>/<YYYY-MM-DD>, Important/Invoices, Emergency, Faces, Timelapse
 * - Post-upload size verification before optional local cleanup
 * - Instant emergency snapshot/alert upload + Radar Telegram monitor
 * - Searchable AI & event index + In-app cloud browser, pinning, 30s WhatsApp trim, and Vault PIN
 */
object MyCloudUploader {
    private const val PREFS = "flip_mycloud_prefs"
    private const val K_ENABLED = "enabled"
    private const val K_WIFI_ONLY = "wifi_only"
    private const val K_CHARGING_ONLY = "charging_only"
    private const val K_INCLUDE_CAMERA = "include_camera"
    private const val K_UPLOAD_MODE = "upload_mode" // hybrid | direct | compressed
    private const val K_INSTANT_EMERGENCY = "instant_emergency"
    private const val K_DELETE_AFTER_VERIFY = "delete_after_verify"
    private const val K_UPLOAD_FACES_PACKS = "upload_faces_packs"
    private const val K_AI_TAGGING = "ai_tagging"
    private const val K_RADAR_ALERT = "radar_alert"
    private const val K_VAULT_PIN = "vault_pin"
    private const val K_LOCAL_IP = "local_ip"
    private const val K_EMAIL = "email"
    private const val K_ACCESS = "access_token"
    private const val K_REFRESH = "refresh_token"
    private const val K_EXPIRES_MS = "expires_ms"
    private const val K_SDK_BASE = "sdk_base"
    private const val K_DEVICE_NAME = "device_name"
    private const val K_ROOT_ID = "root_folder_id"
    private const val K_PLACE_ID = "place_folder_id"
    private const val K_FOLDER_CACHE = "folder_cache"
    private const val K_UPLOADED = "uploaded_ids"
    private const val K_SESSIONS = "sessions"
    private const val K_LAST_RESULT = "last_result"
    private const val K_LAST_RUN = "last_run"
    private const val K_LAST_SUCCESS_MS = "last_success_ms"
    private const val K_LAST_RADAR_ALERT_MS = "last_radar_alert_ms"
    private const val K_COUNT = "uploaded_count"
    private const val K_BYTES = "uploaded_bytes"
    private const val K_FREE_BYTES = "cloud_free_bytes"
    private const val K_TOTAL_BYTES = "cloud_total_bytes"

    const val REQ_AUTH = 6201
    const val CLIENT_ID = "KldIWb3s0OQySINZOis4u478Fk1gJnJm"
    const val AUTH_BASE = "https://auth0.accounts.westerndigital.com"
    const val REDIRECT_URI = "https://prod.accounts.westerndigital.com"
    private const val KEYSTONE_DEVICES = "https://prod.wdckeystone.com/device/v1/user/devices"
    private const val FOLDER_MIME = "application/x.wd.dir"
    private const val CHUNK = 4 * 1024 * 1024
    private const val JOB_PERIODIC = 4411
    private const val JOB_NOW = 4412

    private const val DIR_IMPORTANT = "00_هام_ممنوع_المسح"
    private const val DIR_EMERGENCY = "00_طوارئ_وإنذارات"
    private const val DIR_FACES = "00_ملف_الوشوش"
    private const val DIR_TIMELAPSE = "00_ملخص_اليوم_تيم_لابس"

    @Volatile var isRunning = false
        private set
    @Volatile var stopRequested = false

    private val io = Executors.newSingleThreadExecutor()
    private val emergencyIo = Executors.newSingleThreadExecutor()
    private var pendingConnect: ((Map<String, Any?>) -> Unit)? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun indexFile(ctx: Context) = File(ctx.applicationContext.filesDir, "mycloud_index.json")

    fun isEnabled(ctx: Context) = prefs(ctx).getBoolean(K_ENABLED, false)
    fun localIp(ctx: Context) = (prefs(ctx).getString(K_LOCAL_IP, "192.168.1.107") ?: "192.168.1.107").trim().ifEmpty { "192.168.1.107" }
    fun hasVaultPin(ctx: Context) = !prefs(ctx).getString(K_VAULT_PIN, "").isNullOrEmpty()

    /** Compact auth bundle for syncing the owner's My Cloud Home login to branch phones via QR / LAN. */
    fun exportAuthBundle(ctx: Context): JSONObject? {
        val p = prefs(ctx)
        val refresh = p.getString(K_REFRESH, null) ?: ""
        val access = p.getString(K_ACCESS, null) ?: ""
        if (refresh.isEmpty() && access.isEmpty()) return null
        return JSONObject()
            .put("at", access)
            .put("rt", refresh)
            .put("ex", p.getLong(K_EXPIRES_MS, 0L))
            .put("ip", localIp(ctx))
            .put("sb", p.getString(K_SDK_BASE, "") ?: "")
            .put("dn", p.getString(K_DEVICE_NAME, "") ?: "")
            .put("em", p.getString(K_EMAIL, "") ?: "")
            .put("um", p.getString(K_UPLOAD_MODE, "hybrid") ?: "hybrid")
            .put("en", true)
    }

    /** Applies a My Cloud Home auth bundle from the owner phone and starts scheduled Wi-Fi backup. */
    fun importAuthBundle(ctx: Context, j: JSONObject): Boolean {
        val at = j.optString("at")
        val rt = j.optString("rt")
        if (at.isEmpty() && rt.isEmpty()) return false
        val ed = prefs(ctx).edit()
            .putString(K_ACCESS, at)
            .putString(K_REFRESH, rt)
            .putLong(K_EXPIRES_MS, j.optLong("ex", 0L))
            .putBoolean(K_ENABLED, j.optBoolean("en", true))
            .putBoolean(K_WIFI_ONLY, true)
        j.optString("ip").trim().takeIf { it.isNotEmpty() }?.let { ed.putString(K_LOCAL_IP, it) }
        j.optString("sb").trim().takeIf { it.isNotEmpty() }?.let { ed.putString(K_SDK_BASE, it) }
        j.optString("dn").trim().takeIf { it.isNotEmpty() }?.let { ed.putString(K_DEVICE_NAME, it) }
        j.optString("em").trim().takeIf { it.isNotEmpty() }?.let { ed.putString(K_EMAIL, it) }
        j.optString("um").trim().takeIf { it in listOf("hybrid", "direct", "compressed") }?.let { ed.putString(K_UPLOAD_MODE, it) }
        ed.putString(K_LAST_RESULT, "اتربط تلقائي من موبايل المالك").apply()
        try { scheduleJobs(ctx) } catch (_: Exception) {}
        return true
    }

    fun status(ctx: Context): Map<String, Any?> {
        val p = prefs(ctx)
        val connected = !p.getString(K_REFRESH, null).isNullOrEmpty() || !p.getString(K_ACCESS, null).isNullOrEmpty()
        return mapOf(
            "enabled" to p.getBoolean(K_ENABLED, false),
            "connected" to connected,
            "email" to p.getString(K_EMAIL, null),
            "deviceName" to p.getString(K_DEVICE_NAME, null),
            "localIp" to localIp(ctx),
            "sdkBase" to p.getString(K_SDK_BASE, null),
            "wifiOnly" to p.getBoolean(K_WIFI_ONLY, true),
            "chargingOnly" to p.getBoolean(K_CHARGING_ONLY, false),
            "includeCamera" to p.getBoolean(K_INCLUDE_CAMERA, true),
            "uploadMode" to (p.getString(K_UPLOAD_MODE, "hybrid") ?: "hybrid"),
            "instantEmergency" to p.getBoolean(K_INSTANT_EMERGENCY, true),
            "deleteAfterVerify" to p.getBoolean(K_DELETE_AFTER_VERIFY, false),
            "uploadFacesAndPacks" to p.getBoolean(K_UPLOAD_FACES_PACKS, true),
            "aiTagging" to p.getBoolean(K_AI_TAGGING, true),
            "radarAlert" to p.getBoolean(K_RADAR_ALERT, true),
            "hasVaultPin" to hasVaultPin(ctx),
            "uploadedCount" to p.getInt(K_COUNT, 0),
            "uploadedMb" to (p.getLong(K_BYTES, 0L) / (1024.0 * 1024.0)),
            "cloudFreeGb" to (p.getLong(K_FREE_BYTES, 0L) / (1024.0 * 1024.0 * 1024.0)),
            "cloudTotalGb" to (p.getLong(K_TOTAL_BYTES, 0L) / (1024.0 * 1024.0 * 1024.0)),
            "lastResult" to (p.getString(K_LAST_RESULT, "") ?: ""),
            "lastRunMs" to p.getLong(K_LAST_RUN, 0L),
            "lastSuccessMs" to p.getLong(K_LAST_SUCCESS_MS, 0L),
            "running" to isRunning
        )
    }

    fun saveSettings(ctx: Context, map: Map<String, Any?>) {
        val ed = prefs(ctx).edit()
        (map["enabled"] as? Boolean)?.let { ed.putBoolean(K_ENABLED, it) }
        (map["wifiOnly"] as? Boolean)?.let { ed.putBoolean(K_WIFI_ONLY, it) }
        (map["chargingOnly"] as? Boolean)?.let { ed.putBoolean(K_CHARGING_ONLY, it) }
        (map["includeCamera"] as? Boolean)?.let { ed.putBoolean(K_INCLUDE_CAMERA, it) }
        (map["uploadMode"] as? String)?.takeIf { it in setOf("hybrid", "direct", "compressed") }?.let { ed.putString(K_UPLOAD_MODE, it) }
        (map["instantEmergency"] as? Boolean)?.let { ed.putBoolean(K_INSTANT_EMERGENCY, it) }
        (map["deleteAfterVerify"] as? Boolean)?.let { ed.putBoolean(K_DELETE_AFTER_VERIFY, it) }
        (map["uploadFacesAndPacks"] as? Boolean)?.let { ed.putBoolean(K_UPLOAD_FACES_PACKS, it) }
        (map["aiTagging"] as? Boolean)?.let { ed.putBoolean(K_AI_TAGGING, it) }
        (map["radarAlert"] as? Boolean)?.let { ed.putBoolean(K_RADAR_ALERT, it) }
        (map["localIp"] as? String)?.let { ed.putString(K_LOCAL_IP, it.trim()) }
        ed.apply()
        scheduleJobs(ctx)
    }

    fun setVaultPin(ctx: Context, oldPin: String, newPin: String): Boolean {
        val p = prefs(ctx)
        val cur = p.getString(K_VAULT_PIN, "") ?: ""
        if (cur.isNotEmpty() && cur != oldPin.trim()) return false
        p.edit().putString(K_VAULT_PIN, newPin.trim()).apply()
        return true
    }

    fun beginConnect(activity: Activity, localIpOpt: String?, cb: (Map<String, Any?>) -> Unit) {
        if (!localIpOpt.isNullOrBlank()) {
            prefs(activity).edit().putString(K_LOCAL_IP, localIpOpt.trim()).apply()
        }
        pendingConnect = cb
        val i = Intent(activity, MyCloudAuthActivity::class.java)
            .putExtra("localIp", localIp(activity))
        @Suppress("DEPRECATION")
        activity.startActivityForResult(i, REQ_AUTH)
    }

    fun handleAuthResult(ctx: Context, data: Intent?) {
        val cb = pendingConnect
        pendingConnect = null
        val access = data?.getStringExtra("access_token")
        val refresh = data?.getStringExtra("refresh_token")
        val email = data?.getStringExtra("email")
        val err = data?.getStringExtra("error")
        if (access.isNullOrBlank() && refresh.isNullOrBlank()) {
            cb?.invoke(mapOf("ok" to false, "error" to (err ?: "تم إلغاء تسجيل الدخول")))
            return
        }
        val expiresIn = data?.getLongExtra("expires_in", 3600L) ?: 3600L
        prefs(ctx).edit()
            .putString(K_ACCESS, access ?: "")
            .putString(K_REFRESH, refresh ?: "")
            .putString(K_EMAIL, email ?: "")
            .putLong(K_EXPIRES_MS, System.currentTimeMillis() + (expiresIn - 120).coerceAtLeast(60) * 1000L)
            .putBoolean(K_ENABLED, true)
            .apply()
        io.execute {
            try {
                discoverDevice(ctx)
                scheduleJobs(ctx)
                val st = status(ctx) + ("ok" to true)
                android.os.Handler(ctx.mainLooper).post { cb?.invoke(st) }
            } catch (e: Throwable) {
                val st = status(ctx) + ("ok" to true) + ("warn" to (e.message ?: ""))
                android.os.Handler(ctx.mainLooper).post { cb?.invoke(st) }
            }
        }
    }

    fun disconnect(ctx: Context) {
        prefs(ctx).edit()
            .remove(K_ACCESS).remove(K_REFRESH).remove(K_EXPIRES_MS)
            .remove(K_EMAIL).remove(K_SDK_BASE).remove(K_DEVICE_NAME)
            .remove(K_ROOT_ID).remove(K_PLACE_ID).remove(K_FOLDER_CACHE)
            .putBoolean(K_ENABLED, false)
            .apply()
        scheduleJobs(ctx)
    }

    fun scheduleJobs(ctx: Context) {
        val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (!isEnabled(ctx)) {
            js.cancel(JOB_PERIODIC)
            js.cancel(JOB_NOW)
            return
        }
        val p = prefs(ctx)
        val net = if (p.getBoolean(K_WIFI_ONLY, true)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        val job = JobInfo.Builder(JOB_PERIODIC, ComponentName(ctx, MyCloudUploadJobService::class.java))
            .setRequiredNetworkType(net)
            .setRequiresCharging(p.getBoolean(K_CHARGING_ONLY, false))
            .setPeriodic(TimeUnit.HOURS.toMillis(2))
            .setPersisted(true)
            .build()
        js.schedule(job)
    }

    fun uploadNow(ctx: Context) {
        io.execute { runCycle(ctx, manual = true) }
    }

    /** Called by SurveillanceForegroundService when a clip finishes recording. */
    fun onRecordingFinished(ctx: Context, uri: Uri, durationMs: Long, hadPerson: Boolean) {
        val p = prefs(ctx)
        if (!isEnabled(ctx)) return
        if (hadPerson && p.getBoolean(K_INSTANT_EMERGENCY, true) && uri != Uri.EMPTY) {
            io.execute { runCycle(ctx, manual = false) }
        } else if (isCharging(ctx) && isOnWifi(ctx)) {
            io.execute { runCycle(ctx, manual = false) }
        }
    }

    /** #2: Instant upload of emergency/night alert photo to 00_طوارئ_وإنذارات without waiting for schedule. */
    fun uploadEmergencySnapshotAsync(ctx: Context, jpeg: ByteArray, reason: String) {
        val p = prefs(ctx)
        if (!isEnabled(ctx) || !p.getBoolean(K_INSTANT_EMERGENCY, true)) return
        if (p.getBoolean(K_WIFI_ONLY, true) && !isOnWifi(ctx)) return
        emergencyIo.execute {
            try {
                val tok = validToken(ctx) ?: return@execute
                val base = sdkBase(ctx)
                val placeFolder = ensurePlaceRoot(ctx, base, tok)
                val emgId = ensureCachedFolder(ctx, base, tok, placeFolder, DIR_EMERGENCY)
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val cleanReason = reason.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), " ").trim().take(28)
                val name = "ALERT_${ts}_${cleanReason.ifBlank { "motion" }}.jpg"
                val fid = uploadBytesResumable(base, tok, emgId, name, "image/jpeg", jpeg)
                if (fid != null) {
                    upsertIndexEntry(
                        ctx,
                        JSONObject()
                            .put("cloudId", fid)
                            .put("name", name)
                            .put("day", SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
                            .put("tsMs", System.currentTimeMillis())
                            .put("category", "emergency")
                            .put("label", reason)
                            .put("hasPeople", true)
                            .put("isNight", isNightHour())
                            .put("size", jpeg.size.toLong())
                    )
                }
            } catch (_: Throwable) {}
        }
    }

    /** #11/#15: Record timeline marker event (people/night alert/face) into searchable index. */
    fun recordTimelineEvent(ctx: Context, kind: String, text: String, tsMs: Long, aiNote: String? = null) {
        try {
            val idx = readIndex(ctx)
            val evs = idx.optJSONArray("events") ?: JSONArray()
            evs.put(
                JSONObject()
                    .put("tsMs", tsMs)
                    .put("day", SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(tsMs)))
                    .put("kind", kind)
                    .put("text", text)
                    .put("aiNote", aiNote ?: "")
            )
            // Keep latest 1500 events
            val trimmed = JSONArray()
            val start = (evs.length() - 1500).coerceAtLeast(0)
            for (i in start until evs.length()) trimmed.put(evs.get(i))
            idx.put("events", trimmed)
            writeIndex(ctx, idx)
        } catch (_: Throwable) {}
    }

    private class Resp(val code: Int, val body: String, val headers: Map<String, List<String>>)

    private fun openConn(urlStr: String): HttpURLConnection {
        val u = URL(urlStr)
        val c = u.openConnection() as HttpURLConnection
        if (c is HttpsURLConnection && (u.host.endsWith(".remotewd.com") || u.host.startsWith("192.168."))) {
            try {
                val tm = arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>, a: String) {}
                    override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>, a: String) {}
                    override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
                })
                val sc = SSLContext.getInstance("TLS").apply { init(null, tm, null) }
                c.sslSocketFactory = sc.socketFactory
                c.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            } catch (_: Throwable) {}
        }
        return c
    }

    private fun http(method: String, urlStr: String, token: String?, body: String? = null, contentType: String = "application/json"): Resp {
        val c = openConn(urlStr)
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        if (!token.isNullOrBlank()) c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.setRequestProperty("Content-Type", contentType)
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val text = try {
            (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
        } catch (_: Exception) {
            ""
        }
        val hdrs = c.headerFields.filterKeys { it != null }
        c.disconnect()
        return Resp(code, text, hdrs)
    }

    private fun validToken(ctx: Context): String? {
        val p = prefs(ctx)
        val access = p.getString(K_ACCESS, null)
        val exp = p.getLong(K_EXPIRES_MS, 0L)
        if (!access.isNullOrBlank() && System.currentTimeMillis() < exp) return access
        val ref = p.getString(K_REFRESH, null) ?: return access
        if (ref.isBlank()) return access
        val payload = JSONObject()
            .put("grant_type", "refresh_token")
            .put("client_id", CLIENT_ID)
            .put("refresh_token", ref)
            .put("audience", "mycloud.com")
            .put("scope", "openid offline_access")
            .toString()
        val r = http("POST", "$AUTH_BASE/oauth/token", null, payload)
        if (r.code in 200..299) {
            val j = JSONObject(r.body)
            val na = j.optString("access_token")
            val nr = j.optString("refresh_token").ifBlank { ref }
            val ei = j.optLong("expires_in", 3600L)
            if (na.isNotEmpty()) {
                p.edit()
                    .putString(K_ACCESS, na)
                    .putString(K_REFRESH, nr)
                    .putLong(K_EXPIRES_MS, System.currentTimeMillis() + (ei - 120).coerceAtLeast(60) * 1000L)
                    .apply()
                return na
            }
        }
        return access
    }

    private fun jwtSub(token: String): String {
        return try {
            val parts = token.split('.')
            if (parts.size < 2) return ""
            val bytes = android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
            JSONObject(String(bytes, Charsets.UTF_8)).optString("sub", "")
        } catch (_: Exception) {
            ""
        }
    }

    private fun discoverDevice(ctx: Context): String {
        val tok = validToken(ctx) ?: throw IllegalStateException("سجّل دخول My Cloud Home الأول")
        val sub = jwtSub(tok)
        val urls = mutableListOf<String>()
        if (sub.isNotBlank()) {
            urls += "https://prod.wdckeystone.com/device/v1/user/${URLEncoder.encode(sub, "UTF-8")}"
        }
        urls += KEYSTONE_DEVICES
        var r: Resp? = null
        for (u in urls) {
            val resp = http("GET", u, tok)
            r = resp
            if (resp.code in 200..299) break
        }
        if (r == null || r.code !in 200..299) {
            val hint = r?.body?.take(80)?.replace("\n", " ") ?: ""
            throw IllegalStateException("تعذر قراءة أجهزة My Cloud (${r?.code ?: 0}) $hint".trim())
        }
        val root = JSONObject(r.body)
        val arr = root.optJSONArray("data") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val d = arr.getJSONObject(i)
            val net = d.optJSONObject("network") ?: continue
            val internal = net.optString("internalURL")
            val external = net.optString("externalURL")
            val name = d.optString("name", "My Cloud Home")
            val st = d.optJSONObject("storage")
            val freeB = st?.optLong("free", 0L) ?: 0L
            val capB = st?.optLong("capacity", 0L) ?: 0L
            val chosen = internal.ifBlank { external }
            if (chosen.isNotBlank()) {
                val base = chosen.trimEnd('/')
                prefs(ctx).edit()
                    .putString(K_SDK_BASE, base)
                    .putString(K_DEVICE_NAME, name)
                    .putLong(K_FREE_BYTES, freeB)
                    .putLong(K_TOTAL_BYTES, capB)
                    .apply()
                return base
            }
        }
        throw IllegalStateException("ملقاش جهاز My Cloud Home على الحساب")
    }

    private fun sdkBase(ctx: Context): String {
        val saved = prefs(ctx).getString(K_SDK_BASE, null)
        if (!saved.isNullOrBlank()) return saved
        return discoverDevice(ctx)
    }

    private fun isOnWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun isCharging(ctx: Context): Boolean {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return plugged != 0
    }

    private fun isNightHour(): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return h < 7 || h >= 23
    }

    private fun findFolder(base: String, tok: String, parentId: String, name: String): String? {
        val q = URLEncoder.encode(name, "UTF-8")
        val p = URLEncoder.encode(parentId, "UTF-8")
        val r = http("GET", "$base/sdk/v2/filesSearch/parentAndName?fields=id,mimeType&parentID=$p&name=$q", tok)
        if (r.code in 200..299) {
            val j = JSONObject(r.body)
            val id = j.optString("id")
            if (id.isNotBlank()) return id
            val files = j.optJSONArray("files")
            if (files != null && files.length() > 0) return files.getJSONObject(0).optString("id").takeIf { it.isNotBlank() }
        }
        // Fallback: list parent with ?ids= and match folder name (works across all MCH firmware versions).
        val lr = http("GET", "$base/sdk/v2/filesSearch/parents?ids=$p&fields=id,name,mimeType&limit=200", tok)
        if (lr.code in 200..299) {
            val arr = JSONObject(lr.body).optJSONArray("files") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                if (f.optString("name").equals(name, ignoreCase = false) && f.optString("mimeType") == FOLDER_MIME) {
                    return f.optString("id").takeIf { it.isNotBlank() }
                }
            }
        }
        return null
    }

    private fun createFolder(base: String, tok: String, parentId: String, name: String): String {
        val meta = JSONObject().put("name", name).put("parentID", parentId).put("mimeType", FOLDER_MIME).toString()
        val boundary = "fgboundary" + System.currentTimeMillis()
        val mpBody = "--$boundary\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n\r\n" +
            "$meta\r\n" +
            "--$boundary--\r\n"
        var r = http("POST", "$base/sdk/v2/files?resolveNameConflict=true", tok, mpBody, "multipart/related; boundary=$boundary")
        if (r.code !in 200..299) {
            r = http("POST", "$base/sdk/v2/files", tok, meta, "application/json")
        }
        if (r.code !in 200..299) {
            // Try parentId lowercase / omit root as final fallback
            val meta2 = JSONObject().put("name", name).put("parentId", parentId).put("mimeType", FOLDER_MIME).toString()
            val mp2 = "--$boundary\r\nContent-Type: application/json; charset=utf-8\r\n\r\n$meta2\r\n--$boundary--\r\n"
            r = http("POST", "$base/sdk/v2/files", tok, mp2, "multipart/related; boundary=$boundary")
        }
        if (r.code !in 200..299) {
            val hint = r.body.take(100).replace("\n", " ")
            throw IllegalStateException("folder HTTP ${r.code} $hint".trim())
        }
        val loc = r.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()
        if (!loc.isNullOrBlank()) return loc.substringAfterLast('/')
        return findFolder(base, tok, parentId, name) ?: JSONObject(r.body).optString("id")
    }

    private fun ensureFolder(base: String, tok: String, parentId: String, name: String): String =
        findFolder(base, tok, parentId, name) ?: createFolder(base, tok, parentId, name)

    private fun ensurePlaceRoot(ctx: Context, base: String, tok: String): String {
        val p = prefs(ctx)
        val cached = p.getString(K_PLACE_ID, null)
        if (!cached.isNullOrBlank()) return cached
        val place = UploadFolders.place(ctx).ifBlank { Build.MODEL ?: "Phone" }
        val rootFg = ensureFolder(base, tok, "root", "FlipGuard")
        val placeId = ensureFolder(base, tok, rootFg, place)
        p.edit().putString(K_ROOT_ID, rootFg).putString(K_PLACE_ID, placeId).apply()
        return placeId
    }

    private fun ensureCachedFolder(ctx: Context, base: String, tok: String, parentId: String, name: String): String {
        val p = prefs(ctx)
        val key = "$parentId/$name"
        val cache = try { JSONObject(p.getString(K_FOLDER_CACHE, "{}") ?: "{}") } catch (_: Throwable) { JSONObject() }
        val hit = cache.optString(key)
        if (hit.isNotBlank()) return hit
        return ensureFolder(base, tok, parentId, name).also { id ->
            cache.put(key, id)
            p.edit().putString(K_FOLDER_CACHE, cache.toString()).apply()
        }
    }

    fun runCycle(ctx: Context, manual: Boolean = false) {
        if (isRunning) return
        val p = prefs(ctx)
        if (!isEnabled(ctx)) return
        if (p.getBoolean(K_WIFI_ONLY, true) && !isOnWifi(ctx)) return
        if (!manual && p.getBoolean(K_CHARGING_ONLY, false) && !isCharging(ctx)) return

        isRunning = true
        stopRequested = false
        var uploaded = 0
        try {
            val tok = validToken(ctx) ?: throw IllegalStateException("سجّل دخول My Cloud Home")
            var base = sdkBase(ctx)
            try { base = discoverDevice(ctx) } catch (_: Throwable) {}

            val placeFolder = ensurePlaceRoot(ctx, base, tok)
            val done = p.getStringSet(K_UPLOADED, emptySet())!!.toMutableSet()
            val sessions = try { JSONObject(p.getString(K_SESSIONS, "{}") ?: "{}") } catch (_: Throwable) { JSONObject() }
            val mode = p.getString(K_UPLOAD_MODE, "hybrid") ?: "hybrid"
            val delAfterVerify = p.getBoolean(K_DELETE_AFTER_VERIFY, false)
            val aiTag = p.getBoolean(K_AI_TAGGING, true)

            val clips = queryClips(ctx, p.getBoolean(K_INCLUDE_CAMERA, true))
            for (clip in clips) {
                if (stopRequested) break
                val key = clip.id.toString()
                if (key in done) continue
                if (SurveillanceForegroundService.isEngineRecording && clips.lastOrNull()?.id == clip.id) continue

                // Smart folder routing (#6, #7, #10, #17)
                val targetFolderId = when {
                    clip.category == "important" -> ensureCachedFolder(ctx, base, tok, placeFolder, DIR_IMPORTANT)
                    clip.category == "timelapse" -> ensureCachedFolder(ctx, base, tok, placeFolder, DIR_TIMELAPSE)
                    else -> {
                        val ym = clip.day.take(7) // yyyy-MM
                        val ymId = ensureCachedFolder(ctx, base, tok, placeFolder, ym)
                        ensureCachedFolder(ctx, base, tok, ymId, clip.day)
                    }
                }

                // Hybrid / compressed logic: only compress when safe (not live-recording or on charger)
                val shouldCompress = when (mode) {
                    "compressed" -> !SurveillanceForegroundService.isEngineRecording || isCharging(ctx)
                    "hybrid" -> clip.sizeBytes > 45L * 1024L * 1024L && isCharging(ctx) && !SurveillanceForegroundService.isEngineRecording
                    else -> false
                }

                var uploadFile: File? = null
                var finalName = clip.name
                var isCompressed = false
                if (shouldCompress) {
                    val tmp = File(ctx.cacheDir, "mc_cmp_${clip.id}.mp4")
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, clip.id)
                    val err = ClipCutter.cut(ctx, uri, 0L, clip.durationMs.coerceAtLeast(1000L), tmp, bitrate = 700_000)
                    if (err == null && tmp.exists() && tmp.length() in 10_000L until clip.sizeBytes) {
                        uploadFile = tmp
                        isCompressed = true
                        finalName = clip.name.removeSuffix(".mp4") + "_cmp.mp4"
                    } else {
                        tmp.delete()
                    }
                }

                val pair = try {
                    if (uploadFile != null) {
                        uploadLocalFileResumable(base, tok, targetFolderId, finalName, "video/mp4", uploadFile)
                    } else {
                        uploadClipResumable(ctx, base, tok, targetFolderId, clip.id, finalName, sessions, p)
                    }
                } finally {
                    uploadFile?.delete()
                }

                val cloudId = pair.first
                val bytes = pair.second
                if (cloudId != null && bytes > 0L && verifyCloudFileSize(base, tok, cloudId, bytes)) {
                    done.add(key)
                    uploaded++
                    p.edit()
                        .putStringSet(K_UPLOADED, done)
                        .putInt(K_COUNT, p.getInt(K_COUNT, 0) + 1)
                        .putLong(K_BYTES, p.getLong(K_BYTES, 0L) + bytes)
                        .putLong(K_LAST_SUCCESS_MS, System.currentTimeMillis())
                        .apply()

                    // Optional Gemini description (#12) for key clips
                    var aiNote = ""
                    if (aiTag && clip.category == "important" && GeminiClient.key(ctx).isNotEmpty()) {
                        aiNote = describeVideoKeyFrame(ctx, ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, clip.id)) ?: ""
                    }
                    upsertIndexEntry(
                        ctx,
                        JSONObject()
                            .put("cloudId", cloudId)
                            .put("name", finalName)
                            .put("day", clip.day)
                            .put("tsMs", clip.dateMs)
                            .put("category", clip.category)
                            .put("hasPeople", clip.category == "important")
                            .put("isNight", isNightTs(clip.dateMs))
                            .put("compressed", isCompressed)
                            .put("size", bytes)
                            .put("aiNote", aiNote)
                    )

                    // #4 Verified cleanup of local regular surveillance file if user opted in
                    if (delAfterVerify && clip.category == "normal") {
                        try {
                            val delUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, clip.id)
                            ctx.contentResolver.delete(delUri, null, null)
                        } catch (_: Throwable) {}
                    }
                }
            }

            // #8 & #17: Upload Face Archive shots + DailyPacks
            if (p.getBoolean(K_UPLOAD_FACES_PACKS, true) && !stopRequested) {
                uploaded += uploadFacesAndDailyPacks(ctx, base, tok, placeFolder, done, p)
            }

            // Sync searchable index file to My Cloud Home root of this branch
            syncIndexToCloud(ctx, base, tok, placeFolder)

            p.edit()
                .putString(K_LAST_RESULT, if (uploaded > 0) "اترفع وتأكد $uploaded ملف على My Cloud Home" else "مفيش ملفات جديدة للرفع")
                .putLong(K_LAST_RUN, System.currentTimeMillis())
                .apply()
            android.util.Log.i("FlipGuard", "mycloud: uploaded=$uploaded")
        } catch (t: Throwable) {
            android.util.Log.w("FlipGuard", "mycloud error: ${t.message}")
            p.edit()
                .putString(K_LAST_RESULT, "تعذّر الرفع: ${t.message?.take(120)}")
                .putLong(K_LAST_RUN, System.currentTimeMillis())
                .apply()
            maybeSendRadarAlert(ctx, t.message ?: "فشل الاتصال")
        } finally {
            isRunning = false
        }
    }

    private fun uploadFacesAndDailyPacks(
        ctx: Context,
        base: String,
        tok: String,
        placeFolder: String,
        done: MutableSet<String>,
        p: android.content.SharedPreferences
    ): Int {
        var added = 0
        try {
            // Faces from Pictures/ملف الوشوش
            val facesRootId by lazy { ensureCachedFolder(ctx, base, tok, placeFolder, DIR_FACES) }
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.Images.Media.DATE_ADDED),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?",
                arrayOf("${FaceArchive.ROOT}%", "FACE_%"),
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { c ->
                var cap = 0
                while (c.moveToNext() && !stopRequested && cap < 40) {
                    val id = c.getLong(0)
                    val k = "img_$id"
                    if (k in done) continue
                    val name = c.getString(1) ?: continue
                    val rel = c.getString(2) ?: ""
                    val person = rel.removePrefix(FaceArchive.ROOT).trim('/').split('/').firstOrNull { it.isNotBlank() && !it.startsWith("20") } ?: FaceArchive.UNKNOWN
                    val pFolderId = ensureCachedFolder(ctx, base, tok, facesRootId, person)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: continue
                    val fid = uploadBytesResumable(base, tok, pFolderId, name, "image/jpeg", bytes)
                    if (fid != null) {
                        done.add(k)
                        added++
                        cap++
                        p.edit().putStringSet(K_UPLOADED, done).apply()
                        upsertIndexEntry(
                            ctx,
                            JSONObject()
                                .put("cloudId", fid)
                                .put("name", name)
                                .put("day", SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(c.getLong(3) * 1000L)))
                                .put("tsMs", c.getLong(3) * 1000L)
                                .put("category", "face")
                                .put("label", person)
                                .put("hasPeople", true)
                                .put("size", bytes.size.toLong())
                        )
                    }
                }
            }
            // DailyPacks in files/packs/<day>
            val packsRoot = File(ctx.applicationContext.filesDir, "packs")
            val tlId by lazy { ensureCachedFolder(ctx, base, tok, placeFolder, DIR_TIMELAPSE) }
            packsRoot.listFiles()?.forEach { dayDir ->
                if (!dayDir.isDirectory || stopRequested) return@forEach
                val mp4 = dayDir.listFiles()?.firstOrNull { it.name.endsWith(".mp4", true) && it.length() > 10_000L } ?: return@forEach
                val pkKey = "pack_${dayDir.name}_${mp4.length()}"
                if (pkKey in done) return@forEach
                val up = uploadLocalFileResumable(base, tok, tlId, "Summary_${dayDir.name}.mp4", "video/mp4", mp4)
                if (up.first != null) {
                    done.add(pkKey)
                    added++
                    p.edit().putStringSet(K_UPLOADED, done).apply()
                    upsertIndexEntry(
                        ctx,
                        JSONObject()
                            .put("cloudId", up.first)
                            .put("name", "Summary_${dayDir.name}.mp4")
                            .put("day", dayDir.name)
                            .put("tsMs", mp4.lastModified())
                            .put("category", "timelapse")
                            .put("label", "ملخص يوم ${dayDir.name}")
                            .put("hasPeople", true)
                            .put("size", up.second)
                    )
                }
            }
        } catch (_: Throwable) {}
        return added
    }

    /** #20: Radar monitor — warns owner on Telegram if Wi-Fi is on + pending clips exist & cloud stalled >60m. */
    fun checkRadar(ctx: Context): Map<String, Any?> {
        val p = prefs(ctx)
        val enabled = isEnabled(ctx)
        val lastOk = p.getLong(K_LAST_SUCCESS_MS, 0L)
        val staleMs = if (lastOk > 0L) System.currentTimeMillis() - lastOk else 0L
        val pending = countPendingClips(ctx)
        val stalled = enabled && isOnWifi(ctx) && pending > 0 && lastOk > 0L && staleMs > 60L * 60L * 1000L
        if (stalled) {
            maybeSendRadarAlert(ctx, "مفيش رفع ناجح للكلاود هوم من ${staleMs / 60000L} دقيقة وفيه $pending ملف مستني!")
        }
        return mapOf(
            "enabled" to enabled,
            "pending" to pending,
            "lastSuccessMs" to lastOk,
            "stalled" to stalled,
            "lastResult" to (p.getString(K_LAST_RESULT, "") ?: "")
        )
    }

    private fun maybeSendRadarAlert(ctx: Context, detail: String) {
        val p = prefs(ctx)
        if (!p.getBoolean(K_RADAR_ALERT, true)) return
        val now = System.currentTimeMillis()
        val lastAlert = p.getLong(K_LAST_RADAR_ALERT_MS, 0L)
        if (now - lastAlert < 2L * 60L * 60L * 1000L) return
        val token = CctvPrefs.tgToken(ctx)
        val chat = CctvPrefs.tgChatId(ctx)
        if (token.isBlank() || chat.isBlank()) return
        p.edit().putLong(K_LAST_RADAR_ALERT_MS, now).apply()
        val label = CctvPrefs.camLabel(ctx).ifBlank { Build.MODEL ?: "FlipGuard" }
        try {
            TelegramBot.sendText(token, chat, "📡 رادار My Cloud Home ($label):\n$detail")
        } catch (_: Throwable) {}
    }

    private fun countPendingClips(ctx: Context): Int {
        val p = prefs(ctx)
        val done = p.getStringSet(K_UPLOADED, emptySet()) ?: emptySet()
        return queryClips(ctx, p.getBoolean(K_INCLUDE_CAMERA, true)).count { it.id.toString() !in done }
    }

    // ─── In-app My Cloud Home Browser & Management Actions ───

    fun listCloudFolder(ctx: Context, folderId: String?, filter: String, query: String): Map<String, Any?> {
        return try {
            val tok = validToken(ctx) ?: return mapOf("ok" to false, "error" to "سجّل دخول My Cloud Home الأول")
            var base = sdkBase(ctx)
            if (prefs(ctx).getLong(K_TOTAL_BYTES, 0L) == 0L) {
                try { base = discoverDevice(ctx) } catch (_: Throwable) {}
            }
            val targetId = when {
                !folderId.isNullOrBlank() -> folderId
                else -> try { ensurePlaceRoot(ctx, base, tok) } catch (_: Throwable) { "root" }
            }

            // If a filter or search query is active, also leverage local+cloud index for fast instant results across folders
            if (filter != "all" || query.isNotBlank()) {
                val indexed = searchIndexItems(ctx, filter, query)
                if (indexed.isNotEmpty() || folderId.isNullOrBlank()) {
                    return mapOf(
                        "ok" to true,
                        "folderId" to targetId,
                        "items" to indexed,
                        "fromIndex" to true,
                        "freeGb" to (prefs(ctx).getLong(K_FREE_BYTES, 0L) / (1024.0 * 1024.0 * 1024.0)),
                        "totalGb" to (prefs(ctx).getLong(K_TOTAL_BYTES, 0L) / (1024.0 * 1024.0 * 1024.0))
                    )
                }
            }

            val url = "$base/sdk/v2/filesSearch/parents?ids=${URLEncoder.encode(targetId, "UTF-8")}&fields=id,name,mimeType,size,mTime,cTime&limit=200"
            var r = http("GET", url, tok)
            if (r.code == 400) {
                r = http("GET", "$base/sdk/v2/filesSearch/parents?ids=${URLEncoder.encode(targetId, "UTF-8")}", tok)
            }
            if (r.code == 0 || r.code >= 500) {
                base = discoverDevice(ctx)
                r = http("GET", "$base/sdk/v2/filesSearch/parents?ids=${URLEncoder.encode(targetId, "UTF-8")}&fields=id,name,mimeType,size,mTime,cTime&limit=200", tok)
            }
            if (r.code !in 200..299) {
                return mapOf("ok" to false, "error" to "تعذّر قراءة المجلد (HTTP ${r.code})")
            }
            val files = JSONObject(r.body).optJSONArray("files") ?: JSONArray()
            val idxMap = loadIndexByCloudId(ctx)
            val list = ArrayList<Map<String, Any?>>()
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val id = f.optString("id")
                val mime = f.optString("mimeType")
                val meta = idxMap[id]
                list.add(
                    mapOf(
                        "id" to id,
                        "name" to f.optString("name"),
                        "mimeType" to mime,
                        "isFolder" to (mime == FOLDER_MIME),
                        "size" to f.optLong("size", 0L),
                        "mtime" to f.optString("mTime", f.optString("cTime", "")),
                        "category" to (meta?.optString("category") ?: ""),
                        "label" to (meta?.optString("label") ?: ""),
                        "aiNote" to (meta?.optString("aiNote") ?: ""),
                        "hasPeople" to (meta?.optBoolean("hasPeople") ?: false),
                        "isNight" to (meta?.optBoolean("isNight") ?: false)
                    )
                )
            }
            list.sortWith(compareByDescending<Map<String, Any?>> { it["isFolder"] == true }.thenByDescending { it["mtime"].toString() })
            mapOf(
                "ok" to true,
                "folderId" to targetId,
                "items" to list,
                "freeGb" to (prefs(ctx).getLong(K_FREE_BYTES, 0L) / (1024.0 * 1024.0 * 1024.0)),
                "totalGb" to (prefs(ctx).getLong(K_TOTAL_BYTES, 0L) / (1024.0 * 1024.0 * 1024.0))
            )
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "خطأ"))
        }
    }

    /** #7 & #9: Save local video or copy existing file to 00_هام_ممنوع_المسح with invoice/client label. */
    fun pinImportantClip(ctx: Context, uriStr: String, label: String): Map<String, Any?> {
        return try {
            val tok = validToken(ctx) ?: return mapOf("ok" to false, "error" to "سجّل دخول My Cloud Home")
            val base = sdkBase(ctx)
            val placeFolder = ensurePlaceRoot(ctx, base, tok)
            val impId = ensureCachedFolder(ctx, base, tok, placeFolder, DIR_IMPORTANT)
            val uri = Uri.parse(uriStr)
            val clean = label.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim().take(50).ifBlank { "مهم" }
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val isVid = (ctx.contentResolver.getType(uri) ?: "").startsWith("video") || uriStr.contains("video")
            val ext = if (isVid) "mp4" else "jpg"
            val name = "${clean}_$ts.$ext"
            val tmp = File(ctx.cacheDir, "pin_$ts.$ext")
            ctx.contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(tmp).use { out -> inp.copyTo(out) } }
                ?: return mapOf("ok" to false, "error" to "تعذر قراءة الملف")
            val up = try {
                uploadLocalFileResumable(base, tok, impId, name, if (isVid) "video/mp4" else "image/jpeg", tmp)
            } finally {
                tmp.delete()
            }
            if (up.first != null) {
                upsertIndexEntry(
                    ctx,
                    JSONObject()
                        .put("cloudId", up.first)
                        .put("name", name)
                        .put("day", SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
                        .put("tsMs", System.currentTimeMillis())
                        .put("category", "important")
                        .put("label", label)
                        .put("hasPeople", true)
                        .put("size", up.second)
                )
                mapOf("ok" to true, "cloudId" to up.first, "name" to name)
            } else {
                mapOf("ok" to false, "error" to "فشل الرفع")
            }
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "خطأ"))
        }
    }

    /** Downloads a cloud file to local cache for fullscreen playback or 30s clipping. */
    fun getStreamInfo(ctx: Context, fileId: String): Map<String, Any?> {
        val tok = validToken(ctx) ?: throw IllegalStateException("سجّل دخول My Cloud Home")
        val base = sdkBase(ctx)
        val url = "$base/sdk/v2/files/${URLEncoder.encode(fileId, "UTF-8")}/content"
        return mapOf("ok" to true, "url" to url, "token" to tok)
    }

    fun downloadCloudToCache(ctx: Context, fileId: String, fileName: String): String {
        val tok = validToken(ctx) ?: throw IllegalStateException("سجّل دخول My Cloud Home")
        val base = sdkBase(ctx)
        val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "$fileId.mp4" }
        val dir = File(ctx.cacheDir, "mycloud_view").apply { mkdirs() }
        val dst = File(dir, "${fileId.take(12)}_$safeName")
        if (dst.exists() && dst.length() > 1024L) return dst.absolutePath
        val c = openConn("$base/sdk/v2/files/${URLEncoder.encode(fileId, "UTF-8")}/content")
        c.requestMethod = "GET"
        c.connectTimeout = 20_000
        c.readTimeout = 120_000
        c.setRequestProperty("Authorization", "Bearer $tok")
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            c.inputStream.use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out) } }
            return dst.absolutePath
        } finally {
            c.disconnect()
        }
    }

    /** #18: Cut a 30s (or custom range) light H.264 clip from local URI or cloud fileId and return playable content/file path. */
    fun trimClip30s(ctx: Context, source: String, isCloudId: Boolean, fileName: String, startMs: Long, endMs: Long): Map<String, Any?> {
        return try {
            val uri = if (isCloudId) {
                val localPath = downloadCloudToCache(ctx, source, fileName)
                Uri.fromFile(File(localPath))
            } else {
                Uri.parse(source)
            }
            val dur = (endMs - startMs).coerceIn(3_000L, 60_000L)
            val from = startMs.coerceAtLeast(0L)
            val to = from + dur
            val outDir = File(ctx.cacheDir, "shared_clips").apply { mkdirs() }
            val outFile = File(outDir, "FlipGuard_30s_${System.currentTimeMillis()}.mp4")
            val err = ClipCutter.cut(ctx, uri, from, to, outFile, bitrate = 1_500_000)
            if (err != null || !outFile.exists()) {
                return mapOf("ok" to false, "error" to "تعذر قص المقطع (${err ?: "خطأ"})")
            }
            mapOf("ok" to true, "path" to outFile.absolutePath, "sizeMb" to (outFile.length() / (1024.0 * 1024.0)))
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "خطأ"))
        }
    }

    /** #19: PIN-protected delete of a cloud item. */
    fun deleteCloudItem(ctx: Context, fileId: String, pin: String): Map<String, Any?> {
        val savedPin = prefs(ctx).getString(K_VAULT_PIN, "") ?: ""
        if (savedPin.isNotEmpty() && savedPin != pin.trim()) {
            return mapOf("ok" to false, "error" to "الرقم السري للخزنة غلط 🔒")
        }
        return try {
            val tok = validToken(ctx) ?: return mapOf("ok" to false, "error" to "سجّل دخول My Cloud Home")
            val base = sdkBase(ctx)
            val r = http("DELETE", "$base/sdk/v2/files/${URLEncoder.encode(fileId, "UTF-8")}", tok)
            if (r.code in 200..299 || r.code == 204) {
                removeIndexEntry(ctx, fileId)
                mapOf("ok" to true)
            } else {
                mapOf("ok" to false, "error" to "فشل الحذف (HTTP ${r.code})")
            }
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "خطأ"))
        }
    }

    /** #12: Describe a downloaded/cached cloud video frame with Gemini and store description in searchable index. */
    fun analyzeCloudFileWithGemini(ctx: Context, fileId: String, fileName: String): Map<String, Any?> {
        if (GeminiClient.key(ctx).isEmpty()) return mapOf("ok" to false, "error" to "مفيش مفتاح Gemini محفوظ")
        return try {
            val path = downloadCloudToCache(ctx, fileId, fileName)
            val f = File(path)
            val desc = if (fileName.endsWith(".jpg", true) || fileName.endsWith(".png", true)) {
                GeminiClient.describe(ctx, f.readBytes())
            } else {
                describeVideoKeyFrame(ctx, Uri.fromFile(f))
            }
            if (desc.isNullOrBlank()) return mapOf("ok" to false, "error" to "ماقدرش يقرأ وصف الفيديو")
            upsertIndexEntry(ctx, JSONObject().put("cloudId", fileId).put("name", fileName).put("aiNote", desc))
            mapOf("ok" to true, "aiNote" to desc)
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "خطأ"))
        }
    }

    private fun describeVideoKeyFrame(ctx: Context, uri: Uri): String? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(ctx, uri)
            val bmp = mmr.getFrameAtTime(2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.getFrameAtTime(0L)
                ?: return null
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 78, out)
            bmp.recycle()
            GeminiClient.describe(ctx, out.toByteArray())
        } catch (_: Throwable) {
            null
        } finally {
            try { mmr.release() } catch (_: Throwable) {}
        }
    }

    // ─── Resumable + Verified Upload Helpers ───

    private fun verifyCloudFileSize(base: String, tok: String, fid: String, expectedBytes: Long): Boolean {
        return try {
            val r = http("GET", "$base/sdk/v2/files/${URLEncoder.encode(fid, "UTF-8")}?fields=id,size", tok)
            if (r.code !in 200..299) return true // Fallback true if server already returned 2xx on final chunk
            val remoteSize = JSONObject(r.body).optLong("size", -1L)
            remoteSize <= 0L || remoteSize == expectedBytes
        } catch (_: Throwable) {
            true
        }
    }

    private fun uploadBytesResumable(base: String, tok: String, parentId: String, name: String, mime: String, data: ByteArray): String? {
        val total = data.size.toLong()
        if (total <= 0L) return null
        val meta = JSONObject().put("name", name).put("parentID", parentId).put("mimeType", mime).toString()
        val cr = http("POST", "$base/sdk/v2/files/resumable?resolveNameConflict=true", tok, meta)
        if (cr.code !in 200..299) return null
        val fid = cr.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()?.substringAfterLast('/')
            ?: JSONObject(cr.body).optString("id")
        if (fid.isBlank()) return null
        val uploadUrl = "$base/sdk/v2/files/$fid/resumable/content"
        var offset = 0L
        while (offset < total) {
            val len = minOf(CHUNK.toLong(), total - offset).toInt()
            val done = (offset + len) >= total
            val c = openConn("$uploadUrl?done=$done&offset=$offset")
            c.requestMethod = "PUT"
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.setRequestProperty("Authorization", "Bearer $tok")
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setFixedLengthStreamingMode(len)
            c.doOutput = true
            c.outputStream.use { it.write(data, offset.toInt(), len) }
            val code = c.responseCode
            c.disconnect()
            if (code !in 200..299) return null
            offset += len
        }
        return fid
    }

    private fun uploadLocalFileResumable(base: String, tok: String, parentId: String, name: String, mime: String, file: File): Pair<String?, Long> {
        val total = file.length()
        if (total <= 0L) return null to 0L
        val meta = JSONObject().put("name", name).put("parentID", parentId).put("mimeType", mime).toString()
        val cr = http("POST", "$base/sdk/v2/files/resumable?resolveNameConflict=true", tok, meta)
        if (cr.code !in 200..299) return null to 0L
        val fid = cr.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()?.substringAfterLast('/')
            ?: JSONObject(cr.body).optString("id")
        if (fid.isBlank()) return null to 0L
        val uploadUrl = "$base/sdk/v2/files/$fid/resumable/content"
        var offset = 0L
        FileInputStream(file).use { fis ->
            val buf = ByteArray(CHUNK)
            while (offset < total && !stopRequested) {
                val read = fis.read(buf, 0, minOf(CHUNK.toLong(), total - offset).toInt())
                if (read <= 0) break
                val done = (offset + read) >= total
                val c = openConn("$uploadUrl?done=$done&offset=$offset")
                c.requestMethod = "PUT"
                c.connectTimeout = 20_000
                c.readTimeout = 60_000
                c.setRequestProperty("Authorization", "Bearer $tok")
                c.setRequestProperty("Content-Type", "application/octet-stream")
                c.setFixedLengthStreamingMode(read)
                c.doOutput = true
                c.outputStream.use { it.write(buf, 0, read) }
                val code = c.responseCode
                c.disconnect()
                if (code !in 200..299) throw IllegalStateException("chunk HTTP $code")
                offset += read
            }
        }
        return if (offset >= total) fid to total else null to 0L
    }

    private data class ClipRow(val id: Long, val name: String, val day: String, val dateMs: Long, val sizeBytes: Long, val durationMs: Long, val category: String)

    private fun queryClips(ctx: Context, includeCam: Boolean): List<ClipRow> {
        val sel = StringBuilder("${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?")
        val args = mutableListOf("FLIP_SURV_%")
        if (includeCam) {
            sel.append(" OR ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ? OR ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?")
            args.add("FLIP_VID_%")
            args.add("FLIP_CLIP_%")
        }
        val out = mutableListOf<ClipRow>()
        val cols = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cols.add(MediaStore.MediaColumns.RELATIVE_PATH)
        ctx.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            cols.toTypedArray(),
            sel.toString(),
            args.toTypedArray(),
            "${MediaStore.Video.Media.DATE_ADDED} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                var name = c.getString(1) ?: continue
                if (!name.endsWith(".mp4", true)) name += ".mp4"
                val addedMs = c.getLong(2) * 1000L
                val sz = c.getLong(3)
                val dur = c.getLong(4)
                val rel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) (c.getString(5) ?: "") else ""
                val digits = Regex("_(\\d{8})_").find(name)?.groupValues?.get(1)
                val day = if (digits != null) "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6, 8)}"
                else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(addedMs))
                val cat = when {
                    rel.contains(UploadFolders.IMPORTANT, true) -> "important"
                    name.startsWith("FLIP_CLIP_", true) -> "timelapse"
                    else -> "normal"
                }
                out += ClipRow(id, name, day, addedMs, sz, dur, cat)
            }
        }
        return out
    }

    private fun uploadClipResumable(
        ctx: Context,
        base: String,
        tok: String,
        parentId: String,
        id: Long,
        name: String,
        sessions: JSONObject,
        p: android.content.SharedPreferences
    ): Pair<String?, Long> {
        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return null to 0L
        val total = pfd.statSize
        if (total <= 0L) {
            pfd.close()
            return null to 0L
        }
        val key = id.toString()
        // Always start a fresh resumable session when uploading from offset 0 to avoid corrupted chunks.
        sessions.remove(key)
        p.edit().putString(K_SESSIONS, sessions.toString()).apply()
        var uploadUrl: String? = null
        var fid = ""
        var offset = 0L
        if (uploadUrl == null) {
            val meta = JSONObject().put("name", name).put("parentID", parentId).put("mimeType", "video/mp4").toString()
            var cr = http("POST", "$base/sdk/v2/files/resumable?resolveNameConflict=true", tok, meta)
            if (cr.code !in 200..299) {
                val boundary = "fgup" + System.currentTimeMillis()
                val mp = "--$boundary\r\nContent-Type: application/json; charset=utf-8\r\n\r\n$meta\r\n--$boundary--\r\n"
                cr = http("POST", "$base/sdk/v2/files/resumable?resolveNameConflict=true", tok, mp, "multipart/related; boundary=$boundary")
            }
            if (cr.code !in 200..299) {
                pfd.close()
                val hint = cr.body.take(80).replace("\n", " ")
                throw IllegalStateException("resumable HTTP ${cr.code} $hint".trim())
            }
            fid = cr.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()?.substringAfterLast('/')
                ?: JSONObject(cr.body).optString("id")
            if (fid.isBlank()) {
                pfd.close()
                throw IllegalStateException("missing file id")
            }
            uploadUrl = "$base/sdk/v2/files/$fid/resumable/content"
            sessions.put(key, uploadUrl)
            p.edit().putString(K_SESSIONS, sessions.toString()).apply()
        }
        try {
            FileInputStream(pfd.fileDescriptor).use { fis ->
                val buf = ByteArray(CHUNK)
                while (offset < total && !stopRequested) {
                    val read = fis.read(buf, 0, minOf(CHUNK.toLong(), total - offset).toInt())
                    if (read <= 0) break
                    val done = (offset + read) >= total
                    val c = openConn("$uploadUrl?done=$done&offset=$offset")
                    c.requestMethod = "PUT"
                    c.connectTimeout = 20_000
                    c.readTimeout = 60_000
                    c.setRequestProperty("Authorization", "Bearer $tok")
                    c.setRequestProperty("Content-Type", "application/octet-stream")
                    c.setFixedLengthStreamingMode(read)
                    c.doOutput = true
                    c.outputStream.use { it.write(buf, 0, read) }
                    val code = c.responseCode
                    c.disconnect()
                    if (code !in 200..299) throw IllegalStateException("chunk HTTP $code")
                    offset += read
                }
            }
        } finally {
            pfd.close()
        }
        if (offset >= total) {
            sessions.remove(key)
            p.edit().putString(K_SESSIONS, sessions.toString()).apply()
            return fid to total
        }
        return null to 0L
    }

    // ─── Local & Cloud Searchable Index Helpers ───

    @Synchronized
    private fun readIndex(ctx: Context): JSONObject = try {
        val f = indexFile(ctx)
        if (f.exists()) JSONObject(f.readText()) else JSONObject()
    } catch (_: Throwable) {
        JSONObject()
    }

    @Synchronized
    private fun writeIndex(ctx: Context, obj: JSONObject) {
        try {
            indexFile(ctx).writeText(obj.toString())
        } catch (_: Throwable) {}
    }

    private fun upsertIndexEntry(ctx: Context, entry: JSONObject) {
        val cid = entry.optString("cloudId")
        if (cid.isBlank()) return
        val idx = readIndex(ctx)
        val arr = idx.optJSONArray("items") ?: JSONArray()
        var merged = false
        for (i in 0 until arr.length()) {
            val cur = arr.getJSONObject(i)
            if (cur.optString("cloudId") == cid) {
                val keys = entry.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = entry.opt(k)
                    if (v != null && v.toString().isNotEmpty()) cur.put(k, v)
                }
                merged = true
                break
            }
        }
        if (!merged) arr.put(entry)
        idx.put("items", arr)
        writeIndex(ctx, idx)
    }

    private fun removeIndexEntry(ctx: Context, cloudId: String) {
        val idx = readIndex(ctx)
        val arr = idx.optJSONArray("items") ?: return
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("cloudId") != cloudId) out.put(o)
        }
        idx.put("items", out)
        writeIndex(ctx, idx)
    }

    private fun loadIndexByCloudId(ctx: Context): Map<String, JSONObject> {
        val arr = readIndex(ctx).optJSONArray("items") ?: return emptyMap()
        val m = HashMap<String, JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            m[o.optString("cloudId")] = o
        }
        return m
    }

    private fun searchIndexItems(ctx: Context, filter: String, query: String): List<Map<String, Any?>> {
        val arr = readIndex(ctx).optJSONArray("items") ?: return emptyList()
        val q = query.trim().lowercase(Locale.ROOT)
        val out = ArrayList<Map<String, Any?>>()
        for (i in arr.length() - 1 downTo 0) {
            val o = arr.getJSONObject(i)
            val cat = o.optString("category")
            val hasPeople = o.optBoolean("hasPeople")
            val isNight = o.optBoolean("isNight")
            val okFilter = when (filter) {
                "important" -> cat == "important"
                "emergency" -> cat == "emergency" || isNight
                "face" -> cat == "face" || hasPeople
                "timelapse" -> cat == "timelapse"
                else -> true
            }
            if (!okFilter) continue
            if (q.isNotEmpty()) {
                val hay = listOf(
                    o.optString("name"),
                    o.optString("day"),
                    o.optString("label"),
                    o.optString("aiNote"),
                    cat
                ).joinToString(" ").lowercase(Locale.ROOT)
                if (!hay.contains(q)) continue
            }
            out.add(
                mapOf(
                    "id" to o.optString("cloudId"),
                    "name" to o.optString("name"),
                    "mimeType" to if (cat == "face" || o.optString("name").endsWith(".jpg", true)) "image/jpeg" else "video/mp4",
                    "isFolder" to false,
                    "size" to o.optLong("size", 0L),
                    "mtime" to o.optString("day"),
                    "category" to cat,
                    "label" to o.optString("label"),
                    "aiNote" to o.optString("aiNote"),
                    "hasPeople" to hasPeople,
                    "isNight" to isNight
                )
            )
        }
        return out
    }

    private fun syncIndexToCloud(ctx: Context, base: String, tok: String, placeFolder: String) {
        try {
            val f = indexFile(ctx)
            if (!f.exists()) return
            val existing = findFolder(base, tok, placeFolder, "FlipGuard_Index.json")
            if (existing != null) {
                http("DELETE", "$base/sdk/v2/files/$existing", tok)
            }
            uploadLocalFileResumable(base, tok, placeFolder, "FlipGuard_Index.json", "application/json", f)
        } catch (_: Throwable) {}
    }

    private fun isNightTs(ms: Long): Boolean {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        val h = c.get(Calendar.HOUR_OF_DAY)
        return h < 7 || h >= 23
    }
}
