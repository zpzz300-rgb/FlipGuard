package com.flipcover.flip_cover_hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gemini (cloud AI) with the owner's own API key: describes an alert photo in one or two
 * Egyptian Arabic sentences. Only a small JPEG is sent, and a monthly cap keeps the bill
 * predictable. Blocking calls: worker threads only.
 */
object GeminiClient {
    private const val URL_FMT = "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent"
    private const val AI_PREFS = "flip_ai_prefs" // shared with the camera tab's AI settings

    private const val PROMPT =
        "إنت كاميرا مراقبة في محل. اوصف اللي في الصورة في جملة أو اتنين قصيرين بالعامية المصرية: " +
            "مين موجود (راجل، ست، طفل، وعددهم)، لابسين إيه، وبيعملوا إيه، ولو فيه حاجة شكلها مريب قولها. " +
            "ما تخمّنش أسامي ولا هوية حد. لو مفيش حد في الصورة قول: مفيش حد ظاهر."

    fun key(ctx: Context): String =
        (ctx.getSharedPreferences(AI_PREFS, Context.MODE_PRIVATE).getString("gemini_key", "") ?: "").trim()

    fun setKey(ctx: Context, key: String) {
        ctx.getSharedPreferences(AI_PREFS, Context.MODE_PRIVATE).edit().putString("gemini_key", key.trim()).apply()
    }

    private fun month() = SimpleDateFormat("yyyyMM", Locale.US).format(Date())

    /** Calls used this month. */
    fun used(ctx: Context): Int {
        val p = ctx.getSharedPreferences(AI_PREFS, Context.MODE_PRIVATE)
        return if (p.getString("usage_month", "") == month()) p.getInt("usage_count", 0) else 0
    }

    /** Takes one call from this month's allowance; false when the cap is reached. */
    @Synchronized
    fun take(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(AI_PREFS, Context.MODE_PRIVATE)
        val m = month()
        val n = if (p.getString("usage_month", "") == m) p.getInt("usage_count", 0) else 0
        if (n >= CctvPrefs.geminiCap(ctx)) return false
        p.edit().putString("usage_month", m).putInt("usage_count", n + 1).apply()
        return true
    }

    /**
     * What the owner asks for himself (questions, spoken words, "describe this photo") has its own
     * monthly allowance, so automatic alert descriptions can't use it up. Google's own free
     * limit still applies on top (then the answer says the credit ran out).
     */
    private const val OWNER_CAP = 3000

    @Synchronized
    fun takeOwner(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(AI_PREFS, Context.MODE_PRIVATE)
        val m = month()
        val n = if (p.getString("owner_month", "") == m) p.getInt("owner_count", 0) else 0
        if (n >= OWNER_CAP) return false
        p.edit().putString("owner_month", m).putInt("owner_count", n + 1).apply()
        return true
    }

    /** One- or two-sentence Arabic description of [jpeg], or null (no key, cap, network, error). */
    fun describe(ctx: Context, jpeg: ByteArray): String? {
        val k = key(ctx)
        if (k.isEmpty() || !take(ctx)) return null
        val small = shrink(jpeg) ?: return null
        val d = call(k, small, null, null, PROMPT).first
        if (d != null) BotBrain.addNote(ctx, d)
        return d
    }

    /** Multimodal Gemini analysis for snapshot image and/or recorded audio clip (.m4a/.mp3/.wav). */
    fun askMedia(
        ctx: Context,
        jpeg: ByteArray?,
        audio: ByteArray? = null,
        audioMime: String? = null,
        prompt: String = "اوصف اللي في اللقطة دي بوضوح بالعامية المصرية."
    ): Pair<String?, String?> {
        val k = key(ctx)
        if (k.isEmpty()) return null to "مفيش مفتاح Gemini محفوظ على الموبايل ده"
        if (!takeOwner(ctx)) return null to "وصلت للحد الشهري لأسئلتك ($OWNER_CAP في الشهر)"
        val small = jpeg?.let { shrink(it) }
        val safeAudio = audio?.takeIf { it.size <= 8 * 1024 * 1024 }
        if (audio != null && safeAudio == null) return null to "الملف الصوتي أكبر من 8 ميجا"
        return call(k, small, safeAudio, audioMime, prompt.ifBlank { PROMPT })
    }

    /**
     * A question about several photos at once (the owner asks the camera in Telegram): the
     * photos are sent in order, [prompt] says which is which. Returns (answer, error).
     */
    fun askImages(ctx: Context, images: List<ByteArray>, prompt: String): Pair<String?, String?> {
        val k = key(ctx)
        if (k.isEmpty()) return null to "مفيش مفتاح Gemini محفوظ على الموبايل ده"
        if (!takeOwner(ctx)) return null to "وصلت للحد الشهري لأسئلتك ($OWNER_CAP في الشهر)"
        val small = images.mapNotNull { shrink(it) }
        return call(k, small.firstOrNull(), null, null, prompt, small.drop(1), 500)
    }

    /**
     * Checks a key with a tiny text request: (ok, message). Google's "503 overloaded" says
     * nothing about the key, so then the key is checked by listing models (no AI call): a key
     * that lists fine is kept, and the alerts simply retry later.
     */
    fun test(key: String): Pair<Boolean, String> {
        val k = key.trim()
        val (text, err) = call(k, null, null, null, "قول كلمة واحدة: تمام")
        if (text != null) return true to "✓ المفتاح شغال"
        if (err != null && err.startsWith(BUSY)) {
            return when (keyListsModels(k)) {
                true -> true to "✓ المفتاح سليم واتحفظ. جوجل زحمة دلوقتي، والتطبيق هيستخدمه لوحده أول ما يفضى"
                false -> false to "المفتاح غلط أو مش متفعّل"
                // Google is down for this check too: a key that looks right is kept anyway,
                // instead of refusing every key while their servers are busy.
                null -> if (looksLikeKey(k)) true to "✓ المفتاح اتحفظ. جوجل مش بيرد دلوقتي، وهيتجرب لوحده بعدين"
                else false to "$err. جرّب كمان شوية"
            }
        }
        // 429 = the key works but is out of requests for now: keep it.
        if (err != null && err.startsWith("خلص الرصيد")) return true to "✓ المفتاح سليم واتحفظ، بس $err. هيشتغل لما الحد يتجدد"
        return false to (err ?: "مفيش رد")
    }

    private const val BUSY_PREFIX = "سيرفر جوجل زحمة"
    private const val BUSY = BUSY_PREFIX

    // Tried in order: when one model is overloaded (503) or gone (404), the next one answers.
    // Checked 2026-12-06 with a new key: 2.5/2.0 answer 404 "no longer available to new users"
    // and gemini-flash-latest was 503 (high demand), while the 3.x models answered in 1-5 s.
    // From the Flip, gemini-3.5-flash hung > 40 s while 3.5-flash-lite answered in 0.7 s:
    // the quick ones first, and a model that doesn't answer in time hands over to the next.
    private val MODELS = listOf(
        "gemini-3.5-flash-lite", "gemini-flash-lite-latest", "gemini-3.1-flash-lite",
        "gemini-3.5-flash", "gemini-3-flash-preview", "gemini-flash-latest"
    )
    private const val SLOW = "$BUSY_PREFIX (مفيش رد في الوقت)"

    private fun looksLikeKey(k: String) = k.length in 30..80 && k.none { it.isWhitespace() }

    /** true = key valid, false = key refused, null = could not tell. */
    private fun keyListsModels(key: String): Boolean? = try {
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("x-goog-api-key", key)
        val code = c.responseCode
        c.disconnect()
        when (code) {
            in 200..299 -> true
            400, 401, 403 -> false
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun call(
        key: String,
        jpeg: ByteArray?,
        audio: ByteArray? = null,
        audioMime: String? = null,
        prompt: String = PROMPT,
        more: List<ByteArray> = emptyList(),
        maxTokens: Int = 0
    ): Pair<String?, String?> {
        var last: Pair<String?, String?> = null to "مفيش رد"
        for (model in MODELS) {
            for (attempt in 0..1) {
                val r = callOnce(model, key, jpeg, audio, audioMime, prompt, more, maxTokens)
                if (r.first != null) return r
                last = r
                val err = r.second ?: ""
                // Only "busy" is worth a second try; a model that timed out goes straight to the next.
                if (!err.startsWith(BUSY) || err == SLOW) break
                Thread.sleep(if (attempt == 0) 1500L else 0L)
            }
            val err = last.second ?: ""
            // Key refused / quota / no network: another model won't help.
            if (!err.startsWith(BUSY) && !err.startsWith("الموديل")) return last
        }
        return last
    }

    private fun callOnce(
        model: String,
        key: String,
        jpeg: ByteArray?,
        audio: ByteArray?,
        audioMime: String?,
        prompt: String,
        more: List<ByteArray> = emptyList(),
        maxTokens: Int = 0
    ): Pair<String?, String?> {
        return try {
            val parts = JSONArray().put(JSONObject().put("text", prompt))
            if (jpeg != null) {
                parts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject().put("mime_type", "image/jpeg").put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                    )
                )
            }
            for (m in more) {
                parts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject().put("mime_type", "image/jpeg").put("data", Base64.encodeToString(m, Base64.NO_WRAP))
                    )
                )
            }
            if (audio != null && !audioMime.isNullOrBlank()) {
                parts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject().put("mime_type", audioMime).put("data", Base64.encodeToString(audio, Base64.NO_WRAP))
                    )
                )
            }
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                .put("generationConfig", JSONObject().put("maxOutputTokens", if (maxTokens > 0) maxTokens else if (audio != null) 450 else 280).put("temperature", 0.3))
            val c = URL(URL_FMT.format(model)).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 12_000
            c.readTimeout = if (audio != null || more.isNotEmpty()) 28_000 else 18_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            c.disconnect()
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                }
                // Never the key itself: model, code and Google's own reason, for adb logcat.
                android.util.Log.w("GeminiClient", "model=$model http=$code msg=${msg?.take(200)}")
                return null to when (code) {
                    400 -> if (msg != null && msg.contains("location", true)) "جوجل مش بيدعم Gemini من البلد دي ($msg)"
                    else "المفتاح غلط أو مش متفعّل" + (msg?.let { " ($it)" } ?: "")
                    401, 403 -> "المفتاح غلط أو مش متفعّل" + (msg?.let { " ($it)" } ?: "")
                    429 -> "خلص الرصيد المجاني أو طلبات كتير ورا بعض"
                    404 -> "الموديل $model مش موجود"
                    500, 502, 503, 504 -> "$BUSY (خطأ $code)"
                    else -> "خطأ $code" + (msg?.let { " ($it)" } ?: "")
                }
            }
            val out = StringBuilder()
            val cand = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
            val ps = cand?.optJSONObject("content")?.optJSONArray("parts")
            if (ps != null) for (i in 0 until ps.length()) out.append(ps.optJSONObject(i)?.optString("text") ?: "")
            val s = out.toString().trim()
            if (s.isEmpty()) null to "رد فاضي" else s.take(if (more.isNotEmpty()) 1200 else 600) to null
        } catch (e: Exception) {
            android.util.Log.w("GeminiClient", "model=$model ${e.javaClass.simpleName}: ${e.message?.take(120)}")
            // Before, every failure (even a slow model) read "no internet" and stopped the search.
            null to when (e) {
                is java.net.SocketTimeoutException -> SLOW
                is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException -> "مفيش إنترنت"
                else -> "$BUSY (${e.javaClass.simpleName})"
            }
        }
    }

    /** At most 768 px, JPEG 70: cheap and quick to send. */
    private fun shrink(jpeg: ByteArray): ByteArray? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 768) s *= 2
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = s })
        if (b == null) null else {
            val sc = minOf(1f, 768f / maxOf(b.width, b.height))
            val r = if (sc < 1f) Bitmap.createScaledBitmap(b, (b.width * sc).toInt(), (b.height * sc).toInt(), true) else b
            val out = ByteArrayOutputStream()
            r.compress(Bitmap.CompressFormat.JPEG, 70, out)
            if (r !== b) r.recycle()
            b.recycle()
            out.toByteArray()
        }
    } catch (_: Throwable) {
        null
    }
}
