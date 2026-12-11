package com.flipcover.flip_cover_hub

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Telegram messages that could not go out because the network was down (Wi-Fi dropped,
 * no internet): kept on the phone and sent later, oldest first, each marked with the
 * time it really happened.
 *
 * Stored as files under filesDir/offline_queue: <time>_<seq>.json (+ .jpg for a photo).
 * Capped at [MAX_ITEMS] items / [MAX_BYTES] bytes: the oldest are dropped past that.
 */
object OfflineQueue {
    private const val MAX_ITEMS = 300
    private const val MAX_BYTES = 60L * 1024 * 1024
    private const val TICK_MS = 20_000L

    @Volatile private var app: Context? = null
    private var seq = 0
    private var thread: Thread? = null

    private fun dir(ctx: Context) = File(ctx.filesDir, "offline_queue").apply { mkdirs() }

    /** Called once by the camera service; starts the sender that empties the queue. */
    @Synchronized
    fun init(ctx: Context) {
        app = ctx.applicationContext
        TelegramBot.appCtx = ctx.applicationContext
        pending = size(ctx) > 0
        if (thread?.isAlive == true) return
        thread = Thread({ loop() }, "OfflineQueue").apply { isDaemon = true; start() }
    }

    fun size(ctx: Context): Int = dir(ctx).listFiles { f -> f.name.endsWith(".json") }?.size ?: 0

    /** Something is still waiting: new messages queue behind it so the order stays right. */
    @Volatile var pending = false
        private set

    private val wake = Object()

    private fun kick() = synchronized(wake) { wake.notifyAll() }

    fun addText(token: String, chatId: String, text: String) = add(token, chatId, text, null)

    fun addPhoto(token: String, chatId: String, jpeg: ByteArray, caption: String) = add(token, chatId, caption, jpeg)

    @Synchronized
    private fun add(token: String, chatId: String, text: String, jpeg: ByteArray?) {
        val ctx = app ?: return
        try {
            val d = dir(ctx)
            val now = System.currentTimeMillis()
            val base = String.format(Locale.US, "%013d_%04d", now, seq++ % 10000)
            if (jpeg != null) File(d, "$base.jpg").writeBytes(jpeg)
            val j = JSONObject().put("token", token).put("chat", chatId).put("text", text).put("at", now).put("photo", jpeg != null).put("topic", TelegramBot.topic())
            val tmp = File(d, "$base.json.tmp")
            tmp.writeText(j.toString())
            tmp.renameTo(File(d, "$base.json"))
            trim(d)
            pending = true
        } catch (_: Exception) {
        }
    }

    /** For a message about to be sent live: true = it was queued (behind older ones). */
    fun queueIfWaiting(token: String, chatId: String, text: String, jpeg: ByteArray? = null): Boolean {
        if (!pending || app == null) return false
        add(token, chatId, text, jpeg)
        kick()
        return true
    }

    private fun trim(d: File) {
        val items = d.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return
        var total = d.listFiles()?.sumOf { it.length() } ?: 0L
        var count = items.size
        for (f in items) {
            if (count <= MAX_ITEMS && total <= MAX_BYTES) break
            val jpg = File(d, f.name.removeSuffix(".json") + ".jpg")
            total -= f.length() + (if (jpg.exists()) jpg.length() else 0L)
            f.delete()
            jpg.delete()
            count--
        }
    }

    private fun loop() {
        while (true) {
            try {
                synchronized(wake) { wake.wait(TICK_MS) }
                flush()
            } catch (_: InterruptedException) {
                return
            } catch (_: Throwable) {
            }
        }
    }

    /** Sends what is waiting, oldest first; stops at the first failure (still offline). */
    private fun flush() {
        val ctx = app ?: return
        val d = dir(ctx)
        val items = d.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return
        if (items.isEmpty()) {
            pending = false
            return
        }
        val fmt = SimpleDateFormat("HH:mm:ss — dd/MM", Locale.US)
        for (f in items) {
            val j = try { JSONObject(f.readText()) } catch (_: Exception) { f.delete(); continue }
            val jpg = File(d, f.name.removeSuffix(".json") + ".jpg")
            val at = j.optLong("at")
            // Only a real delay gets the note (not one that just waited its turn for a few seconds).
            val text = if (System.currentTimeMillis() - at > 60_000L) {
                "⏳ اتأخرت عشان النت كان فاصل — حصلت الساعة " + fmt.format(Date(at)) + "\n" + j.optString("text")
            } else j.optString("text")
            val token = j.optString("token")
            val chat = j.optString("chat")
            val ok = TelegramBot.withTopic(j.optString("topic")) {
                if (j.optBoolean("photo") && jpg.exists()) {
                    TelegramBot.sendPhotoId(token, chat, jpg.readBytes(), text.take(1024), queueOnFail = false) != 0L
                } else {
                    TelegramBot.post(token, "sendMessage", mapOf("chat_id" to chat, "text" to text)) != null
                }
            }
            if (!ok) return
            f.delete()
            jpg.delete()
            Thread.sleep(1_200L) // Telegram: stay under the per-chat rate limit
        }
        // New ones may have come in while sending: the next tick (or kick) takes them.
        if (size(ctx) == 0) pending = false
    }
}
