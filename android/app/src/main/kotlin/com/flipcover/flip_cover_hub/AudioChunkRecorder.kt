package com.flipcover.flip_cover_hub

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Sound only" surveillance: the camera stays off and the microphone is recorded in pieces
 * (AAC in .m4a, ~64 kbps mono ≈ 28 MB an hour), next to the videos:
 * Music/FlipSurveillance/yyyy-MM-dd/FLIP_AUDIO_yyyyMMdd_HHmmss.m4a.
 * Much lighter than video: no camera, no heat, a fraction of the battery.
 */
class AudioChunkRecorder(private val ctx: Context) {
    private var rec: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    var startedAt = 0L
        private set

    val active: Boolean get() = rec != null

    /** Starts a new piece; false if the microphone can't be opened. */
    fun start(): Boolean {
        if (rec != null) return true
        val now = Date()
        val name = "FLIP_AUDIO_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now) + ".m4a"
        val folder = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/FlipSurveillance/$folder")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        return try {
            val u = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            val fd = ctx.contentResolver.openFileDescriptor(u, "w") ?: return false
            val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(64_000)
            r.setOutputFile(fd.fileDescriptor)
            r.prepare()
            r.start()
            rec = r
            pfd = fd
            uri = u
            startedAt = System.currentTimeMillis()
            Log.i("FlipGuard", "audio piece started: $name")
            true
        } catch (e: Exception) {
            Log.w("FlipGuard", "audio piece failed: ${e.message}")
            cleanup(delete = true)
            false
        }
    }

    /** Finishes the current piece (it shows up in the gallery / file list right away). */
    fun stop() {
        val r = rec ?: return
        var ok = true
        try {
            r.stop()
        } catch (_: Exception) {
            ok = false // stopped right after starting: nothing usable was written
        }
        cleanup(delete = !ok)
    }

    private fun cleanup(delete: Boolean) {
        try { rec?.release() } catch (_: Exception) {}
        rec = null
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        val u = uri ?: return
        uri = null
        try {
            if (delete) {
                ctx.contentResolver.delete(u, null, null)
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                }
                DailyStats.add(ctx, DailyStats.CLIPS)
            }
        } catch (_: Exception) {
        }
    }
}
