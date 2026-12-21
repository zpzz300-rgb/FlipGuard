package com.flipcover.flip_cover_hub

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.TextureRegistry
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Studio video player: ExoPlayer drawing into a Flutter texture, so the Dart side can
 * zoom/pan (InteractiveViewer), rotate and go full screen freely.
 *
 * Speeds 0.1x–16x: above 4x the audio track is switched off (the time-stretcher
 * can't follow and it only makes noise) and seeks snap to key frames.
 * Volume 0–2.0: above 1.0 a LoudnessEnhancer boosts quiet recordings.
 */
class VideoTexturePlayers(
    private val context: Context,
    messenger: BinaryMessenger,
    private val textures: TextureRegistry
) {
    private class Entry(
        val player: ExoPlayer,
        val producer: TextureRegistry.SurfaceProducer
    ) {
        var speed = 1f
        var volume = 1f
        var boost: LoudnessEnhancer? = null
        var audioOff = false
        var error: String? = null
    }

    private val players = HashMap<Long, Entry>()
    private val channel = MethodChannel(messenger, "flip_cover_hub/vplayer")

    /** A video is open: the volume keys must change its volume, not take a photo. */
    val hasPlayers: Boolean get() = players.isNotEmpty()

    init {
        channel.setMethodCallHandler { call, result ->
            try {
                if (call.method == "create") {
                    @Suppress("UNCHECKED_CAST")
                    val hdrs = call.argument<Map<String, String>>("headers")
                    result.success(create(call.argument<String>("uri") ?: "", hdrs))
                    return@setMethodCallHandler
                }
                // Phone media volume, for the swipe-up/down gesture (no system popup).
                val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                val music = android.media.AudioManager.STREAM_MUSIC
                if (call.method == "getSysVol") {
                    result.success(mapOf("cur" to am.getStreamVolume(music), "max" to am.getStreamMaxVolume(music)))
                    return@setMethodCallHandler
                }
                if (call.method == "setSysVol") {
                    val v = (call.argument<Number>("v")?.toInt() ?: 0).coerceIn(0, am.getStreamMaxVolume(music))
                    try { am.setStreamVolume(music, v, 0) } catch (_: Exception) {}
                    result.success(am.getStreamVolume(music))
                    return@setMethodCallHandler
                }
                val id = (call.argument<Number>("id"))?.toLong() ?: -1L
                val e = players[id]
                if (e == null) {
                    result.success(null)
                    return@setMethodCallHandler
                }
                val p = e.player
                when (call.method) {
                    "getState" -> result.success(state(e))
                    "play" -> {
                        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                        p.play(); result.success(true)
                    }
                    "pause" -> { p.pause(); result.success(false) }
                    "togglePlayPause" -> {
                        if (p.isPlaying) p.pause() else {
                            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                            p.play()
                        }
                        result.success(p.playWhenReady)
                    }
                    "seekTo" -> {
                        val ms = call.argument<Number>("ms")?.toLong() ?: 0L
                        val exact = call.argument<Boolean>("exact") ?: true
                        p.setSeekParameters(if (exact) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
                        p.seekTo(clampPos(p, ms))
                        result.success(true)
                    }
                    "seekBy" -> {
                        val d = call.argument<Number>("deltaMs")?.toLong() ?: 0L
                        p.setSeekParameters(SeekParameters.EXACT)
                        p.seekTo(clampPos(p, p.currentPosition + d))
                        result.success(true)
                    }
                    "frameStep" -> {
                        val dir = call.argument<Number>("dir")?.toInt() ?: 1
                        p.pause()
                        val fps = p.videoFormat?.frameRate?.takeIf { it > 1f } ?: 30f
                        val step = (1000f / fps).roundToInt().coerceAtLeast(1)
                        p.setSeekParameters(SeekParameters.EXACT)
                        p.seekTo(clampPos(p, p.currentPosition + dir * step))
                        result.success(true)
                    }
                    "setSpeed" -> {
                        val s = (call.argument<Number>("speed")?.toFloat() ?: 1f).coerceIn(0.1f, 16f)
                        e.speed = s
                        p.playbackParameters = PlaybackParameters(s)
                        val wantAudioOff = s > 4.01f
                        if (wantAudioOff != e.audioOff) {
                            e.audioOff = wantAudioOff
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, wantAudioOff)
                                .build()
                        }
                        p.setSeekParameters(if (s >= 8f) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
                        result.success(true)
                    }
                    "setVolume" -> {
                        val v = (call.argument<Number>("volume")?.toFloat() ?: 1f).coerceIn(0f, 2f)
                        e.volume = v
                        applyVolume(e)
                        result.success(true)
                    }
                    "dispose" -> { release(id); result.success(true) }
                    else -> result.notImplemented()
                }
            } catch (ex: Exception) {
                result.error("vplayer", ex.message, null)
            }
        }
    }

    private fun clampPos(p: ExoPlayer, ms: Long): Long {
        val dur = p.duration
        val max = if (dur == C.TIME_UNSET || dur <= 0) Long.MAX_VALUE else dur
        return ms.coerceIn(0L, max)
    }

    private fun create(uri: String, headers: Map<String, String>? = null): Map<String, Any?> {
        val producer = textures.createSurfaceProducer()
        val builder = ExoPlayer.Builder(context)
        if (!headers.isNullOrEmpty()) {
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(headers)
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
        }
        val player = builder.build()
        val e = Entry(player, producer)
        val id = producer.id()
        players[id] = e

        producer.setCallback(object : TextureRegistry.SurfaceProducer.Callback {
            override fun onSurfaceAvailable() {
                try { player.setVideoSurface(producer.surface) } catch (_: Exception) {}
            }
            override fun onSurfaceCleanup() {
                try { player.clearVideoSurface() } catch (_: Exception) {}
            }
        })
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val f = player.videoFormat
                val w = f?.width?.takeIf { it > 0 } ?: videoSize.width
                val h = f?.height?.takeIf { it > 0 } ?: videoSize.height
                if (w > 0 && h > 0) producer.setSize(w, h)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                e.error = error.errorCodeName
            }
        })
        player.setVideoSurface(producer.surface)
        player.setMediaItem(MediaItem.fromUri(Uri.parse(uri)))
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.prepare()
        player.playWhenReady = true
        return mapOf("id" to id)
    }

    private fun applyVolume(e: Entry) {
        val p = e.player
        p.volume = e.volume.coerceAtMost(1f)
        if (e.volume > 1.01f) {
            try {
                val b = e.boost ?: LoudnessEnhancer(p.audioSessionId).also { e.boost = it }
                // 2.0x ≈ +6 dB; allow a bit more push for whispers.
                val mB = (2000f * log10(e.volume) * 1.6f).roundToInt()
                b.setTargetGain(mB)
                b.enabled = true
            } catch (_: Exception) {
            }
        } else {
            try { e.boost?.enabled = false } catch (_: Exception) {}
        }
    }

    private fun state(e: Entry): Map<String, Any?> {
        val p = e.player
        val f = p.videoFormat
        val dur = p.duration
        val rot = if (e.producer.handlesCropAndRotation()) 0 else (f?.rotationDegrees ?: 0)
        return mapOf(
            "positionMs" to p.currentPosition,
            "durationMs" to (if (dur == C.TIME_UNSET) 0L else dur),
            "isPlaying" to p.isPlaying,
            "playWhenReady" to p.playWhenReady,
            "ended" to (p.playbackState == Player.STATE_ENDED),
            "buffering" to (p.playbackState == Player.STATE_BUFFERING),
            "speed" to e.speed,
            "volume" to e.volume,
            "width" to (f?.width ?: 0),
            "height" to (f?.height ?: 0),
            "rotation" to rot,
            "fps" to (f?.frameRate ?: 0f),
            "hasAudio" to (p.currentTracks.containsType(C.TRACK_TYPE_AUDIO) || e.audioOff),
            "error" to e.error
        )
    }

    private fun release(id: Long) {
        val e = players.remove(id) ?: return
        try { e.boost?.release() } catch (_: Exception) {}
        try { e.player.release() } catch (_: Exception) {}
        try { e.producer.release() } catch (_: Exception) {}
    }

    fun disposeAll() {
        for (id in players.keys.toList()) release(id)
        channel.setMethodCallHandler(null)
    }
}
