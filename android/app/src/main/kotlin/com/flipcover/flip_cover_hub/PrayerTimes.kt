package com.flipcover.flip_cover_hub

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Prayer times worked out on the phone, with no internet, by the Egyptian General Authority
 * of Survey method (Fajr 19.5°, Isha 17.5°, Asr by shadow = 1), the one Egyptian mosques use.
 */
object PrayerTimes {
    class City(val key: String, val name: String, val lat: Double, val lng: Double)

    val CITIES = listOf(
        City("cairo", "القاهرة", 30.0444, 31.2357),
        City("giza", "الجيزة", 30.0131, 31.2089),
        City("alex", "الإسكندرية", 31.2001, 29.9187),
        City("qalyubia", "بنها", 30.4660, 31.1848),
        City("mansoura", "المنصورة", 31.0409, 31.3785),
        City("tanta", "طنطا", 30.7865, 31.0004),
        City("zagazig", "الزقازيق", 30.5877, 31.5020),
        City("shebin", "شبين الكوم", 30.5594, 31.0110),
        City("kafr", "كفر الشيخ", 31.1107, 30.9388),
        City("damanhur", "دمنهور", 31.0341, 30.4682),
        City("portsaid", "بورسعيد", 31.2653, 32.3019),
        City("ismailia", "الإسماعيلية", 30.5965, 32.2715),
        City("suez", "السويس", 29.9668, 32.5498),
        City("fayoum", "الفيوم", 29.3084, 30.8428),
        City("benisuef", "بني سويف", 29.0661, 31.0994),
        City("minya", "المنيا", 28.1099, 30.7503),
        City("assiut", "أسيوط", 27.1809, 31.1837),
        City("sohag", "سوهاج", 26.5591, 31.6957),
        City("qena", "قنا", 26.1551, 32.7160),
        City("luxor", "الأقصر", 25.6872, 32.6396),
        City("aswan", "أسوان", 24.0889, 32.8998),
        City("hurghada", "الغردقة", 27.2579, 33.8116),
    )

    fun city(key: String) = CITIES.firstOrNull { it.key == key } ?: CITIES[0]

    /** The five prayers (sunrise left out), as names and minutes after midnight. */
    val NAMES = listOf("الفجر", "الظهر", "العصر", "المغرب", "العشاء")

    /** Minutes after local midnight for Fajr, Sunrise, Dhuhr, Asr, Maghrib, Isha. */
    fun minutes(cal: Calendar, lat: Double, lng: Double): IntArray {
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val noonLocal = Calendar.getInstance(cal.timeZone).apply {
            clear(); set(y, m - 1, d, 12, 0)
        }
        val tz = cal.timeZone.getOffset(noonLocal.timeInMillis) / 3_600_000.0
        val jd = julian(y, m, d) - lng / (15 * 24)

        // Two passes: the sun's place at each time's own moment (as praytimes.org does).
        var t = doubleArrayOf(5.0, 6.0, 12.0, 13.0, 18.0, 18.0)
        repeat(2) {
            t = doubleArrayOf(
                angleTime(jd, 19.5, t[0] / 24, lat, ccw = true),
                angleTime(jd, 0.833, t[1] / 24, lat, ccw = true),
                midDay(jd, t[2] / 24),
                asrTime(jd, 1.0, t[3] / 24, lat),
                angleTime(jd, 0.833, t[4] / 24, lat, ccw = false),
                angleTime(jd, 17.5, t[5] / 24, lat, ccw = false),
            )
        }
        val adjust = tz - lng / 15
        // Egyptian timetables: Dhuhr a couple of minutes after noon, Maghrib a little after sunset.
        val extra = doubleArrayOf(0.0, 0.0, 2.0 / 60, 0.0, 2.0 / 60, 0.0)
        return IntArray(6) { i -> Math.round((t[i] + adjust + extra[i]) * 60).toInt().mod(24 * 60) }
    }

    /** Today's five prayers: name to minutes after midnight. */
    fun today(lat: Double, lng: Double, cal: Calendar = Calendar.getInstance(TimeZone.getDefault())): List<Pair<String, Int>> {
        val all = minutes(cal, lat, lng)
        return listOf(NAMES[0] to all[0], NAMES[1] to all[2], NAMES[2] to all[3], NAMES[3] to all[4], NAMES[4] to all[5])
    }

    fun fmt(min: Int): String {
        val h = min / 60
        val mm = min % 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "%d:%02d %s".format(h12, mm, if (h < 12) "ص" else "م")
    }

    // ── astronomy (degrees) ──
    private fun dsin(x: Double) = sin(Math.toRadians(x))
    private fun dcos(x: Double) = cos(Math.toRadians(x))
    private fun dtan(x: Double) = tan(Math.toRadians(x))
    private fun darcsin(x: Double) = Math.toDegrees(asin(x))
    private fun darccos(x: Double) = Math.toDegrees(acos(x.coerceIn(-1.0, 1.0)))
    private fun darctan2(y: Double, x: Double) = Math.toDegrees(atan2(y, x))
    private fun darccot(x: Double) = Math.toDegrees(atan(1 / x))
    private fun fixAngle(a: Double) = a - 360 * floor(a / 360)
    private fun fixHour(a: Double) = a - 24 * floor(a / 24)

    private fun julian(year: Int, month: Int, day: Int): Double {
        var y = year
        var m = month
        if (m <= 2) { y -= 1; m += 12 }
        val a = floor(y / 100.0)
        val b = 2 - a + floor(a / 4)
        return floor(365.25 * (y + 4716)) + floor(30.6001 * (m + 1)) + day + b - 1524.5
    }

    /** Declination and equation of time for a Julian date. */
    private fun sunPosition(jd: Double): Pair<Double, Double> {
        val d = jd - 2451545.0
        val g = fixAngle(357.529 + 0.98560028 * d)
        val q = fixAngle(280.459 + 0.98564736 * d)
        val l = fixAngle(q + 1.915 * dsin(g) + 0.020 * dsin(2 * g))
        val e = 23.439 - 0.00000036 * d
        val ra = darctan2(dcos(e) * dsin(l), dcos(l)) / 15
        val eqt = q / 15 - fixHour(ra)
        val decl = darcsin(dsin(e) * dsin(l))
        return decl to eqt
    }

    private fun midDay(jd: Double, time: Double): Double {
        val eqt = sunPosition(jd + time).second
        return fixHour(12 - eqt)
    }

    private fun angleTime(jd: Double, angle: Double, time: Double, lat: Double, ccw: Boolean): Double {
        val decl = sunPosition(jd + time).first
        val noon = midDay(jd, time)
        val t = darccos((-dsin(angle) - dsin(decl) * dsin(lat)) / (dcos(decl) * dcos(lat))) / 15
        return noon + if (ccw) -t else t
    }

    private fun asrTime(jd: Double, factor: Double, time: Double, lat: Double): Double {
        val decl = sunPosition(jd + time).first
        val angle = -darccot(factor + dtan(abs(lat - decl)))
        return angleTime(jd, angle, time, lat, ccw = false)
    }
}
