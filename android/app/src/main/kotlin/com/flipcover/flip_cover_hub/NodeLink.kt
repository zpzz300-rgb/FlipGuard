package com.flipcover.flip_cover_hub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Branch side of phase 2 (runs inside the camera service while this phone is a paired branch):
 *
 *  - every 10 s asks Supabase for the owner's new orders and does them: photo / 20 s video
 *    (sent to Telegram from here: no media ever goes to Supabase, only the short result text),
 *    recording on/off, siren, "send your status now", open/closed preset;
 *  - keeps the owner's open/close plan on the phone and applies it by the clock, so it keeps
 *    working when the shop's internet is down;
 *  - every 2 minutes shares the named faces' fingerprints with the other branches (FaceBook sync).
 */
object NodeLink {

    /** What the camera service lets the owner do. */
    interface Actions {
        fun snap(): ByteArray?
        fun clip(sec: Int): java.io.File?
        fun setPause(paused: Boolean)
        fun recording(): Boolean
        fun armedChanged()
        fun toggleLens(): Boolean
        fun setTorch(on: Boolean): Boolean
        fun faceSnap(): Int
        fun rename(newName: String)
        fun setQuality(q: String, lock: Boolean)
        fun setCaptureMode(m: String)
    }

    private const val POLL_SEC = 10L
    private const val FACE_SYNC_MS = 120_000L

    private var exec: ScheduledExecutorService? = null
    @Volatile private var actions: Actions? = null
    private lateinit var app: Context

    @Synchronized
    fun start(ctx: Context, a: Actions) {
        app = ctx.applicationContext
        actions = a
        if (exec != null) return
        exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "FlipGuard-NodeLink").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay({ tick() }, 5, POLL_SEC, TimeUnit.SECONDS) }
    }

    @Synchronized
    fun stop() {
        exec?.shutdownNow()
        exec = null
        actions = null
    }

    private fun tick() {
        try {
            if (!CloudLink.isNode(app)) return
            poll()
            applyPlan()
            val p = CloudLink.prefs(app)
            if (System.currentTimeMillis() - p.getLong("face_sync_ms", 0L) > FACE_SYNC_MS) {
                p.edit().putLong("face_sync_ms", System.currentTimeMillis()).apply()
                syncFaces()
            }
        } catch (t: Throwable) {
            android.util.Log.w("FlipGuard", "node tick: ${t.message}")
        }
    }

    private fun auth(o: JSONObject) = o.put("p_node", CloudLink.nodeId(app)).put("p_secret", CloudLink.nodeSecret(app))

    // ───────────── orders ─────────────

    private fun poll() {
        val p = CloudLink.prefs(app)
        val planAt = p.getString("plan_at", "") ?: ""
        val r = CloudLink.http("POST", "/rest/v1/rpc/node_poll",
            auth(JSONObject()).put("p_plan_at", if (planAt.isEmpty()) JSONObject.NULL else planAt).toString())
        if (!r.ok) return
        val o = try { JSONObject(r.body) } catch (_: Exception) { return }
        o.optJSONObject("plan")?.let { plan ->
            p.edit().putString("plan", plan.toString()).putString("plan_at", o.optString("plan_at"))
                .remove("plan_applied").apply()
        }
        val cmds = o.optJSONArray("cmds") ?: return
        for (i in 0 until cmds.length()) {
            val c = cmds.getJSONObject(i)
            val (ok, msg) = try {
                run(c.optString("cmd"), c.optString("arg"))
            } catch (t: Throwable) {
                false to ("خطأ: " + (t.message ?: "").take(80))
            }
            CloudLink.http("POST", "/rest/v1/rpc/node_command_done",
                auth(JSONObject()).put("p_id", c.optLong("id")).put("p_ok", ok).put("p_result", msg).toString())
        }
    }

    private fun label() = CctvPrefs.camLabel(app).ifBlank { "الفرع" }

    /** Does one order; returns (ok, short Arabic result for the owner's card). */
    private fun run(cmd: String, arg: String): Pair<Boolean, String> {
        val a = actions ?: return false to "المراقبة مش شغالة"
        val tg = CctvPrefs.telegramReady(app)
        val token = CctvPrefs.tgToken(app)
        val chat = CctvPrefs.tgChatId(app)
        return when (cmd) {
            "snap" -> {
                if (!tg) return false to "تليجرام مش متظبط على الفرع ده"
                val jpeg = a.snap() ?: return false to "الكاميرا مش جاهزة"
                val id = TelegramBot.sendPhotoId(token, chat, jpeg, "📸 ${label()} — طلب من موبايل المالك")
                if (id != 0L) true to "📸 الصورة اتبعتت على تليجرام" else false to "الصورة ما اتبعتتش"
            }
            "clip" -> {
                if (!tg) return false to "تليجرام مش متظبط على الفرع ده"
                if (!a.recording()) return false to "مش بيسجل فيديو دلوقتي"
                val sec = arg.toIntOrNull()?.coerceIn(5, 60) ?: 20
                val f = a.clip(sec) ?: return false to "ما قدرش يجهّز الفيديو"
                val ok = try {
                    TelegramBot.sendVideo(token, chat, f, "🎥 آخر $sec ثانية — ${label()} — طلب من موبايل المالك")
                } finally {
                    f.delete()
                }
                if (ok) true to "🎥 الفيديو اتبعت على تليجرام" else false to "الفيديو ما اتبعتش (النت؟)"
            }
            "rec_off" -> {
                a.setPause(true)
                true to "⏸️ التسجيل وقف"
            }
            "rec_on" -> {
                a.setPause(false)
                true to "▶️ التسجيل رجع"
            }
            "siren" -> {
                ShopSpeaker.siren(app, arg.toIntOrNull()?.coerceIn(3, 60) ?: 15)
                true to "🚨 السرينة شغالة"
            }
            "siren_off" -> {
                ShopSpeaker.stopSiren()
                true to "🔇 السرينة وقفت"
            }
            "status" -> {
                CloudLink.beatSoon()
                true to "📊 الحالة هتتحدّث خلال ثواني"
            }
            "preset" -> {
                if (arg != "open" && arg != "closed") return false to "وضع مش معروف"
                applyPreset(arg, "من موبايل المالك")
                true to presetName(arg)
            }
            "lens_flip" -> {
                val front = a.toggleLens()
                true to if (front) "🤳 اتقلبت للكاميرا الأمامية" else "📷 اتقلبت للكاميرا الخلفية"
            }
            "flash_on" -> {
                val ok = a.setTorch(true)
                if (ok) true to "🔦 الكشاف شغّال" else false to "الفلاش مش متاح (أمامية أو مطوية نص طية)"
            }
            "flash_off" -> {
                a.setTorch(false)
                true to "🔦 الكشاف اتطفى"
            }
            "face_snap" -> {
                when (a.faceSnap()) {
                    1 -> true to "👤 اتاخدت لقطة وش واتحفظت"
                    0 -> false to "مفيش وش واضح قدام الكاميرا دلوقتي"
                    else -> false to "المراقبة مش شغالة"
                }
            }
            "rename" -> {
                if (arg.isBlank()) false to "الاسم فاضي"
                else {
                    a.rename(arg)
                    true to "✏️ الاسم اتغيّر إلى ${arg.take(40)}"
                }
            }
            "qual_fhd" -> {
                a.setQuality("FHD", true)
                true to "🎬 الجودة اتظبطت على 1080p FHD (مثبّتة)"
            }
            "qual_hd" -> {
                a.setQuality("HD", true)
                true to "🎬 الجودة اتظبطت على 720p HD (مثبّتة)"
            }
            "mode_av" -> {
                a.setCaptureMode("av")
                true to "🎬 الوضع: صوت وصورة"
            }
            "mode_audio" -> {
                a.setCaptureMode("audio")
                true to "🎧 الوضع: صوت بس"
            }
            "mode_video" -> {
                a.setCaptureMode("video")
                true to "🎥 الوضع: صورة بس"
            }
            else -> false to "أمر مش معروف"
        }
    }

    // ───────────── open / closed ─────────────

    fun presetName(p: String) = if (p == "open") "🏪 فتحنا الشغل" else "🔒 قفلنا المحلات"

    /**
     * «فتحنا الشغل»: people are expected, so no motion alerts (recording, counting and the black
     * list keep working). «قفلنا المحلات»: any movement is an alert. Both make sure it records.
     */
    private fun applyPreset(p: String, why: String) {
        val open = p == "open"
        CctvPrefs.setAlertsArmed(app, !open)
        actions?.armedChanged()
        actions?.setPause(false)
        if (CctvPrefs.telegramReady(app)) {
            TelegramBot.sendText(CctvPrefs.tgToken(app), CctvPrefs.tgChatId(app),
                "${presetName(p)} — ${label()} ($why)\n" + if (open) "إنذار الحركة اتقفل، والتسجيل شغال" else "أي حركة هتوصلك فوراً")
        }
    }

    /** The plan's current step by the phone's own clock (works offline). */
    private fun applyPlan() {
        val p = CloudLink.prefs(app)
        val plan = try { JSONObject(p.getString("plan", "") ?: "") } catch (_: Exception) { return }
        if (!plan.optBoolean("on", false)) return
        val items = plan.optJSONArray("items") ?: return
        val steps = ArrayList<Pair<Int, String>>()
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val t = it.optString("t")
            val h = t.substringBefore(':').toIntOrNull() ?: continue
            val m = t.substringAfter(':').toIntOrNull() ?: continue
            val preset = it.optString("p")
            if (preset == "open" || preset == "closed") steps += (h * 60 + m) to preset
        }
        if (steps.isEmpty()) return
        steps.sortBy { it.first }
        val cal = Calendar.getInstance()
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val today = steps.lastOrNull { it.first <= nowMin }
        val (key, preset) = if (today != null) {
            (day.format(cal.time) + "@" + today.first) to today.second
        } else {
            cal.add(Calendar.DAY_OF_YEAR, -1)
            val last = steps.last()
            (day.format(cal.time) + "@" + last.first) to last.second
        }
        if (p.getString("plan_applied", "") == key) return
        p.edit().putString("plan_applied", key).apply()
        applyPreset(preset, "بالجدول")
    }

    // ───────────── shared faces ─────────────

    /** Triggers an immediate face-people sync with Supabase in the background. */
    fun syncFacesNow() {
        if (!::app.isInitialized || CloudLink.nodeId(app).isEmpty()) return
        Thread({ try { syncFaces() } catch (_: Throwable) {} }, "FlipGuard-FaceSync").start()
    }

    private fun syncFaces() {
        val p = CloudLink.prefs(app)
        // Push what changed here (in small batches: each person carries up to 24×192 numbers).
        val out = FaceBook.syncOut(app)
        for (batch in out.chunked(8)) {
            val r = CloudLink.http("POST", "/rest/v1/rpc/node_faces_push",
                auth(JSONObject()).put("p_people", JSONArray(batch)).toString())
            if (!r.ok) return
            FaceBook.markPushed(app, batch)
        }
        // Pull what the other branches changed.
        var since = p.getLong("face_seq", 0L)
        repeat(10) {
            val r = CloudLink.http("POST", "/rest/v1/rpc/node_faces_pull",
                auth(JSONObject()).put("p_since", since).toString())
            if (!r.ok) return
            val rows = try { JSONArray(r.body) } catch (_: Exception) { return }
            if (rows.length() == 0) return
            FaceBook.syncIn(app, rows, CloudLink.nodeId(app))
            for (i in 0 until rows.length()) since = maxOf(since, rows.getJSONObject(i).optLong("seq"))
            p.edit().putLong("face_seq", since).apply()
            if (rows.length() < 40) return
        }
    }
}
