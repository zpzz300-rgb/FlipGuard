package com.flipcover.flip_cover_hub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Remote control over Telegram (free, works from anywhere, no server of our own).
 * The camera phone long-polls the owner's bot; only messages from the saved chat id are
 * obeyed. The owner gets a button keyboard in Telegram, so it feels like a viewer app:
 * photo, photo with flash, torch, bell, status, pause/resume, armed/disarmed, and any
 * voice note sent to the bot is played out loud in the shop.
 */
class TelegramBot(private val ctx: Context, private val handler: Handler) {

    /** Actions the camera service performs for the bot. All are called on a worker thread. */
    interface Handler {
        fun snap(flash: Boolean): ByteArray?
        fun setTorch(on: Boolean): Boolean
        fun statusText(): String

        /** Today's summary (visits, alerts, faces, heat). */
        fun reportText(): String = statusText()
        fun setRemotePause(paused: Boolean)
        fun onArmedChanged(armed: Boolean)

        /** The live-view link, or null when live view is off. */
        fun liveLink(): String?

        /** The last [sec] seconds of video as a small MP4 (closes the current clip), or null. */
        fun clip(sec: Int): File? = null

        /** Light pattern: on, off, strobe, traffic, sos, fast, double. */
        fun setLight(mode: String): Boolean = false

        /** True while a video clip is being recorded (not paused, not sound-only). */
        fun recording(): Boolean = true
    }

    companion object {
        const val BTN_SNAP = "📸 صورة"
        const val BTN_SNAP_FLASH = "📸 صورة بالفلاش"
        const val BTN_BELL = "🔔 جرس"
        const val BTN_STATUS = "📊 الحالة"
        const val BTN_TORCH_ON = "💡 نوّر"
        const val BTN_TORCH_OFF = "⚫ طفّي النور"
        const val BTN_ARM = "🛡️ شغّل الإنذار"
        const val BTN_DISARM = "😴 أنا موجود"
        const val BTN_LIVE = "📺 بث مباشر"
        const val BTN_MODE_AV = "🎬 صوت وصورة"
        const val BTN_MODE_AUDIO = "🎧 صوت بس"
        const val BTN_MODE_VIDEO = "🎥 صورة بس"
        const val BTN_TALK = "🎙️ كلّمني"
        const val BTN_TALK_CALL = "📣 ناديه يرد دلوقتي"
        const val BTN_TALK_END = "❌ خلّصت كلام"
        const val BTN_MORE = "📋 كل الأزرار"
        const val BTN_VIDEO = "🎥 فيديو 20 ثانية"
        const val BTN_LISTEN = "🎧 اسمع المحل 30 ثانية"

        /** The big button panel ("📋 كل الأزرار"), as rows of (key, label). */
        private val MENU: List<List<Pair<String, String>>> = listOf(
            listOf("/snap" to "📸 صورة", "/flash" to "🔦 صورة بالفلاش", "burst" to "🖼️ 3 صور ورا بعض"),
            listOf("ai" to "🤖 صورة وجيميناي يوصفها"),
            listOf("v10" to "🎥 فيديو 10 ث", "v30" to "🎥 فيديو 30 ث", "v60" to "🎥 فيديو دقيقة"),
            listOf("l15" to "🎧 اسمع 15 ث", "l30" to "🎧 اسمع 30 ث", "l60" to "🎧 اسمع دقيقة"),
            listOf("/live" to "📺 بث مباشر", "talk" to "🎙️ كلّمني"),
            listOf("voicehelp" to "🎤 ابعتلهم فويس يتسمع"),
            listOf("/bell" to "🔔 جرس", "siren" to "🚨 سرينة 10 ث", "sirenoff" to "🔇 وقّف السرينة"),
            listOf("s0" to "🗣️ استنى، صاحب المحل جاي", "s1" to "🗣️ أهلاً، ثواني"),
            listOf("s2" to "🗣️ المكان متراقب", "s3" to "🗣️ ممنوع الدخول"),
            listOf("/light_on" to "💡 نوّر", "/light_off" to "⚫ طفّي", "blink" to "✨ يرمش", "sos" to "🆘 استغاثة"),
            listOf("volup" to "🔊 علّي الصوت", "voldown" to "🔉 وطّي الصوت"),
            listOf("/status" to "📊 الحالة", "/report" to "📅 تقرير النهارده", "storage" to "💾 المساحة"),
            listOf("faces" to "👤 وشوش النهارده", "who" to "🧑 مين جه النهارده", "attendance" to "👷 حضور الموظفين"),
            listOf("askhelp" to "🤖 اسأل الكاميرا (اكتب سؤالك)"),
            listOf("/adb on" to "🔧 شغّل التصحيح اللاسلكي"),
            listOf("/arm" to "🛡️ شغّل الإنذار", "/disarm" to "😴 أنا موجود"),
            listOf("/pause" to "⏸️ وقّف التسجيل", "/resume" to "▶️ كمّل التسجيل"),
            listOf("/av" to "🎬 صوت وصورة", "/audio" to "🎧 صوت بس", "/video" to "🎥 صورة بس"),
            listOf("/prayer" to "🕌 مواعيد الصلاة", "/salawat" to "📿 صلّوا على النبي"),
            listOf("qual" to "🎚️ الجودة التكيفية", "/backup" to "☁️ النسخ الاحتياطي"),
            listOf("tts:Charon" to "🗣️ صوت راجل هادي", "tts:Puck" to "🗣️ راجل مبهج", "tts:Fenrir" to "🗣️ راجل تخين"),
            listOf("tts:Kore" to "🗣️ صوت ست", "tts:Aoede" to "🗣️ ست هادية", "help" to "❓ المساعدة"),
        )

        fun menuJson(): String {
            val rows = JSONArray()
            for (r in MENU) {
                rows.put(JSONArray().apply { r.forEach { (k, l) -> put(JSONObject().put("text", l).put("callback_data", "m:$k")) } })
            }
            return JSONObject().put("inline_keyboard", rows).toString()
        }
        val TALK_SECS = listOf(15, 30, 60)
        private const val TALK_IDLE_MS = 15 * 60_000L
        private val MAIN_BUTTONS = setOf(
            BTN_SNAP, BTN_SNAP_FLASH, BTN_BELL, BTN_STATUS, BTN_TORCH_ON, BTN_TORCH_OFF,
            BTN_ARM, BTN_DISARM, BTN_LIVE, BTN_MODE_AV, BTN_MODE_AUDIO, BTN_MODE_VIDEO, BTN_TALK,
            BTN_MORE, BTN_VIDEO, BTN_LISTEN
        )

        /** Set by the camera service: lets the static senders read the topic settings. */
        @Volatile var appCtx: Context? = null
        private val forcedTopic = ThreadLocal<String?>()

        /** The forum topic this send goes to ("" = none). */
        fun topic(): String = forcedTopic.get() ?: appCtx?.let { CctvPrefs.tgTopic(it) } ?: ""

        /** Runs [block] with its sends going to [topic] (a queued message keeps its topic this way). */
        fun <T> withTopic(topic: String, block: () -> T): T {
            val old = forcedTopic.get()
            forcedTopic.set(topic)
            try {
                return block()
            } finally {
                if (old == null) forcedTopic.remove() else forcedTopic.set(old)
            }
        }

        /** Runs [block] with its sends going to the serious-alerts topic (when one is set). */
        fun <T> asAlarm(block: () -> T): T {
            val t = appCtx?.let { CctvPrefs.tgAlarmTopic(it) }.orEmpty()
            return if (t.isEmpty()) block() else withTopic(t, block)
        }

        private val THREADED = setOf("sendMessage", "sendPhoto", "sendMediaGroup", "sendVoice", "sendAudio", "sendVideo", "sendDocument", "sendChatAction")

        private fun api(token: String, method: String) =URL("https://api.telegram.org/bot$token/$method")

        private fun read(conn: HttpURLConnection): String {
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            return stream?.bufferedReader()?.use { it.readText() } ?: ""
        }

        fun post(token: String, method: String, params: Map<String, String>, timeoutMs: Int = 15000): JSONObject? {
            val t = topic()
            if (t.isNotEmpty() && method in THREADED && "message_thread_id" !in params) {
                val r = postRaw(token, method, params + ("message_thread_id" to t), timeoutMs)
                // Wrong topic id (or not a forum group): send it to the plain chat instead of losing it.
                if (r != null && !r.optBoolean("ok") && r.optString("description").contains("thread", true)) {
                    return postRaw(token, method, params, timeoutMs)
                }
                return r
            }
            return postRaw(token, method, params, timeoutMs)
        }

        private fun postRaw(token: String, method: String, params: Map<String, String>, timeoutMs: Int): JSONObject? {
            return try {
                val conn = api(token, method).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 10000
                conn.readTimeout = timeoutMs
                val body = params.entries.joinToString("&") {
                    "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}"
                }
                conn.outputStream.use { it.write(body.toByteArray()) }
                val txt = read(conn)
                conn.disconnect()
                JSONObject(txt)
            } catch (_: Exception) {
                null
            }
        }

        fun sendText(token: String, chatId: String, text: String, keyboard: Boolean = false) {
            val p = mutableMapOf("chat_id" to chatId, "text" to text)
            if (keyboard) p["reply_markup"] = keyboardJson()
            if (OfflineQueue.queueIfWaiting(token, chatId, text)) return
            // No answer at all = no network: keep it and send it when the internet is back.
            if (post(token, "sendMessage", p) == null) OfflineQueue.addText(token, chatId, text)
        }

        fun sendPhoto(token: String, chatId: String, jpeg: ByteArray, caption: String): Boolean =
            sendPhotoId(token, chatId, jpeg, caption) != 0L

        /** Changes a sent photo's caption (e.g. to add Gemini's description under it). */
        fun editCaption(token: String, chatId: String, messageId: Long, caption: String) {
            post(token, "editMessageCaption", mapOf("chat_id" to chatId, "message_id" to messageId.toString(), "caption" to caption.take(1024)))
        }

        /** Up to 10 photos as one album; the caption goes under the first one. */
        fun sendAlbum(token: String, chatId: String, jpegs: List<ByteArray>, caption: String): Boolean {
            if (jpegs.isEmpty()) return false
            if (jpegs.size == 1) return sendPhoto(token, chatId, jpegs[0], caption)
            return try {
                val boundary = "----FlipGuard${System.nanoTime()}"
                val conn = api(token, "sendMediaGroup").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 10000
                conn.readTimeout = 90000
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                val media = JSONArray()
                jpegs.take(10).forEachIndexed { i, _ ->
                    media.put(JSONObject().put("type", "photo").put("media", "attach://p$i").apply { if (i == 0) put("caption", caption.take(1024)) })
                }
                DataOutputStream(conn.outputStream).use { out ->
                    fun field(name: String, value: String) {
                        out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n")
                        out.write(value.toByteArray(Charsets.UTF_8))
                        out.writeBytes("\r\n")
                    }
                    field("chat_id", chatId)
                    topic().takeIf { it.isNotEmpty() }?.let { field("message_thread_id", it) }
                    field("media", media.toString())
                    jpegs.take(10).forEachIndexed { i, j ->
                        out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"p$i\"; filename=\"p$i.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
                        out.write(j)
                        out.writeBytes("\r\n")
                    }
                    out.writeBytes("--$boundary--\r\n")
                }
                val ok = conn.responseCode in 200..299
                conn.disconnect()
                ok
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Sends a photo; returns its message id (0 when it failed). With no network it is kept
         * in [OfflineQueue] (unless [queueOnFail] is false) and 1 is returned, so callers don't
         * also send a text fallback.
         */
        fun sendPhotoId(token: String, chatId: String, jpeg: ByteArray, caption: String, queueOnFail: Boolean = true, replyMarkup: String? = null): Long {
            if (queueOnFail && OfflineQueue.queueIfWaiting(token, chatId, caption, jpeg)) return 1L
            return try {
                val boundary = "----FlipGuard${System.nanoTime()}"
                val conn = api(token, "sendPhoto").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 10000
                conn.readTimeout = 60000
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                DataOutputStream(conn.outputStream).use { out ->
                    fun field(name: String, value: String) {
                        out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n")
                        out.write(value.toByteArray(Charsets.UTF_8))
                        out.writeBytes("\r\n")
                    }
                    field("chat_id", chatId)
                    topic().takeIf { it.isNotEmpty() }?.let { field("message_thread_id", it) }
                    field("caption", caption)
                    if (!replyMarkup.isNullOrBlank()) field("reply_markup", replyMarkup)
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"snap.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
                    out.write(jpeg)
                    out.writeBytes("\r\n--$boundary--\r\n")
                }
                val ok = conn.responseCode in 200..299
                val id = if (ok) try { JSONObject(read(conn)).optJSONObject("result")?.optLong("message_id", 1L) ?: 1L } catch (_: Exception) { 1L } else 0L
                conn.disconnect()
                id
            } catch (_: java.io.IOException) {
                if (queueOnFail) {
                    OfflineQueue.addPhoto(token, chatId, jpeg, caption)
                    1L
                } else 0L
            } catch (_: Exception) {
                0L
            }
        }

        /** Inline buttons under a face shot sent to Telegram. */
        fun faceButtonsJson(fileName: String, personId: String? = null, lowConf: Boolean = false): String {
            val rows = JSONArray()
            if (lowConf && !personId.isNullOrEmpty()) {
                rows.put(JSONArray().apply {
                    put(JSONObject().put("text", "✅ أيوه هو").put("callback_data", "f:ok:$fileName:$personId"))
                    put(JSONObject().put("text", "❌ مش هو").put("callback_data", "f:no:$fileName"))
                })
            } else {
                rows.put(JSONArray().apply {
                    put(JSONObject().put("text", "✏️ اكتب اسمه").put("callback_data", "f:askname:$fileName"))
                })
                rows.put(JSONArray().apply {
                    put(JSONObject().put("text", "⭐ زبون مهم").put("callback_data", "f:role:$fileName:vip"))
                    put(JSONObject().put("text", "👷 موظف").put("callback_data", "f:role:$fileName:staff"))
                })
                rows.put(JSONArray().apply {
                    put(JSONObject().put("text", "⚠️ تحذير").put("callback_data", "f:role:$fileName:alert"))
                    put(JSONObject().put("text", "🙈 تجاهل").put("callback_data", "f:role:$fileName:ignore"))
                    put(JSONObject().put("text", "🎥 فيديو الدخول").put("callback_data", "f:clip:15"))
                })
            }
            return JSONObject().put("inline_keyboard", rows).toString()
        }

        @Volatile
        private var pendingNameFile: String? = null
        @Volatile
        private var pendingNameAtMs: Long = 0L

        private val faceMsgLock = Any()

        /** Remembers Telegram message_id → face shot fileName so the owner can Reply with a name. */
        fun rememberFaceMessage(ctx: Context, msgId: Long, fileName: String, personId: String? = null) {
            if (msgId <= 1L || fileName.isBlank()) return
            synchronized(faceMsgLock) {
                try {
                    val f = File(ctx.filesDir, "tg_face_msgs.json")
                    val root = if (f.exists()) JSONObject(f.readText()) else JSONObject()
                    val rec = JSONObject().put("fn", fileName).put("ts", System.currentTimeMillis())
                    if (!personId.isNullOrEmpty()) rec.put("pid", personId)
                    root.put(msgId.toString(), rec)
                    val keys = root.keys().asSequence().toList()
                    if (keys.size > 200) {
                        keys.sortedBy { root.optJSONObject(it)?.optLong("ts", 0L) ?: 0L }
                            .take(keys.size - 200)
                            .forEach { root.remove(it) }
                    }
                    f.writeText(root.toString())
                } catch (_: Throwable) {
                }
            }
        }

        fun findFaceMessage(ctx: Context, msgId: Long): Pair<String, String?>? {
            if (msgId <= 0L) return null
            synchronized(faceMsgLock) {
                return try {
                    val f = File(ctx.filesDir, "tg_face_msgs.json")
                    if (!f.exists()) return null
                    val o = JSONObject(f.readText()).optJSONObject(msgId.toString()) ?: return null
                    val fn = o.optString("fn")
                    if (fn.isBlank()) null else fn to o.optString("pid").ifBlank { null }
                } catch (_: Throwable) {
                    null
                }
            }
        }

        /** Uploads a recorded reply: as a voice note (ogg/opus or m4a), else as a plain audio file. */
        fun sendVoice(token: String, chatId: String, file: File, caption: String, markup: String? = null): Boolean {
            fun upload(method: String, field: String): Boolean = try {
                val boundary = "----FlipGuard${System.nanoTime()}"
                val conn = api(token, method).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 10000
                conn.readTimeout = 90000
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                val mime = if (file.name.endsWith(".ogg")) "audio/ogg" else "audio/mp4"
                DataOutputStream(conn.outputStream).use { out ->
                    fun part(name: String, value: String) {
                        out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n")
                        out.write(value.toByteArray(Charsets.UTF_8))
                        out.writeBytes("\r\n")
                    }
                    part("chat_id", chatId)
                    topic().takeIf { it.isNotEmpty() }?.let { part("message_thread_id", it) }
                    part("caption", caption)
                    if (markup != null) part("reply_markup", markup)
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"${file.name}\"\r\nContent-Type: $mime\r\n\r\n")
                    file.inputStream().use { it.copyTo(out) }
                    out.writeBytes("\r\n--$boundary--\r\n")
                }
                val ok = conn.responseCode in 200..299
                conn.disconnect()
                ok
            } catch (_: Exception) {
                false
            }
            return upload("sendVoice", "voice") || upload("sendAudio", "audio")
        }

        /** Uploads an MP4 as a Telegram video (up to 50 MB). */
        fun sendVideo(token: String, chatId: String, file: File, caption: String): Boolean = try {
            val boundary = "----FlipGuard${System.nanoTime()}"
            val conn = api(token, "sendVideo").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 10000
            conn.readTimeout = 180000
            conn.setChunkedStreamingMode(64 * 1024)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            DataOutputStream(conn.outputStream).use { out ->
                fun part(name: String, value: String) {
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n")
                    out.write(value.toByteArray(Charsets.UTF_8))
                    out.writeBytes("\r\n")
                }
                part("chat_id", chatId)
                topic().takeIf { it.isNotEmpty() }?.let { part("message_thread_id", it) }
                part("caption", caption)
                part("supports_streaming", "true")
                out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"video\"; filename=\"clip.mp4\"\r\nContent-Type: video/mp4\r\n\r\n")
                file.inputStream().use { it.copyTo(out) }
                out.writeBytes("\r\n--$boundary--\r\n")
            }
            val ok = conn.responseCode in 200..299
            conn.disconnect()
            ok
        } catch (_: Exception) {
            false
        }

        /** The keyboard while "كلّمني" is on: reply length, call them now, done. */
        fun talkKeyboardJson(sec: Int): String {
            val rows = JSONArray()
            fun row(vararg b: String) = rows.put(JSONArray().apply { b.forEach { put(JSONObject().put("text", it)) } })
            row(*TALK_SECS.map { (if (it == sec) "✅ " else "") + "$it ثانية" }.toTypedArray())
            row(BTN_TALK_CALL, BTN_TALK_END)
            return JSONObject().put("keyboard", rows).put("resize_keyboard", true).put("is_persistent", true).toString()
        }

        fun keyboardJson(): String {
            val rows = JSONArray()
            fun row(vararg b: String) = rows.put(JSONArray().apply { b.forEach { put(JSONObject().put("text", it)) } })
            row(BTN_MORE)
            row(BTN_LIVE, BTN_TALK)
            row(BTN_SNAP, BTN_VIDEO)
            row(BTN_LISTEN, BTN_SNAP_FLASH)
            row(BTN_BELL, BTN_STATUS)
            row(BTN_TORCH_ON, BTN_TORCH_OFF)
            row(BTN_ARM, BTN_DISARM)
            row(BTN_MODE_AUDIO, BTN_MODE_AV, BTN_MODE_VIDEO)
            // Not persistent + one-time: the chat stays full screen; the buttons pop up from the
            // ⌨️ icon in the typing box (or /keys) and fold away after a tap.
            return JSONObject().put("keyboard", rows).put("resize_keyboard", true)
                .put("is_persistent", false).put("one_time_keyboard", true)
                .put("input_field_placeholder", "📋 /menu = كل الأزرار").toString()
        }

        /**
         * Setup helper: the owner sends any message to the bot, then this finds their chat id.
         * Returns {ok, chatId, name} or {ok:false, error}.
         */
        fun detectChat(token: String): Map<String, Any> {
            if (token.isBlank()) return mapOf("ok" to false, "error" to "اكتب التوكن الأول")
            val me = post(token, "getMe", emptyMap())
                ?: return mapOf("ok" to false, "error" to "مفيش اتصال بالإنترنت")
            if (!me.optBoolean("ok")) return mapOf("ok" to false, "error" to "التوكن غلط")
            val bot = me.optJSONObject("result")?.optString("username") ?: ""
            // A webhook blocks getUpdates; FlipGuard uses polling, so clear any old webhook.
            post(token, "deleteWebhook", emptyMap())
            val res = post(token, "getUpdates", mapOf("timeout" to "0"))
            val arr = res?.optJSONArray("result") ?: JSONArray()
            for (i in arr.length() - 1 downTo 0) {
                val msg = arr.getJSONObject(i).optJSONObject("message") ?: continue
                val chat = msg.optJSONObject("chat") ?: continue
                val name = listOf(chat.optString("first_name"), chat.optString("last_name"))
                    .filter { it.isNotBlank() }.joinToString(" ").ifBlank { chat.optString("title") }
                return mapOf("ok" to true, "chatId" to chat.optLong("id").toString(), "name" to name, "bot" to bot)
            }
            return mapOf(
                "ok" to false,
                "bot" to bot,
                "error" to "ابعت أي رسالة للبوت @$bot من تليجرام الأول، وبعدين اضغط تاني"
            )
        }
    }

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var conn: HttpURLConnection? = null

    private val token get() = CctvPrefs.tgToken(ctx)
    private val chatId get() = CctvPrefs.tgChatId(ctx)

    // "كلّمني": while on, each voice note (or typed line) is heard in the shop, then their reply is recorded and sent back.
    @Volatile
    private var talkUntil = 0L
    @Volatile
    private var talkBusy = false
    private val talkOn get() = System.currentTimeMillis() < talkUntil

    fun start() {
        appCtx = ctx.applicationContext
        if (running) return
        if (token.isEmpty() || chatId.isEmpty() || !CctvPrefs.remoteEnabled(ctx)) return
        running = true
        thread = Thread({ loop() }, "FlipGuard-Telegram").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            conn?.disconnect()
        } catch (_: Exception) {
        }
        thread?.interrupt()
        thread = null
    }

    fun send(text: String, keyboard: Boolean = false) {
        val t = token
        val c = chatId
        if (t.isEmpty() || c.isEmpty()) return
        Thread { sendText(t, c, text, keyboard) }.start()
    }

    private fun loop() {
        val t = token
        post(t, "deleteWebhook", emptyMap())
        post(
            t, "setMyCommands", mapOf(
                "commands" to JSONArray().apply {
                    listOf(
                        "menu" to "📋 كل الأزرار (كل الإمكانيات)",
                        "keys" to "⌨️ الزراير السريعة تحت الكتابة",
                        "live" to "بث مباشر بالصوت والصورة",
                        "snap" to "صورة دلوقتي",
                        "flash" to "صورة بالفلاش",
                        "bell" to "رن جرس في المكان",
                        "status" to "البطارية والحرارة والتسجيل",
                        "report" to "تقرير النهارده: زيارات وإنذارات ووشوش",
                        "light_on" to "نوّر الفلاش",
                        "light_off" to "طفّي الفلاش",
                        "say" to "الموبايل يقول كلام: /say اهلا",
                        "talk" to "كلّمني: رسالتك تتسمع وردّهم يوصلك",
                        "audio" to "صوت بس (الكاميرا تتقفل)",
                        "video" to "صورة بس (من غير مايك)",
                        "av" to "صوت وصورة",
                        "prayer" to "مواعيد الصلاة النهارده",
                        "adhan" to "الأذان في المحل: on / off / test",
                        "salawat" to "تذكير صلّوا على النبي: on / off / 30",
                        "quality" to "الجودة التكيفية (أعلى لما فيه ناس): on / off",
                        "find" to "دوّر في سجل الأسبوع: /find سؤال",
                        "voice" to "الأوامر الصوتية: on / off",
                        "viewer" to "مشاهدين بصلاحية النظر بس",
                        "backup" to "حالة النسخ الاحتياطي على درايف",
                        "myid" to "رقم الشات",
                        "pause" to "وقّف التسجيل مؤقتاً",
                        "resume" to "كمّل التسجيل",
                        "ask" to "اسأل الكاميرا: /ask كام واحد جه النهارده؟",
                        "adb" to "التصحيح اللاسلكي للكمبيوتر: on / off",
                        "clip" to "فيديو آخر 20 ثانية: /clip 30",
                        "listen" to "اسمع المحل: /listen 30",
                        "tts" to "صوت جيميناي في المحل",
                        "help" to "المساعدة"
                    ).forEach { put(JSONObject().put("command", it.first).put("description", it.second)) }
                }.toString()
            )
        )
        // The blue "القائمة" button next to the typing box opens the command list above.
        post(t, "setChatMenuButton", mapOf("menu_button" to JSONObject().put("type", "commands").toString()))
        var offset = CctvPrefs.tgOffset(ctx)
        var backoff = 5_000L
        while (running) {
            try {
                val url = URL(
                    "https://api.telegram.org/bot$t/getUpdates?timeout=50&offset=$offset" +
                        "&allowed_updates=" + URLEncoder.encode("[\"message\",\"callback_query\"]", "UTF-8")
                )
                val c = url.openConnection() as HttpURLConnection
                conn = c
                c.connectTimeout = 15_000
                c.readTimeout = 65_000
                val body = read(c)
                c.disconnect()
                val json = JSONObject(body)
                if (!json.optBoolean("ok")) throw IllegalStateException(json.optString("description"))
                val arr = json.optJSONArray("result") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val upd = arr.getJSONObject(i)
                    offset = upd.optLong("update_id") + 1
                    CctvPrefs.setTgOffset(ctx, offset)
                    upd.optJSONObject("message")?.let { handleMessage(it) }
                    upd.optJSONObject("callback_query")?.let { handleCallback(it) }
                }
                backoff = 5_000L
            } catch (_: InterruptedException) {
                break
            } catch (_: Exception) {
                if (!running) break
                try {
                    Thread.sleep(backoff)
                } catch (_: InterruptedException) {
                    break
                }
                backoff = (backoff * 2).coerceAtMost(120_000L)
            }
        }
    }

    private fun handleMessage(msg: JSONObject) {
        val from = msg.optJSONObject("chat")?.optLong("id")?.toString() ?: return
        // Only the owner's chat is obeyed. Anyone else who finds the bot gets nothing.
        if (from != chatId) {
            if (System.currentTimeMillis() / 1000 - msg.optLong("date", 0) <= 120) handleOther(from, msg)
            return
        }
        // Commands queued while the camera was off (e.g. a "bell" from hours ago) must not
        // fire by surprise when monitoring starts again.
        val ageSec = System.currentTimeMillis() / 1000 - msg.optLong("date", 0)
        if (ageSec > 120) return

        val voice = msg.optJSONObject("voice") ?: msg.optJSONObject("audio")
            ?: msg.optJSONObject("document")?.takeIf { it.optString("mime_type").startsWith("audio") }
        val caption = msg.optString("caption").trim()
        if (voice != null && (caption.contains("اذان") || caption.contains("أذان") || caption.lowercase().contains("adhan"))) {
            saveAdhan(voice.optString("file_id"), voice.optLong("file_size", 0))
            return
        }
        val isOrder = caption.contains("امر") || caption.contains("أمر") || caption.lowercase().contains("cmd")
        if (voice != null && talkOn && !isOrder) {
            talkTurn(voice.optString("file_id"), voice.optLong("file_size", 0), null)
            return
        }
        if (voice != null && (isOrder || BotBrain.voiceMode(ctx))) {
            voiceOrder(voice.optString("file_id"), voice.optLong("file_size", 0))
            return
        }
        if (voice != null) {
            playVoice(voice.optString("file_id"), voice.optLong("file_size", 0))
            return
        }

        val text = msg.optString("text").trim()
        if (text.isEmpty()) return

        // Pending face name from "✏️ اكتب اسمه" button -> accept plain text without needing Reply.
        val pFile = pendingNameFile
        if (pFile != null && !text.startsWith("/") && System.currentTimeMillis() - pendingNameAtMs < 5 * 60_000L) {
            pendingNameFile = null
            var clean = text.trim()
            var role = ""
            var alert: Boolean? = null
            when {
                clean.endsWith(" موظف") -> { role = "staff"; clean = clean.removeSuffix(" موظف").trim() }
                clean.endsWith(" vip", true) || clean.endsWith(" مهم") -> { role = "vip"; clean = clean.substringBeforeLast(" ").trim() }
                clean.endsWith(" تحذير") -> { alert = true; clean = clean.removeSuffix(" تحذير").trim() }
            }
            Thread({
                val res = FaceBook.nameShotByFile(ctx, pFile, clean, role, alert)
                if (res["ok"] == true) {
                    NodeLink.syncFacesNow()
                    send("✅ ${res["msg"]} واترفع للسيرفر — أول ما ييجي تاني هبلّغك على طول!")
                } else {
                    send("⚠️ ${res["msg"] ?: "ما قدرتش أحفظ الاسم"}")
                }
            }, "FlipGuard-FaceName").start()
            return
        }

        // Reply on a face photo -> name that person & sync to Supabase immediately.
        val replyId = msg.optJSONObject("reply_to_message")?.optLong("message_id", 0L) ?: 0L
        if (replyId > 0L && !text.startsWith("/")) {
            val hit = findFaceMessage(ctx, replyId)
            if (hit != null) {
                val (fn, _) = hit
                var clean = text.trim()
                var role = ""
                var alert: Boolean? = null
                when {
                    clean.endsWith(" موظف") -> { role = "staff"; clean = clean.removeSuffix(" موظف").trim() }
                    clean.endsWith(" vip", true) || clean.endsWith(" مهم") -> { role = "vip"; clean = clean.substringBeforeLast(" ").trim() }
                    clean.endsWith(" تحذير") -> { alert = true; clean = clean.removeSuffix(" تحذير").trim() }
                }
                Thread({
                    val res = FaceBook.nameShotByFile(ctx, fn, clean, role, alert)
                    if (res["ok"] == true) {
                        NodeLink.syncFacesNow()
                        send("✅ ${res["msg"]} واترفع للسيرفر — أول ما ييجي تاني هبلّغك على طول!")
                    } else {
                        send("⚠️ ${res["msg"] ?: "ما قدرتش أحفظ الاسم"}")
                    }
                }, "FlipGuard-FaceName").start()
                return
            }
        }

        val cmd = text.substringBefore(' ').substringBefore('@').lowercase()
        val arg = text.substringAfter(' ', "").trim()
        if (handleTalkText(text, cmd, arg)) return
        when {
            cmd == "/search" || cmd == "/بحث" -> {
                if (arg.isEmpty()) return send("اكتب الاسم بعد الأمر، مثلاً:\n/search أحمد")
                Thread({
                    val hits = FaceBook.searchByName(ctx, arg)
                    if (hits.isEmpty()) {
                        send("🔍 مفيش حد مسجّل بالاسم ده: «$arg»")
                    } else {
                        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                        val sb = StringBuilder("🔍 نتائج البحث عن «$arg»:\n")
                        for (h in hits.take(5)) {
                            val last = (h["lastSeenMs"] as? Long ?: 0L).let { if (it > 0L) fmt.format(java.util.Date(it)) else "غير مسجل" }
                            val r = when (h["role"]) {
                                "vip" -> "⭐ VIP"
                                "staff" -> "👷 موظف"
                                else -> if (h["alert"] == true) "⚠️ تحذير" else "👤 زبون"
                            }
                            sb.appendLine("• ${h["name"]} ($r) — الزيارات: ${h["shots"]} • آخر ظهور: $last")
                        }
                        send(sb.toString().trim())
                    }
                }, "FlipGuard-FaceSearch").start()
            }
            cmd == "/attendance" || cmd == "/حضور" -> runAction("attendance")
            cmd == "/clear_faces" -> {
                Thread({
                    FaceBook.clearAll(ctx)
                    NodeLink.syncFacesNow()
                    send("🧹 اتمسحت كل الوشوش والأسماء القديمة من الجهاز والسيرفر، ونقدر نبدأ على نظافة.")
                }, "FlipGuard-FaceClear").start()
            }
            text == BTN_MORE || cmd == "/menu" || cmd == "/start" -> sendMenu()
            cmd == "/keys" || text == "الزراير" -> send("⌨️ الزراير السريعة طلعت تحت 👇 (بتختفي بعد ما تدوس، وترجّعها من علامة ⌨️ جنب الكتابة)", keyboard = true)
            text == BTN_VIDEO || cmd == "/clip" -> doClip(arg.toIntOrNull()?.coerceIn(5, 60) ?: 20)
            text == BTN_LISTEN || cmd == "/listen" -> doListen(arg.toIntOrNull()?.coerceIn(5, 120) ?: 30)
            cmd == "/tts" -> runAction(if (arg.isEmpty()) "ttslist" else "tts:$arg")
            cmd == "/adb" -> {
                when (arg.lowercase()) {
                    "on", "شغل", "شغّل" -> {
                        CctvPrefs.saveConfig(ctx, mapOf("keepAdb" to true))
                        val ok = AdbWifi.set(ctx, true)
                        send(if (ok) "🔧 التصحيح اللاسلكي اشتغل، وهفضل أرجّعه لو الواي فاي فصل ورجع. الكمبيوتر يقدر يوصل دلوقتي." else "ما قدرتش أشغّله (الإذن ناقص أو خيارات المطوّر مقفولة)")
                    }
                    "off", "اقفل", "وقف" -> {
                        CctvPrefs.saveConfig(ctx, mapOf("keepAdb" to false))
                        AdbWifi.set(ctx, false)
                        send("🔧 التصحيح اللاسلكي اتقفل، ومش هرجّعه")
                    }
                    else -> send("🔧 التصحيح اللاسلكي: " + (if (AdbWifi.isOn(ctx)) "شغال" else "مقفول") + " • تثبيته: " + (if (CctvPrefs.keepAdb(ctx)) "شغال" else "مقفول") + "\n/adb on • /adb off")
                }
            }
            cmd == "/ask" || cmd == "/اسأل" -> {
                if (arg.isEmpty()) send(askHelp()) else askCamera(arg)
            }
            text == BTN_LIVE || cmd == "/live" || text == "بث" -> {
                val link = handler.liveLink()
                if (link == null) {
                    send("📺 البث المباشر مقفول. شغّله من التطبيق: ⚙️ الإعدادات ← المشاهدة من موبايل تاني")
                } else {
                    send("📺 افتح اللينك ده عشان تشوف وتسمع المكان مباشر، وتتكلم معاهم:\n$link\n\n⚠️ متبعتش اللينك لحد: اللي معاه اللينك يقدر يتفرج.")
                }
            }
            text == BTN_SNAP || cmd == "/snap" || text == "صورة" -> doSnap(false)
            text == BTN_SNAP_FLASH || cmd == "/flash" -> doSnap(true)
            text == BTN_BELL || cmd == "/bell" || text == "جرس" -> {
                if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
                ShopSpeaker.ringBell(ctx, 3)
                send("🔔 الجرس رن في المكان")
            }
            text == BTN_STATUS || cmd == "/status" || text == "الحالة" -> send(handler.statusText())
            cmd == "/report" || text == "التقرير" || text == "تقرير" -> send(handler.reportText())
            text == BTN_TORCH_ON || cmd == "/light_on" -> {
                if (!CctvPrefs.allowFlash(ctx)) return send("الفلاش من بعيد مقفول من إعدادات التطبيق")
                send(if (handler.setTorch(true)) "💡 النور شغال" else "الكاميرا مش جاهزة دلوقتي")
            }
            text == BTN_TORCH_OFF || cmd == "/light_off" -> {
                handler.setTorch(false)
                send("⚫ النور اتطفى")
            }
            cmd == "/say" -> {
                if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
                if (arg.isEmpty()) return send("اكتب الكلام بعد الأمر، مثلاً:\n/say لو سمحت استنى دقيقة")
                ShopSpeaker.say(ctx, arg)
                send("🗣️ اتقال في المكان: $arg")
            }
            text == BTN_MODE_AUDIO || text == BTN_MODE_VIDEO || text == BTN_MODE_AV ||
                cmd == "/audio" || cmd == "/video" || cmd == "/av" || cmd == "/mode" -> {
                val mode = when {
                    text == BTN_MODE_AUDIO || cmd == "/audio" || arg == "audio" || arg == "صوت" -> "audio"
                    text == BTN_MODE_VIDEO || cmd == "/video" || arg == "video" || arg == "صورة" -> "video"
                    text == BTN_MODE_AV || cmd == "/av" || arg == "av" -> "av"
                    else -> return send("الوضع دلوقتي: ${CctvPrefs.captureModeLabel(CctvPrefs.captureMode(ctx))}\nاختار: /audio صوت بس • /video صورة بس • /av الاتنين")
                }
                CctvPrefs.saveConfig(ctx, mapOf("captureMode" to mode))
                send(
                    "تمام: ${CctvPrefs.captureModeLabel(mode)}" + when (mode) {
                        "audio" -> "\nالكاميرا اتقفلت، والمايك بس اللي بيسجل. افتح /live وانت هتسمع المكان."
                        "video" -> "\nبيسجل صورة من غير صوت."
                        else -> ""
                    },
                    keyboard = false
                )
            }
            cmd == "/prayer" || text == "مواعيد الصلاة" || text == "الصلاة" -> send(ShopAnnouncer.timesText(ctx))
            cmd == "/salawat" -> {
                when (arg.lowercase()) {
                    "on", "شغل", "شغّل" -> CctvPrefs.saveConfig(ctx, mapOf("salawatOn" to true))
                    "off", "اقفل", "وقف" -> CctvPrefs.saveConfig(ctx, mapOf("salawatOn" to false))
                    "", "test", "دلوقتي" -> {}
                    else -> arg.toIntOrNull()?.let { CctvPrefs.saveConfig(ctx, mapOf("salawatMin" to it, "salawatOn" to true)) }
                        ?: CctvPrefs.saveConfig(ctx, mapOf("salawatText" to arg, "salawatOn" to true))
                }
                if (arg.isEmpty() || arg == "test" || arg == "دلوقتي") {
                    if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
                    ShopSpeaker.say(ctx, CctvPrefs.salawatText(ctx), chime = false)
                }
                send(
                    "📿 التذكير: " + (if (CctvPrefs.salawatOn(ctx)) "شغال كل ${CctvPrefs.salawatMin(ctx)} دقيقة" else "مقفول") +
                        " (من ${CctvPrefs.salawatFrom(ctx)} لـ ${CctvPrefs.salawatTo(ctx)})\n\"${CctvPrefs.salawatText(ctx)}\"\n" +
                        "/salawat on • /salawat off • /salawat 20 (كل 20 دقيقة) • /salawat الكلام اللي يتقال",
                    keyboard = false
                )
            }
            cmd == "/adhan" -> {
                when (arg.lowercase()) {
                    "on", "شغل", "شغّل" -> CctvPrefs.saveConfig(ctx, mapOf("adhanOn" to true))
                    "off", "اقفل", "وقف" -> CctvPrefs.saveConfig(ctx, mapOf("adhanOn" to false))
                    "fajr", "الفجر" -> CctvPrefs.saveConfig(ctx, mapOf("adhanFajr" to !CctvPrefs.adhanFajr(ctx)))
                    "test", "جرب", "جرّب" -> {
                        if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
                        ShopAnnouncer.playAdhan(ctx, "الظهر")
                    }
                    else -> PrayerTimes.CITIES.firstOrNull { it.name == arg || it.key == arg.lowercase() }?.let {
                        CctvPrefs.saveConfig(ctx, mapOf("adhanCity" to it.key))
                    }
                }
                val hasFile = ShopAnnouncer.adhanFile(ctx).exists()
                send(
                    ShopAnnouncer.timesText(ctx) + "\n\n" +
                        (if (hasFile) "🎵 صوت الأذان: التسجيل اللي بعته" else "🎵 صوت الأذان: إعلان بالكلام. ابعت ملف أذان صوتي واكتب عليه \"اذان\" ويتشغل هو") +
                        "\n/adhan on • /adhan off • /adhan test • /adhan fajr (الفجر كمان) • /adhan اسم المدينة",
                    keyboard = false
                )
            }
            cmd == "/quality" || cmd == "/adaptive" -> {
                when (arg.lowercase()) {
                    "on", "شغل", "شغّل" -> CctvPrefs.saveConfig(ctx, mapOf("adaptiveQuality" to true))
                    "off", "اقفل", "وقف" -> CctvPrefs.saveConfig(ctx, mapOf("adaptiveQuality" to false))
                }
                send(
                    "🎚️ الجودة التكيفية: " + (if (CctvPrefs.adaptiveQuality(ctx)) "شغالة" else "مقفولة") +
                        "\nلما حد يبقى قدام الكاميرا، الجودة بترفع درجة (لحد 1080p) وترجع لوحدها بعد ما يمشي.\n/quality on • /quality off",
                    keyboard = false
                )
            }
            cmd == "/find" || cmd == "/search" || text.startsWith("دور ") -> {
                val q = if (cmd == "/find" || cmd == "/search") arg else text.removePrefix("دور ").trim()
                if (q.isEmpty()) return send("اكتب سؤالك بعد الأمر، مثلاً:\n/find امتى آخر مرة دخلت ست؟")
                send("🔎 بدوّر…")
                Thread { send("🔎 " + BotBrain.find(ctx, q)) }.start()
            }
            cmd == "/voice" -> {
                when (arg.lowercase()) {
                    "on", "شغل", "شغّل" -> BotBrain.setVoiceMode(ctx, true)
                    "off", "اقفل", "وقف" -> BotBrain.setVoiceMode(ctx, false)
                }
                send(
                    "🎙️ الأوامر الصوتية: " + (if (BotBrain.voiceMode(ctx)) "كل رسالة صوتية بتتنفّذ كأمر" else "بس الرسالة اللي مكتوب عليها \"امر\"") +
                        "\nقول مثلاً: \"صورة\" أو \"شغّل النور\" أو \"قول للزبون استنى دقيقة\"\n/voice on • /voice off"
                )
            }
            cmd == "/myid" -> send("رقم الشات ده: $chatId")
            cmd == "/viewer" -> {
                val a = arg.substringBefore(' ').lowercase()
                val id = arg.substringAfter(' ', "").trim()
                when {
                    (a == "add" || a == "اضف") && id.isNotEmpty() -> BotBrain.addViewer(ctx, id)
                    (a == "remove" || a == "شيل") && id.isNotEmpty() -> BotBrain.removeViewer(ctx, id)
                }
                val v = BotBrain.viewers(ctx)
                send(
                    "👥 مشاهدين (صورة وحالة وتقرير وبحث بس، من غير تحكم):\n" +
                        (if (v.isEmpty()) "لسه مفيش" else v.joinToString("\n")) +
                        "\n\nالشخص يبعت للبوت /myid ويديك رقمه، وبعدين:\n/viewer add الرقم\n/viewer remove الرقم"
                )
            }
            cmd == "/backup" -> {
                val st = DriveUploader.status(ctx)
                send(
                    "☁️ النسخ الاحتياطي على درايف: " + (if (DriveUploader.isEnabled(ctx)) "شغال" else "مقفول (فعّله من الإعدادات ← جوجل درايف)") +
                        "\nآخر نتيجة: ${st["lastResult"] ?: st["last_result"] ?: "لسه"}" +
                        "\nاترفع: ${st["uploadedCount"] ?: st["count"] ?: 0} ملف"
                )
            }
            cmd == "/pause" -> {
                handler.setRemotePause(true)
                send("⏸️ التسجيل وقف مؤقتاً. ابعت /resume عشان يكمّل")
            }
            cmd == "/resume" -> {
                handler.setRemotePause(false)
                send("▶️ التسجيل رجع")
            }
            text == BTN_ARM || cmd == "/arm" -> {
                CctvPrefs.setAlertsArmed(ctx, true)
                handler.onArmedChanged(true)
                send("🛡️ الإنذار شغال: هيبعتلك صورة مع أي حركة")
            }
            text == BTN_DISARM || cmd == "/disarm" -> {
                CctvPrefs.setAlertsArmed(ctx, false)
                handler.onArmedChanged(false)
                send("😴 تمام، مش هبعت إنذارات حركة لحد ما تضغط \"شغّل الإنذار\". التسجيل مكمّل عادي.")
            }
            // A plain sentence = a question for the camera ("كام واحد جه النهارده؟").
            !text.startsWith("/") && text.length >= 4 && text !in MAIN_BUTTONS -> askCamera(text)
            else -> send(helpText())
        }
    }

    private fun askHelp() = "🤖 اسألني عن المحل بكلام عادي، من غير أمر، وأنا أرد عليك. مثلاً:\n" +
        "• كام واحد جه النهارده؟\n• فيه كام شخص دلوقتي؟\n• حد جه النهارده لابس تيشيرت أحمر؟\n• مين جه من الناس اللي أعرفهم؟\n• إيه اللي حصل الصبح؟\n" +
        "بشوف أرقام اليوم وصور الناس اللي دخلوا، ولو سؤالك عن \"دلوقتي\" باخد لقطة حية وأعدّ الناس منها."

    @Volatile
    private var askBusy = false

    /** Answers a free question about the shop (numbers, today's photos, a live photo when it says "now"). */
    private fun askCamera(question: String) {
        if (askBusy) return send("⏳ لسه بجاوب على السؤال اللي فات")
        askBusy = true
        Thread({
            try {
                send("🤔 بسأل الكاميرا…")
                val answer = BotBrain.ask(ctx, question) { handler.snap(false) }
                send("🤖 $answer")
            } catch (e: Exception) {
                send("ما قدرتش أجاوب دلوقتي، جرّب كمان شوية")
            } finally {
                askBusy = false
            }
        }, "FlipGuard-Ask").start()
    }

    private fun sendMenu() {
        val t = token
        val c = chatId
        Thread {
            post(t, "sendMessage", mapOf("chat_id" to c, "text" to "📋 كل الأزرار: دوس على اللي انت عايزه", "reply_markup" to menuJson()))
        }.start()
    }

    /** A tap on one of the "📋 كل الأزرار" buttons. */
    private fun handleCallback(cq: JSONObject) {
        val id = cq.optString("id")
        val from = cq.optJSONObject("message")?.optJSONObject("chat")?.optLong("id")?.toString()
            ?: cq.optJSONObject("from")?.optLong("id")?.toString() ?: ""
        val data = cq.optString("data")
        val t = token
        if (from != chatId) {
            post(t, "answerCallbackQuery", mapOf("callback_query_id" to id, "text" to "مش مسموح"))
            return
        }
        if (data.startsWith("f:")) {
            handleFaceCallback(id, data.removePrefix("f:"))
            return
        }
        if (!data.startsWith("m:")) {
            post(t, "answerCallbackQuery", mapOf("callback_query_id" to id, "text" to "مش مسموح"))
            return
        }
        post(t, "answerCallbackQuery", mapOf("callback_query_id" to id))
        runAction(data.removePrefix("m:"))
    }

    private fun handleFaceCallback(cqId: String, payload: String) {
        val parts = payload.split(":")
        val op = parts.getOrNull(0) ?: return
        Thread({
            when (op) {
                "askname" -> {
                    val fn = parts.getOrNull(1) ?: return@Thread
                    pendingNameFile = fn
                    pendingNameAtMs = System.currentTimeMillis()
                    post(token, "answerCallbackQuery", mapOf("callback_query_id" to cqId, "text" to "اكتب الاسم دلوقتي"))
                    send("✍️ اكتب الاسم دلوقتي في رسالة عادية (مثلاً: ياسر أو ياسر موظف):")
                }
                "role" -> {
                    val fn = parts.getOrNull(1) ?: return@Thread
                    val role = parts.getOrNull(2) ?: return@Thread
                    val res = FaceBook.setShotRole(ctx, fn, role)
                    NodeLink.syncFacesNow()
                    val msg = res["msg"]?.toString() ?: "تم"
                    post(token, "answerCallbackQuery", mapOf("callback_query_id" to cqId, "text" to msg))
                    send("✅ $msg")
                }
                "ok" -> {
                    val fn = parts.getOrNull(1) ?: return@Thread
                    val pid = parts.getOrNull(2) ?: return@Thread
                    val name = FaceBook.confirmShot(ctx, fn, pid) ?: "الشخص"
                    NodeLink.syncFacesNow()
                    post(token, "answerCallbackQuery", mapOf("callback_query_id" to cqId, "text" to "اتثبّتت لـ $name"))
                    send("✅ تمام، اتضافت اللقطة لبصمة «$name» عشان الدقة تزيد.")
                }
                "no" -> {
                    val fn = parts.getOrNull(1) ?: return@Thread
                    FaceBook.clearShot(ctx, fn)
                    post(token, "answerCallbackQuery", mapOf("callback_query_id" to cqId, "text" to "اتفصلت اللقطة"))
                    send("❌ تمام، فصلت اللقطة دي. اعمل Reply على الصورة بالاسم الصح لو تحب.")
                }
                "clip" -> {
                    post(token, "answerCallbackQuery", mapOf("callback_query_id" to cqId, "text" to "بجهّز الفيديو…"))
                    doClip(parts.getOrNull(1)?.toIntOrNull()?.coerceIn(5, 60) ?: 15)
                }
            }
        }, "FlipGuard-FaceCb").start()
    }

    /** Runs a panel button: either a typed command ("/snap") or one of the panel's own actions. */
    private fun runAction(key: String) {
        if (key.startsWith("/")) {
            handleMessage(
                JSONObject().put("chat", JSONObject().put("id", chatId.toLongOrNull() ?: 0L))
                    .put("date", System.currentTimeMillis() / 1000).put("text", key)
            )
            return
        }
        Thread({
            try {
                action(key)
            } catch (_: Exception) {
                send("حصلت مشكلة، جرّب تاني")
            }
        }, "FlipGuard-BotAction").start()
    }

    private fun label() = CctvPrefs.camLabel(ctx).ifBlank { "FlipGuard" }

    private fun action(key: String) {
        val t = token
        val c = chatId
        when {
            key == "burst" -> {
                val shots = ArrayList<ByteArray>()
                for (i in 0 until 3) {
                    handler.snap(false)?.let { shots += it }
                    if (i < 2) Thread.sleep(1500)
                }
                if (shots.isEmpty()) send("الكاميرا مش جاهزة دلوقتي") else sendAlbum(t, c, shots, "🖼️ ${shots.size} صور ورا بعض — ${label()}")
            }
            key == "ai" -> {
                val jpeg = handler.snap(false) ?: return send("الكاميرا مش جاهزة دلوقتي")
                val msgId = sendPhotoId(t, c, jpeg, "📸 ${label()} — جيميناي بيوصف الصورة…")
                val d = GeminiClient.describe(ctx, jpeg)
                if (msgId > 1) editCaption(t, c, msgId, "📸 ${label()}\n🤖 " + (d ?: "جيميناي ما ردّش (المفتاح أو النت)"))
            }
            key.startsWith("v") && key.drop(1).toIntOrNull() != null -> doClip(key.drop(1).toInt())
            key.startsWith("l") && key.drop(1).toIntOrNull() != null -> doListen(key.drop(1).toInt())
            key == "talk" -> handleTalkText(BTN_TALK, "", "")
            key == "voicehelp" -> send("🎤 سجّل رسالة صوتية هنا في الشات وابعتها: هتتسمع بصوت عالي في المحل على طول.\nعايز ردّهم كمان؟ دوس 🎙️ كلّمني الأول.")
            key == "siren" -> {
                if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
                ShopSpeaker.siren(ctx, 10)
                send("🚨 السرينة شغالة 10 ثواني")
            }
            key == "sirenoff" -> {
                ShopSpeaker.stopSiren()
                send("🔇 السرينة وقفت")
            }
            key.length == 2 && key[0] == 's' && key[1].isDigit() -> {
                if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
                val line = GeminiVoice.PRESETS.getOrNull(key[1] - '0') ?: return
                ShopSpeaker.say(ctx, line) { why ->
                    send(if (why == null) "🗣️ اتقال في المحل: $line" else "ما اتقالش: صوت جيميناي ما اشتغلش ($why)")
                }
            }
            key == "blink" || key == "sos" -> {
                if (!CctvPrefs.allowFlash(ctx)) return send("الفلاش من بعيد مقفول من إعدادات التطبيق")
                val ok = handler.setLight(if (key == "blink") "strobe" else "sos")
                send(if (ok) (if (key == "blink") "✨ النور بيرمش. دوس ⚫ طفّي عشان يقف" else "🆘 النور بيعمل إشارة استغاثة. دوس ⚫ طفّي عشان يقف") else "الكاميرا مش جاهزة دلوقتي")
            }
            key == "volup" || key == "voldown" -> {
                val (lvl, max) = ShopSpeaker.talkLevel(ctx)
                val n = ShopSpeaker.setTalkLevel(ctx, lvl + if (key == "volup") 2 else -2)
                send("🔊 صوت المحل بقى $n من $max")
                if (CctvPrefs.allowTalk(ctx)) ShopSpeaker.ringBell(ctx, 1)
            }
            key == "storage" -> {
                val st = LoopStorageManager.getStats(ctx)
                send("💾 فاضي ${"%.1f".format(java.util.Locale.US, st.freeGb)} جيجا من ${"%.0f".format(java.util.Locale.US, st.totalGb)}\n🎥 التسجيلات واخدة ${"%.1f".format(java.util.Locale.US, st.survGb)} جيجا")
            }
            key == "faces" -> {
                val shots = FaceCollector.todayShots(ctx).takeLast(30)
                if (shots.isEmpty()) return send("👤 لسه مفيش وشوش النهارده")
                val tags = try { FaceBook.shotTags(ctx) } catch (_: Throwable) { emptyMap() }
                val names = shots.mapNotNull { tags[it.first]?.get("person") as? String }.distinct()
                val jpegs = shots.mapNotNull { (_, u) -> try { ctx.contentResolver.openInputStream(u)?.use { it.readBytes() } } catch (_: Exception) { null } }
                jpegs.chunked(10).forEachIndexed { i, part ->
                    val cap = if (i == 0) "👤 وشوش النهارده (${shots.size})" + (if (names.isNotEmpty()) "\nمنهم: " + names.joinToString("، ") else "") else ""
                    sendAlbum(t, c, part, cap)
                }
            }
            key == "who" -> {
                val shots = FaceCollector.todayShots(ctx)
                val tags = try { FaceBook.shotTags(ctx) } catch (_: Throwable) { emptyMap() }
                val count = LinkedHashMap<String, MutableList<String>>()
                var unknown = 0
                for ((fn, _) in shots) {
                    val p = tags[fn]?.get("person") as? String
                    if (p == null) { unknown++; continue }
                    // FACE_yyyyMMdd_HHmmss.jpg → HH:mm
                    val hm = fn.substringAfter('_').substringAfter('_').take(4).let { if (it.length == 4) it.take(2) + ":" + it.drop(2) else "" }
                    count.getOrPut(p) { ArrayList() } += hm
                }
                send(
                    if (count.isEmpty() && unknown == 0) "🧑 لسه محدش جه النهارده (أو لقطات الوشوش مقفولة)"
                    else "🧑 مين جه النهارده:\n" + count.entries.joinToString("\n") { "• ${it.key}: ${it.value.size} مرة (${it.value.joinToString("، ")})" } +
                        (if (unknown > 0) "\n• ناس من غير اسم: $unknown — سمّيهم من التطبيق (الوشوش والأسامي)" else "")
                )
            }
            key == "qual" -> {
                val on = !CctvPrefs.adaptiveQuality(ctx)
                CctvPrefs.saveConfig(ctx, mapOf("adaptiveQuality" to on))
                send("🎚️ الجودة التكيفية " + if (on) "اشتغلت: الجودة بتعلى لما حد يبقى قدام الكاميرا" else "اتقفلت")
            }
            key == "ttslist" -> post(t, "sendMessage", mapOf("chat_id" to c, "text" to "🗣️ اختار صوت جيميناي اللي بيتكلم في المحل:", "reply_markup" to menuJson()))
            key.startsWith("tts:") -> {
                val v = key.removePrefix("tts:")
                val pick = GeminiVoice.VOICES.firstOrNull { it.equals(v, true) } ?: return send("الأصوات: " + GeminiVoice.VOICES.joinToString(" • "))
                CctvPrefs.setTtsVoice(ctx, pick)
                send("🗣️ تمام، ده الصوت دلوقتي. هيتقال جملة تجربة في المحل…")
                if (CctvPrefs.allowTalk(ctx)) ShopSpeaker.say(ctx, "أهلاً، ده صوتي الجديد") { why ->
                    if (why != null) send("صوت جيميناي ما اشتغلش: $why")
                }
            }
            key == "attendance" -> {
                val list = FaceBook.staffAttendanceToday(ctx)
                if (list.isEmpty()) {
                    send("👷 مفيش موظفين اتسجّل حضورهم النهارده لسه.\n(صنّف أي شخص كـ «👷 موظف» تحت صورته عشان يظهر هنا)")
                } else {
                    val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                    val sb = StringBuilder("👷 حضور الموظفين النهارده (${label()}):\n")
                    for (m in list) {
                        val f = fmt.format(java.util.Date(m["firstMs"] as Long))
                        val l = fmt.format(java.util.Date(m["lastMs"] as Long))
                        sb.appendLine("• ${m["name"]}: أول ظهور $f — آخر ظهور $l")
                    }
                    send(sb.toString().trim())
                }
            }
            key == "askhelp" -> send(askHelp())
            key == "help" -> send(helpText())
        }
    }

    @Volatile
    private var clipBusy = false

    /** "🎥 فيديو": the last [sec] seconds as a video message. */
    private fun doClip(sec: Int) {
        if (clipBusy) return send("⏳ لسه بجهّز الفيديو اللي فات")
        if (!handler.recording()) return send("🎥 مفيش فيديو بيتسجل دلوقتي (التسجيل واقف أو على صوت بس)")
        clipBusy = true
        Thread({
            try {
                send("🎥 بجهّز آخر $sec ثانية…")
                val f = handler.clip(sec)
                if (f == null) {
                    send("ما قدرتش أجهّز الفيديو دلوقتي، جرّب كمان شوية")
                } else {
                    val ok = sendVideo(token, chatId, f, "🎥 آخر $sec ثانية — ${label()}")
                    f.delete()
                    if (!ok) send("الفيديو اتجهّز بس ما اتبعتش (النت؟)")
                }
            } finally {
                clipBusy = false
            }
        }, "FlipGuard-Clip").start()
    }

    /** "🎧 اسمع": [sec] seconds from the shop's microphone as a voice note. */
    private fun doListen(sec: Int) {
        if (talkBusy) return send("⏳ المايك مشغول دلوقتي، استنى ثواني")
        talkBusy = true
        Thread({
            try {
                send("🎧 بسمع المحل $sec ثانية…")
                val f = TalkRecorder.record(ctx, sec)
                if (f == null) {
                    send("المايك ما اشتغلش")
                } else {
                    if (!sendVoice(token, chatId, f, "🎧 صوت المحل دلوقتي ($sec ثانية) — ${label()}")) send("اتسجّل بس ما اتبعتش (النت؟)")
                    f.delete()
                }
            } finally {
                talkBusy = false
            }
        }, "FlipGuard-Listen").start()
    }

    private fun doSnap(flash: Boolean) {
        if (flash && !CctvPrefs.allowFlash(ctx)) return send("الفلاش من بعيد مقفول من إعدادات التطبيق")
        val jpeg = handler.snap(flash)
        if (jpeg == null) {
            send("ما قدرتش آخد صورة دلوقتي (الكاميرا مش جاهزة). جرّب كمان شوية.")
            return
        }
        sendPhoto(token, chatId, jpeg, "📸 ${CctvPrefs.camLabel(ctx).ifBlank { "FlipGuard" }}")
    }

    /** Sends [text] with the "كلّمني" keyboard (or the main one when talk mode is off). */
    private fun sendTalk(text: String) {
        val t = token
        val c = chatId
        val markup = if (talkOn) talkKeyboardJson(CctvPrefs.talkReplySec(ctx)) else keyboardJson()
        Thread { post(t, "sendMessage", mapOf("chat_id" to c, "text" to text, "reply_markup" to markup)) }.start()
    }

    /** The "كلّمني" buttons and /talk. Returns true when [text] was one of them. */
    private fun handleTalkText(text: String, cmd: String, arg: String): Boolean {
        val now = System.currentTimeMillis()
        val secBtn = TALK_SECS.firstOrNull { text == "$it ثانية" || text == "✅ $it ثانية" }
        when {
            text == BTN_TALK || (cmd == "/talk" && arg.isEmpty()) -> {
                if (!CctvPrefs.allowTalk(ctx)) { send("الصوت من بعيد مقفول من إعدادات التطبيق"); return true }
                talkUntil = now + TALK_IDLE_MS
                val sec = CctvPrefs.talkReplySec(ctx)
                sendTalk(
                    "🎙️ وضع الكلام شغال\n" +
                        "• ابعت رسالة صوتية (أو اكتب كلام يتقال بصوت جيميناي): تتسمع في المحل، وبعدها الموبايل يصفّر بس.\n" +
                        "• يسجّل ردهم $sec ثانية، يصفّر لما الوقت يخلص، ويبعتهولك هنا.\n" +
                        "• عايز تكمّل؟ ابعت صوتية تانية.\n" +
                        "اختار مدة الرد من تحت. \"📣 ناديه\" = يسجّل ردهم من غير ما تبعت حاجة.\n" +
                        "الاسم اللي بيتقال: /talk name أبو فلان"
                )
            }
            cmd == "/talk" && (arg == "off" || arg == "وقف") || text == BTN_TALK_END -> {
                talkUntil = 0L
                send("✅ خلّصنا كلام. الأزرار رجعت.", keyboard = true)
            }
            cmd == "/talk" && arg.startsWith("name ") || cmd == "/talk" && arg.startsWith("اسم ") -> {
                CctvPrefs.setTalkName(ctx, arg.substringAfter(' ').trim())
                sendTalk("تمام، هيقول: \"${CctvPrefs.talkName(ctx)} مستني ردك\"")
            }
            cmd == "/talk" && arg.toIntOrNull() != null || secBtn != null && talkOn -> {
                CctvPrefs.setTalkReplySec(ctx, secBtn ?: arg.toInt())
                talkUntil = now + TALK_IDLE_MS
                sendTalk("⏱️ الرد هيبقى ${CctvPrefs.talkReplySec(ctx)} ثانية")
            }
            text == BTN_TALK_CALL && talkOn -> talkTurn(null, 0, null)
            talkOn && !text.startsWith("/") && text !in MAIN_BUTTONS -> talkTurn(null, 0, text)
            else -> return false
        }
        return true
    }

    private fun secondsWords(s: Int) = when (s) {
        15 -> "ربع دقيقة"
        30 -> "نص دقيقة"
        60 -> "دقيقة"
        else -> "$s ثانية"
    }

    /**
     * One turn of "كلّمني": the owner's voice note (or [say] text) is heard in the shop, the
     * phone says the owner is waiting, beeps, records their reply, beeps again, and sends it.
     */
    private fun talkTurn(fileId: String?, size: Long, say: String?) {
        if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
        if (talkBusy) return sendTalk("⏳ لسه بيسجّل الرد اللي فات، استنى ثواني")
        talkBusy = true
        talkUntil = System.currentTimeMillis() + TALK_IDLE_MS
        Thread({
            try {
                val sec = CctvPrefs.talkReplySec(ctx)
                if (fileId != null) {
                    val f = downloadVoice(fileId, size) ?: return@Thread
                    val done = java.util.concurrent.CountDownLatch(1)
                    ShopSpeaker.playFile(ctx, f) { done.countDown() }
                    done.await(200, java.util.concurrent.TimeUnit.SECONDS)
                } else if (say != null) {
                    val rung = java.util.concurrent.CountDownLatch(1)
                    ShopSpeaker.ringBell(ctx, 1) { rung.countDown() }
                    rung.await(6, java.util.concurrent.TimeUnit.SECONDS)
                    ShopSpeaker.sayAndWait(ctx, say)
                } else {
                    val rung = java.util.concurrent.CountDownLatch(1)
                    ShopSpeaker.ringBell(ctx, 1) { rung.countDown() }
                    rung.await(6, java.util.concurrent.TimeUnit.SECONDS)
                }
                // The "<name> is waiting for your reply" line is off by default (people laughed at it):
                // just the beep, then recording.
                if (CctvPrefs.talkPrompt(ctx)) {
                    ShopSpeaker.sayAndWait(ctx, "${CctvPrefs.talkName(ctx)} مستني ردك. اتكلم بعد الصفارة، معاك ${secondsWords(sec)}")
                }
                ShopSpeaker.beepStart(ctx)
                sendTalk("🔴 بيسجّل ردهم دلوقتي ($sec ثانية)…")
                val reply = TalkRecorder.record(ctx, sec)
                ShopSpeaker.beepEnd(ctx)
                if (reply == null) {
                    sendTalk("المايك ما اشتغلش، ما قدرتش أسجّل الرد")
                } else {
                    val ok = sendVoice(
                        token, chatId, reply,
                        "🗣️ ردّهم ($sec ثانية). ابعت صوتية تانية تكمّل، أو ❌ خلّصت كلام",
                        talkKeyboardJson(sec)
                    )
                    reply.delete()
                    if (!ok) sendTalk("اتسجّل الرد بس ما قدرتش أبعته (النت؟)")
                }
                DailyStats.event(ctx, "🎙️", "كلّمني: اتسجّل رد $sec ثانية")
            } catch (_: Exception) {
            } finally {
                talkBusy = false
                talkUntil = System.currentTimeMillis() + TALK_IDLE_MS
            }
        }, "FlipGuard-Talk").start()
    }

    /** Downloads a Telegram voice note to the cache, or tells the owner why not. */
    private fun downloadVoice(fileId: String, size: Long): File? {
        if (size > 8_000_000) { send("الرسالة الصوتية كبيرة. ابعت رسالة أقصر من دقيقتين"); return null }
        val t = token
        val info = post(t, "getFile", mapOf("file_id" to fileId))
        val path = info?.optJSONObject("result")?.optString("file_path")
        if (path.isNullOrEmpty()) { send("ما قدرتش أنزّل الرسالة"); return null }
        val ext = path.substringAfterLast('.', "ogg")
        val f = File(ctx.cacheDir, "tg_voice_${System.currentTimeMillis()}.$ext")
        return try {
            val c = URL("https://api.telegram.org/file/bot$t/$path").openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 60000
            c.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
            c.disconnect()
            f
        } catch (_: Exception) {
            f.delete()
            send("ما قدرتش أنزّل الرسالة")
            null
        }
    }

    private fun playVoice(fileId: String, size: Long) {
        if (!CctvPrefs.allowTalk(ctx)) return send("الصوت من بعيد مقفول من إعدادات التطبيق")
        val f = downloadVoice(fileId, size) ?: return
        ShopSpeaker.playFile(ctx, f) { ok ->
            send(if (ok) "🔊 الرسالة اتسمعت في المكان" else "الموبايل ما قدرش يشغّل الرسالة")
        }
    }

    /** An audio file sent with the caption "اذان" becomes the shop's adhan sound. */
    private fun saveAdhan(fileId: String, size: Long) {
        if (size > 19_000_000) return send("الملف كبير. ابعت ملف أذان أقل من 19 ميجا")
        val t = token
        val info = post(t, "getFile", mapOf("file_id" to fileId)) ?: return send("ما قدرتش أنزّل الملف")
        val path = info.optJSONObject("result")?.optString("file_path") ?: return send("ما قدرتش أنزّل الملف")
        val tmp = File(ctx.filesDir, "adhan_audio.part")
        try {
            val c = URL("https://api.telegram.org/file/bot$t/$path").openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 90000
            c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            c.disconnect()
            val mmr = android.media.MediaMetadataRetriever()
            val ms = try {
                mmr.setDataSource(tmp.absolutePath)
                mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                mmr.release()
            }
            if (ms < 5_000) {
                tmp.delete()
                return send("الملف ده مش صوت أو قصير أوي")
            }
            val dest = ShopAnnouncer.adhanFile(ctx)
            dest.delete()
            tmp.renameTo(dest)
            CctvPrefs.saveConfig(ctx, mapOf("adhanOn" to true))
            send("🕌 تمام، ده بقى صوت الأذان في المحل (${ms / 1000} ثانية). والأذان اتشغّل.\n" + ShopAnnouncer.timesText(ctx))
        } catch (_: Exception) {
            tmp.delete()
            send("ما قدرتش أنزّل الملف")
        }
    }

    private fun helpText() = buildString {
        appendLine("🎛️ التحكم في كاميرا ${CctvPrefs.camLabel(ctx).ifBlank { "FlipGuard" }}")
        appendLine()
        appendLine("استخدم الزراير تحت، أو:")
        appendLine("📺 /live بث مباشر بالصوت والصورة")
        appendLine("🎤 ابعت رسالة صوتية: هتتسمع بصوت عالي في المكان")
        appendLine("🎙️ كلّمني (/talk): رسالتك تتسمع، وردّهم يتسجّل ويوصلك هنا")
        appendLine("/say كلام: الموبايل يقوله بصوته")
        appendLine("/snap صورة • /flash صورة بالفلاش")
        appendLine("/bell جرس • /status الحالة")
        appendLine("/light_on و /light_off الفلاش")
        appendLine("/audio صوت بس • /video صورة بس • /av الاتنين")
        appendLine("🕌 /prayer مواعيد الصلاة • /adhan الأذان في المحل")
        appendLine("📿 /salawat تذكير صلّوا على النبي")
        appendLine("/pause و /resume التسجيل")
        appendLine("/arm و /disarm إنذار الحركة")
        appendLine("🤖 اكتب أي سؤال عادي: \"كام واحد جه النهارده؟\" \"فيه حد لابس أحمر؟\" \"كام شخص دلوقتي؟\" وأنا أرد")
        appendLine("🔎 /find سؤال: بدور في سجل الأسبوع (مثلاً: /find امتى آخر مرة دخلت ست؟)")
        appendLine("🗣️ ابعت رسالة صوتية واكتب عليها \"امر\" وأنا أنفذها • /voice on يخلي كل الرسايل الصوتية أوامر")
        appendLine("👥 /viewer مشاهدين بالنظر بس • /myid رقم الشات • /backup النسخ الاحتياطي على درايف")
        append("")
    }

    /** Chats that are not the owner: look-only commands, answered to that chat itself. */
    private fun handleOther(from: String, msg: JSONObject) {
        val text = msg.optString("text").trim()
        val cmd = text.substringBefore(' ').substringBefore('@').lowercase()
        val arg = text.substringAfter(' ', "").trim()
        val t = token
        if (cmd == "/myid" || cmd == "/start") {
            sendText(t, from, "رقم الشات ده: $from\nابعته لصاحب الكاميرا لو عايز يديك صلاحية المشاهدة.")
            return
        }
        if (!BotBrain.isViewer(ctx, from)) return
        when (cmd) {
            "/snap" -> {
                val jpeg = handler.snap(false) ?: return sendText(t, from, "الكاميرا مش جاهزة دلوقتي")
                sendPhoto(t, from, jpeg, "📸 ${CctvPrefs.camLabel(ctx).ifBlank { "FlipGuard" }}")
            }
            "/status" -> sendText(t, from, handler.statusText())
            "/report" -> sendText(t, from, handler.reportText())
            "/prayer" -> sendText(t, from, ShopAnnouncer.timesText(ctx))
            "/find" -> {
                if (arg.isEmpty()) return sendText(t, from, "اكتب سؤالك بعد الأمر")
                sendText(t, from, "🔎 " + BotBrain.find(ctx, arg))
            }
            else -> sendText(t, from, "صلاحيتك مشاهدة بس: /snap /status /report /prayer /find")
        }
    }

    /** A voice note that is an order: transcribed by Gemini, then run like a typed command. */
    private fun voiceOrder(fileId: String, size: Long) {
        if (size > 4_000_000) return send("الرسالة كبيرة. ابعت أمر قصير")
        val t = token
        val info = post(t, "getFile", mapOf("file_id" to fileId)) ?: return send("ما قدرتش أنزّل الرسالة")
        val path = info.optJSONObject("result")?.optString("file_path") ?: return send("ما قدرتش أنزّل الرسالة")
        val bytes = try {
            val c = URL("https://api.telegram.org/file/bot$t/$path").openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            val b = c.inputStream.use { it.readBytes() }
            c.disconnect()
            b
        } catch (_: Exception) {
            return send("ما قدرتش أنزّل الرسالة")
        }
        val mime = when (path.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mp3"
            "m4a" -> "audio/aac"
            "wav" -> "audio/wav"
            else -> "audio/ogg"
        }
        val (cmdText, err) = BotBrain.voiceToCommand(ctx, bytes, mime)
        if (cmdText == null) return send("🎙️ " + (err ?: "ما فهمتش"))
        send("🎙️ فهمت: $cmdText")
        handleMessage(
            JSONObject().put("chat", JSONObject().put("id", chatId.toLongOrNull() ?: 0L))
                .put("date", System.currentTimeMillis() / 1000).put("text", cmdText)
        )
    }
}
