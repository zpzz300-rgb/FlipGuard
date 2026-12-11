package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * «ملف الوشوش»: the organised, permanent copy of every face shot, meant to be backed up
 * (My Cloud Home's auto backup, Drive, the PC sync) as one folder:
 *
 *   Pictures/ملف الوشوش/<person>/<yyyy-MM-dd>/FACE_yyyyMMdd_HHmmss.jpg
 *
 * One folder per person (the name the owner gave, "زائر N" for a face that came back but has
 * no name yet, "غير معروف" for a face seen once), a folder per day inside it, and the file
 * name carries the time. When a face is named or renamed its shots move to the right folder.
 * The shots themselves stay in Pictures/FlipGuard/Faces/<day> too (that is what the app lists).
 * Needs Android 10+ (folders through MediaStore); older phones just keep the plain album.
 */
object FaceArchive {
    const val ROOT = "Pictures/ملف الوشوش"
    const val UNKNOWN = "غير معروف"

    private fun clean(name: String?): String {
        val n = (name ?: "").replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), " ").trim().take(40)
        return n.ifBlank { UNKNOWN }
    }

    /** "FACE_20261210_134512.jpg" → "2026-12-10". */
    private fun dayOf(fileName: String): String {
        val d = fileName.removePrefix("FACE_").take(8)
        return if (d.length == 8 && d.all { it.isDigit() }) "${d.substring(0, 4)}-${d.substring(4, 6)}-${d.substring(6, 8)}"
        else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
    }

    private val images get() = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    private fun findCopy(ctx: Context, fileName: String): android.net.Uri? = try {
        ctx.contentResolver.query(
            images, arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf(fileName, "$ROOT/%"), null
        )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(images, c.getLong(0)) else null }
    } catch (_: Exception) {
        null
    }

    private fun findMaster(ctx: Context, fileName: String): android.net.Uri? = try {
        ctx.contentResolver.query(
            images, arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf(fileName, "${FaceCollector.RELATIVE_DIR}/%"), null
        )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(images, c.getLong(0)) else null }
    } catch (_: Exception) {
        null
    }

    /**
     * Puts the shot [fileName] into [person]'s folder (null = unknown). Moves the existing copy,
     * or makes it from [jpeg] / the album copy. Returns false when nothing could be done.
     */
    @Synchronized
    fun place(ctx: Context, fileName: String, person: String?, jpeg: ByteArray? = null): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || fileName.isBlank()) return false
        // With a place name (المحل / المخزن ...): Pictures/ملف الوشوش/<place>/<person>/<day>.
        val place = UploadFolders.place(ctx)
        val rel = (if (place.isEmpty()) ROOT else "$ROOT/$place") + "/${clean(person)}/${dayOf(fileName)}"
        val r = ctx.contentResolver
        try {
            val existing = findCopy(ctx, fileName)
            if (existing != null) {
                val moved = try {
                    r.update(existing, ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, rel) }, null, null) > 0
                } catch (_: Exception) {
                    false
                }
                if (moved) return true
            }
            val bytes = jpeg ?: findMaster(ctx, fileName)?.let { u -> r.openInputStream(u)?.use { it.readBytes() } } ?: return false
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = r.insert(images, values) ?: return false
            try {
                r.openOutputStream(uri)?.use { it.write(bytes) }
                r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (_: Exception) {
                try { r.delete(uri, null, null) } catch (_: Exception) {}
                return false
            }
            // The old copy (if the move failed) goes away.
            if (existing != null) try { r.delete(existing, null, null) } catch (_: Exception) {}
            return true
        } catch (_: Exception) {
            return false
        }
    }

    /** The shot was deleted by the owner: its archive copy goes too. */
    @Synchronized
    fun forget(ctx: Context, fileName: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            findCopy(ctx, fileName)?.let { ctx.contentResolver.delete(it, null, null) }
        } catch (_: Exception) {
        }
    }
}
