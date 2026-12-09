package com.flipcover.flip_cover_hub

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/**
 * Records the shop's spoken reply for "كلّمني": [seconds] from the microphone into a small
 * voice-note file (ogg/opus, which Telegram shows as a voice message; m4a on old phones).
 * Blocking; returns null when the microphone could not be used.
 */
object TalkRecorder {
    fun record(ctx: Context, seconds: Int): File? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) once(ctx, seconds, ogg = true)?.let { return it }
        return once(ctx, seconds, ogg = false)
    }

    private fun once(ctx: Context, seconds: Int, ogg: Boolean): File? {
        val f = File(ctx.cacheDir, "talk_reply_${System.currentTimeMillis()}.${if (ogg) "ogg" else "m4a"}")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
        var started = false
        return try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (ogg && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                rec.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                rec.setAudioSamplingRate(48000)
                rec.setAudioEncodingBitRate(32000)
            } else {
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(44100)
                rec.setAudioEncodingBitRate(64000)
            }
            rec.setAudioChannels(1)
            rec.setOutputFile(f.absolutePath)
            rec.prepare()
            rec.start()
            started = true
            Thread.sleep(seconds * 1000L)
            rec.stop()
            started = false
            if (f.length() > 800) f else { f.delete(); null }
        } catch (_: Exception) {
            if (started) try { rec.stop() } catch (_: Exception) {}
            f.delete()
            null
        } finally {
            try { rec.release() } catch (_: Exception) {}
        }
    }
}
