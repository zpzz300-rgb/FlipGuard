package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore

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
                MediaStore.Video.Media.DATE_ADDED
            )
            val selection = "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("FLIP_SURV_%")
            val sort = "${MediaStore.Video.Media.DATE_ADDED} ASC"

            val items = mutableListOf<Pair<Long, Long>>()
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
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val sz = c.getLong(sizeCol)
                    items.add(id to sz)
                    totalBytes += sz
                }
            }

            val maxBytes = (maxSurvGb * 1024.0 * 1024.0 * 1024.0).toLong()
            val stat = StatFs(Environment.getDataDirectory().path)
            var freeBytes = stat.availableBytes
            val minFreeBytes = (minFreeGb * 1024.0 * 1024.0 * 1024.0).toLong()

            for ((id, sz) in items) {
                if (totalBytes <= maxBytes && freeBytes >= minFreeBytes) break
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
        } catch (_: Exception) {
        }
        return deleted
    }
}
