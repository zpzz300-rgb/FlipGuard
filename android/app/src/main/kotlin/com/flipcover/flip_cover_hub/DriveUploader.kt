package com.flipcover.flip_cover_hub

import android.accounts.Account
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
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Uploads finished recordings to the user's own Google Drive (any account: 15 GB free or
 * a 1 TB plan), into  "FlipGuard / YYYY-MM-DD /".  No server of ours is involved.
 *
 * - Only the `drive.file` scope: the app sees only files it created, nothing else in Drive.
 * - Resumable uploads in 8 MB pieces: a dropped Wi-Fi or a stopped job continues where it
 *   stopped instead of starting the 300 MB clip again.
 * - Runs as a JobScheduler job: by default only on Wi-Fi, optionally only while charging,
 *   and it pauses when the battery is hot so uploading never adds to the heat.
 * - One switch in the app turns it on/off. The folder can be shared from Drive with others.
 */
object DriveUploader {
    private const val PREFS = "flip_drive_prefs"
    private const val K_ENABLED = "enabled"
    private const val K_WIFI_ONLY = "wifi_only"
    private const val K_CHARGING_ONLY = "charging_only"
    private const val K_DELETE_AFTER = "delete_after"
    private const val K_INCLUDE_CAMERA = "include_camera"
    private const val K_EMAIL = "email"
    private const val K_FOLDER_ID = "folder_id"
    private const val K_FOLDER_LINK = "folder_link"
    private const val K_DAY_FOLDERS = "day_folders"
    private const val K_UPLOADED = "uploaded_ids"
    private const val K_SESSIONS = "sessions"
    private const val K_LAST_RESULT = "last_result"
    private const val K_LAST_RUN = "last_run"
    private const val K_COUNT = "uploaded_count"
    private const val K_BYTES = "uploaded_bytes"
    private const val K_QUOTA_USED = "quota_used"
    private const val K_QUOTA_LIMIT = "quota_limit"

    const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val REQ_AUTH = 6101
    private const val JOB_PERIODIC = 4301
    private const val JOB_NOW = 4302
    private const val CHUNK = 8 * 1024 * 1024 // multiple of 256 KB as Drive requires
    private const val API = "https://www.googleapis.com/drive/v3"
    private const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3"
    private const val FOLDER_MIME = "application/vnd.google-apps.folder"

    @Volatile
    var isRunning = false
        private set

    @Volatile
    var stopRequested = false

    private val io = Executors.newSingleThreadExecutor()
    private var pendingConnect: ((Map<String, Any?>) -> Unit)? = null

    private class AuthExpired : Exception()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context) = prefs(ctx).getBoolean(K_ENABLED, false)

    /** MediaStore ids of the clips already uploaded to Drive (safe to delete locally). */
    fun uploadedIds(ctx: Context): Set<String> = prefs(ctx).getStringSet(K_UPLOADED, emptySet()) ?: emptySet()

    // ---------------------------------------------------------------- settings & status

    fun status(ctx: Context): Map<String, Any?> {
        val p = prefs(ctx)
        return mapOf(
            "enabled" to p.getBoolean(K_ENABLED, false),
            "connected" to (p.getString(K_EMAIL, null) != null),
            "email" to p.getString(K_EMAIL, null),
            "wifiOnly" to p.getBoolean(K_WIFI_ONLY, true),
            "chargingOnly" to p.getBoolean(K_CHARGING_ONLY, false),
            "deleteAfter" to p.getBoolean(K_DELETE_AFTER, false),
            "includeCamera" to p.getBoolean(K_INCLUDE_CAMERA, true),
            "folderLink" to p.getString(K_FOLDER_LINK, null),
            "lastResult" to (p.getString(K_LAST_RESULT, "") ?: ""),
            "lastRunMs" to p.getLong(K_LAST_RUN, 0L),
            "uploadedCount" to p.getInt(K_COUNT, 0),
            "uploadedGb" to p.getLong(K_BYTES, 0L) / (1024.0 * 1024.0 * 1024.0),
            "quotaUsedGb" to p.getLong(K_QUOTA_USED, 0L) / (1024.0 * 1024.0 * 1024.0),
            "quotaLimitGb" to p.getLong(K_QUOTA_LIMIT, 0L) / (1024.0 * 1024.0 * 1024.0),
            "running" to isRunning
        )
    }

    fun saveSettings(ctx: Context, m: Map<String, Any?>) {
        val e = prefs(ctx).edit()
        (m["enabled"] as? Boolean)?.let { e.putBoolean(K_ENABLED, it) }
        (m["wifiOnly"] as? Boolean)?.let { e.putBoolean(K_WIFI_ONLY, it) }
        (m["chargingOnly"] as? Boolean)?.let { e.putBoolean(K_CHARGING_ONLY, it) }
        (m["deleteAfter"] as? Boolean)?.let { e.putBoolean(K_DELETE_AFTER, it) }
        (m["includeCamera"] as? Boolean)?.let { e.putBoolean(K_INCLUDE_CAMERA, it) }
        e.apply()
        scheduleJobs(ctx)
    }

    private fun setResult(ctx: Context, msg: String) {
        prefs(ctx).edit().putString(K_LAST_RESULT, msg).putLong(K_LAST_RUN, System.currentTimeMillis()).apply()
    }

    // ---------------------------------------------------------------- Google sign-in

    private fun authRequest(email: String?): AuthorizationRequest {
        val b = AuthorizationRequest.Builder().setRequestedScopes(listOf(Scope(SCOPE)))
        if (email != null) b.setAccount(Account(email, "com.google"))
        return b.build()
    }

    /** Opens Google's account picker / consent screen if needed. Result via [callback]. */
    fun beginConnect(activity: Activity, callback: (Map<String, Any?>) -> Unit) {
        Identity.getAuthorizationClient(activity).authorize(authRequest(null))
            .addOnSuccessListener { res ->
                if (res.hasResolution()) {
                    pendingConnect = callback
                    try {
                        activity.startIntentSenderForResult(res.pendingIntent!!.intentSender, REQ_AUTH, null, 0, 0, 0, null)
                    } catch (e: Exception) {
                        pendingConnect = null
                        callback(mapOf("ok" to false, "error" to (e.message ?: "تعذر فتح شاشة جوجل")))
                    }
                } else {
                    finishConnect(activity, res.accessToken, callback)
                }
            }
            .addOnFailureListener { e -> callback(mapOf("ok" to false, "error" to describe(e))) }
    }

    /** Called from MainActivity.onActivityResult. */
    fun handleAuthResult(activity: Activity, data: Intent?) {
        val cb = pendingConnect ?: return
        pendingConnect = null
        try {
            val res = Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(data)
            finishConnect(activity, res.accessToken, cb)
        } catch (e: Exception) {
            cb(mapOf("ok" to false, "error" to describe(e)))
        }
    }

    private fun finishConnect(ctx: Context, token: String?, callback: (Map<String, Any?>) -> Unit) {
        val app = ctx.applicationContext
        if (token.isNullOrEmpty()) {
            callback(mapOf("ok" to false, "error" to "لم يتم منح الإذن"))
            return
        }
        io.execute {
            val result = try {
                refreshAbout(app, token)
                ensureRootFolder(app, token)
                prefs(app).edit().putBoolean(K_ENABLED, true).apply()
                setResult(app, "تم الربط — الرفع هيبدأ تلقائياً")
                scheduleJobs(app)
                uploadNow(app)
                status(app) + mapOf("ok" to true)
            } catch (e: Exception) {
                mapOf("ok" to false, "error" to (e.message ?: "خطأ في الاتصال بجوجل درايف"))
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(result) }
        }
    }

    fun disconnect(ctx: Context) {
        val app = ctx.applicationContext
        val email = prefs(app).getString(K_EMAIL, null)
        if (email != null) {
            try {
                Identity.getAuthorizationClient(app).revokeAccess(
                    RevokeAccessRequest.builder()
                        .setAccount(Account(email, "com.google"))
                        .setScopes(listOf(Scope(SCOPE)))
                        .build()
                )
            } catch (_: Exception) {
            }
        }
        prefs(app).edit().clear().apply()
        cancelJobs(app)
    }

    private fun describe(e: Exception): String {
        if (e is ApiException && e.statusCode == 10) {
            return "DEVELOPER_ERROR: لازم تفعيل Google Drive API للتطبيق مرة واحدة (شوف الخطوات في README)"
        }
        if (e is ApiException && (e.statusCode == 16 || e.statusCode == 12501)) return "تم الإلغاء"
        return e.message ?: e.javaClass.simpleName
    }

    /** Background token, no UI. Null if the user must sign in again from the app. */
    private fun tokenBlocking(ctx: Context): String? {
        val email = prefs(ctx).getString(K_EMAIL, null) ?: return null
        val res = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(authRequest(email)), 30, TimeUnit.SECONDS)
        return if (res.hasResolution()) null else res.accessToken
    }

    private fun clearToken(ctx: Context, token: String) {
        try {
            Tasks.await(
                Identity.getAuthorizationClient(ctx).clearToken(ClearTokenRequest.builder().setToken(token).build()),
                10, TimeUnit.SECONDS
            )
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- HTTP helpers

    private class Resp(val code: Int, val body: String, val headers: Map<String, List<String>>)

    private fun http(method: String, url: String, token: String, json: JSONObject? = null, extra: Map<String, String> = emptyMap()): Resp {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $token")
            extra.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        if (json != null) {
            val bytes = json.toString().toByteArray(Charsets.UTF_8)
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
        } else if (method == "PUT") {
            // Empty body (resumable-upload status query).
            c.doOutput = true
            c.setFixedLengthStreamingMode(0)
            c.outputStream.close()
        }
        val code = c.responseCode
        val body = try {
            (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
        } catch (_: Exception) {
            ""
        }
        val headers = c.headerFields.filterKeys { it != null }
        c.disconnect()
        if (code == 401) throw AuthExpired()
        return Resp(code, body, headers)
    }

    private fun header(r: Resp, name: String): String? =
        r.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---------------------------------------------------------------- Drive operations

    private fun refreshAbout(ctx: Context, token: String) {
        val r = http("GET", "$API/about?fields=user(emailAddress),storageQuota(limit,usage)", token)
        if (r.code != 200) throw IllegalStateException("Drive about: HTTP ${r.code}")
        val j = JSONObject(r.body)
        val quota = j.optJSONObject("storageQuota")
        prefs(ctx).edit()
            .putString(K_EMAIL, j.optJSONObject("user")?.optString("emailAddress"))
            .putLong(K_QUOTA_USED, quota?.optString("usage")?.toLongOrNull() ?: 0L)
            .putLong(K_QUOTA_LIMIT, quota?.optString("limit")?.toLongOrNull() ?: 0L)
            .apply()
    }

    private fun findFolder(token: String, name: String, parent: String): JSONObject? {
        val query = "name='$name' and mimeType='$FOLDER_MIME' and trashed=false and '$parent' in parents"
        val r = http("GET", "$API/files?q=${q(query)}&fields=files(id,webViewLink)&spaces=drive", token)
        if (r.code != 200) return null
        return JSONObject(r.body).optJSONArray("files")?.optJSONObject(0)
    }

    private fun createFolder(token: String, name: String, parent: String?): JSONObject {
        val meta = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
        if (parent != null) meta.put("parents", org.json.JSONArray().put(parent))
        val r = http("POST", "$API/files?fields=id,webViewLink", token, meta)
        if (r.code !in 200..299) throw IllegalStateException("Drive folder: HTTP ${r.code}")
        return JSONObject(r.body)
    }

    private fun ensureRootFolder(ctx: Context, token: String): String {
        val p = prefs(ctx)
        p.getString(K_FOLDER_ID, null)?.let { id ->
            val r = http("GET", "$API/files/$id?fields=id,trashed", token)
            if (r.code == 200 && !JSONObject(r.body).optBoolean("trashed")) return id
        }
        val f = findFolder(token, "FlipGuard", "root") ?: createFolder(token, "FlipGuard", null)
        p.edit()
            .putString(K_FOLDER_ID, f.getString("id"))
            .putString(K_FOLDER_LINK, f.optString("webViewLink"))
            .putString(K_DAY_FOLDERS, "{}")
            .apply()
        return f.getString("id")
    }

    private fun ensureDayFolder(ctx: Context, token: String, root: String, day: String): String {
        val p = prefs(ctx)
        val map = JSONObject(p.getString(K_DAY_FOLDERS, "{}") ?: "{}")
        map.optString(day).takeIf { it.isNotEmpty() }?.let { return it }
        val f = findFolder(token, day, root) ?: createFolder(token, day, root)
        map.put(day, f.getString("id"))
        p.edit().putString(K_DAY_FOLDERS, map.toString()).apply()
        return f.getString("id")
    }

    private data class Clip(val id: Long, val name: String, val day: String)

    private fun localClips(ctx: Context): List<Clip> {
        val includeCamera = prefs(ctx).getBoolean(K_INCLUDE_CAMERA, true)
        val sel = StringBuilder("${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?")
        val args = mutableListOf("FLIP_SURV_%")
        if (includeCamera) {
            sel.append(" OR ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ? OR ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?")
            args.add("FLIP_VID_%")
            args.add("FLIP_CLIP_%")
        }
        val out = mutableListOf<Clip>()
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
                // FLIP_SURV_20261204_153412 -> 2026-12-04 (falls back to the file date)
                val digits = Regex("_(\\d{8})_").find(name)?.groupValues?.get(1)
                val day = if (digits != null) "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6, 8)}"
                else java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(c.getLong(dC) * 1000L))
                out.add(Clip(c.getLong(idC), name, day))
            }
        }
        return out
    }

    /** Returns true when the file is fully on Drive. */
    private fun uploadOne(ctx: Context, token: String, clip: Clip, parent: String): Boolean {
        val p = prefs(ctx)
        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, clip.id)
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return false
        pfd.use {
            val total = pfd.statSize
            if (total <= 0) return false
            val sessions = JSONObject(p.getString(K_SESSIONS, "{}") ?: "{}")
            var session = sessions.optString(clip.id.toString()).takeIf { it.isNotEmpty() }
            var offset = 0L

            if (session != null) {
                // Ask Drive how much of the previous attempt it already has.
                val r = http("PUT", session, token, extra = mapOf("Content-Range" to "bytes */$total"))
                when (r.code) {
                    200, 201 -> return true
                    308 -> offset = header(r, "Range")?.substringAfter("-")?.toLongOrNull()?.plus(1) ?: 0L
                    else -> session = null
                }
            }
            if (session == null) {
                val meta = JSONObject().put("name", clip.name).put("parents", org.json.JSONArray().put(parent))
                val r = http(
                    "POST", "$UPLOAD_API/files?uploadType=resumable", token, meta,
                    mapOf("X-Upload-Content-Type" to "video/mp4", "X-Upload-Content-Length" to total.toString())
                )
                session = header(r, "Location") ?: throw IllegalStateException("Drive: HTTP ${r.code}")
                sessions.put(clip.id.toString(), session)
                p.edit().putString(K_SESSIONS, sessions.toString()).apply()
                offset = 0L
            }

            val sessionUrl: String = session
            FileInputStream(pfd.fileDescriptor).use { input ->
                val ch = input.channel
                val buf = ByteArray(256 * 1024)
                while (offset < total) {
                    if (stopRequested || !conditionsOk(ctx)) return false
                    val len = minOf(CHUNK.toLong(), total - offset)
                    val c = (URL(sessionUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "PUT"
                        instanceFollowRedirects = false
                        doOutput = true
                        connectTimeout = 20_000
                        readTimeout = 120_000
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("Content-Range", "bytes $offset-${offset + len - 1}/$total")
                        setFixedLengthStreamingMode(len)
                    }
                    ch.position(offset)
                    c.outputStream.use { os ->
                        var left = len
                        while (left > 0) {
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n <= 0) break
                            os.write(buf, 0, n)
                            left -= n
                        }
                    }
                    val code = c.responseCode
                    val range = c.getHeaderField("Range")
                    c.disconnect()
                    when (code) {
                        200, 201 -> {
                            sessions.remove(clip.id.toString())
                            p.edit().putString(K_SESSIONS, sessions.toString())
                                .putInt(K_COUNT, p.getInt(K_COUNT, 0) + 1)
                                .putLong(K_BYTES, p.getLong(K_BYTES, 0L) + total)
                                .apply()
                            return true
                        }
                        308 -> offset = range?.substringAfter("-")?.toLongOrNull()?.plus(1) ?: offset
                        401 -> throw AuthExpired()
                        404, 410 -> {
                            sessions.remove(clip.id.toString())
                            p.edit().putString(K_SESSIONS, sessions.toString()).apply()
                            return false
                        }
                        else -> return false
                    }
                }
            }
        }
        return false
    }

    private fun batteryTempC(ctx: Context): Double {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
    }

    /** Wi-Fi-only / charging-only / not-too-hot checks, re-evaluated between pieces. */
    private fun conditionsOk(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean(K_ENABLED, false)) return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (cm.activeNetwork == null) return false
        if (p.getBoolean(K_WIFI_ONLY, true) && cm.isActiveNetworkMetered) return false
        if (p.getBoolean(K_CHARGING_ONLY, false)) {
            if (!PowerState.plugged(ctx)) return false
        }
        return batteryTempC(ctx) < 41.0
    }

    /** One upload pass. Runs on the job's worker thread. */
    fun runCycle(ctx: Context) {
        if (!isEnabled(ctx) || isRunning) return
        isRunning = true
        stopRequested = false
        try {
            if (!conditionsOk(ctx)) {
                setResult(ctx, if (batteryTempC(ctx) >= 41.0) "مؤجل: الموبايل سخن" else "مؤجل: في انتظار الواي فاي/الشحن")
                return
            }
            var token = tokenBlocking(ctx)
            if (token == null) {
                setResult(ctx, "محتاج تسجيل دخول جوجل تاني من الإعدادات")
                return
            }
            var done = 0
            var attemptedRefresh = false
            while (true) {
                try {
                    val root = ensureRootFolder(ctx, token!!)
                    val uploaded = prefs(ctx).getStringSet(K_UPLOADED, emptySet())!!.toMutableSet()
                    val clips = localClips(ctx)
                    // Forget IDs of clips that no longer exist on the phone (loop recording).
                    uploaded.retainAll(clips.map { it.id.toString() }.toSet())
                    val pending = clips.filter { it.id.toString() !in uploaded }
                    for (clip in pending) {
                        if (stopRequested || !conditionsOk(ctx)) break
                        val parent = ensureDayFolder(ctx, token, root, clip.day)
                        if (uploadOne(ctx, token, clip, parent)) {
                            uploaded.add(clip.id.toString())
                            prefs(ctx).edit().putStringSet(K_UPLOADED, HashSet(uploaded)).apply()
                            done++
                            if (prefs(ctx).getBoolean(K_DELETE_AFTER, false)) {
                                try {
                                    ctx.contentResolver.delete(
                                        ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, clip.id), null, null
                                    )
                                } catch (_: Exception) {
                                }
                            }
                        } else {
                            break // retry later (network/quota/stop)
                        }
                    }
                    prefs(ctx).edit().putStringSet(K_UPLOADED, HashSet(uploaded)).apply()
                    try {
                        refreshAbout(ctx, token)
                    } catch (_: Exception) {
                    }
                    val left = localClips(ctx).count { it.id.toString() !in uploaded }
                    setResult(ctx, if (left == 0) "كل التسجيلات اترفعت ✓ (رُفع $done الآن)" else "رُفع $done — باقي $left هيترفعوا بعدين")
                    break
                } catch (e: AuthExpired) {
                    if (attemptedRefresh) throw e
                    attemptedRefresh = true
                    clearToken(ctx, token!!)
                    token = tokenBlocking(ctx) ?: run {
                        setResult(ctx, "محتاج تسجيل دخول جوجل تاني من الإعدادات")
                        return
                    }
                }
            }
        } catch (e: Exception) {
            setResult(ctx, "خطأ: ${e.message ?: e.javaClass.simpleName} — هيعيد المحاولة")
        } finally {
            isRunning = false
        }
    }

    // ---------------------------------------------------------------- scheduling

    private fun jobInfo(ctx: Context, id: Int, periodic: Boolean): JobInfo {
        val p = prefs(ctx)
        val b = JobInfo.Builder(id, ComponentName(ctx, DriveUploadJobService::class.java))
            .setRequiredNetworkType(if (p.getBoolean(K_WIFI_ONLY, true)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setRequiresCharging(p.getBoolean(K_CHARGING_ONLY, false))
            .setPersisted(true)
        if (periodic) b.setPeriodic(60 * 60 * 1000L) else b.setMinimumLatency(5_000L)
        return b.build()
    }

    fun scheduleJobs(ctx: Context) {
        val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (!isEnabled(ctx) || prefs(ctx).getString(K_EMAIL, null) == null) {
            js.cancel(JOB_PERIODIC)
            js.cancel(JOB_NOW)
            return
        }
        try {
            js.schedule(jobInfo(ctx, JOB_PERIODIC, periodic = true))
        } catch (_: Exception) {
        }
    }

    private fun cancelJobs(ctx: Context) {
        val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        js.cancel(JOB_PERIODIC)
        js.cancel(JOB_NOW)
    }

    fun uploadNow(ctx: Context) {
        if (!isEnabled(ctx)) return
        try {
            (ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).schedule(jobInfo(ctx, JOB_NOW, periodic = false))
        } catch (_: Exception) {
        }
    }

    /** Called whenever a clip is finalized. */
    fun onRecordingFinished(ctx: Context) {
        if (isEnabled(ctx)) uploadNow(ctx.applicationContext)
    }
}
