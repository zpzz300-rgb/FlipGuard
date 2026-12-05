package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Plays a recording that is stored on the camera phone into the live stream, so the owner
 * can look back from far away without downloading a 400 MB file. Video only: decoded with
 * the hardware decoder and handed to [sink] picture by picture, paced by the clip's own
 * timestamps (0.25x to 16x; from 10x only key frames). Pause, seek and speed are just flags
 * read by the decoding thread.
 */
class ClipPlayer(
    private val ctx: Context,
    val clipId: Long,
    startMs: Long,
    private val sink: (Image, Int) -> Unit,
    private val onState: (JSONObject) -> Unit
) {
    companion object {
        private val nameFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        private const val FAST_SKIP = 10.0

        /** The newest recordings: id, start time (ms), length (ms), size (bytes). Finished clips only. */
        fun list(ctx: Context, max: Int = 80): JSONArray {
            val out = JSONArray()
            try {
                ctx.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(
                        MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                        MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE
                    ),
                    "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?",
                    arrayOf("FLIP_SURV_%"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { c ->
                    while (c.moveToNext() && out.length() < max) {
                        val dur = c.getLong(2)
                        if (dur < 3_000L) continue // a 2-second stub from a restart is not worth showing
                        val ts = startOf(c.getString(1)) ?: continue
                        out.put(JSONObject().put("id", c.getLong(0)).put("ts", ts).put("dur", dur).put("size", c.getLong(3)))
                    }
                }
            } catch (_: Exception) {
            }
            return out
        }

        private fun startOf(name: String?): Long? = try {
            val stamp = name?.removePrefix("FLIP_SURV_")?.take(15) ?: return null
            synchronized(nameFmt) { nameFmt.parse(stamp)?.time }
        } catch (_: Exception) {
            null
        }
    }

    @Volatile private var stopped = false
    @Volatile var paused = false
        private set
    @Volatile var speed = 1.0
        private set
    @Volatile private var seekToMs = startMs
    @Volatile private var lastPosMs = startMs
    @Volatile private var durMs = 0L
    private var ended = false

    private val thread = Thread({ run() }, "live-playback").apply { isDaemon = true }

    fun start() = thread.start()

    fun stop() {
        stopped = true
        thread.interrupt()
    }

    fun pause(on: Boolean) {
        paused = on
        if (!on && ended) seekToMs = 0L // play again from the start after the end
        report()
    }

    fun seek(ms: Long) {
        seekToMs = ms.coerceAtLeast(0L)
    }

    fun setSpeed(x: Double) {
        if (!x.isFinite()) return
        speed = x.coerceIn(0.25, 16.0)
        report()
    }

    fun state(): JSONObject = JSONObject()
        .put("type", "pb").put("on", true).put("id", clipId)
        .put("pos", lastPosMs).put("dur", durMs)
        .put("playing", !paused && !ended).put("speed", speed).put("ended", ended)

    private fun report() = try {
        onState(state())
    } catch (_: Exception) {
    }

    private fun run() {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, clipId)
            val ex = MediaExtractor().also { extractor = it }
            ex.setDataSource(ctx, uri, null)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) throw IllegalStateException("no video")
            ex.selectTrack(track)
            durMs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
            val rotation = if (format.containsKey("rotation-degrees")) format.getInteger("rotation-degrees") else 0
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            dec.configure(format, null, null, 0)
            dec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var targetUs = -1L        // after a seek: drop pictures before this time
            var anchorPts = -1L       // pacing: clip time ↔ wall clock
            var anchorWall = 0L
            var anchorSpeed = speed
            var lastPushNs = 0L
            var lastReport = 0L

            while (!stopped) {
                val seek = seekToMs
                if (seek >= 0) {
                    seekToMs = -1
                    ex.seekTo(seek * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    dec.flush()
                    inputDone = false
                    ended = false
                    targetUs = seek * 1000
                    anchorPts = -1L
                    lastPosMs = seek
                    report()
                }
                if (paused || ended) {
                    anchorPts = -1L
                    Thread.sleep(80)
                    continue
                }
                if (!inputDone) {
                    val inIdx = dec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val buf = dec.getInputBuffer(inIdx)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                            // 10x and faster: only the key frames (about one per second of video).
                            // Decoding every picture at 16x would heat the phone for nothing,
                            // since the stream only carries ~15 pictures a second anyway.
                            if (speed >= FAST_SKIP && targetUs < 0) {
                                while (ex.sampleTime >= 0 && (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) == 0) {
                                    if (!ex.advance()) break
                                }
                            }
                        }
                    }
                }
                val outIdx = dec.dequeueOutputBuffer(info, 5_000)
                if (outIdx < 0) continue
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    dec.releaseOutputBuffer(outIdx, false)
                    ended = true
                    lastPosMs = durMs
                    report()
                    continue
                }
                val pts = info.presentationTimeUs
                if (targetUs >= 0 && pts < targetUs) {
                    dec.releaseOutputBuffer(outIdx, false)
                    continue
                }
                targetUs = -1L
                // Wait until this picture is due at the chosen speed.
                if (anchorPts < 0 || anchorSpeed != speed) {
                    anchorPts = pts
                    anchorWall = System.nanoTime()
                    anchorSpeed = speed
                }
                val dueNs = anchorWall + ((pts - anchorPts) * 1000 / anchorSpeed).toLong()
                var waitNs = dueNs - System.nanoTime()
                while (waitNs > 0 && !stopped && seekToMs < 0 && !paused) {
                    Thread.sleep((waitNs / 1_000_000).coerceIn(1, 40))
                    waitNs = dueNs - System.nanoTime()
                }
                if (stopped || seekToMs >= 0 || paused) {
                    dec.releaseOutputBuffer(outIdx, false)
                    continue
                }
                lastPosMs = pts / 1000
                // The stream carries ~15 pictures a second; at 4x/8x most decoded ones are skipped.
                val now = System.nanoTime()
                if (now - lastPushNs >= 60_000_000L) {
                    lastPushNs = now
                    try {
                        dec.getOutputImage(outIdx)?.let { img -> sink(img, rotation) }
                    } catch (_: Exception) {
                    }
                }
                dec.releaseOutputBuffer(outIdx, false)
                if (System.currentTimeMillis() - lastReport > 1_000L) {
                    lastReport = System.currentTimeMillis()
                    report()
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            if (!stopped) {
                try {
                    onState(JSONObject().put("type", "pb").put("on", false).put("err", "التسجيل ده مش بيتفتح (${e.javaClass.simpleName})"))
                } catch (_: Exception) {
                }
            }
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor?.release()
            } catch (_: Exception) {
            }
        }
    }
}
