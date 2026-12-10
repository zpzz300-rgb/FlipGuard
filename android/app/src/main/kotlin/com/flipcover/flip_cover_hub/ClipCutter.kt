package com.flipcover.flip_cover_hub

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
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
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Cuts [fromMs]..[toMs] of a recorded clip into a small H.264 MP4 for Telegram (the bot's
 * "🎥 فيديو" buttons). Blocking, worker thread only. Returns null when it worked, else why not.
 */
@OptIn(UnstableApi::class)
object ClipCutter {
    fun cut(ctx: Context, uri: Uri, fromMs: Long, toMs: Long, out: File, bitrate: Int = 2_000_000): String? {
        val item = EditedMediaItem.Builder(
            MediaItem.Builder().setUri(uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(fromMs).setEndPositionMs(toMs).build()
            ).build()
        ).build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(listOf(item)).build()).build()
        val thread = HandlerThread("clip-cut").apply { start() }
        val h = Handler(thread.looper)
        val latch = CountDownLatch(1)
        var err: String? = null
        var transformer: Transformer? = null
        h.post {
            try {
                val t = Transformer.Builder(ctx)
                    .setLooper(thread.looper)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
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
                            err = exportException.errorCodeName
                            latch.countDown()
                        }
                    })
                    .build()
                transformer = t
                t.start(composition, out.absolutePath)
            } catch (e: Exception) {
                err = e.javaClass.simpleName
                latch.countDown()
            }
        }
        if (!latch.await(4, TimeUnit.MINUTES)) {
            err = "timeout"
            h.post { try { transformer?.cancel() } catch (_: Exception) {} }
            latch.await(10, TimeUnit.SECONDS)
        }
        thread.quitSafely()
        return err
    }
}
