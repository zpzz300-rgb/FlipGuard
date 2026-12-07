package com.flipcover.flip_cover_hub

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The day's report as one HTML page that opens on the PC from the extracted ZIP:
 * numbers, visits per hour (bars), the busiest hour, the times someone was there, the
 * summary video and the face shots (files next to it in the ZIP).
 */
object DayReport {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun hhmm(ms: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    private fun hourLabel(h: Int): String {
        val h12 = if (h % 12 == 0) 12 else h % 12
        val part = when (h) {
            in 0..4 -> "بالليل"
            in 5..11 -> "الصبح"
            in 12..15 -> "الضهر"
            in 16..18 -> "العصر"
            else -> "بالليل"
        }
        return "$h12 $part"
    }

    fun html(r: JSONObject): String {
        val day = r.optString("day")
        val date = if (day.length == 8) "${day.substring(6, 8)}/${day.substring(4, 6)}/${day.substring(0, 4)}" else day
        val hours = r.optJSONArray("hours")
        val visits = IntArray(24) { hours?.optJSONObject(it)?.optInt("visits") ?: 0 }
        val peak = IntArray(24) { hours?.optJSONObject(it)?.optInt("peak") ?: 0 }
        val maxV = maxOf(1, visits.maxOrNull() ?: 1)
        val busiest = visits.indices.maxByOrNull { visits[it] * 100 + peak[it] }?.takeIf { visits[it] > 0 || peak[it] > 0 }
        val seg = r.optJSONArray("seg")
        val faces = r.optJSONArray("faces")
        val summary = r.optString("summary").takeIf { it.isNotEmpty() && it != "null" }
        val sumMin = r.optLong("summarySec") / 60
        val sumMb = r.optLong("summaryBytes") / 1048576.0

        val sb = StringBuilder()
        sb.append(
            """<!DOCTYPE html><html dir="rtl" lang="ar"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>FlipGuard — تقرير $date</title>
<style>
body{font-family:"Segoe UI",Tahoma,sans-serif;background:#f6f4f5;color:#222;margin:0;padding:24px;font-size:18px}
h1{font-size:30px;margin:0 0 4px}h2{font-size:22px;margin:28px 0 10px}
.sub{color:#666}.cards{display:flex;flex-wrap:wrap;gap:12px;margin-top:16px}
.card{background:#fff;border-radius:14px;padding:14px 18px;min-width:150px;box-shadow:0 1px 3px #0001}
.card b{display:block;font-size:30px;color:#c2185b}
.bars{display:flex;align-items:flex-end;gap:4px;height:200px;background:#fff;border-radius:14px;padding:14px 10px 6px;direction:ltr}
.bar{flex:1;display:flex;flex-direction:column;justify-content:flex-end;align-items:center;height:100%}
.bar i{display:block;width:100%;background:#c2185b;border-radius:4px 4px 0 0;min-height:2px}
.bar i.z{background:#ddd}.bar span{font-size:11px;color:#777;margin-top:4px}.bar em{font-size:11px;color:#333;font-style:normal}
table{border-collapse:collapse;background:#fff;border-radius:14px;overflow:hidden;width:100%;max-width:620px}
td,th{padding:8px 12px;border-bottom:1px solid #eee;text-align:right}
.faces{display:flex;flex-wrap:wrap;gap:10px}.faces figure{margin:0;background:#fff;border-radius:12px;padding:6px;text-align:center}
.faces img{width:150px;height:150px;object-fit:cover;border-radius:8px;display:block}.faces figcaption{font-size:14px;color:#555}
video{max-width:100%;border-radius:14px;background:#000}
</style></head><body>"""
        )
        sb.append("<h1>تقرير يوم $date</h1><div class=\"sub\">${esc(r.optString("camera", "FlipGuard"))}</div>")
        sb.append("<div class=\"cards\">")
        sb.append("<div class=\"card\"><b>${r.optInt("visits")}</b>زيارة</div>")
        if (busiest != null) sb.append("<div class=\"card\"><b>${hourLabel(busiest)}</b>أزحم ساعة</div>")
        sb.append("<div class=\"card\"><b>${peak.maxOrNull() ?: 0}</b>أكتر عدد في نفس الوقت</div>")
        sb.append("<div class=\"card\"><b>${faces?.length() ?: 0}</b>لقطة وش</div>")
        sb.append("<div class=\"card\"><b>${r.optLong("recordedMin") / 60}س ${r.optLong("recordedMin") % 60}د</b>اتسجل</div>")
        sb.append("</div>")

        sb.append("<h2>الزيارات في كل ساعة</h2><div class=\"bars\">")
        for (h in 0 until 24) {
            val pct = visits[h] * 100 / maxV
            sb.append("<div class=\"bar\" title=\"${hourLabel(h)}: ${visits[h]} زيارة، أكتر عدد ${peak[h]}\">")
            if (visits[h] > 0) sb.append("<em>${visits[h]}</em>")
            sb.append("<i class=\"${if (visits[h] == 0) "z" else ""}\" style=\"height:${maxOf(pct, 1)}%\"></i><span>$h</span></div>")
        }
        sb.append("</div>")

        sb.append("<h2>ملخص الفيديو</h2>")
        if (summary != null) {
            sb.append("<p>كل اللحظات اللي كان فيها حد: ${sumMin} دقيقة، ${"%.0f".format(sumMb)} ميجا (${esc(r.optString("codec"))}).</p>")
            sb.append("<video controls preload=\"metadata\" src=\"${esc(summary)}\"></video>")
        } else {
            sb.append("<p class=\"sub\">مفيش ملخص فيديو لليوم ده (محدش ظهر، أو اليوم ده قبل ما الميزة تشتغل).</p>")
        }

        if (seg != null && seg.length() > 0) {
            sb.append("<h2>الأوقات اللي كان فيها حد</h2><table><tr><th>من</th><th>لحد</th><th>المدة</th><th>عدد</th></tr>")
            for (i in 0 until seg.length()) {
                val a = seg.optJSONArray(i) ?: continue
                val s = a.optLong(0)
                val e = a.optLong(1)
                val secs = ((e - s) / 1000).coerceAtLeast(1)
                val dur = if (secs >= 60) "${secs / 60} د ${secs % 60} ث" else "$secs ث"
                sb.append("<tr><td>${hhmm(s)}</td><td>${hhmm(e)}</td><td>$dur</td><td>${a.optLong(2, 1)}</td></tr>")
            }
            sb.append("</table>")
        }

        if (faces != null && faces.length() > 0) {
            sb.append("<h2>الوشوش</h2><div class=\"faces\">")
            for (i in 0 until faces.length()) {
                val n = faces.optString(i)
                val t = n.removePrefix("FACE_").take(15).let { s -> if (s.length >= 13) "${s.substring(9, 11)}:${s.substring(11, 13)}" else "" }
                sb.append("<figure><a href=\"faces/${esc(n)}\"><img loading=\"lazy\" src=\"faces/${esc(n)}\"></a><figcaption>$t</figcaption></figure>")
            }
            sb.append("</div>")
        }
        sb.append("<p class=\"sub\" style=\"margin-top:30px\">اتعمل بـ FlipGuard</p></body></html>")
        return sb.toString()
    }
}
