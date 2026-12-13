package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Direct background uploader to WD My Cloud Home (e.g. 192.168.1.107 on LAN or via WD cloud relay).
 * Uses the user's OAuth tokens obtained via interactive login (never stores plaintext passwords).
 * Runs chunked resumable uploads in background JobScheduler/Executor so the UI never freezes.
 */
object MyCloudUploader {
    private const val PREFS = "flip_mycloud_prefs"
    private const val K_ENABLED = "enabled"
    private const val K_WIFI_ONLY = "wifi_only"
    private const val K_CHARGING_ONLY = "charging_only"
    private const val K_INCLUDE_CAMERA = "include_camera"
    private const val K_LOCAL_IP = "local_ip"
    private const val K_EMAIL = "email"
    private const val K_ACCESS = "access_token"
    private const val K_REFRESH = "refresh_token"
    private const val K_EXPIRES_MS = "expires_ms"
    private const val K_SDK_BASE = "sdk_base"
    private const val K_DEVICE_NAME = "device_name"
    private const val K_ROOT_ID = "root_folder_id"
    private const val K_DAY_FOLDERS = "day_folders"
    private const val K_UPLOADED = "uploaded_ids"
    private const val K_SESSIONS = "sessions"
    private const val K_LAST_RESULT = "last_result"
    private const val K_LAST_RUN = "last_run"
    private const val K_COUNT = "uploaded_count"
    private const val K_BYTES = "uploaded_bytes"

    const val REQ_AUTH = 6201
    const val CLIENT_ID = "KldIWb3s0OQySINZOis4u478Fk1gJnJm"
    const val AUTH_BASE = "https://auth0.accounts.westerndigital.com"
    const val REDIRECT_URI = "https://prod.accounts.westerndigital.com"
    private const val KEYSTONE_DEVICES = "https://prod.wdckeystone.com/device/v1/user/devices"
    private const val FOLDER_MIME = "application/x.wd.dir"
    private const val CHUNK = 4 * 1024 * 1024
    private const val JOB_PERIODIC = 4401
    private const val JOB_NOW = 4402

    @Volatile var isRunning = false
        private set
    @Volatile var stopRequested = false

    private val io = Executors.newSingleThreadExecutor()
    private var pendingConnect: ((Map<String, Any?>) -> Unit)? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context) = prefs(ctx).getBoolean(K_ENABLED, false)

    fun localIp(ctx: Context) = (prefs(ctx).getString(K_LOCAL_IP, "192.168.1.107") ?: "192.168.1.107").trim().ifEmpty { "192.168.1.107" }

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
            "uploadedCount" to p.getInt(K_COUNT, 0),
            "uploadedMb" to (p.getLong(K_BYTES, 0L) / (1024.0 * 1024.0)),
            "lastResult" to (p.getString(K_LAST_RESULT, "") ?: ""),
            "lastRunMs" to p.getLong(K_LAST_RUN, 0L),
            "running" to isRunning
        )
    }

    fun saveSettings(ctx: Context, map: Map<String, Any?>) {
        val ed = prefs(ctx).edit()
        (map["enabled"] as? Boolean)?.let { ed.putBoolean(K_ENABLED, it) }
        (map["wifiOnly"] as? Boolean)?.let { ed.putBoolean(K_WIFI_ONLY, it) }
        (map["chargingOnly"] as? Boolean)?.let { ed.putBoolean(K_CHARGING_ONLY, it) }
        (map["includeCamera"] as? Boolean)?.let { ed.putBoolean(K_INCLUDE_CAMERA, it) }
        (map["localIp"] as? String)?.let { ed.putString(K_LOCAL_IP, it.trim()) }
        ed.apply()
        scheduleJobs(ctx)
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
            .remove(K_ROOT_ID).remove(K_DAY_FOLDERS)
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
            .setPeriodic(TimeUnit.HOURS.toMillis(3))
            .setPersisted(true)
            .build()
        js.schedule(job)
    }

    fun uploadNow(ctx: Context) {
        io.execute { runCycle(ctx) }
    }

    private class Resp(val code: Int, val body: String, val headers: Map<String, List<String>>)

    private fun openConn(urlStr: String): HttpURLConnection {
        val u = URL(urlStr)
        val c = u.openConnection() as HttpURLConnection
        // WD local device-local.*.remotewd.com uses device cert; trust only when host is local LAN/remotewd.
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

    private fun discoverDevice(ctx: Context): String {
        val tok = validToken(ctx) ?: throw IllegalStateException("سجّل دخول My Cloud Home الأول")
        val r = http("GET", KEYSTONE_DEVICES, tok)
        if (r.code !in 200..299) throw IllegalStateException("تعذر قراءة أجهزة My Cloud (${r.code})")
        val root = JSONObject(r.body)
        val arr = root.optJSONArray("data") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val d = arr.getJSONObject(i)
            val net = d.optJSONObject("network") ?: continue
            val internal = net.optString("internalURL")
            val external = net.optString("externalURL")
            val name = d.optString("name", "My Cloud Home")
            val chosen = internal.ifBlank { external }
            if (chosen.isNotBlank()) {
                val base = chosen.trimEnd('/')
                prefs(ctx).edit().putString(K_SDK_BASE, base).putString(K_DEVICE_NAME, name).apply()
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
        return null
    }

    private fun createFolder(base: String, tok: String, parentId: String, name: String): String {
        val meta = JSONObject().put("name", name).put("parentID", parentId).put("mimeType", FOLDER_MIME).toString()
        val r = http("POST", "$base/sdk/v2/files", tok, meta)
        if (r.code !in 200..299) throw IllegalStateException("folder HTTP ${r.code}")
        val loc = r.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()
        if (!loc.isNullOrBlank()) return loc.substringAfterLast('/')
        return findFolder(base, tok, parentId, name) ?: JSONObject(r.body).optString("id")
    }

    private fun ensureFolder(base: String, tok: String, parentId: String, name: String): String =
        findFolder(base, tok, parentId, name) ?: createFolder(base, tok, parentId, name)

    fun runCycle(ctx: Context) {
        if (isRunning) return
        val p = prefs(ctx)
        if (!isEnabled(ctx)) return
        if (p.getBoolean(K_WIFI_ONLY, true) && !isOnWifi(ctx)) return
        if (p.getBoolean(K_CHARGING_ONLY, false) && !isCharging(ctx)) return

        isRunning = true
        stopRequested = false
        var uploaded = 0
        try {
            val tok = validToken(ctx) ?: throw IllegalStateException("سجّل دخول My Cloud Home")
            var base = sdkBase(ctx)
            // Refresh device endpoint in case LAN IP/DNS changed
            try { base = discoverDevice(ctx) } catch (_: Throwable) {}

            val place = CctvPrefs.camLabel(ctx).ifBlank { android.os.Build.MODEL ?: "Phone" }
            val rootFg = ensureFolder(base, tok, "root", "FlipGuard")
            val placeFolder = ensureFolder(base, tok, rootFg, place)

            val done = p.getStringSet(K_UPLOADED, emptySet())!!.toMutableSet()
            val sessions = JSONObject(p.getString(K_SESSIONS, "{}") ?: "{}")
            val dayCache = JSONObject(p.getString(K_DAY_FOLDERS, "{}") ?: "{}")

            val clips = queryClips(ctx, p.getBoolean(K_INCLUDE_CAMERA, true))
            for ((id, name, day) in clips) {
                if (stopRequested) break
                val key = id.toString()
                if (key in done) continue
                if (SurveillanceForegroundService.isEngineRecording && clips.lastOrNull()?.first == id) continue

                val dayId = dayCache.optString(day).ifBlank {
                    ensureFolder(base, tok, placeFolder, day).also {
                        dayCache.put(day, it)
                        p.edit().putString(K_DAY_FOLDERS, dayCache.toString()).apply()
                    }
                }
                val bytes = uploadClipResumable(ctx, base, tok, dayId, id, name, sessions, p)
                if (bytes > 0L) {
                    done.add(key)
                    uploaded++
                    p.edit()
                        .putStringSet(K_UPLOADED, done)
                        .putInt(K_COUNT, p.getInt(K_COUNT, 0) + 1)
                        .putLong(K_BYTES, p.getLong(K_BYTES, 0L) + bytes)
                        .apply()
                }
            }
            p.edit()
                .putString(K_LAST_RESULT, if (uploaded > 0) "اترفع $uploaded ملف على My Cloud Home" else "مفيش ملفات جديدة للرفع")
                .putLong(K_LAST_RUN, System.currentTimeMillis())
                .apply()
        } catch (t: Throwable) {
            p.edit()
                .putString(K_LAST_RESULT, "تعذّر الرفع: ${t.message?.take(80)}")
                .putLong(K_LAST_RUN, System.currentTimeMillis())
                .apply()
        } finally {
            isRunning = false
        }
    }

    private fun queryClips(ctx: Context, includeCam: Boolean): List<Triple<Long, String, String>> {
        val sel = StringBuilder("${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?")
        val args = mutableListOf("FLIP_SURV_%")
        if (includeCam) {
            sel.append(" OR ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ? OR ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?")
            args.add("FLIP_VID_%")
            args.add("FLIP_CLIP_%")
        }
        val out = mutableListOf<Triple<Long, String, String>>()
        ctx.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED),
            sel.toString(),
            args.toTypedArray(),
            "${MediaStore.Video.Media.DATE_ADDED} ASC"
        )?.use { c ->
            val idC = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nC = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val dC = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            while (c.moveToNext()) {
                var name = c.getString(nC) ?: continue
                if (!name.endsWith(".mp4", true)) name += ".mp4"
                val digits = Regex("_(\\d{8})_").find(name)?.groupValues?.get(1)
                val day = if (digits != null) "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6, 8)}"
                else java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(c.getLong(dC) * 1000L))
                out += Triple(c.getLong(idC), name, day)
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
    ): Long {
        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return 0L
        val total = pfd.statSize
        if (total <= 0L) {
            pfd.close()
            return 0L
        }
        val key = id.toString()
        var uploadUrl = sessions.optString(key).takeIf { it.isNotEmpty() }
        var offset = 0L
        if (uploadUrl == null) {
            val meta = JSONObject().put("name", name).put("parentID", parentId).put("mimeType", "video/mp4").put("size", total).toString()
            val cr = http("POST", "$base/sdk/v2/files/resumable?resolveNameConflict=true", tok, meta)
            if (cr.code !in 200..299) {
                pfd.close()
                throw IllegalStateException("create resumable HTTP ${cr.code}")
            }
            val fid = cr.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()?.substringAfterLast('/')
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
            return total
        }
        return 0L
    }
}
