package com.flipcover.flip_cover_hub

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small whole-person photo for each visit (320 px, ~20 KB), kept for 3 days in
 * files/visits/yyyyMMdd/HHmmss.jpg. The face shots only show heads; these are what lets
 * the owner ask the camera "who wore a red shirt today?" (the question is answered by Gemini
 * looking at these photos). At most one every [GAP_MS] and [MAX_PER_DAY] a day.
 */
object VisitShots {
    const val GAP_MS = 45_000L
    private const val MAX_PER_DAY = 80
    private const val KEEP_DAYS = 3

    @Volatile
    var lastSavedMs = 0L

    private fun root(ctx: Context) = File(ctx.applicationContext.filesDir, "visits")

    fun due(now: Long) = now - lastSavedMs >= GAP_MS

    fun save(ctx: Context, jpeg: ByteArray, at: Long = System.currentTimeMillis()) {
        try {
            val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(at))
            val d = File(root(ctx), day).apply { mkdirs() }
            if ((d.list()?.size ?: 0) >= MAX_PER_DAY) return
            File(d, SimpleDateFormat("HHmmss", Locale.US).format(Date(at)) + ".jpg").writeBytes(jpeg)
            lastSavedMs = at
            root(ctx).listFiles()?.sortedByDescending { it.name }?.drop(KEEP_DAYS)?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {
        }
    }

    /** Today's photos, oldest first: (time as HH:mm, jpeg). At most [max], spread over the day. */
    fun today(ctx: Context, max: Int = 14): List<Pair<String, ByteArray>> {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val files = File(root(ctx), day).listFiles()?.filter { it.name.endsWith(".jpg") }?.sortedBy { it.name } ?: return emptyList()
        val pick = if (files.size <= max) files else List(max) { files[it * (files.size - 1) / (max - 1)] }
        return pick.mapNotNull { f ->
            val n = f.name.removeSuffix(".jpg")
            val hm = if (n.length >= 4) n.take(2) + ":" + n.substring(2, 4) else n
            try {
                hm to f.readBytes()
            } catch (_: Exception) {
                null
            }
        }
    }

    fun countToday(ctx: Context): Int {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        return File(root(ctx), day).list()?.size ?: 0
    }
}
