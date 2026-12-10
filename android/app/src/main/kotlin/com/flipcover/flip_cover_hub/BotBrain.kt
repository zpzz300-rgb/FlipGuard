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

    private val NOW_WORDS = listOf("دلوقتي", "دلوقت", "الآن", "الان", "حالا", "حاليا", "حالياً", "في اللحظة", "لسه", "قدام الكاميرا", "بيعمل", "بيعملوا")
    private val SEE_WORDS = listOf("لابس", "لابسة", "لابسين", "لون", "تيشيرت", "قميص", "جاكت", "شنطة", "نضارة", "حجاب", "طرحة", "كاب", "شكله", "شكلها", "بيحمل", "ماسك", "ماسكة", "طويل", "قصير", "أحمر", "احمر", "أزرق", "ازرق", "أخضر", "اخضر", "أصفر", "اصفر", "أسود", "اسود", "أبيض", "ابيض")

    /**
     * "Ask the camera": the owner types a question in Telegram ("كام واحد جه النهارده؟",
     * "في حد لابس تيشيرت أحمر؟", "فيه كام شخص دلوقتي؟"). The answer comes from today's numbers,
     * the visit log, who the owner named, Gemini's notes, today's whole-person photos and,
     * for "now" questions, a fresh photo. Blocking: worker thread only.
     */
    fun ask(ctx: Context, question: String, live: () -> ByteArray?): String {
        if (GeminiClient.key(ctx).isEmpty()) return "عشان أجاوب على الأسئلة محتاج مفتاح Gemini في إعدادات التطبيق."
        val q = question.trim()
        val now = System.currentTimeMillis()
        val wantLive = NOW_WORDS.any { q.contains(it) }
        val images = ArrayList<ByteArray>()
        val labels = StringBuilder()
        if (wantLive) {
            live()?.let {
                images += it
                labels.append("الصورة 1: لقطة حية من الكاميرا الآن (").append(SimpleDateFormat("HH:mm", Locale.US).format(Date(now))).append(")\n")
            }
        }
        // Today's photos of people (clothes visible), spread over the day.
        val shots = VisitShots.today(ctx, if (wantLive) 12 else 14)
        for ((hm, jpeg) in shots) {
            images += jpeg
            labels.append("الصورة ").append(images.size).append(": شخص دخل الساعة ").append(hm).append('\n')
        }
        val st = StringBuilder()
        st.append("الوقت دلوقتي: ").append(clock(now)).append('\n')
        st.append("أرقام النهارده: زيارات=").append(DailyStats.get(ctx, DailyStats.VISITS))
            .append("، إنذارات=").append(DailyStats.get(ctx, DailyStats.ALERTS))
            .append("، لقطات وشوش=").append(DailyStats.get(ctx, DailyStats.FACES)).append('\n')
        // Who the owner named, with times.
        try {
            val tags = FaceBook.shotTags(ctx)
            val who = LinkedHashMap<String, MutableList<String>>()
            for ((fn, _) in FaceCollector.todayShots(ctx)) {
                val p = tags[fn]?.get("person") as? String ?: continue
                val hm = fn.substringAfter('_').substringAfter('_').take(4).let { if (it.length == 4) it.take(2) + ":" + it.drop(2) else "" }
                who.getOrPut(p) { ArrayList() } += hm
            }
            if (who.isNotEmpty()) st.append("ناس معروفين جُم النهارده: ").append(who.entries.joinToString("، ") { "${it.key} (${it.value.joinToString(" ")})" }).append('\n')
        } catch (_: Throwable) {
        }
        val visits = visitSummary(ctx, 1)
        if (visits.isNotBlank()) st.append("أوقات وجود ناس النهارده (وأقصى عدد مع بعض):\n").append(visits)
        val notes = recentNotes(ctx, 1)
        if (notes.isNotBlank()) st.append("وصف لقطات الإنذار النهارده:\n").append(notes.lines().takeLast(25).joinToString("\n")).append('\n')
        try {
            val ev = DailyStats.events(ctx)
            val lines = ArrayList<String>()
            for (i in maxOf(0, ev.length() - 25) until ev.length()) {
                val o = ev.optJSONObject(i) ?: continue
                lines += SimpleDateFormat("HH:mm", Locale.US).format(Date(o.optLong("ts"))) + " " + o.optString("x")
            }
            if (lines.isNotEmpty()) st.append("أحداث النهارده:\n").append(lines.joinToString("\n")).append('\n')
        } catch (_: Throwable) {
        }
        val prompt = "إنت مساعد كاميرا مراقبة في محل، وصاحب المحل بيسألك. جاوب بالعامية المصرية في سطر أو اتنين، " +
            "واضح ومباشر، بالأرقام لو السؤال عن عدد. اعتمد على المعلومات والصور اللي تحت بس ومتألفش. " +
            "الزيارات رقم تقريبي بيتحسب من حركة ناس قدام الكاميرا (نفس الشخص لو خرج ورجع ممكن يتعدّ مرتين). " +
            "الصور مش كل اللي دخلوا، هي عينة صغيرة بتتاخد كل حوالي دقيقة وتتخزن النهارده بس: قول كده لو بتحكم من الصور، " +
            "ولو السؤال عن حاجة مش ظاهرة في الصور قول إنك ما شفتهاش في اللقطات اللي معاك بدل ما تنفيها نهائياً. " +
            "لو السؤال عن عدد الناس دلوقتي، عدّهم من اللقطة الحية. ما تخمّنش هوية حد ولا اسمه من وشه إلا من القايمة المكتوبة.\n\n" +
            "المعلومات:\n" + st + "\nالصور بالترتيب:\n" + labels.toString().ifBlank { "(مفيش صور متخزنة لسه)\n" } +
            "\nسؤال صاحب المحل: " + q
        val (text, err) = GeminiClient.askImages(ctx, images, prompt)
        return text ?: ("ما قدرتش أجاوب: " + (err ?: "مفيش رد"))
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
