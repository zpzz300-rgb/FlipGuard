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
    // Google's alias for its current Flash model, so the app keeps working as models change.
    private const val MODEL = "gemini-flash-latest"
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

    /** One- or two-sentence Arabic description of [jpeg], or null (no key, cap, network, error). */
    fun describe(ctx: Context, jpeg: ByteArray): String? {
        val k = key(ctx)
        if (k.isEmpty() || !take(ctx)) return null
        val small = shrink(jpeg) ?: return null
        return call(k, small).first
    }

    /** Checks a key with a tiny text request: (ok, message). */
    fun test(key: String): Pair<Boolean, String> {
        val (text, err) = call(key.trim(), null, "قول كلمة واحدة: تمام")
        return if (text != null) true to "✓ المفتاح شغال" else false to (err ?: "مفيش رد")
    }

    private fun call(key: String, jpeg: ByteArray?, prompt: String = PROMPT): Pair<String?, String?> {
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
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                .put("generationConfig", JSONObject().put("maxOutputTokens", 200).put("temperature", 0.3))
            val c = URL(URL_FMT.format(MODEL)).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 10_000
            c.readTimeout = 25_000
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
                return null to when (code) {
                    400, 401, 403 -> "المفتاح غلط أو مش متفعّل" + (msg?.let { " ($it)" } ?: "")
                    429 -> "خلص الرصيد المجاني أو طلبات كتير ورا بعض"
                    else -> "خطأ $code"
                }
            }
            val out = StringBuilder()
            val cand = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
            val ps = cand?.optJSONObject("content")?.optJSONArray("parts")
            if (ps != null) for (i in 0 until ps.length()) out.append(ps.optJSONObject(i)?.optString("text") ?: "")
            val s = out.toString().trim()
            if (s.isEmpty()) null to "رد فاضي" else s.take(600) to null
        } catch (e: Exception) {
            null to "مفيش إنترنت"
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
