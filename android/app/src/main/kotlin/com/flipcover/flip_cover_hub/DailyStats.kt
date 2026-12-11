package com.flipcover.flip_cover_hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Today's numbers for the daily Telegram report and the browser dashboard: alerts, visits,
 * faces, clips, heat, plus a short list of what happened and small face thumbnails.
 * Kept on disk so a restart during the day doesn't lose them; a new day starts from zero
 * by itself.
 */
object DailyStats {
    private const val PREF = "flip_daily_stats"
    private const val KEY_DAY = "day"
    private const val KEY_EVENTS = "events"
    private const val MAX_EVENTS = 40
    private const val MAX_FACES = 6

    const val ALERTS = "alerts"
    const val VISITS = "visits"
    const val FACES = "faces"
    const val CLIPS = "clips"
    const val HOT = "hot_events"
    const val PAUSES = "pauses"
    const val VIEWERS = "viewers"
    const val LINE_IN = "line_in"
    const val LINE_OUT = "line_out"

    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun faceDir(ctx: Context) = File(ctx.applicationContext.filesDir, "dash_faces")

    @Synchronized
    private fun fresh(ctx: Context): android.content.SharedPreferences {
        val p = prefs(ctx)
        val d = today()
        if (p.getString(KEY_DAY, null) != d) {
            p.edit().clear().putString(KEY_DAY, d).putLong("since", System.currentTimeMillis()).apply()
            faceDir(ctx).listFiles()?.forEach { if (!it.name.startsWith(d)) it.delete() }
        }
        return p
    }

    @Synchronized
    fun add(ctx: Context, name: String) {
        val p = fresh(ctx)
        p.edit().putInt(name, p.getInt(name, 0) + 1).apply()
    }

    @Synchronized
    fun temp(ctx: Context, c: Double) {
        if (c <= 0) return
        val p = fresh(ctx)
        if (c > p.getFloat("max_temp", 0f)) p.edit().putFloat("max_temp", c.toFloat()).apply()
    }

    @Synchronized
    fun get(ctx: Context, name: String): Int = fresh(ctx).getInt(name, 0)

    fun maxTemp(ctx: Context): Float = fresh(ctx).getFloat("max_temp", 0f)

    /** One line in today's list ("🚶 شخص دخل"), newest last, at most [MAX_EVENTS]. */
    @Synchronized
    fun event(ctx: Context, icon: String, text: String) {
        val p = fresh(ctx)
        val arr = try {
            JSONArray(p.getString(KEY_EVENTS, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        arr.put(JSONObject().put("ts", System.currentTimeMillis()).put("i", icon).put("x", text.take(300)))
        while (arr.length() > MAX_EVENTS) arr.remove(0)
        p.edit().putString(KEY_EVENTS, arr.toString()).apply()
    }

    @Synchronized
    fun events(ctx: Context): JSONArray = try {
        JSONArray(fresh(ctx).getString(KEY_EVENTS, "[]"))
    } catch (_: Exception) {
        JSONArray()
    }

    /** Keeps a small copy of today's newest face shots for the dashboard. */
    @Synchronized
    fun saveFaceThumb(ctx: Context, jpeg: ByteArray) {
        fresh(ctx)
        try {
            val src = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
            val scale = 200f / maxOf(src.width, src.height)
            val bmp = if (scale < 1f) {
                Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
            } else {
                src
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
            if (bmp !== src) bmp.recycle()
            src.recycle()
            val dir = faceDir(ctx).apply { mkdirs() }
            File(dir, "${today()}_${System.currentTimeMillis()}.jpg").writeBytes(out.toByteArray())
            dir.listFiles()?.sortedByDescending { it.name }?.drop(MAX_FACES)?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    /** Today's face thumbnails, newest first: (time ms, jpeg). */
    @Synchronized
    fun faceThumbs(ctx: Context): List<Pair<Long, ByteArray>> {
        fresh(ctx)
        val d = today()
        return faceDir(ctx).listFiles()
            ?.filter { it.name.startsWith(d) }
            ?.sortedByDescending { it.name }
            ?.take(MAX_FACES)
            ?.mapNotNull { f ->
                val ts = f.name.substringAfter('_').substringBefore('.').toLongOrNull() ?: return@mapNotNull null
                try {
                    ts to f.readBytes()
                } catch (_: Exception) {
                    null
                }
            } ?: emptyList()
    }

    /** Numbers + events for the browser dashboard. */
    fun dash(ctx: Context): JSONObject = JSONObject()
        .put("visits", get(ctx, VISITS))
        .put("alerts", get(ctx, ALERTS))
        .put("faces", get(ctx, FACES))
        .put("clips", get(ctx, CLIPS))
        .put("hot", get(ctx, HOT))
        .put("pauses", get(ctx, PAUSES))
        .put("viewers", get(ctx, VIEWERS))
        .put("maxTemp", Math.round(maxTemp(ctx) * 10) / 10.0)
        .put("events", events(ctx))
}
