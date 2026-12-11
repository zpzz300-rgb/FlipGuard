package com.flipcover.flip_cover_hub

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where things are saved, in three levels, so My Cloud Home (or any phone backup) can upload
 * each folder on its own schedule:
 *
 *  1) right away:  Pictures/ملف الوشوش/<place>/<person>/<day>         ([FaceArchive])
 *  2) important:   Movies/FlipGuard مهم/<place>/<day>                 clips with a person in them + the day's summary
 *  3) archive:     Movies/FlipSurveillance/<day>                      everything else (upload at night on the charger)
 *
 * Files are found everywhere by name, never by folder, so moving them is safe for the app.
 */
object UploadFolders {
    const val IMPORTANT = "Movies/FlipGuard مهم"

    /** The place name as a folder ("" when not set). */
    fun place(ctx: Context): String =
        CctvPrefs.camLabel(ctx).replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), " ").trim().take(40)

    /** "Movies/FlipGuard مهم/<place>/<yyyy-MM-dd>". */
    fun importantDir(ctx: Context, at: Long = System.currentTimeMillis()): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))
        val p = place(ctx)
        return if (p.isEmpty()) "$IMPORTANT/$day" else "$IMPORTANT/$p/$day"
    }

    /**
     * Puts [rel]/[fileName] in [values] the way this Android understands: RELATIVE_PATH on 10+,
     * a full DATA path on 9 and older (without it Android 8 saved clips as /sdcard/video/<n>.3gp).
     */
    fun putPath(values: ContentValues, rel: String, fileName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
        } else {
            try {
                @Suppress("DEPRECATION")
                val dir = java.io.File(android.os.Environment.getExternalStorageDirectory(), rel)
                dir.mkdirs()
                @Suppress("DEPRECATION")
                values.put(MediaStore.MediaColumns.DATA, java.io.File(dir, fileName).absolutePath)
            } catch (_: Exception) {
            }
        }
    }

    /** Moves a finished recording into the important folder (Android 10+). */
    fun markImportant(ctx: Context, uri: Uri, at: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            ctx.contentResolver.update(
                uri, ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, importantDir(ctx, at)) }, null, null
            ) > 0
        } catch (_: Exception) {
            false
        }
    }
}
