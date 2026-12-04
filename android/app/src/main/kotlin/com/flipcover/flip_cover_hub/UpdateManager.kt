package com.flipcover.flip_cover_hub

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * GitHub-release based updater shared by the app UI and the background job.
 *
 * Background flow (every ~6h, and after boot):
 *  1. Ask GitHub for the latest release.
 *  2. If it is newer: post a notification (Samsung/most launchers then show a red badge
 *     on the app icon) and light the red dot inside the app.
 *  3. If auto-update is on and we are on Wi-Fi: download the APK and verify its SHA-256.
 *  4. If Shizuku is granted and nothing is recording: install silently.
 *     Otherwise the notification becomes "tap to install" (already downloaded).
 */
object UpdateManager {
    const val REPO = "zpzz300-rgb/FlipGuard"
    const val LATEST_APK_URL = "https://github.com/$REPO/releases/latest/download/FlipGuard.apk"
    const val RELEASES_PAGE_URL = "https://github.com/$REPO/releases/latest"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"

    private const val PREFS = "flip_update_prefs"
    private const val KEY_AUTO = "auto_update"
    private const val KEY_LATEST = "latest_version"
    private const val KEY_APK_URL = "latest_apk_url"
    private const val KEY_DIGEST = "latest_digest"
    private const val KEY_NOTES = "latest_notes"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_DOWNLOADED = "downloaded_version"

    private const val CHANNEL_ID = "flip_updates"
    private const val NOTIF_ID = 7799
    private const val JOB_ID = 4242
    const val EXTRA_SHOW_UPDATE = "show_update"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun apkFile(ctx: Context) = File(ctx.cacheDir, "FlipGuard_update.apk")

    fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.0.0"
    } catch (_: Exception) {
        "0.0.0"
    }

    fun isAutoUpdate(ctx: Context) = prefs(ctx).getBoolean(KEY_AUTO, true)

    fun setAutoUpdate(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_AUTO, on).apply()
    }

    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V")
            .split('.', '+', '-').mapNotNull { it.toIntOrNull() }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until 3) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** Last known state without touching the network (used to light the red dot at app start). */
    fun cachedState(ctx: Context): Map<String, Any?> {
        val p = prefs(ctx)
        val current = currentVersion(ctx)
        val latest = p.getString(KEY_LATEST, null)
        val downloaded = p.getString(KEY_DOWNLOADED, null)
        return mapOf(
            "current" to current,
            "latest" to latest,
            "available" to (latest != null && compareVersions(latest, current) > 0),
            "apkUrl" to (p.getString(KEY_APK_URL, null) ?: LATEST_APK_URL),
            "notes" to (p.getString(KEY_NOTES, "") ?: ""),
            "downloaded" to (downloaded != null && downloaded == latest && apkFile(ctx).exists()),
            "autoUpdate" to isAutoUpdate(ctx),
            "lastCheckMs" to p.getLong(KEY_LAST_CHECK, 0L),
            "downloadUrl" to LATEST_APK_URL,
            "releasesUrl" to RELEASES_PAGE_URL
        )
    }

    /** Queries GitHub. Returns cachedState() plus "ok"/"error". Must run off the main thread. */
    fun checkNow(ctx: Context): Map<String, Any?> {
        return try {
            val conn = (URL(API_LATEST).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "FlipGuard-Updater")
            }
            val code = conn.responseCode
            if (code != 200) {
                conn.disconnect()
                return cachedState(ctx) + mapOf("ok" to false, "error" to "HTTP $code")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            conn.disconnect()

            val tag = json.optString("tag_name", "")
            var apkUrl: String? = null
            var digest: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url")
                        digest = a.optString("digest", "").takeIf { it.startsWith("sha256:") }
                        break
                    }
                }
            }
            prefs(ctx).edit()
                .putString(KEY_LATEST, tag.removePrefix("v"))
                .putString(KEY_APK_URL, apkUrl ?: LATEST_APK_URL)
                .putString(KEY_DIGEST, digest)
                .putString(KEY_NOTES, json.optString("body", "").take(1500))
                .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                .apply()
            cachedState(ctx) + mapOf("ok" to true)
        } catch (e: Exception) {
            cachedState(ctx) + mapOf("ok" to false, "error" to (e.message ?: "network error"))
        }
    }

    /**
     * Downloads the latest APK (if not already downloaded) and verifies the SHA-256 digest
     * GitHub publishes for the asset. Returns the file or null.
     */
    fun downloadLatest(ctx: Context, onProgress: (Int) -> Unit = {}): File? {
        val p = prefs(ctx)
        val latest = p.getString(KEY_LATEST, null)
        val url = p.getString(KEY_APK_URL, null) ?: LATEST_APK_URL
        val digest = p.getString(KEY_DIGEST, null)
        val out = apkFile(ctx)
        if (latest != null && p.getString(KEY_DOWNLOADED, null) == latest && out.exists() &&
            (digest == null || sha256Matches(out, digest))
        ) {
            onProgress(100)
            return out
        }
        if (!url.startsWith("https://")) return null
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "FlipGuard-Updater")
            }
            if (conn.responseCode !in 200..299 || conn.url.protocol != "https") {
                conn.disconnect()
                return null
            }
            val total = conn.contentLengthLong.coerceAtLeast(1L)
            val tmp = File(ctx.cacheDir, "FlipGuard_update.part")
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        done += n
                        val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
            conn.disconnect()
            if (digest != null && !sha256Matches(tmp, digest)) {
                tmp.delete()
                return null
            }
            out.delete()
            tmp.renameTo(out)
            p.edit().putString(KEY_DOWNLOADED, latest).apply()
            out
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256Matches(f: File, digest: String): Boolean {
        val expected = digest.removePrefix("sha256:").lowercase()
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) } == expected
    }

    /** Recording of any kind is running: a silent install would kill it, so we wait. */
    fun isBusyRecording(): Boolean =
        SurveillanceForegroundService.isServiceRunning || SurveillanceForegroundService.isEngineRecording

    /** Silent install through Shizuku. Returns true on success (the app process is then replaced). */
    fun trySilentInstall(helper: SystemControlsHelper, file: File): Boolean {
        val shell = helper.awaitShell(6_000L) ?: return false
        return try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val res = shell.installApk(pfd, file.length())
            pfd.close()
            res.startsWith("OK_SILENT")
        } catch (_: Throwable) {
            false
        }
    }

    /** One background cycle. Runs on a worker thread from UpdateJobService. */
    fun runBackgroundCycle(ctx: Context) {
        val state = checkNow(ctx)
        if (state["available"] != true) {
            cancelNotification(ctx)
            return
        }
        val latest = state["latest"] as? String ?: return
        if (!isAutoUpdate(ctx)) {
            notifyAvailable(ctx, latest, downloaded = false)
            return
        }
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val onWifi = !cm.isActiveNetworkMetered
        val file = if (onWifi) downloadLatest(ctx) else null
        if (file == null) {
            notifyAvailable(ctx, latest, downloaded = false)
            return
        }
        if (!isBusyRecording()) {
            val helper = SystemControlsHelper(ctx.applicationContext)
            try {
                notifyAvailable(ctx, latest, downloaded = true, installing = true)
                if (trySilentInstall(helper, file)) return // process gets replaced
            } finally {
                helper.destroy()
            }
        }
        notifyAvailable(ctx, latest, downloaded = true)
    }

    fun scheduleBackgroundChecks(ctx: Context) {
        try {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (js.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * 60 * 60 * 1000L)
                .setPersisted(true)
                .build()
            js.schedule(job)
        } catch (_: Exception) {
        }
    }

    fun onAppUpdated(ctx: Context) {
        cancelNotification(ctx)
        apkFile(ctx).delete()
        prefs(ctx).edit().remove(KEY_DOWNLOADED).apply()
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, "تحديثات FlipGuard", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setShowBadge(true) // red badge on the launcher icon
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun notifyAvailable(ctx: Context, version: String, downloaded: Boolean, installing: Boolean = false) {
        try {
            ensureChannel(ctx)
            val open = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_SHOW_UPDATE, true)
            }
            val pi = PendingIntent.getActivity(
                ctx, 77, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val text = when {
                installing -> "جاري تثبيت التحديث v$version في الخلفية..."
                downloaded -> "التحديث v$version جاهز — اضغط للتثبيت"
                else -> "إصدار جديد v$version متاح — اضغط للتحديث"
            }
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setColor(0xFFE53935.toInt())
                .setContentTitle("تحديث FlipGuard")
                .setContentText(text)
                .setNumber(1)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, n)
        } catch (_: Exception) {
        }
    }

    fun cancelNotification(ctx: Context) {
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
        } catch (_: Exception) {
        }
    }
}
