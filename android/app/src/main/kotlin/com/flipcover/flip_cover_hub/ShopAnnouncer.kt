package com.flipcover.flip_cover_hub

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Sounds that play in the shop by themselves while the surveillance runs:
 *  • "صلّوا على النبي" every N minutes during opening hours,
 *  • the adhan (or a spoken "time for prayer") at each prayer time, worked out on the phone.
 * Never talks over a voice already playing (bell, voice note, the owner talking live): it waits
 * for the next minute instead. Spoken lines use Gemini's voice once, then play from the phone.
 */
object ShopAnnouncer {
    private const val TAG = "FlipGuard"
    private const val TICK_MS = 30_000L
    private const val ADHAN_LATE_MS = 10 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var lastSalawat = 0L
    private val doneToday = HashSet<String>() // "yyyyMMdd|prayer index"

    private val tick = object : Runnable {
        override fun run() {
            val c = app ?: return
            try {
                step(c)
            } catch (e: Exception) {
                Log.w(TAG, "announcer: ${e.message}")
            }
            main.postDelayed(this, TICK_MS)
        }
    }

    fun start(ctx: Context) {
        val c = ctx.applicationContext
        main.post {
            if (app != null) return@post
            app = c
            // The first reminder comes one interval after starting, not the moment the camera opens.
            lastSalawat = System.currentTimeMillis()
            markPassedPrayers(c)
            main.postDelayed(tick, TICK_MS)
            Log.i(TAG, "announcer: on (salawat=${CctvPrefs.salawatOn(c)}, adhan=${CctvPrefs.adhanOn(c)})")
        }
    }

    fun stop() {
        main.post {
            main.removeCallbacks(tick)
            app = null
        }
    }

    /** The owner's own adhan recording (sent to the bot), if there is one. */
    fun adhanFile(ctx: Context) = File(ctx.filesDir, "adhan_audio")

    private fun step(c: Context) {
        val now = System.currentTimeMillis()
        if (CctvPrefs.adhanOn(c)) checkAdhan(c, now)
        if (CctvPrefs.salawatOn(c)) checkSalawat(c, now)
    }

    private fun checkSalawat(c: Context, now: Long) {
        if (now - lastSalawat < CctvPrefs.salawatMin(c) * 60_000L) return
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val from = CctvPrefs.salawatFrom(c)
        val to = CctvPrefs.salawatTo(c)
        val open = if (from <= to) h in from until to else (h >= from || h < to)
        if (!open) return
        if (ShopSpeaker.busy || ShopSpeaker.sirenOn) return // try again next tick
        if (nearPrayer(c, now)) return // the adhan has the floor
        lastSalawat = now
        ShopSpeaker.say(c, CctvPrefs.salawatText(c), chime = false)
        DailyStats.event(c, "📿", "صلّوا على النبي")
    }

    /** Within two minutes before a prayer: keep quiet so the adhan is not stepped on. */
    private fun nearPrayer(c: Context, now: Long): Boolean {
        if (!CctvPrefs.adhanOn(c)) return false
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return todayTimes(c).any { (_, t) -> t - m in 0..2 }
    }

    private fun todayTimes(c: Context): List<Pair<String, Int>> {
        val city = PrayerTimes.city(CctvPrefs.adhanCity(c))
        return PrayerTimes.today(city.lat, city.lng)
    }

    private fun dayKey() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** Prayers already over when monitoring starts are not called late. */
    private fun markPassedPrayers(c: Context) {
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val d = dayKey()
        todayTimes(c).forEachIndexed { i, (_, t) -> if (m - t > ADHAN_LATE_MS / 60_000) doneToday.add("$d|$i") }
    }

    private fun checkAdhan(c: Context, now: Long) {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val d = dayKey()
        doneToday.removeAll { !it.startsWith(d) }
        val withFajr = CctvPrefs.adhanFajr(c)
        todayTimes(c).forEachIndexed { i, (name, t) ->
            val key = "$d|$i"
            if (key in doneToday) return@forEachIndexed
            if (m < t || m - t > ADHAN_LATE_MS / 60_000) return@forEachIndexed
            if (i == 0 && !withFajr) {
                doneToday.add(key)
                return@forEachIndexed
            }
            if (ShopSpeaker.busy || ShopSpeaker.sirenOn) return // wait for the voice to finish
            doneToday.add(key)
            lastSalawat = now // no reminder straight after the adhan
            playAdhan(c, name)
            return
        }
    }

    /** Plays the adhan now (also used by the "try it" button and /adhan test). */
    fun playAdhan(ctx: Context, prayer: String) {
        val c = ctx.applicationContext
        val city = PrayerTimes.city(CctvPrefs.adhanCity(c)).name
        val file = adhanFile(c)
        Log.i(TAG, "announcer: adhan $prayer ($city, file=${file.exists()})")
        DailyStats.event(c, "🕌", "أذان $prayer")
        val line = "حان الآن موعد أذان $prayer، حسب التوقيت المحلي لمدينة $city"
        if (file.exists() && file.length() > 10_000) {
            ShopSpeaker.say(c, "حان الآن موعد أذان $prayer", chime = false) {
                ShopSpeaker.playFile(c, file, keep = true, chime = false)
            }
        } else {
            ShopSpeaker.say(c, line, chime = true)
        }
        SurveillanceForegroundService.tell("🕌 أذان $prayer اتقال في المحل")
    }

    /** Today's times as text, with the next prayer marked. */
    fun timesText(ctx: Context): String {
        val c = ctx.applicationContext
        val city = PrayerTimes.city(CctvPrefs.adhanCity(c))
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val times = PrayerTimes.today(city.lat, city.lng)
        val next = times.indexOfFirst { it.second > m }
        return buildString {
            appendLine("🕌 مواعيد الصلاة النهارده (${city.name})")
            times.forEachIndexed { i, (n, t) ->
                appendLine((if (i == next) "👉 " else "• ") + "$n: ${PrayerTimes.fmt(t)}")
            }
            append(
                if (CctvPrefs.adhanOn(c)) "الأذان في المحل: شغال" + (if (CctvPrefs.adhanFajr(c)) "" else " (من غير الفجر)")
                else "الأذان في المحل: مقفول (/adhan on)"
            )
        }
    }
}
