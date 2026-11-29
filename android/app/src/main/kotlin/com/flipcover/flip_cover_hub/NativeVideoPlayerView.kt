package com.flipcover.flip_cover_hub

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.VideoView
import io.flutter.plugin.platform.PlatformView

class NativeVideoPlayerView(
    context: Context,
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

    init {
        val uriStr = args["uri"] as? String ?: ""
        val controller = MediaController(context)
        controller.setAnchorView(videoView)
        videoView.setMediaController(controller)
        container.addView(videoView)
        if (uriStr.isNotEmpty()) {
            videoView.setVideoURI(Uri.parse(uriStr))
            videoView.setOnPreparedListener { mp ->
                mp.isLooping = false
                videoView.start()
            }
        }
    }

    override fun getView(): View = container

    override fun dispose() {
        try {
            videoView.stopPlayback()
        } catch (_: Exception) {
        }
    }
}
