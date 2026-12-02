package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VoiceRecorderHelper(
    private val context: Context,
    private val onTick: (Map<String, Any?>) -> Unit
) {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var currentUri: Uri? = null
    private var currentFileName: String? = null
    private var startTimeMs: Long = 0L
    private var isRecording = false
    private var isPaused = false
    private var playingUri: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (isRecording) {
                val elapsedSec = if (isPaused) 0L else (System.currentTimeMillis() - startTimeMs) / 1000L
                val amp = try {
                    recorder?.maxAmplitude ?: 0
                } catch (_: Exception) {
                    0
                }
                onTick(
                    mapOf(
                        "type" to "voice_tick",
                        "isRecording" to isRecording,
                        "isPaused" to isPaused,
                        "seconds" to elapsedSec,
                        "amplitude" to (amp / 32767.0).coerceIn(0.0, 1.0)
                    )
                )
                handler.postDelayed(this, 150L)
            }
        }
    }

    fun startRecording(): Map<String, Any?> {
        if (isRecording) return mapOf("ok" to false, "error" to "Already recording")
        stopPlayback()

        val name = "FLIP_AUD_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".m4a"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/Recordings")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: return mapOf("ok" to false, "error" to "MediaStore insert failed")

        return try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "w")
                ?: return mapOf("ok" to false, "error" to "Cannot open fd")

            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(192000)
            rec.setAudioSamplingRate(48000)
            rec.setOutputFile(pfd.fileDescriptor)
            rec.prepare()
            rec.start()
            pfd.close()

            recorder = rec
            currentUri = uri
            currentFileName = name
            startTimeMs = System.currentTimeMillis()
            isRecording = true
            isPaused = false
            handler.post(ticker)
            mapOf("ok" to true, "name" to name)
        } catch (e: Exception) {
            try {
                context.contentResolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            mapOf("ok" to false, "error" to (e.message ?: "Record failed"))
        }
    }

    fun stopRecording(): Map<String, Any?> {
        if (!isRecording) return mapOf("ok" to false)
        handler.removeCallbacks(ticker)
        try {
            recorder?.stop()
        } catch (_: Exception) {
        }
        try {
            recorder?.release()
        } catch (_: Exception) {
        }
        recorder = null
        isRecording = false
        isPaused = false

        val uri = currentUri
        if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            try {
                context.contentResolver.update(uri, cv, null, null)
            } catch (_: Exception) {
            }
        }
        onTick(
            mapOf(
                "type" to "voice_tick",
                "isRecording" to false,
                "isPaused" to false,
                "seconds" to 0,
                "amplitude" to 0.0
            )
        )
        return mapOf("ok" to true, "uri" to uri?.toString(), "name" to currentFileName)
    }

    fun getRecordings(limit: Int = 25): List<Map<String, Any?>> {
        val list = mutableListOf<Map<String, Any?>>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED
        )
        val selection = "${MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("FLIP_AUD_%")
        val sort = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                sort
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(
                        mapOf(
                            "uri" to uri.toString(),
                            "name" to cursor.getString(nameCol),
                            "durationMs" to cursor.getLong(durCol)
                        )
                    )
                    count++
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun playOrStop(uriString: String): Boolean {
        if (playingUri == uriString && player != null) {
            stopPlayback()
            return false
        }
        stopPlayback()
        return try {
            val mp = MediaPlayer()
            mp.setDataSource(context, Uri.parse(uriString))
            mp.setOnCompletionListener {
                stopPlayback()
                onTick(mapOf("type" to "voice_play_done", "uri" to uriString))
            }
            mp.prepare()
            mp.start()
            player = mp
            playingUri = uriString
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopPlayback() {
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
        playingUri = null
    }

    fun isActive(): Boolean = isRecording

    fun destroy() {
        if (isRecording) stopRecording()
        stopPlayback()
    }
}
