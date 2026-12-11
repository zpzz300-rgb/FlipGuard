package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import java.util.Locale

object LoopStorageManager {

    data class StorageStats(
        val totalGb: Double,
        val freeGb: Double,
        val survGb: Double,
        val survCount: Int
    )

    fun getStats(context: Context): StorageStats {
        val stat = StatFs(Environment.getDataDirectory().path)
        val totalGb = stat.totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val freeGb = stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

        var survBytes = 0L
        var survCount = 0
        try {
            val projection = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.SIZE)
            val selection = "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("FLIP_SURV_%")
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { c ->
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                while (c.moveToNext()) {
                    survBytes += c.getLong(sizeCol)
                    survCount++
                }
            }
        } catch (_: Exception) {
        }

        return StorageStats(
            totalGb = totalGb,
            freeGb = freeGb,
            survGb = survBytes.toDouble() / (1024.0 * 1024.0 * 1024.0),
            survCount = survCount
        )
    }

    fun enforceQuota(context: Context, maxSurvGb: Double, minFreeGb: Double): Int {
        var deleted = 0
        try {
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DISPLAY_NAME
            )
            val selection = "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("FLIP_SURV_%")
            val sort = "${MediaStore.Video.Media.DATE_ADDED} ASC"

            val items = mutableListOf<Triple<Long, Long, String>>()
            var totalBytes = 0L
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                sort
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val sz = c.getLong(sizeCol)
                    items.add(Triple(id, sz, c.getString(nameCol) ?: ""))
                    totalBytes += sz
                }
            }

            val maxBytes = (maxSurvGb * 1024.0 * 1024.0 * 1024.0).toLong()
            val stat = StatFs(Environment.getDataDirectory().path)
            var freeBytes = stat.availableBytes
            val minFreeBytes = (minFreeGb * 1024.0 * 1024.0 * 1024.0).toLong()

            // Space protection: an old clip goes only when it is known to be uploaded (Drive),
            // or its day was announced on Telegram [GRACE_MS] ago (time to check My Cloud Home
            // has it), or the phone is about to run out of space (recording would stop).
            val uploaded = DriveUploader.uploadedIds(context)
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val warnDays = LinkedHashMap<String, Pair<Int, Long>>()
            var forced = 0
            for ((id, sz, name) in items) {
                if (totalBytes <= maxBytes && freeBytes >= minFreeBytes) break
                val day = name.removePrefix("FLIP_SURV_").take(8)
                val warnedAt = p.getLong("warn_$day", 0L)
                val ok = id.toString() in uploaded || (warnedAt > 0L && now - warnedAt >= GRACE_MS)
                if (!ok) {
                    if (freeBytes >= CRITICAL_FREE) {
                        if (warnedAt == 0L) {
                            val (n, b) = warnDays[day] ?: (0 to 0L)
                            warnDays[day] = (n + 1) to (b + sz)
                        }
                        continue
                    }
                    forced++
                }
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                // Per-file try: after a reinstall old clips belong to the "previous" app and
                // delete() throws. That used to abort the whole cleanup, so the disk filled up.
                try {
                    if (context.contentResolver.delete(uri, null, null) > 0) {
                        totalBytes -= sz
                        freeBytes += sz
                        deleted++
                    }
                } catch (_: Exception) {
                }
            }
            if (warnDays.isNotEmpty()) {
                val ed = p.edit()
                warnDays.keys.forEach { ed.putLong("warn_$it", now) }
                ed.apply()
                val lines = warnDays.entries.joinToString("\n") { (d, v) ->
                    "• ${d.substring(6, 8)}/${d.substring(4, 6)}: ${v.first} فيديو (${"%.1f".format(Locale.US, v.second / GB)} GB)"
                }
                notify(context, "💾 المساحة قربت تخلص. الفيديوهات دي مش متأكدين إنها اترفعت، وهتتمسح بعد ${GRACE_MS / 3_600_000} ساعة:\n$lines\nاتأكد إنها على My Cloud Home قبل كده.")
            }
            if (forced > 0 && now - p.getLong("forced_note", 0L) > 6 * 3_600_000L) {
                p.edit().putLong("forced_note", now).apply()
                notify(context, "⚠️ المساحة خلصت: اتمسح $forced فيديو قديم قبل ما نتأكد إنه اترفع، عشان التسجيل ما يقفش.")
            }
        } catch (_: Exception) {
        }
        return deleted
    }

    private const val PREFS = "flip_loop_storage"
    private const val GRACE_MS = 12 * 3_600_000L
    private const val CRITICAL_FREE = 3L * 1024 * 1024 * 1024
    private const val GB = 1024.0 * 1024.0 * 1024.0

    /** Telegram note, off the calling thread (this runs on the main thread before each chunk). */
    private fun notify(ctx: Context, text: String) {
        if (!CctvPrefs.telegramReady(ctx)) return
        val label = CctvPrefs.camLabel(ctx).ifBlank { "FlipGuard" }
        val token = CctvPrefs.tgToken(ctx)
        val chat = CctvPrefs.tgChatId(ctx)
        Thread { TelegramBot.sendText(token, chat, "$label — $text") }.start()
    }
}
