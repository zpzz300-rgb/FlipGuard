package com.flipcover.flip_cover_hub

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.VideoView
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.platform.PlatformView

class NativeVideoPlayerView(
    context: Context,
    messenger: BinaryMessenger,
    viewId: Int,
    args: Map<String, Any?>
) : PlatformView {

    private val container = FrameLayout(context).apply {
        setBackgroundColor(Color.BLACK)
    }

    private val videoView = VideoView(context).apply {
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        )
    }

    private var mediaPlayerRef: android.media.MediaPlayer? = null
    private var durationMs: Int = 0
    private var currentSpeed: Float = 1.0f
    private val channel = MethodChannel(messenger, "flip_cover_hub/video_player_$viewId")

    init {
        val uriStr = args["uri"] as? String ?: ""
        container.addView(videoView)

        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "togglePlayPause" -> {
                    if (videoView.isPlaying) {
                        videoView.pause()
                    } else {
                        videoView.start()
                    }
                    result.success(videoView.isPlaying)
                }
                "seekTo" -> {
                    val ms = (call.argument<Number>("ms")?.toInt()) ?: 0
                    val clamped = ms.coerceIn(0, durationMs.coerceAtLeast(0))
                    videoView.seekTo(clamped)
                    result.success(clamped)
                }
                "seekBy" -> {
                    val delta = (call.argument<Number>("deltaMs")?.toInt()) ?: 0
                    val next = (videoView.currentPosition + delta).coerceIn(0, durationMs.coerceAtLeast(0))
                    videoView.seekTo(next)
                    result.success(next)
                }
                "setSpeed" -> {
                    val spd = (call.argument<Number>("speed")?.toFloat()) ?: 1.0f
                    currentSpeed = spd
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        try {
                            mediaPlayerRef?.let { mp ->
                                mp.playbackParams = mp.playbackParams.setSpeed(spd)
                            }
                        } catch (_: Exception) {
                        }
                    }
                    result.success(true)
                }
                "getState" -> {
                    val dur = if (durationMs > 0) durationMs else videoView.duration.coerceAtLeast(0)
                    result.success(
                        mapOf(
                            "positionMs" to videoView.currentPosition,
                            "durationMs" to dur,
                            "isPlaying" to videoView.isPlaying,
                            "speed" to currentSpeed
                        )
                    )
                }
                else -> result.notImplemented()
            }
        }

        if (uriStr.isNotEmpty()) {
            videoView.setVideoURI(Uri.parse(uriStr))
            videoView.setOnPreparedListener { mp ->
                mediaPlayerRef = mp
                durationMs = mp.duration.coerceAtLeast(0)
                mp.isLooping = false
                videoView.start()
            }
        }
    }

    override fun getView(): View = container

    override fun dispose() {
        channel.setMethodCallHandler(null)
        mediaPlayerRef = null
        try {
            videoView.stopPlayback()
        } catch (_: Exception) {
        }
    }
}
