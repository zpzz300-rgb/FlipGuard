package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The day pack: one small summary video with only the moments someone was in the picture
 * (re-encoded to HEVC, which is what really shrinks a video; zipping an MP4 saves ~2%),
 * plus a report (visits per hour, busiest hour, the stretches with people) and the day's
 * face shots. The PC archiver downloads it as one ZIP (LocalFileServer /api/pack).
 *
 * Made at night on the charger (DailyPackJobService) for the days that don't have one yet,
 * or on demand for "today so far".
 */
@OptIn(UnstableApi::class)
object DailyPack {
    private const val TAG = "FlipGuard"
    private const val PAD_BEFORE_MS = 4_000L
    private const val PAD_AFTER_MS = 4_000L
    private const val MERGE_GAP_MS = 8_000L
    private const val MIN_CLIP_MS = 1_500L
    private const val MAX_TOTAL_MS = 4 * 60 * 60 * 1000L // never more than 4 h of summary
    private const val HOT_C = 42.0

    private val running = AtomicBoolean(false)

    /** What the pack maker is doing now, for the app ("" when idle). */
    @Volatile var status: String = ""
        private set

    data class Chunk(val uri: Uri, val name: String, val start: Long, val durMs: Long)
    data class Clip(val uri: Uri, val fromMs: Long, val toMs: Long)

    private val dayFmt get() = SimpleDateFormat("yyyyMMdd", Locale.US)
    private val nameFmt get() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    fun today(): String = dayFmt.format(Date())

    fun packDir(ctx: Context, day: String) = File(ctx.applicationContext.filesDir, "packs/$day")

    fun state(ctx: Context, day: String): JSONObject? = try {
        JSONObject(File(packDir(ctx, day), "state.json").readText())
    } catch (_: Exception) {
        null
    }

    fun isFinal(ctx: Context, day: String) = state(ctx, day)?.optBoolean("final") == true

    /** Packs the finished days (the last week) that don't have one yet. */
    fun runPendingAsync(ctx: Context) {
        val app = ctx.applicationContext
        Thread({ runPending(app) }, "day-pack").start()
    }

    /** "Today so far": a pack of today until now (made again at night as the final one). */
    fun makeTodayAsync(ctx: Context) {
        val app = ctx.applicationContext
        Thread({
            if (!running.compareAndSet(false, true)) return@Thread
            try {
                make(app, today(), final = false)
            } finally {
                running.set(false)
            }
        }, "day-pack").start()
    }

    private fun runPending(ctx: Context) {
        if (!CctvPrefs.dailyPack(ctx) || !running.compareAndSet(false, true)) return
        try {
            val cal = Calendar.getInstance()
            val days = (7 downTo 1).map { back ->
                (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -back) }.let { dayFmt.format(it.time) }
            }
            for (d in days) {
                if (isFinal(ctx, d)) continue
                if (chunks(ctx, d).isEmpty() && File(ActivityLog.dir(ctx), "$d.json").exists().not()) continue
                if (!charging(ctx) || batteryTemp(ctx) >= HOT_C) {
                    Log.i(TAG, "pack: waiting (charging=${charging(ctx)} temp=${batteryTemp(ctx)})")
                    break
                }
                make(ctx, d, final = true)
            }
            // Packs are small (reports); the videos live in the gallery. Keep a month.
            File(ctx.filesDir, "packs").listFiles()?.sortedByDescending { it.name }?.drop(31)?.forEach { it.deleteRecursively() }
        } finally {
            running.set(false)
            status = ""
        }
    }

    /** Makes [day]'s pack. Returns false when it should be tried again later. */
    private fun make(ctx: Context, day: String, final: Boolean): Boolean {
        val label = "${day.substring(6, 8)}/${day.substring(4, 6)}"
        status = "بيجهز ملخص يوم $label…"
        val dir = packDir(ctx, day).apply { mkdirs() }
        val log = ActivityLog.read(ctx, day)
        val all = chunks(ctx, day)
        val clips = clipsFor(all, log.optJSONArray("seg") ?: JSONArray())
        val totalMs = clips.sumOf { it.toMs - it.fromMs }
        Log.i(TAG, "pack $day: chunks=${all.size} clips=${clips.size} total=${totalMs / 1000}s final=$final")

        var summaryName: String? = null
        var bytes = 0L
        var codec = ""
        var error: String? = null
        if (clips.isNotEmpty()) {
            val out = File(ctx.cacheDir, "summary_$day.mp4")
            out.delete()
            val hevc = hasEncoder(MimeTypes.VIDEO_H265)
            codec = if (hevc) "HEVC" else "H.264"
            status = "بيضغط ملخص يوم $label ($codec، ${totalMs / 60000} دقيقة)…"
            error = encode(ctx, clips, out, hevc, removeAudio = false)
            if (error != null && error != "hot" && error != "timeout") {
                Log.w(TAG, "pack $day: $error; trying again without sound")
                out.delete()
                error = encode(ctx, clips, out, hevc, removeAudio = true)
            }
            if (error == null && out.length() > 0) {
                summaryName = "FLIP_SUMMARY_$day.mp4"
                bytes = out.length()
                if (publish(ctx, out, day, summaryName) == null) {
                    error = "مقدرش يحفظ الملخص"
                    summaryName = null
                }
            }
            out.delete()
            if (error == "hot") {
                status = ""
                return false // the phone got hot: again later, cooler
            }
        }

        val faces = faceShots(ctx, day)
        val report = JSONObject()
            .put("day", day)
            .put("visits", sum(log.optJSONArray("visits")))
            .put("hours", JSONArray().apply {
                val v = log.optJSONArray("visits")
                val p = log.optJSONArray("peak")
                for (h in 0 until 24) put(JSONObject().put("h", h).put("visits", v?.optInt(h) ?: 0).put("peak", p?.optInt(h) ?: 0))
            })
            .put("seg", log.optJSONArray("seg") ?: JSONArray())
            .put("chunks", all.size)
            .put("recordedMin", all.sumOf { it.durMs } / 60000)
            .put("summary", summaryName ?: JSONObject.NULL)
            .put("summarySec", totalMs / 1000)
            .put("summaryBytes", bytes)
            .put("codec", codec)
            .put("faces", JSONArray(faces.map { it.second }))
            .put("camera", CctvPrefs.camLabel(ctx).ifBlank { "FlipGuard" })
            .put("madeAt", System.currentTimeMillis())
        File(dir, "report.json").writeText(report.toString())
        File(dir, "report.html").writeText(DayReport.html(report))
        File(dir, "state.json").writeText(
            JSONObject().put("final", final && error == null).put("summary", summaryName ?: JSONObject.NULL)
                .put("bytes", bytes).put("seconds", totalMs / 1000).put("clips", clips.size)
                .put("codec", codec).put("error", error ?: JSONObject.NULL).put("madeAt", System.currentTimeMillis())
                .toString()
        )
        Log.i(TAG, "pack $day done: summary=$summaryName ${bytes / 1048576} MB faces=${faces.size} error=$error")
        status = ""
        return error == null
    }

    // ---- which parts of the day -------------------------------------------------------

    fun chunks(ctx: Context, day: String): List<Chunk> {
        val out = ArrayList<Chunk>()
        try {
            ctx.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION),
                "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?",
                arrayOf("FLIP_SURV_${day}_%"),
                "${MediaStore.Video.Media.DISPLAY_NAME} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    val start = try {
                        nameFmt.parse(name.removePrefix("FLIP_SURV_").take(15))?.time
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                    var dur = c.getLong(2)
                    if (dur <= 0) dur = durationOf(ctx, uri)
                    if (dur > 0) out.add(Chunk(uri, name, start, dur))
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun durationOf(ctx: Context, uri: Uri): Long = try {
        MediaMetadataRetriever().run {
            setDataSource(ctx, uri)
            val d = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            release()
            d
        }
    } catch (_: Exception) {
        0L
    }

    /** The stretches with people, padded and joined, cut out of the recorded chunks. */
    fun clipsFor(chunks: List<Chunk>, seg: JSONArray): List<Clip> {
        val spans = ArrayList<LongArray>()
        for (i in 0 until seg.length()) {
            val a = seg.optJSONArray(i) ?: continue
            val s = a.optLong(0) - PAD_BEFORE_MS
            val e = a.optLong(1) + PAD_AFTER_MS
            val last = spans.lastOrNull()
            if (last != null && s - last[1] <= MERGE_GAP_MS) last[1] = maxOf(last[1], e) else spans.add(longArrayOf(s, e))
        }
        val clips = ArrayList<Clip>()
        var total = 0L
        for (sp in spans) {
            for (c in chunks) {
                val cEnd = c.start + c.durMs
                val from = maxOf(sp[0], c.start)
                val to = minOf(sp[1], cEnd)
                if (to - from < MIN_CLIP_MS) continue
                clips.add(Clip(c.uri, from - c.start, to - c.start))
                total += to - from
                if (total >= MAX_TOTAL_MS) return clips
            }
        }
        return clips
    }

    // ---- encoding ---------------------------------------------------------------------

    private fun hasEncoder(mime: String): Boolean = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { ci ->
            ci.isEncoder && ci.supportedTypes.any { it.equals(mime, true) }
        }
    } catch (_: Exception) {
        false
    }

    private fun videoSize(ctx: Context, uri: Uri): Pair<Int, Int> = try {
        MediaMetadataRetriever().run {
            setDataSource(ctx, uri)
            val w = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
            val h = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            release()
            w to h
        }
    } catch (_: Exception) {
        1280 to 720
    }

    /** null = done; otherwise why not ("hot", "timeout" or the encoder's error). */
    private fun encode(ctx: Context, clips: List<Clip>, out: File, hevc: Boolean, removeAudio: Boolean): String? {
        val (w, h) = videoSize(ctx, clips.first().uri)
        // Bits per pixel at 15 fps: surveillance footage is mostly still, so HEVC needs little.
        val bpp = when (CctvPrefs.packQuality(ctx)) {
            "small" -> 0.045
            "original" -> 0.14
            else -> 0.08
        } * (if (hevc) 1.0 else 1.6)
        val bitrate = (w.toDouble() * h * 15 * bpp).toInt().coerceIn(300_000, 8_000_000)

        val items = clips.map { c ->
            EditedMediaItem.Builder(
                MediaItem.Builder().setUri(c.uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.fromMs).setEndPositionMs(c.toMs).build()
                ).build()
            ).setRemoveAudio(removeAudio).build()
        }
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(items).build()).build()

        val thread = HandlerThread("pack-encode").apply { start() }
        val handler = Handler(thread.looper)
        val latch = CountDownLatch(1)
        var err: String? = null
        var transformer: Transformer? = null
        handler.post {
            try {
                val t = Transformer.Builder(ctx)
                    .setLooper(thread.looper)
                    .setVideoMimeType(if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(ctx)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                            .setEnableFallback(true)
                            .build()
                    )
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            latch.countDown()
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            err = "${exportException.errorCodeName}: ${exportException.message?.take(120)}"
                            latch.countDown()
                        }
                    })
                    .build()
                transformer = t
                t.start(composition, out.absolutePath)
            } catch (e: Exception) {
                err = e.javaClass.simpleName + ": " + e.message?.take(120)
                latch.countDown()
            }
        }
        // Watch the heat while encoding (the camera may be recording at the same time).
        val deadline = System.currentTimeMillis() + 3 * 60 * 60 * 1000L
        while (!latch.await(30, TimeUnit.SECONDS)) {
            val hot = batteryTemp(ctx) >= HOT_C + 1
            if (hot || System.currentTimeMillis() > deadline) {
                err = if (hot) "hot" else "timeout"
                handler.post { try { transformer?.cancel() } catch (_: Exception) {} }
                latch.await(10, TimeUnit.SECONDS)
                break
            }
        }
        thread.quitSafely()
        return err
    }

    /** Puts the summary next to the day's recordings, replacing an older one. */
    private fun publish(ctx: Context, file: File, day: String, name: String): Uri? {
        val r = ctx.contentResolver
        try {
            r.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media._ID),
                "${MediaStore.Video.Media.DISPLAY_NAME} = ?", arrayOf(name), null
            )?.use { c ->
                while (c.moveToNext()) {
                    try {
                        r.delete(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), null, null)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        val folder = "${day.substring(0, 4)}-${day.substring(4, 6)}-${day.substring(6, 8)}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // The day's summary is "important": its own folder for quick upload.
                val p = UploadFolders.place(ctx)
                put(MediaStore.MediaColumns.RELATIVE_PATH, UploadFolders.IMPORTANT + (if (p.isEmpty()) "" else "/$p") + "/$folder")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        return try {
            val uri = r.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            r.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o, 256 * 1024) } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            uri
        } catch (e: Exception) {
            Log.w(TAG, "pack publish: ${e.message}")
            null
        }
    }

    // ---- the day's other files ----------------------------------------------------------

    /** The day's face shots: (uri, name). */
    fun faceShots(ctx: Context, day: String): List<Pair<Uri, String>> {
        val out = ArrayList<Pair<Uri, String>>()
        try {
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME),
                "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?", arrayOf("FACE_${day}_%"),
                "${MediaStore.Images.Media.DISPLAY_NAME} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    out.add(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) to (c.getString(1) ?: continue))
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** The summary video of [day], if made. */
    fun summaryUri(ctx: Context, day: String): Uri? = try {
        ctx.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media.DISPLAY_NAME} = ?", arrayOf("FLIP_SUMMARY_$day.mp4"), null
        )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) else null }
    } catch (_: Exception) {
        null
    }

    private fun sum(a: JSONArray?): Int {
        var s = 0
        if (a != null) for (i in 0 until a.length()) s += a.optInt(i)
        return s
    }

    private fun charging(ctx: Context) = PowerState.plugged(ctx)

    private fun batteryTemp(ctx: Context): Double =
        (ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
}
