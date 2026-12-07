package com.flipcover.flip_cover_hub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * When people were in the picture, per day: the stretches of time with someone visible
 * (for the day's summary video) and, per hour, how many visits started and the most people
 * seen at once (for the "busy hours" chart). Kept in files/activity/yyyyMMdd.json.
 *
 * Fed by the person detector, not by raw motion: a fan or a TV moves all day long.
 */
object ActivityLog {
    /** Someone gone this long ends the stretch; shorter gaps are joined. */
    private const val JOIN_GAP_MS = 20_000L
    private const val SAVE_EVERY_MS = 60_000L

    private var day: String? = null
    private val segs = ArrayList<LongArray>() // [start, end, maxPeople]
    private val visits = IntArray(24)
    private val peak = IntArray(24)
    private var lastSave = 0L

    private fun dayOf(ms: Long) = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms))
    private fun hourOf(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.HOUR_OF_DAY)

    fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "activity").apply { mkdirs() }
    private fun file(ctx: Context, d: String) = File(dir(ctx), "$d.json")

    /** The person detector saw [people] (>= 1) people at [now]. */
    @Synchronized
    fun person(ctx: Context, now: Long, people: Int) {
        roll(ctx, now)
        val h = hourOf(now)
        if (people > peak[h]) peak[h] = people
        val last = segs.lastOrNull()
        if (last != null && now - last[1] <= JOIN_GAP_MS) {
            last[1] = now
            if (people > last[2]) last[2] = people.toLong()
        } else {
            segs.add(longArrayOf(now, now, people.toLong()))
        }
        if (now - lastSave > SAVE_EVERY_MS) save(ctx)
    }

    /** A new visit started (the same rule as the daily report's visit count). */
    @Synchronized
    fun visit(ctx: Context, now: Long) {
        roll(ctx, now)
        visits[hourOf(now)]++
        save(ctx)
    }

    @Synchronized
    fun flush(ctx: Context) {
        if (day != null) save(ctx)
    }

    /** A day's log: {"seg":[[start,end,people]...], "visits":[24], "peak":[24]}; empty when none. */
    @Synchronized
    fun read(ctx: Context, d: String): JSONObject {
        if (d == day) save(ctx)
        return try {
            JSONObject(file(ctx, d).readText())
        } catch (_: Exception) {
            JSONObject().put("seg", JSONArray()).put("visits", JSONArray(IntArray(24).toList()))
                .put("peak", JSONArray(IntArray(24).toList()))
        }
    }

    private fun roll(ctx: Context, now: Long) {
        val d = dayOf(now)
        if (d == day) return
        if (day != null) save(ctx)
        day = d
        segs.clear()
        visits.fill(0)
        peak.fill(0)
        // Carry on with what was logged earlier today (the service may have restarted).
        try {
            val o = JSONObject(file(ctx, d).readText())
            val s = o.optJSONArray("seg") ?: JSONArray()
            for (i in 0 until s.length()) {
                val a = s.getJSONArray(i)
                segs.add(longArrayOf(a.getLong(0), a.getLong(1), a.optLong(2, 1)))
            }
            val v = o.optJSONArray("visits")
            val p = o.optJSONArray("peak")
            for (h in 0 until 24) {
                visits[h] = v?.optInt(h) ?: 0
                peak[h] = p?.optInt(h) ?: 0
            }
        } catch (_: Exception) {
        }
        // Keep two months of logs.
        dir(ctx).listFiles()?.sortedByDescending { it.name }?.drop(62)?.forEach { it.delete() }
    }

    private fun save(ctx: Context) {
        val d = day ?: return
        lastSave = System.currentTimeMillis()
        try {
            val s = JSONArray()
            for (a in segs) s.put(JSONArray().put(a[0]).put(a[1]).put(a[2]))
            val o = JSONObject().put("seg", s).put("visits", JSONArray(visits.toList())).put("peak", JSONArray(peak.toList()))
            val f = file(ctx, d)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        } catch (_: Exception) {
        }
    }
}
