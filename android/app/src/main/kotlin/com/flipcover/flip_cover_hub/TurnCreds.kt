package com.flipcover.flip_cover_hub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.net.HttpURLConnection
import java.net.URL

/**
 * TURN relay for the live view: when the two phones can't reach each other directly (mobile
 * data / CGNAT), the picture goes through a relay server instead of failing.
 *
 * Two ways to set it up (settings → المشاهدة من بعيد):
 *  - Cloudflare: the owner pastes the TURN key id + API token; short-lived credentials (24 h)
 *    are made from them here and handed to each viewer inside its sealed answer.
 *  - Any other TURN server (metered.ca, coturn): a fixed url, user name and password.
 * The secret token never leaves the camera phone; viewers only get the 24-hour credentials.
 */
object TurnCreds {
    private const val PREF = "flip_turn"
    private const val TTL_SEC = 86_400

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun mode(ctx: Context) = prefs(ctx).getString("mode", "off") ?: "off" // off | cloudflare | static

    /** Compact TURN config bundle for syncing from owner phone to branch phones via QR / LAN. */
    fun exportBundle(ctx: Context): JSONObject? {
        val m = mode(ctx)
        if (m == "off") return null
        val p = prefs(ctx)
        return JSONObject()
            .put("m", m)
            .put("ck", p.getString("cf_key", "") ?: "")
            .put("ct", p.getString("cf_token", "") ?: "")
            .put("u", p.getString("urls", "") ?: "")
            .put("un", p.getString("user", "") ?: "")
            .put("pw", p.getString("pass", "") ?: "")
    }

    /** Applies a TURN config bundle received from the owner phone. */
    fun importBundle(ctx: Context, j: JSONObject): Boolean {
        val m = j.optString("m")
        if (m !in listOf("off", "cloudflare", "static")) return false
        val map = mutableMapOf<String, String>("turnMode" to m)
        j.optString("ck").takeIf { it.isNotBlank() }?.let { map["turnCfKeyId"] = it }
        j.optString("ct").takeIf { it.isNotBlank() }?.let { map["turnCfToken"] = it }
        j.optString("u").takeIf { it.isNotBlank() }?.let { map["turnUrls"] = it }
        j.optString("un").takeIf { it.isNotBlank() }?.let { map["turnUser"] = it }
        j.optString("pw").takeIf { it.isNotBlank() }?.let { map["turnPass"] = it }
        save(ctx, map)
        return true
    }

    fun config(ctx: Context): Map<String, Any> {
        val p = prefs(ctx)
        return mapOf(
            "turnMode" to mode(ctx),
            "turnCfKeyId" to (p.getString("cf_key", "") ?: ""),
            "turnCfTokenSet" to !(p.getString("cf_token", "").isNullOrEmpty()),
            "turnUrls" to (p.getString("urls", "") ?: ""),
            "turnUser" to (p.getString("user", "") ?: ""),
            "turnPassSet" to !(p.getString("pass", "").isNullOrEmpty()),
            "turnStatus" to (p.getString("status", "") ?: "")
        )
    }

    fun save(ctx: Context, map: Map<*, *>) {
        val ed = prefs(ctx).edit()
        (map["turnMode"] as? String)?.let { ed.putString("mode", it) }
        (map["turnCfKeyId"] as? String)?.let { ed.putString("cf_key", it.trim()) }
        (map["turnCfToken"] as? String)?.takeIf { it.isNotBlank() }?.let { ed.putString("cf_token", it.trim()) }
        (map["turnUrls"] as? String)?.let { ed.putString("urls", it.trim()) }
        (map["turnUser"] as? String)?.let { ed.putString("user", it.trim()) }
        (map["turnPass"] as? String)?.takeIf { it.isNotBlank() }?.let { ed.putString("pass", it.trim()) }
        ed.remove("cache").remove("cache_exp").apply()
    }

    /**
     * The relay servers as JSON (WebRTC browser format: [{urls, username, credential}]), or an
     * empty array when off / not working. Network: call off the main thread.
     */
    @Synchronized
    fun iceJson(ctx: Context): JSONArray {
        val p = prefs(ctx)
        return when (mode(ctx)) {
            "static" -> {
                val urls = (p.getString("urls", "") ?: "").split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                if (urls.isEmpty()) JSONArray()
                else JSONArray().put(
                    JSONObject().put("urls", JSONArray(urls))
                        .put("username", p.getString("user", "") ?: "")
                        .put("credential", p.getString("pass", "") ?: "")
                )
            }
            "cloudflare" -> {
                val now = System.currentTimeMillis()
                // Reuse credentials until 2 hours before they run out.
                if (p.getLong("cache_exp", 0) - now > 2 * 3_600_000L) {
                    try { return JSONArray(p.getString("cache", "[]")) } catch (_: Exception) {}
                }
                val fresh = fetchCloudflare(ctx)
                if (fresh != null && fresh.length() > 0) {
                    p.edit().putString("cache", fresh.toString()).putLong("cache_exp", now + TTL_SEC * 1000L).apply()
                    fresh
                } else {
                    // Network hiccup: old credentials may still be valid for a while.
                    if (p.getLong("cache_exp", 0) > now) try { JSONArray(p.getString("cache", "[]")) } catch (_: Exception) { JSONArray() }
                    else JSONArray()
                }
            }
            else -> JSONArray()
        }
    }

    /** Epoch milliseconds at which the credentials in [iceJson] stop working (0 = never). */
    fun expiresAt(ctx: Context): Long = if (mode(ctx) == "cloudflare") prefs(ctx).getLong("cache_exp", 0) else 0L

    private fun fetchCloudflare(ctx: Context): JSONArray? {
        val p = prefs(ctx)
        val key = p.getString("cf_key", "") ?: ""
        val token = p.getString("cf_token", "") ?: ""
        if (key.isEmpty() || token.isEmpty()) {
            setStatus(ctx, "ناقص الـ Key ID أو الـ API Token")
            return null
        }
        return cfCall(ctx, key, token, "generate-ice-servers") ?: cfCall(ctx, key, token, "generate")
    }

    private fun cfCall(ctx: Context, key: String, token: String, method: String): JSONArray? {
        return try {
            val c = URL("https://rtc.live.cloudflare.com/v1/turn/keys/$key/credentials/$method")
                .openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write("{\"ttl\":$TTL_SEC}".toByteArray()) }
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            c.disconnect()
            if (code !in 200..299) {
                setStatus(ctx, if (code == 401 || code == 403) "Cloudflare رفض المفتاح (اتأكد من الـ Token)" else "Cloudflare رد بخطأ $code")
                return null
            }
            val j = JSONObject(body)
            // Newer API: an array; older: one object.
            val arr = j.optJSONArray("iceServers") ?: j.optJSONObject("iceServers")?.let { JSONArray().put(it) } ?: JSONArray()
            setStatus(ctx, if (arr.length() > 0) "شغال ✅" else "Cloudflare ما رجّعش سيرفرات")
            arr
        } catch (e: Exception) {
            setStatus(ctx, "مفيش اتصال بـ Cloudflare")
            null
        }
    }

    private fun setStatus(ctx: Context, s: String) = prefs(ctx).edit().putString("status", s).apply()

    /** Checks the settings now (from the app's "جرّب" button): returns a short Arabic result. */
    fun test(ctx: Context): String {
        prefs(ctx).edit().remove("cache").remove("cache_exp").apply()
        val arr = iceJson(ctx)
        if (mode(ctx) == "static") return if (arr.length() > 0) "اتحفظ (هيتجرّب أول ما حد يفتح البث)" else "اكتب عنوان السيرفر"
        return prefs(ctx).getString("status", "") ?: ""
    }

    /** The same servers for the camera's own WebRTC. */
    fun iceServers(ctx: Context): List<PeerConnection.IceServer> {
        val arr = try { iceJson(ctx) } catch (_: Exception) { JSONArray() }
        val out = ArrayList<PeerConnection.IceServer>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val urls = o.optJSONArray("urls")?.let { a -> (0 until a.length()).map { a.getString(it) } }
                ?: listOfNotNull(o.optString("urls").takeIf { it.isNotEmpty() })
            if (urls.isEmpty()) continue
            out += PeerConnection.IceServer.builder(urls)
                .setUsername(o.optString("username"))
                .setPassword(o.optString("credential"))
                .createIceServer()
        }
        return out
    }
}
