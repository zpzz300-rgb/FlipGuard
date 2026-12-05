package com.flipcover.flip_cover_hub

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Today's numbers for the daily Telegram report: alerts, visits, faces, clips, heat.
 * Kept in SharedPreferences so a restart during the day doesn't lose them; a new day
 * starts from zero by itself.
 */
object DailyStats {
    private const val PREF = "flip_daily_stats"
    private const val KEY_DAY = "day"

    const val ALERTS = "alerts"
    const val VISITS = "visits"
    const val FACES = "faces"
    const val CLIPS = "clips"
    const val HOT = "hot_events"
    const val PAUSES = "pauses"
    const val VIEWERS = "viewers"

    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    @Synchronized
    private fun fresh(ctx: Context): android.content.SharedPreferences {
        val p = prefs(ctx)
        val d = today()
        if (p.getString(KEY_DAY, null) != d) {
            p.edit().clear().putString(KEY_DAY, d).putLong("since", System.currentTimeMillis()).apply()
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
}
