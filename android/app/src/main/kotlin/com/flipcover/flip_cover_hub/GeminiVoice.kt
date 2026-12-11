package com.flipcover.flip_cover_hub

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Spoken announcements with Gemini's text-to-speech (v2.5): a clear man's voice in Egyptian
 * Arabic instead of the phone's robotic one. Uses the owner's Gemini key and its monthly cap.
 * Every sentence is kept on the phone after the first time, so the ready-made phrases play
 * at once, cost nothing again and work without internet. Blocking calls: worker threads only.
 */
object GeminiVoice {
    // Tried in order; the one that answers is remembered. Google renames preview models.
    private val MODELS = listOf(
        "gemini-2.5-flash-preview-tts",
        "gemini-3.8-flash-tts",
        "gemini-3.1-flash-tts-preview",
        "gemini-3.8-flash-lite-tts",
    )
    /** Gemini voices the owner can pick (settings «صوت الكلام» or /tts). */
    val VOICES = listOf("Charon", "Puck", "Fenrir", "Kore", "Aoede")
    const val DEFAULT_VOICE = "Charon"
    private const val URL_FMT = "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent"
    private const val PREFS = "flip_ai_prefs"
    private const val MAX_CACHE = 80

    // Plain and natural, like Gemini talking normally (the old "polite shop man" style sounded
    // like a TV drama and made people in the shop laugh, 2026-12-10).
    private const val STYLE =
        "قول الكلام ده بالمصري بشكل عادي وطبيعي خالص، زي ما حد بيتكلم في التليفون، من غير تمثيل " +
            "ولا مبالغة. قوله زي ما هو بالظبط:\n"

    /** The phrases on the live page: made ahead of time so they play instantly. */
    val PRESETS = listOf(
        "لو سمحت استنى، صاحب المحل جاي حالاً",
        "أهلاً بيك، ثواني وهكون معاك",
        "المكان متراقب بالكاميرا والتسجيل شغال",
        "ممنوع الدخول هنا، اتفضل برا لو سمحت",
    )

    class Pcm(val data: ByteArray, val rate: Int)

    @Volatile var lastError: String? = null
        private set

    private fun dir(ctx: Context) = File(ctx.filesDir, "voice").apply { mkdirs() }

    fun voice(ctx: Context): String = CctvPrefs.ttsVoice(ctx).takeIf { it in VOICES } ?: DEFAULT_VOICE

    @Volatile private var curVoice = DEFAULT_VOICE

    private fun hash(text: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest("$curVoice|v2|${text.trim()}".toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun cached(ctx: Context, text: String): Pcm? {
        val h = hash(text)
        val f = dir(ctx).listFiles()?.firstOrNull { it.name.startsWith(h + "_") && it.name.endsWith(".pcm") } ?: return null
        val rate = f.name.substringAfter('_').removeSuffix(".pcm").toIntOrNull() ?: return null
        return try {
            f.setLastModified(System.currentTimeMillis())
            Pcm(f.readBytes(), rate)
        } catch (_: Exception) {
            null
        }
    }

    fun isCached(ctx: Context, text: String): Boolean {
        curVoice = voice(ctx)
        return cached(ctx, text) != null
    }

    /** The sentence as 16-bit mono PCM, from the phone or from Gemini; null when not possible. */
    fun get(ctx: Context, text: String): Pcm? {
        val t = text.trim().take(400)
        if (t.isEmpty()) return null
        curVoice = voice(ctx)
        cached(ctx, t)?.let { return it }
        val key = GeminiClient.key(ctx)
        if (key.isEmpty()) {
            lastError = "مفيش مفتاح Gemini"
            return null
        }
        if (!GeminiClient.takeOwner(ctx)) {
            lastError = "خلص حد Gemini الشهري"
            return null
        }
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val known = p.getString("tts_model", null)
        val order = (listOfNotNull(known) + MODELS).distinct()
        for (m in order) {
            val r = call(key, m, t, curVoice)
            if (r != null) {
                if (m != known) p.edit().putString("tts_model", m).apply()
                save(ctx, t, r)
                lastError = null
                return r
            }
            if (lastError?.startsWith("model") != true) break // only a missing model tries the next one
        }
        return null
    }

    /** Makes the ready-made phrases ahead of time (one by one, skipping the ones already here). */
    @Volatile private var warming = false

    fun prewarm(ctx: Context) {
        val app = ctx.applicationContext
        if (warming || GeminiClient.key(app).isEmpty()) return
        warming = true
        Thread {
            try {
                for (s in PRESETS) {
                    if (isCached(app, s)) continue
                    if (get(app, s) == null) break
                    Thread.sleep(1500) // gentle with the free quota
                }
            } catch (_: Exception) {
            } finally {
                warming = false
            }
        }.start()
    }

    private fun save(ctx: Context, text: String, pcm: Pcm) {
        try {
            File(dir(ctx), "${hash(text)}_${pcm.rate}.pcm").writeBytes(pcm.data)
            val all = dir(ctx).listFiles()?.sortedByDescending { it.lastModified() } ?: return
            // Keep the newest; never drop the ready-made phrases.
            val keep = PRESETS.map { hash(it) }.toSet()
            all.drop(MAX_CACHE).filter { f -> keep.none { f.name.startsWith(it) } }.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    private fun call(key: String, model: String, text: String, voiceName: String): Pcm? {
        return try {
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", STYLE + text)))))
                .put(
                    "generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put(
                            "speechConfig", JSONObject().put(
                                "voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                            )
                        )
                )
            val c = URL(URL_FMT.format(model)).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 10_000
            c.readTimeout = 40_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val resp = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            c.disconnect()
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(resp).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                } ?: ""
                lastError = when {
                    code == 404 || (code == 400 && (msg.contains("model", true) || msg.contains("modality", true))) -> "model $model: $code $msg"
                    code == 429 -> "طلبات كتير أو خلص الرصيد المجاني"
                    code in 401..403 -> "المفتاح غلط أو مش متفعّل"
                    else -> "خطأ $code"
                }
                android.util.Log.i("FlipGuard", "voice: $model → $code ${msg.take(160)}")
                return null
            }
            val parts = JSONObject(resp).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: run {
                lastError = "رد فاضي"
                return null
            }
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.let { it.optJSONObject("inlineData") ?: it.optJSONObject("inline_data") } ?: continue
                val mime = inline.optString("mimeType", inline.optString("mime_type", ""))
                val data = Base64.decode(inline.optString("data", ""), Base64.DEFAULT)
                if (data.size < 2000) continue
                val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                android.util.Log.i("FlipGuard", "voice: $model made ${data.size / 1024} KB ($mime)")
                return Pcm(data, rate)
            }
            lastError = "مفيش صوت في الرد"
            null
        } catch (e: Exception) {
            lastError = "مفيش إنترنت"
            null
        }
    }
}
