package com.flipcover.flip_cover_hub

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class CctvScheduleWindow(
    val id: Int,
    val startHour: Int,
    val startMin: Int,
    val endHour: Int,
    val endMin: Int,
    val enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("startHour", startHour)
        put("startMin", startMin)
        put("endHour", endHour)
        put("endMin", endMin)
        put("enabled", enabled)
    }

    fun toMap(): Map<String, Any> = mapOf(
        "id" to id,
        "startHour" to startHour,
        "startMin" to startMin,
        "endHour" to endHour,
        "endMin" to endMin,
        "enabled" to enabled
    )

    companion object {
        fun fromJson(obj: JSONObject): CctvScheduleWindow = CctvScheduleWindow(
            id = obj.optInt("id", 1),
            startHour = obj.optInt("startHour", 12),
            startMin = obj.optInt("startMin", 0),
            endHour = obj.optInt("endHour", 15),
            endMin = obj.optInt("endMin", 0),
            enabled = obj.optBoolean("enabled", true)
        )
    }
}

object CctvPrefs {
    private const val PREF_NAME = "flip_cover_cctv_prefs"
    private const val KEY_WINDOWS = "windows_json"
    private const val KEY_LENS = "cctv_lens"
    private const val KEY_QUALITY = "cctv_quality"
    private const val KEY_FPS = "cctv_fps"
    private const val KEY_CHUNK_MIN = "cctv_chunk_min"
    private const val KEY_MAX_GB = "cctv_max_gb"
    private const val KEY_MIN_FREE_GB = "cctv_min_free_gb"
    private const val KEY_THERMAL_GUARD = "cctv_thermal_guard"
    private const val KEY_LOCK_QUALITY = "cctv_lock_quality"
    private const val KEY_MOTION_ONLY = "cctv_motion_only"
    private const val KEY_TG_TOKEN = "cctv_tg_token"
    private const val KEY_TG_CHAT = "cctv_tg_chat"
    private const val KEY_SCHEDULER_ENABLED = "cctv_scheduler_enabled"
    private const val KEY_CCTV_SHOULD_RUN = "cctv_should_run"
    private const val KEY_STAMP = "rec_timestamp"
    private const val KEY_CAM_LABEL = "rec_cam_label"
    private const val KEY_INDICATOR = "rec_indicator_mode"

    // Battery & device protection
    private const val KEY_AUTO_DIM_MIN = "prot_auto_dim_min"        // 0 = off
    private const val KEY_SCREEN_OFF = "prot_screen_off_after_dim"
    private const val KEY_THERMAL_LIMIT = "prot_thermal_limit_c"
    private const val KEY_LOW_BATT_STOP = "prot_low_batt_stop"
    private const val KEY_LOW_BATT_PCT = "prot_low_batt_pct"
    private const val KEY_IDLE_SAVER = "prot_idle_saver"
    private const val KEY_IDLE_SAVER_MIN = "prot_idle_saver_min"
    private const val KEY_OFF_HOURS = "cctv_off_hours_mode"
    private const val KEY_NIGHT_PSM = "prot_night_psm"
    private const val KEY_PSM_BY_US = "prot_psm_by_us"

    // Remote control & alerts (Telegram)
    private const val KEY_REMOTE = "rc_enabled"
    private const val KEY_MOTION_ALERT = "rc_motion_alert"
    private const val KEY_ALERT_COOLDOWN = "rc_alert_cooldown_s"
    private const val KEY_ALERT_POWER = "rc_alert_power"
    private const val KEY_ALERT_HEAT = "rc_alert_heat"
    private const val KEY_FACE_MATCH = "rc_face_match_pct"
    private const val KEY_KNOWN_ALERTS = "rc_known_alerts"
    private const val KEY_TTS_VOICE = "rc_tts_voice"
    private const val KEY_PHONE_VOICE = "rc_phone_voice"
    private const val KEY_TALK_PROMPT = "rc_talk_prompt"
    private const val KEY_ALERT_BOXES = "rc_alert_boxes"
    private const val KEY_KEEP_ADB = "rc_keep_adb"
    private const val KEY_ALLOW_TALK = "rc_allow_talk"
    private const val KEY_TALK_VOLUME = "rc_talk_volume"
    private const val KEY_ALLOW_FLASH = "rc_allow_flash"
    private const val KEY_ARMED = "rc_armed"
    private const val KEY_TG_OFFSET = "rc_tg_offset"
    private const val KEY_TAMPER_ALERT = "rc_tamper_alert"
    private const val KEY_LOITER_SEC = "rc_loiter_sec"
    private const val KEY_TG_TOPIC = "rc_tg_topic"
    private const val KEY_TG_ALARM_TOPIC = "rc_tg_alarm_topic"
    private const val KEY_LINE_MODE = "rc_line_mode"
    private const val KEY_LINE_POS = "rc_line_pos"
    private const val KEY_LINE_FLIP = "rc_line_flip"
    private const val KEY_CROWD_ALERT = "rc_crowd_alert"
    private const val KEY_CROWD_THRESHOLD = "rc_crowd_threshold"
    private const val KEY_CROWD_COOLDOWN = "rc_crowd_cooldown_s"
    private const val KEY_COUNT_REPORT = "rc_count_report"

    // Live view from a web link (WebRTC, signalled through ntfy.sh, end-to-end encrypted)
    private const val KEY_LIVE = "live_enabled"
    private const val KEY_LIVE_AUDIO = "live_audio"
    private const val KEY_LIVE_SAVER = "live_data_saver"
    private const val KEY_LIVE_MAX_MIN = "live_max_min"
    private const val KEY_LIVE_TOPIC = "live_topic"
    private const val KEY_LIVE_KEY = "live_key"

    // On-device AI (v1.10): person-only alerts, finger-drawn zones, best face shot
    private const val KEY_PERSON_ONLY = "ai_person_only"
    private const val KEY_ZONES = "ai_zones"
    private const val KEY_FACE_SHOTS = "ai_face_shots"
    private const val KEY_FACE_TG = "ai_face_tg"

    // Cloud AI (v2.0): Gemini description of alert photos, daily Telegram report
    private const val KEY_GEMINI_DESCRIBE = "g_describe"
    private const val KEY_GEMINI_CAP = "g_month_cap"
    private const val KEY_REPORT = "report_enabled"
    private const val KEY_REPORT_HOUR = "report_hour"
    private const val KEY_REPORT_LAST = "report_last_day"

    /** Zones are a ZONE_COLS x ZONE_ROWS grid over the upright camera picture. */
    const val ZONE_COLS = 12
    const val ZONE_ROWS = 12

    /** The viewer page, served by GitHub Pages from docs/live in the repository. */
    const val LIVE_VIEWER_URL = "https://zpzz300-rgb.github.io/FlipGuard/live/"

    /** How the user is told that recording is running. */
    const val INDICATOR_OVERLAY = "overlay"           // red dot over every app + notification
    const val INDICATOR_NOTIFICATION = "notification" // notification only
    const val INDICATOR_HIDDEN = "hidden"             // silent, minimised notification only
    const val REQ_DEFERRED_START = 9001

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getWindows(ctx: Context): List<CctvScheduleWindow> {
        val raw = prefs(ctx).getString(KEY_WINDOWS, null) ?: return defaultCoolingWindows()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { CctvScheduleWindow.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            defaultCoolingWindows()
        }
    }

    fun saveWindows(ctx: Context, list: List<CctvScheduleWindow>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY_WINDOWS, arr.toString()).apply()
    }

    fun defaultCoolingWindows(): List<CctvScheduleWindow> = listOf(
        CctvScheduleWindow(1, 12, 0, 15, 0, true),
        CctvScheduleWindow(2, 15, 3, 18, 0, true),
        CctvScheduleWindow(3, 18, 3, 21, 0, true),
        CctvScheduleWindow(4, 21, 3, 23, 59, true)
    )

    fun getConfig(ctx: Context): Map<String, Any> {
        val p = prefs(ctx)
        return TurnCreds.config(ctx) + mapOf(
            "lensKey" to (p.getString(KEY_LENS, "back_main") ?: "back_main"),
            "camZoom" to p.getFloat("cctv_zoom", 1.0f).toDouble(),
            "quality" to (p.getString(KEY_QUALITY, "HD") ?: "HD"),
            "fps" to p.getInt(KEY_FPS, 15),
            "chunkMinutes" to p.getInt(KEY_CHUNK_MIN, 30),
            "maxGb" to p.getFloat(KEY_MAX_GB, 350f).toDouble(),
            "minFreeGb" to p.getFloat(KEY_MIN_FREE_GB, 20f).toDouble(),
            "thermalGuard" to p.getBoolean(KEY_THERMAL_GUARD, true),
            "lockQuality" to p.getBoolean(KEY_LOCK_QUALITY, false),
            "motionOnly" to p.getBoolean(KEY_MOTION_ONLY, false),
            // "wide" = 16:9 landscape video while the Flip stands upright (half folded).
            "frame" to (p.getString("cctv_frame", "auto") ?: "auto"),
            "tgToken" to (p.getString(KEY_TG_TOKEN, "") ?: ""),
            "tgChatId" to (p.getString(KEY_TG_CHAT, "") ?: ""),
            "schedulerEnabled" to p.getBoolean(KEY_SCHEDULER_ENABLED, false),
            "stampEnabled" to p.getBoolean(KEY_STAMP, true),
            "camLabel" to (p.getString(KEY_CAM_LABEL, "") ?: ""),
            "indicatorMode" to (p.getString(KEY_INDICATOR, INDICATOR_OVERLAY) ?: INDICATOR_OVERLAY),
            "autoDimMin" to p.getInt(KEY_AUTO_DIM_MIN, 2),
            "screenOffAfterDim" to p.getBoolean(KEY_SCREEN_OFF, true),
            "thermalLimit" to p.getInt(KEY_THERMAL_LIMIT, 43),
            "lowBatteryStop" to p.getBoolean(KEY_LOW_BATT_STOP, true),
            "lowBatteryPct" to p.getInt(KEY_LOW_BATT_PCT, 15),
            "idleSaver" to (p.getString(KEY_IDLE_SAVER, "battery") ?: "battery"),
            "idleSaverMin" to p.getInt(KEY_IDLE_SAVER_MIN, 10),
            "offHoursMode" to (p.getString(KEY_OFF_HOURS, "off") ?: "off"),
            "nightPowerSave" to p.getBoolean(KEY_NIGHT_PSM, true),
            "heatScreenOff" to p.getBoolean("prot_heat_screen_off", true),
            "alertPhotoGapMin" to p.getInt("tg_photo_gap_min", 5),
            "faceTgMode" to (p.getString("tg_face_mode", "visit") ?: "visit"),
            "faceCooldownMin" to p.getInt("tg_face_cooldown_min", 120),
            "vipGreet" to p.getBoolean("ai_vip_greet", true),
            "remoteEnabled" to p.getBoolean(KEY_REMOTE, true),
            "motionAlert" to p.getBoolean(KEY_MOTION_ALERT, true),
            "alertCooldownSec" to p.getInt(KEY_ALERT_COOLDOWN, 120),
            "alertPower" to p.getBoolean(KEY_ALERT_POWER, true),
            "alertHeat" to p.getBoolean(KEY_ALERT_HEAT, true),
            "faceMatchPct" to p.getInt(KEY_FACE_MATCH, 62),
            "knownAlerts" to p.getBoolean(KEY_KNOWN_ALERTS, true),
            "ttsVoice" to (p.getString(KEY_TTS_VOICE, "Charon") ?: "Charon"),
            "phoneVoice" to p.getBoolean(KEY_PHONE_VOICE, false),
            "talkPrompt" to p.getBoolean(KEY_TALK_PROMPT, false),
            "alertBoxes" to p.getBoolean(KEY_ALERT_BOXES, true),
            "keepAdb" to p.getBoolean(KEY_KEEP_ADB, true),
            "allowTalk" to p.getBoolean(KEY_ALLOW_TALK, true),
            "talkVolume" to p.getInt(KEY_TALK_VOLUME, 85),
            "allowFlash" to p.getBoolean(KEY_ALLOW_FLASH, true),
            "alertsArmed" to p.getBoolean(KEY_ARMED, true),
            "tamperAlert" to p.getBoolean(KEY_TAMPER_ALERT, true),
            "loiterSec" to p.getInt(KEY_LOITER_SEC, 0),
            "tgTopic" to (p.getString(KEY_TG_TOPIC, "") ?: ""),
            "tgAlarmTopic" to (p.getString(KEY_TG_ALARM_TOPIC, "") ?: ""),
            "lineMode" to p.getInt(KEY_LINE_MODE, 0),
            "linePos" to p.getInt(KEY_LINE_POS, 50),
            "lineFlip" to p.getBoolean(KEY_LINE_FLIP, false),
            "crowdAlert" to p.getBoolean(KEY_CROWD_ALERT, false),
            "crowdThreshold" to p.getInt(KEY_CROWD_THRESHOLD, 6),
            "countReport" to p.getBoolean(KEY_COUNT_REPORT, false),
            "liveEnabled" to p.getBoolean(KEY_LIVE, false),
            "liveAudio" to p.getBoolean(KEY_LIVE_AUDIO, true),
            "liveSaver" to p.getBoolean(KEY_LIVE_SAVER, false),
            "liveMaxMin" to p.getInt(KEY_LIVE_MAX_MIN, 20),
            "personOnly" to p.getBoolean(KEY_PERSON_ONLY, true),
            "zones" to zones(ctx),
            "faceShots" to p.getBoolean(KEY_FACE_SHOTS, true),
            "faceToTelegram" to p.getBoolean(KEY_FACE_TG, true),
            "geminiDescribe" to p.getBoolean(KEY_GEMINI_DESCRIBE, true),
            "geminiCap" to p.getInt(KEY_GEMINI_CAP, 300),
            "dailyReport" to p.getBoolean(KEY_REPORT, true),
            "reportHour" to p.getInt(KEY_REPORT_HOUR, 22),
            "captureMode" to (p.getString("capture_mode", "av") ?: "av"),
            "dailyPack" to p.getBoolean("daily_pack", true),
            "packQuality" to (p.getString("pack_quality", "balanced") ?: "balanced"),
            "pcArchive" to p.getBoolean("pc_archive", false),
            "pcUrl" to pcArchiveUrl(ctx),
            "salawatOn" to salawatOn(ctx),
            "salawatMin" to salawatMin(ctx),
            "salawatText" to salawatText(ctx),
            "salawatFrom" to salawatFrom(ctx),
            "salawatTo" to salawatTo(ctx),
            "adhanOn" to adhanOn(ctx),
            "adhanCity" to adhanCity(ctx),
            "adhanFajr" to adhanFajr(ctx)
        )
    }

    // ── Sounds in the shop by themselves (ShopAnnouncer) ──
    const val SALAWAT_DEFAULT = "صلّوا على النبي، عليه الصلاة والسلام"
    fun salawatOn(ctx: Context) = prefs(ctx).getBoolean("salawat_on", false)
    fun salawatMin(ctx: Context) = prefs(ctx).getInt("salawat_min", 30).coerceIn(5, 240)
    fun salawatText(ctx: Context) = (prefs(ctx).getString("salawat_text", "") ?: "").trim().ifEmpty { SALAWAT_DEFAULT }
    fun salawatFrom(ctx: Context) = prefs(ctx).getInt("salawat_from", 9).coerceIn(0, 23)
    fun salawatTo(ctx: Context) = prefs(ctx).getInt("salawat_to", 23).coerceIn(0, 24)
    fun adhanOn(ctx: Context) = prefs(ctx).getBoolean("adhan_on", false)
    fun adhanCity(ctx: Context) = prefs(ctx).getString("adhan_city", "cairo") ?: "cairo"
    fun adhanFajr(ctx: Context) = prefs(ctx).getBoolean("adhan_fajr", false)

    /**
     * What the surveillance captures: "av" picture + sound, "audio" sound only (camera off),
     * "video" picture only (no microphone). Applies to the recording and to the live view.
     */
    fun captureMode(ctx: Context): String = prefs(ctx).getString("capture_mode", "av") ?: "av"

    fun setCaptureMode(ctx: Context, mode: String) {
        if (mode in listOf("av", "audio", "video")) prefs(ctx).edit().putString("capture_mode", mode).apply()
    }

    fun captureModeLabel(mode: String) = when (mode) {
        "audio" -> "🎧 صوت بس"
        "video" -> "🎥 صورة بس"
        else -> "🎬 صوت وصورة"
    }

    /** The day's summary video + report is made at night (on the charger). */
    fun dailyPack(ctx: Context) = prefs(ctx).getBoolean("daily_pack", true)

    /** small / balanced / original: how hard the summary video is squeezed. */
    fun packQuality(ctx: Context) = prefs(ctx).getString("pack_quality", "balanced") ?: "balanced"

    /** The Wi-Fi server stays on with the surveillance so the PC can fetch each day by itself. */
    fun pcArchive(ctx: Context) = prefs(ctx).getBoolean("pc_archive", false)

    /** A fixed key for the PC archiver (the browser link's key changes every start). */
    fun archiveKey(ctx: Context): String {
        val p = prefs(ctx)
        p.getString("archive_key", null)?.let { if (it.length >= 12) return it }
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val rnd = java.security.SecureRandom()
        val k = (1..16).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
        p.edit().putString("archive_key", k).apply()
        return k
    }

    fun pcArchiveUrl(ctx: Context): String = LocalFileServer.shared(ctx).archiveUrl()

    fun geminiDescribe(ctx: Context) = prefs(ctx).getBoolean(KEY_GEMINI_DESCRIBE, true)
    fun geminiCap(ctx: Context) = prefs(ctx).getInt(KEY_GEMINI_CAP, 300).coerceIn(10, 5000)
    fun dailyReport(ctx: Context) = prefs(ctx).getBoolean(KEY_REPORT, true)
    fun reportHour(ctx: Context) = prefs(ctx).getInt(KEY_REPORT_HOUR, 22).coerceIn(0, 23)
    fun reportLastDay(ctx: Context) = prefs(ctx).getString(KEY_REPORT_LAST, "") ?: ""
    fun setReportLastDay(ctx: Context, d: String) = prefs(ctx).edit().putString(KEY_REPORT_LAST, d).apply()

    fun personOnly(ctx: Context) = prefs(ctx).getBoolean(KEY_PERSON_ONLY, true)
    fun adaptiveQuality(ctx: Context) = prefs(ctx).getBoolean("adaptive_quality", true)
    fun faceShots(ctx: Context) = prefs(ctx).getBoolean(KEY_FACE_SHOTS, true)
    fun faceToTelegram(ctx: Context) = prefs(ctx).getBoolean(KEY_FACE_TG, true)

    /** "" = the whole picture; otherwise ZONE_COLS*ZONE_ROWS chars of '0'/'1', row by row. */
    fun zones(ctx: Context): String {
        val z = prefs(ctx).getString(KEY_ZONES, "") ?: ""
        return if (z.length == ZONE_COLS * ZONE_ROWS && z.contains('1')) z else ""
    }

    private fun cleanZones(z: String): String =
        if (z.length == ZONE_COLS * ZONE_ROWS && z.all { it == '0' || it == '1' } && z.contains('1')) z else ""

    fun liveEnabled(ctx: Context) = prefs(ctx).getBoolean(KEY_LIVE, false)
    fun liveAudio(ctx: Context) = prefs(ctx).getBoolean(KEY_LIVE_AUDIO, true)
    fun liveSaver(ctx: Context) = prefs(ctx).getBoolean(KEY_LIVE_SAVER, false)
    fun liveMaxMs(ctx: Context) = prefs(ctx).getInt(KEY_LIVE_MAX_MIN, 20).coerceIn(5, 120) * 60_000L

    /** Random ntfy topic + AES key, created once. Both live only in the link's #hash. */
    @Synchronized
    fun liveSecrets(ctx: Context): Pair<String, String> {
        val p = prefs(ctx)
        var topic = p.getString(KEY_LIVE_TOPIC, null)
        var key = p.getString(KEY_LIVE_KEY, null)
        if (topic.isNullOrEmpty() || key.isNullOrEmpty()) {
            topic = LiveCrypto.newTopic()
            key = LiveCrypto.newKey()
            p.edit().putString(KEY_LIVE_TOPIC, topic).putString(KEY_LIVE_KEY, key).apply()
        }
        return topic to key
    }

    /**
     * Makes a new public link: the old one (and anyone who had it) stops working. The topic
     * stays, so phones linked with their own key (pairing code) keep watching.
     */
    fun resetLiveSecrets(ctx: Context) {
        liveSecrets(ctx)
        prefs(ctx).edit().putString(KEY_LIVE_KEY, LiveCrypto.newKey()).apply()
    }

    // ── Phones allowed to watch, each with its own key (v2.3.1) ──
    private const val KEY_VIEWERS = "live_viewers"

    /** [{id, name, key, added, last}] */
    @Synchronized
    fun viewers(ctx: Context): List<JSONObject> = try {
        val arr = JSONArray(prefs(ctx).getString(KEY_VIEWERS, "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (_: Exception) {
        emptyList()
    }

    @Synchronized
    private fun storeViewers(ctx: Context, list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(ctx).edit().putString(KEY_VIEWERS, arr.toString()).apply()
    }

    /** A new phone allowed to watch: returns it with its own key. Keeps at most 20. */
    @Synchronized
    fun addViewer(ctx: Context, name: String): JSONObject {
        val v = JSONObject()
            .put("id", LiveCrypto.newTopic().takeLast(10))
            .put("name", name.take(40).ifBlank { "موبايل" })
            .put("key", LiveCrypto.newKey())
            .put("added", System.currentTimeMillis())
            .put("last", 0L)
        storeViewers(ctx, (viewers(ctx) + v).takeLast(20))
        return v
    }

    @Synchronized
    fun removeViewer(ctx: Context, id: String) = storeViewers(ctx, viewers(ctx).filter { it.optString("id") != id })

    @Synchronized
    fun touchViewer(ctx: Context, id: String) {
        val list = viewers(ctx)
        list.find { it.optString("id") == id }?.put("last", System.currentTimeMillis()) ?: return
        storeViewers(ctx, list)
    }

    /** The live link for one phone: same topic, that phone's own key. */
    fun viewerUrl(ctx: Context, key: String): String {
        val (topic, _) = liveSecrets(ctx)
        val name = java.net.URLEncoder.encode(camLabel(ctx).ifBlank { "FlipGuard" }, "UTF-8").replace("+", "%20")
        return "$LIVE_VIEWER_URL#t=$topic&k=$key&n=$name"
    }

    fun liveUrl(ctx: Context): String {
        val (topic, key) = liveSecrets(ctx)
        val name = java.net.URLEncoder.encode(camLabel(ctx).ifBlank { "FlipGuard" }, "UTF-8").replace("+", "%20")
        return "$LIVE_VIEWER_URL#t=$topic&k=$key&n=$name"
    }

    fun tgToken(ctx: Context) = (prefs(ctx).getString(KEY_TG_TOKEN, "") ?: "").trim()
    fun tgChatId(ctx: Context) = (prefs(ctx).getString(KEY_TG_CHAT, "") ?: "").trim()
    fun telegramReady(ctx: Context) = tgToken(ctx).isNotEmpty() && tgChatId(ctx).isNotEmpty()
    fun remoteEnabled(ctx: Context) = prefs(ctx).getBoolean(KEY_REMOTE, true)
    fun motionAlert(ctx: Context) = prefs(ctx).getBoolean(KEY_MOTION_ALERT, true)
    fun alertCooldownMs(ctx: Context) = prefs(ctx).getInt(KEY_ALERT_COOLDOWN, 120).coerceIn(30, 3600) * 1000L
    fun alertPower(ctx: Context) = prefs(ctx).getBoolean(KEY_ALERT_POWER, true)
    fun alertHeat(ctx: Context) = prefs(ctx).getBoolean(KEY_ALERT_HEAT, true)
    /** How alike a face must be to a named one (cosine, 0.50 loose … 0.80 strict). */
    fun faceMatch(ctx: Context) = prefs(ctx).getInt(KEY_FACE_MATCH, 62).coerceIn(45, 85) / 100f
    fun knownAlerts(ctx: Context) = prefs(ctx).getBoolean(KEY_KNOWN_ALERTS, true)
    fun ttsVoice(ctx: Context) = prefs(ctx).getString(KEY_TTS_VOICE, "Charon") ?: "Charon"
    fun setTtsVoice(ctx: Context, v: String) = prefs(ctx).edit().putString(KEY_TTS_VOICE, v).apply()
    /** Fall back to the phone's own (robotic) voice when Gemini's voice fails. Off by default. */
    fun phoneVoice(ctx: Context) = prefs(ctx).getBoolean(KEY_PHONE_VOICE, false)
    /** "كلّمني": say "<name> is waiting for your reply" before recording. Off: beep only. */
    fun talkPrompt(ctx: Context) = prefs(ctx).getBoolean(KEY_TALK_PROMPT, false)
    /** Green boxes on people and yellow squares on faces in the alert photo. */
    fun alertBoxes(ctx: Context) = prefs(ctx).getBoolean(KEY_ALERT_BOXES, true)
    /** Keep Android's wireless debugging switched on (the PC needs it to update/check the phone). */
    fun keepAdb(ctx: Context) = prefs(ctx).getBoolean(KEY_KEEP_ADB, true)
    fun allowTalk(ctx: Context) = prefs(ctx).getBoolean(KEY_ALLOW_TALK, true)
    fun talkVolume(ctx: Context) = prefs(ctx).getInt(KEY_TALK_VOLUME, 85).coerceIn(5, 100)
    fun setTalkVolume(ctx: Context, pct: Int) = prefs(ctx).edit().putInt(KEY_TALK_VOLUME, pct.coerceIn(5, 100)).apply()
    fun allowFlash(ctx: Context) = prefs(ctx).getBoolean(KEY_ALLOW_FLASH, true)

    // Fewer photos: an alert photo at most every N minutes (texts in between), faces with the daily report.
    fun alertPhotoGapMin(ctx: Context) = prefs(ctx).getInt("tg_photo_gap_min", 5).coerceIn(0, 60)
    fun faceTgMode(ctx: Context) = prefs(ctx).getString("tg_face_mode", "visit") ?: "visit" // daily | visit
    fun faceCooldownMin(ctx: Context) = prefs(ctx).getInt("tg_face_cooldown_min", 120).coerceIn(0, 720)
    fun vipGreet(ctx: Context) = prefs(ctx).getBoolean("ai_vip_greet", true)

    // Heat: let the screen sleep while warm ("stay awake while charging" is put back afterwards).
    fun heatScreenOff(ctx: Context) = prefs(ctx).getBoolean("prot_heat_screen_off", true)
    fun savedStayOn(ctx: Context) = prefs(ctx).getInt("prot_saved_stay_on", 0)
    fun setSavedStayOn(ctx: Context, v: Int) = prefs(ctx).edit().putInt("prot_saved_stay_on", v).apply()

    // "كلّمني": after the owner's voice note plays in the shop, record the shop's reply.
    fun talkReplySec(ctx: Context) = prefs(ctx).getInt("talk_reply_sec", 30).coerceIn(5, 120)
    fun setTalkReplySec(ctx: Context, s: Int) = prefs(ctx).edit().putInt("talk_reply_sec", s.coerceIn(5, 120)).apply()
    fun talkName(ctx: Context) = prefs(ctx).getString("talk_name", "صاحب المحل") ?: "صاحب المحل"
    fun setTalkName(ctx: Context, n: String) = prefs(ctx).edit().putString("talk_name", n.take(40)).apply()
    fun alertsArmed(ctx: Context) = prefs(ctx).getBoolean(KEY_ARMED, true)
    /** Telegram group with topics: this branch's topic id ("" = none / plain chat). */
    fun tgTopic(ctx: Context) = (prefs(ctx).getString(KEY_TG_TOPIC, "") ?: "").filter { it.isDigit() }
    /** Topic for serious alerts only ("" = same as [tgTopic]). */
    fun tgAlarmTopic(ctx: Context) = (prefs(ctx).getString(KEY_TG_ALARM_TOPIC, "") ?: "").filter { it.isDigit() }
    /** Counting line: 0 off, 1 vertical (left/right), 2 horizontal (top/bottom). */
    fun lineMode(ctx: Context) = prefs(ctx).getInt(KEY_LINE_MODE, 0).coerceIn(0, 2)
    fun linePos(ctx: Context) = prefs(ctx).getInt(KEY_LINE_POS, 50).coerceIn(10, 90) / 100f
    /** false: left→right / top→bottom counts as "in". */
    fun lineFlip(ctx: Context) = prefs(ctx).getBoolean(KEY_LINE_FLIP, false)
    fun tamperAlert(ctx: Context) =prefs(ctx).getBoolean(KEY_TAMPER_ALERT, true)
    /** Seconds a stranger may stand still before the loitering alert; 0 = off. */
    fun loiterSec(ctx: Context) = prefs(ctx).getInt(KEY_LOITER_SEC, 0).coerceIn(0, 600)
    fun crowdAlert(ctx: Context) =prefs(ctx).getBoolean(KEY_CROWD_ALERT, false)
    fun crowdThreshold(ctx: Context) = prefs(ctx).getInt(KEY_CROWD_THRESHOLD, 6).coerceIn(2, 50)
    fun crowdCooldownMs(ctx: Context) = prefs(ctx).getInt(KEY_CROWD_COOLDOWN, 600).coerceIn(60, 3600) * 1000L
    fun countReport(ctx: Context) = prefs(ctx).getBoolean(KEY_COUNT_REPORT, false)

    // v2.4: the camera's own zoom (0.5 = wide lens on phones that have one) and the light
    // that switches on by itself in the dark while someone watches or something moves.
    fun lockQuality(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_LOCK_QUALITY, false)

    fun camZoom(ctx: Context) = prefs(ctx).getFloat("cctv_zoom", 1.0f)
    fun autoLight(ctx: Context) = prefs(ctx).getBoolean("cctv_auto_light", false)
    fun setAutoLight(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("cctv_auto_light", v).apply()
    fun setCamDefaults(ctx: Context, zoom: Float, front: Boolean) = prefs(ctx).edit()
        .putFloat("cctv_zoom", zoom)
        .putString(KEY_LENS, if (front) "front" else "back_main")
        .apply()
    fun setAlertsArmed(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean(KEY_ARMED, v).apply()
    fun tgOffset(ctx: Context) = prefs(ctx).getLong(KEY_TG_OFFSET, 0L)
    fun setTgOffset(ctx: Context, v: Long) = prefs(ctx).edit().putLong(KEY_TG_OFFSET, v).apply()

    fun thermalLimit(ctx: Context) = prefs(ctx).getInt(KEY_THERMAL_LIMIT, 43).coerceIn(38, 46)
    fun lowBatteryStop(ctx: Context) = prefs(ctx).getBoolean(KEY_LOW_BATT_STOP, true)
    fun lowBatteryPct(ctx: Context) = prefs(ctx).getInt(KEY_LOW_BATT_PCT, 15).coerceIn(5, 50)
    /** "battery" (only off the charger), "always", or "off". */
    fun idleSaver(ctx: Context) = prefs(ctx).getString(KEY_IDLE_SAVER, "battery") ?: "battery"
    fun idleSaverMin(ctx: Context) = prefs(ctx).getInt(KEY_IDLE_SAVER_MIN, 10).coerceIn(2, 60)
    /** Outside the schedule windows: "off" (service stops) or "watch" (records only when someone moves). */
    fun offHoursMode(ctx: Context) = prefs(ctx).getString(KEY_OFF_HOURS, "off") ?: "off"
    fun offHoursWatch(ctx: Context) =
        isSchedulerEnabled(ctx) && offHoursMode(ctx) == "watch" && !isNowInsideActiveWindow(ctx)
    fun nightPowerSave(ctx: Context) = prefs(ctx).getBoolean(KEY_NIGHT_PSM, true)
    fun psmByUs(ctx: Context) = prefs(ctx).getBoolean(KEY_PSM_BY_US, false)
    fun setPsmByUs(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean(KEY_PSM_BY_US, v).apply()

    fun isStampEnabled(ctx: Context) = prefs(ctx).getBoolean(KEY_STAMP, true)
    fun camLabel(ctx: Context) = prefs(ctx).getString(KEY_CAM_LABEL, "") ?: ""
    fun indicatorMode(ctx: Context) = prefs(ctx).getString(KEY_INDICATOR, INDICATOR_OVERLAY) ?: INDICATOR_OVERLAY

    fun saveConfig(ctx: Context, map: Map<String, Any?>) {
        if (map.keys.any { it.startsWith("turn") }) TurnCreds.save(ctx, map)
        val ed = prefs(ctx).edit()
        (map["lensKey"] as? String)?.let { ed.putString(KEY_LENS, it) }
        (map["camZoom"] as? Number)?.let { ed.putFloat("cctv_zoom", it.toFloat().coerceIn(0.5f, 10f)) }
        (map["quality"] as? String)?.let { ed.putString(KEY_QUALITY, it) }
        (map["fps"] as? Number)?.let { ed.putInt(KEY_FPS, it.toInt()) }
        (map["chunkMinutes"] as? Number)?.let { ed.putInt(KEY_CHUNK_MIN, it.toInt()) }
        (map["maxGb"] as? Number)?.let { ed.putFloat(KEY_MAX_GB, it.toFloat()) }
        (map["minFreeGb"] as? Number)?.let { ed.putFloat(KEY_MIN_FREE_GB, it.toFloat()) }
        (map["thermalGuard"] as? Boolean)?.let { ed.putBoolean(KEY_THERMAL_GUARD, it) }
        (map["lockQuality"] as? Boolean)?.let { ed.putBoolean(KEY_LOCK_QUALITY, it) }
        (map["motionOnly"] as? Boolean)?.let { ed.putBoolean(KEY_MOTION_ONLY, it) }
        (map["frame"] as? String)?.let { if (it == "auto" || it == "wide") ed.putString("cctv_frame", it) }
        (map["tgToken"] as? String)?.let { ed.putString(KEY_TG_TOKEN, it) }
        (map["tgChatId"] as? String)?.let { ed.putString(KEY_TG_CHAT, it) }
        (map["schedulerEnabled"] as? Boolean)?.let { ed.putBoolean(KEY_SCHEDULER_ENABLED, it) }
        (map["stampEnabled"] as? Boolean)?.let { ed.putBoolean(KEY_STAMP, it) }
        (map["camLabel"] as? String)?.let { ed.putString(KEY_CAM_LABEL, it.take(40)) }
        (map["indicatorMode"] as? String)?.let { ed.putString(KEY_INDICATOR, it) }
        (map["autoDimMin"] as? Number)?.let { ed.putInt(KEY_AUTO_DIM_MIN, it.toInt()) }
        (map["screenOffAfterDim"] as? Boolean)?.let { ed.putBoolean(KEY_SCREEN_OFF, it) }
        (map["thermalLimit"] as? Number)?.let { ed.putInt(KEY_THERMAL_LIMIT, it.toInt()) }
        (map["lowBatteryStop"] as? Boolean)?.let { ed.putBoolean(KEY_LOW_BATT_STOP, it) }
        (map["lowBatteryPct"] as? Number)?.let { ed.putInt(KEY_LOW_BATT_PCT, it.toInt()) }
        (map["idleSaver"] as? String)?.let { if (it in listOf("battery", "always", "off")) ed.putString(KEY_IDLE_SAVER, it) }
        (map["idleSaverMin"] as? Number)?.let { ed.putInt(KEY_IDLE_SAVER_MIN, it.toInt()) }
        (map["offHoursMode"] as? String)?.let { if (it == "off" || it == "watch") ed.putString(KEY_OFF_HOURS, it) }
        (map["nightPowerSave"] as? Boolean)?.let { ed.putBoolean(KEY_NIGHT_PSM, it) }
        (map["heatScreenOff"] as? Boolean)?.let { ed.putBoolean("prot_heat_screen_off", it) }
        (map["alertPhotoGapMin"] as? Number)?.let { ed.putInt("tg_photo_gap_min", it.toInt()) }
        (map["faceTgMode"] as? String)?.let { ed.putString("tg_face_mode", it) }
        (map["faceCooldownMin"] as? Number)?.let { ed.putInt("tg_face_cooldown_min", it.toInt()) }
        (map["vipGreet"] as? Boolean)?.let { ed.putBoolean("ai_vip_greet", it) }
        (map["remoteEnabled"] as? Boolean)?.let { ed.putBoolean(KEY_REMOTE, it) }
        (map["motionAlert"] as? Boolean)?.let { ed.putBoolean(KEY_MOTION_ALERT, it) }
        (map["alertCooldownSec"] as? Number)?.let { ed.putInt(KEY_ALERT_COOLDOWN, it.toInt()) }
        (map["alertPower"] as? Boolean)?.let { ed.putBoolean(KEY_ALERT_POWER, it) }
        (map["alertHeat"] as? Boolean)?.let { ed.putBoolean(KEY_ALERT_HEAT, it) }
        (map["faceMatchPct"] as? Number)?.let { ed.putInt(KEY_FACE_MATCH, it.toInt()) }
        (map["knownAlerts"] as? Boolean)?.let { ed.putBoolean(KEY_KNOWN_ALERTS, it) }
        (map["ttsVoice"] as? String)?.let { ed.putString(KEY_TTS_VOICE, it) }
        (map["phoneVoice"] as? Boolean)?.let { ed.putBoolean(KEY_PHONE_VOICE, it) }
        (map["talkPrompt"] as? Boolean)?.let { ed.putBoolean(KEY_TALK_PROMPT, it) }
        (map["alertBoxes"] as? Boolean)?.let { ed.putBoolean(KEY_ALERT_BOXES, it) }
        (map["keepAdb"] as? Boolean)?.let { ed.putBoolean(KEY_KEEP_ADB, it) }
        (map["allowTalk"] as? Boolean)?.let { ed.putBoolean(KEY_ALLOW_TALK, it) }
        (map["talkVolume"] as? Number)?.let { ed.putInt(KEY_TALK_VOLUME, it.toInt()) }
        (map["allowFlash"] as? Boolean)?.let { ed.putBoolean(KEY_ALLOW_FLASH, it) }
        (map["alertsArmed"] as? Boolean)?.let { ed.putBoolean(KEY_ARMED, it) }
        (map["tamperAlert"] as? Boolean)?.let { ed.putBoolean(KEY_TAMPER_ALERT, it) }
        (map["loiterSec"] as? Number)?.let { ed.putInt(KEY_LOITER_SEC, it.toInt().coerceIn(0, 600)) }
        (map["tgTopic"] as? String)?.let { ed.putString(KEY_TG_TOPIC, it.trim().take(20)) }
        (map["tgAlarmTopic"] as? String)?.let { ed.putString(KEY_TG_ALARM_TOPIC, it.trim().take(20)) }
        (map["lineMode"] as? Number)?.let { ed.putInt(KEY_LINE_MODE, it.toInt().coerceIn(0, 2)) }
        (map["linePos"] as? Number)?.let { ed.putInt(KEY_LINE_POS, it.toInt().coerceIn(10, 90)) }
        (map["lineFlip"] as? Boolean)?.let { ed.putBoolean(KEY_LINE_FLIP, it) }
        (map["crowdAlert"] as? Boolean)?.let { ed.putBoolean(KEY_CROWD_ALERT, it) }
        (map["crowdThreshold"] as? Number)?.let { ed.putInt(KEY_CROWD_THRESHOLD, it.toInt().coerceIn(2, 50)) }
        (map["countReport"] as? Boolean)?.let { ed.putBoolean(KEY_COUNT_REPORT, it) }
        (map["liveEnabled"] as? Boolean)?.let { ed.putBoolean(KEY_LIVE, it) }
        (map["liveAudio"] as? Boolean)?.let { ed.putBoolean(KEY_LIVE_AUDIO, it) }
        (map["liveSaver"] as? Boolean)?.let { ed.putBoolean(KEY_LIVE_SAVER, it) }
        (map["liveMaxMin"] as? Number)?.let { ed.putInt(KEY_LIVE_MAX_MIN, it.toInt()) }
        (map["personOnly"] as? Boolean)?.let { ed.putBoolean(KEY_PERSON_ONLY, it) }
        (map["zones"] as? String)?.let { ed.putString(KEY_ZONES, cleanZones(it)) }
        (map["faceShots"] as? Boolean)?.let { ed.putBoolean(KEY_FACE_SHOTS, it) }
        (map["faceToTelegram"] as? Boolean)?.let { ed.putBoolean(KEY_FACE_TG, it) }
        (map["geminiDescribe"] as? Boolean)?.let { ed.putBoolean(KEY_GEMINI_DESCRIBE, it) }
        (map["geminiCap"] as? Number)?.let { ed.putInt(KEY_GEMINI_CAP, it.toInt()) }
        (map["dailyReport"] as? Boolean)?.let { ed.putBoolean(KEY_REPORT, it) }
        (map["reportHour"] as? Number)?.let { ed.putInt(KEY_REPORT_HOUR, it.toInt()) }
        (map["dailyPack"] as? Boolean)?.let { ed.putBoolean("daily_pack", it) }
        val newMode = (map["captureMode"] as? String)?.takeIf { it in listOf("av", "audio", "video") && it != captureMode(ctx) }
        newMode?.let { ed.putString("capture_mode", it) }
        (map["packQuality"] as? String)?.let { if (it in listOf("small", "balanced", "original")) ed.putString("pack_quality", it) }
        (map["pcArchive"] as? Boolean)?.let { ed.putBoolean("pc_archive", it) }
        (map["adaptiveQuality"] as? Boolean)?.let { ed.putBoolean("adaptive_quality", it) }
        (map["salawatOn"] as? Boolean)?.let { ed.putBoolean("salawat_on", it) }
        (map["salawatMin"] as? Number)?.let { ed.putInt("salawat_min", it.toInt().coerceIn(5, 240)) }
        (map["salawatText"] as? String)?.let { ed.putString("salawat_text", it.trim().take(200)) }
        (map["salawatFrom"] as? Number)?.let { ed.putInt("salawat_from", it.toInt().coerceIn(0, 23)) }
        (map["salawatTo"] as? Number)?.let { ed.putInt("salawat_to", it.toInt().coerceIn(0, 24)) }
        (map["adhanOn"] as? Boolean)?.let { ed.putBoolean("adhan_on", it) }
        (map["adhanCity"] as? String)?.let { k -> if (PrayerTimes.CITIES.any { it.key == k }) ed.putString("adhan_city", k) }
        (map["adhanFajr"] as? Boolean)?.let { ed.putBoolean("adhan_fajr", it) }
        ed.apply()
        (map["pcArchive"] as? Boolean)?.let { on ->
            val srv = LocalFileServer.shared(ctx)
            if (on) srv.start() else if (!srv.browserOn) srv.stop()
        }
        if (map.containsKey("dailyPack")) DailyPackJobService.schedule(ctx)
        // A running surveillance switches over at once.
        if (newMode != null) SurveillanceForegroundService.applyCaptureMode(ctx)
    }

    fun isSchedulerEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SCHEDULER_ENABLED, false)

    /** True while the user (or the schedule) wants background CCTV running. */
    fun shouldCctvRun(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_CCTV_SHOULD_RUN, false)

    fun setCctvShouldRun(ctx: Context, run: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_CCTV_SHOULD_RUN, run).apply()
    }

    fun isNowInsideActiveWindow(ctx: Context): Boolean {
        val now = Calendar.getInstance()
        val nowMins = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return getWindows(ctx).any { w ->
            if (!w.enabled) return@any false
            val startM = w.startHour * 60 + w.startMin
            val endM = w.endHour * 60 + w.endMin
            if (startM <= endM) {
                nowMins in startM until endM
            } else {
                nowMins >= startM || nowMins < endM
            }
        }
    }

    /** When the schedule starts recording next (ms), or 0 when there is no schedule. */
    fun nextWindowStartMs(ctx: Context): Long {
        if (!isSchedulerEnabled(ctx)) return 0L
        val now = System.currentTimeMillis()
        return getWindows(ctx).filter { it.enabled }.minOfOrNull { w ->
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, w.startHour)
                set(Calendar.MINUTE, w.startMin)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis
        } ?: 0L
    }

    fun rescheduleAllAlarms(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val windows = getWindows(ctx)

        // Clear possible old IDs up to 30
        for (i in 1..30) {
            cancelAlarm(ctx, am, i * 10 + 1, ScheduleAlarmReceiver.ACTION_START)
            cancelAlarm(ctx, am, i * 10 + 2, ScheduleAlarmReceiver.ACTION_STOP)
        }

        if (!isSchedulerEnabled(ctx)) return

        for (w in windows) {
            if (!w.enabled) continue
            scheduleNextDailyAlarm(ctx, am, w.id * 10 + 1, w.startHour, w.startMin, ScheduleAlarmReceiver.ACTION_START)
            scheduleNextDailyAlarm(ctx, am, w.id * 10 + 2, w.endHour, w.endMin, ScheduleAlarmReceiver.ACTION_STOP)
        }
    }

    private fun scheduleNextDailyAlarm(
        ctx: Context,
        am: AlarmManager,
        reqCode: Int,
        hour: Int,
        minute: Int,
        action: String
    ) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val intent = Intent(ctx, ScheduleAlarmReceiver::class.java).apply {
            this.action = action
        }
        val pi = PendingIntent.getBroadcast(
            ctx,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        }
    }

    /**
     * Starts CCTV a few seconds later through an exact alarm instead of directly.
     * Android 15 forbids starting a camera foreground service straight from
     * BOOT_COMPLETED, while an exact alarm is an allowed trigger.
     */
    fun scheduleDeferredStart(ctx: Context, delayMs: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(ctx, ScheduleAlarmReceiver::class.java).apply {
            action = ScheduleAlarmReceiver.ACTION_START
        }
        val pi = PendingIntent.getBroadcast(
            ctx,
            REQ_DEFERRED_START,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val at = System.currentTimeMillis() + delayMs
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (_: Exception) {
        }
    }

    private fun cancelAlarm(ctx: Context, am: AlarmManager, reqCode: Int, action: String) {
        val intent = Intent(ctx, ScheduleAlarmReceiver::class.java).apply {
            this.action = action
        }
        val pi = PendingIntent.getBroadcast(
            ctx,
            reqCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }
}
