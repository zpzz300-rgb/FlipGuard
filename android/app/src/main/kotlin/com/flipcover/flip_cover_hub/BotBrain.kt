package com.flipcover.flip_cover_hub

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Telegram bot's "smart" side:
 *  - AiNotes: every Gemini description of an alert snapshot is kept (time + text), so /find can search them.
 *  - find(): answers a question ("when was the last time a woman came in?") from the notes
 *    and the visit log of the last 7 days, using Gemini on text only.
 *  - voice(): turns a spoken order (Telegram voice note) into one of the bot's commands.
 *  - viewers: extra chats that may only look (snap/status/report/prayer/find), never control.
 */
object BotBrain {
    private const val PREFS = "flipguard_bot"
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- notes ----
    private fun notesFile(ctx: Context) = File(ctx.applicationContext.filesDir, "ai_notes.jsonl")

    @Synchronized
    fun addNote(ctx: Context, text: String) {
        if (text.isBlank()) return
        try {
            val f = notesFile(ctx)
            val line = JSONObject().put("t", System.currentTimeMillis()).put("x", text.take(300)).toString()
            f.appendText(line + "\n")
            if (f.length() > 200_000) {
                val keep = f.readLines().takeLast(400)
                f.writeText(keep.joinToString("\n") + "\n")
            }
        } catch (_: Exception) {
        }
    }

    private fun clock(ms: Long) = SimpleDateFormat("EEEE d/M HH:mm", Locale("ar")).format(Date(ms))

    private fun recentNotes(ctx: Context, days: Int): String {
        val since = System.currentTimeMillis() - days * 86_400_000L
        val f = notesFile(ctx)
        if (!f.exists()) return ""
        return f.readLines().mapNotNull {
            try {
                val o = JSONObject(it)
                if (o.optLong("t") >= since) "${clock(o.optLong("t"))}: ${o.optString("x")}" else null
            } catch (_: Exception) {
                null
            }
        }.takeLast(120).joinToString("\n")
    }

    private fun visitSummary(ctx: Context, days: Int): String {
        val sb = StringBuilder()
        val now = System.currentTimeMillis()
        val fmtDay = SimpleDateFormat("yyyyMMdd", Locale.US)
        for (i in 0 until days) {
            val ms = now - i * 86_400_000L
            val o = try {
                ActivityLog.read(ctx, fmtDay.format(Date(ms)))
            } catch (_: Exception) {
                continue
            }
            val seg = o.optJSONArray("seg") ?: continue
            if (seg.length() == 0) continue
            sb.append(SimpleDateFormat("EEEE d/M", Locale("ar")).format(Date(ms))).append(": ")
            val hm = SimpleDateFormat("HH:mm", Locale.US)
            for (k in 0 until minOf(seg.length(), 40)) {
                val s = seg.optJSONArray(k) ?: continue
                sb.append(hm.format(Date(s.optLong(0)))).append('-').append(hm.format(Date(s.optLong(1))))
                    .append(" (").append(s.optInt(2)).append(" أشخاص) ")
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun find(ctx: Context, question: String): String {
        val notes = recentNotes(ctx, 7)
        val visits = visitSummary(ctx, 7)
        if (notes.isEmpty() && visits.isEmpty()) {
            return "مفيش سجل لسه أدور فيه. السجل بيتملي مع الإنذارات والزيارات."
        }
        val prompt = "إنت مساعد كاميرا مراقبة محل. عندك سجل آخر أسبوع. جاوب على السؤال بالعامية المصرية في سطرين بالكتير، " +
            "من السجل بس، وما تألفش حاجة مش موجودة. لو مش لاقي قول كده.\n\n" +
            "وصف اللقطات اللي اتصورت:\n" + notes.ifEmpty { "(مفيش)" } + "\n\nأوقات تواجد ناس في الصورة:\n" +
            visits.ifEmpty { "(مفيش)" } + "\n\nالسؤال: " + question
        val (text, err) = GeminiClient.askMedia(ctx, null, null, null, prompt)
        return text ?: ("ما قدرتش أدور: " + (err ?: "مفيش رد"))
    }

    // ---- voice orders ----
    private val ORDERS = setOf(
        "snap", "flash", "bell", "status", "report", "light_on", "light_off", "live",
        "audio", "video", "av", "pause", "resume", "arm", "disarm", "prayer"
    )

    /** One command text like "/snap" or "/say كلام", or null when it isn't an order. */
    fun voiceToCommand(ctx: Context, audio: ByteArray, mime: String): Pair<String?, String?> {
        val prompt = "ده أمر صوتي لكاميرا مراقبة. اسمعه وارجع سطر واحد بس من غير شرح: " +
            "كلمة واحدة من القائمة دي: " + ORDERS.joinToString(", ") + ". " +
            "(snap=صورة، flash=صورة بفلاش، bell=جرس، status=الحالة، report=تقرير، light_on/light_off=النور، " +
            "live=بث، audio/video/av=وضع التسجيل، pause/resume=وقف/كمّل، arm/disarm=الإنذار، prayer=مواعيد الصلاة). " +
            "ولو قال 'قول' أو 'قله' وبعدها كلام، ارجع: say: ثم الكلام. ولو مش أمر ارجع: none"
        val (text, err) = GeminiClient.askMedia(ctx, null, audio, mime, prompt)
        if (text == null) return null to err
        val t = text.trim().trim('`', '"', '.', ' ').lowercase()
        if (t.startsWith("say:") || t.startsWith("say ")) {
            val said = text.trim().substringAfter(':', text.trim().substringAfter(' ')).trim()
            return if (said.isNotEmpty()) "/say $said" to null else null to "ما فهمتش الكلام"
        }
        val word = t.split(Regex("\\s+")).firstOrNull() ?: ""
        return if (word in ORDERS) "/$word" to null else null to "ما فهمتش أمر"
    }

    fun voiceMode(ctx: Context) = prefs(ctx).getBoolean("voice_cmd", false)
    fun setVoiceMode(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("voice_cmd", on).apply()

    // ---- viewers (look-only chats) ----
    fun viewers(ctx: Context): List<String> =
        (prefs(ctx).getString("viewers", "") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun isViewer(ctx: Context, chat: String) = chat in viewers(ctx)

    fun addViewer(ctx: Context, chat: String) {
        val v = (viewers(ctx) + chat).distinct()
        prefs(ctx).edit().putString("viewers", v.joinToString(",")).apply()
    }

    fun removeViewer(ctx: Context, chat: String) {
        prefs(ctx).edit().putString("viewers", viewers(ctx).filter { it != chat }.joinToString(",")).apply()
    }
}
