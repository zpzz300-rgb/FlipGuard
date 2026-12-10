package com.flipcover.flip_cover_hub

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Plays sound out loud on the camera phone so the owner can talk to the people in the shop:
 * a door-bell chime, a voice note sent from Telegram, or text read out with Arabic TTS.
 * The media volume is raised for the announcement and put back afterwards.
 */
object ShopSpeaker {
    private val main = Handler(Looper.getMainLooper())
    private var savedVolume = -1
    private var activeJobs = 0
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pendingSay = ArrayList<String>()

    private fun am(ctx: Context) = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Something is sounding now (bell, voice, siren, or the owner talking from the live page). */
    val busy: Boolean get() = activeJobs > 0

    /** Raises the media volume to the "talk volume" until the matching [endLoud]. Nests. */
    @Synchronized
    fun beginLoud(ctx: Context, percent: Int = -1) {
        val a = am(ctx)
        val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val pct = if (percent > 0) percent else CctvPrefs.talkVolume(ctx)
        if (activeJobs == 0) savedVolume = a.getStreamVolume(AudioManager.STREAM_MUSIC)
        // Raise only: a quieter job starting during the siren must not turn it down.
        val want = (max * pct / 100).coerceIn(1, max)
        if (activeJobs == 0 || want > a.getStreamVolume(AudioManager.STREAM_MUSIC)) {
            try {
                a.setStreamVolume(AudioManager.STREAM_MUSIC, want, 0)
            } catch (_: Exception) {
            }
        }
        activeJobs++
    }

    /** The level the bell / voice / talk play at, as (step, max steps) of the media volume. */
    fun talkLevel(ctx: Context): Pair<Int, Int> {
        val max = am(ctx).getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val lvl = Math.round(max * CctvPrefs.talkVolume(ctx) / 100f).coerceIn(1, max)
        return lvl to max
    }

    /** Sets the talk level from the viewer; applies at once if something is playing now. */
    @Synchronized
    fun setTalkLevel(ctx: Context, level: Int): Int {
        val a = am(ctx)
        val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val lvl = level.coerceIn(1, max)
        CctvPrefs.setTalkVolume(ctx, Math.ceil(lvl * 100.0 / max).toInt())
        if (activeJobs > 0) {
            try {
                a.setStreamVolume(AudioManager.STREAM_MUSIC, lvl, 0)
            } catch (_: Exception) {
            }
        }
        return lvl
    }

    @Synchronized
    fun endLoud(ctx: Context) {
        activeJobs = (activeJobs - 1).coerceAtLeast(0)
        if (activeJobs == 0 && savedVolume >= 0) {
            try {
                am(ctx).setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0)
            } catch (_: Exception) {
            }
            savedVolume = -1
        }
    }

    private val mediaAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** A two-tone door chime ("ding-dong"), [times] in a row. Synthesised, no sound file needed. */
    fun ringBell(ctx: Context, times: Int = 2, onDone: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread {
            val rate = 22050
            val pcm = buildChime(rate, times)
            beginLoud(app)
            try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(mediaAttrs)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(pcm.size * 1000L / rate + 150)
                track.stop()
                track.release()
            } catch (_: Exception) {
            } finally {
                endLoud(app)
                onDone?.let { main.post(it) }
            }
        }.start()
    }

    /** A short two-note "beep-beep" (~0.3 s) so people look up before the owner starts talking. */
    fun blip(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            val rate = 22050
            val one = (rate * 0.12).toInt()
            val gap = (rate * 0.05).toInt()
            val pcm = ShortArray(one * 2 + gap)
            for (n in 0 until 2) {
                val freq = if (n == 0) 880.0 else 1175.0
                val off = n * (one + gap)
                for (i in 0 until one) {
                    val env = if (i < 200) i / 200.0 else exp(-3.0 * i / one)
                    pcm[off + i] = (sin(2 * PI * freq * i / rate) * env * 0.6 * Short.MAX_VALUE).toInt().toShort()
                }
            }
            beginLoud(app)
            try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(mediaAttrs)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(pcm.size * 1000L / rate + 80)
                track.stop()
                track.release()
            } catch (_: Exception) {
            } finally {
                endLoud(app)
            }
        }.start()
    }

    private fun buildChime(rate: Int, times: Int): ShortArray {
        val note = (rate * 0.75).toInt()
        val tones = doubleArrayOf(784.0, 622.25) // G5 then D#5: a classic door bell
        val out = ShortArray(note * tones.size * times)
        var i = 0
        repeat(times) {
            for (f in tones) {
                for (n in 0 until note) {
                    val t = n.toDouble() / rate
                    val env = exp(-3.2 * t) * (if (n < 220) n / 220.0 else 1.0)
                    val s = sin(2 * PI * f * t) * 0.7 + sin(2 * PI * f * 2 * t) * 0.2 + sin(2 * PI * f * 3 * t) * 0.1
                    out[i++] = (s * env * 30000).toInt().coerceIn(-32767, 32767).toShort()
                }
            }
        }
        return out
    }

    @Volatile
    private var sirenUntil = 0L

    val sirenOn: Boolean get() = System.currentTimeMillis() < sirenUntil

    fun stopSiren() {
        sirenUntil = 0L
    }

    /**
     * A loud rising-and-falling alarm for [seconds], at full media volume, to scare off a
     * thief. Calling it again while it sounds just makes it last longer.
     */
    fun siren(ctx: Context, seconds: Int = 15) {
        val app = ctx.applicationContext
        val already = sirenOn
        sirenUntil = System.currentTimeMillis() + seconds.coerceIn(3, 60) * 1000L
        if (already) return
        Thread {
            val rate = 22050
            val block = rate / 10
            val pcm = ShortArray(block)
            var phase = 0.0
            var t = 0.0
            beginLoud(app, 100)
            var track: AudioTrack? = null
            try {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA) // the stream beginLoud turns up
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(block * 4)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()
                while (System.currentTimeMillis() < sirenUntil) {
                    for (i in 0 until block) {
                        // Wail between 650 and 1500 Hz every 1.4 s; a slightly square wave carries further.
                        val f = 1075 + 425 * sin(2 * PI * t / 1.4)
                        phase += 2 * PI * f / rate
                        val s = sin(phase)
                        val shaped = (s * 1.6).coerceIn(-1.0, 1.0)
                        pcm[i] = (shaped * 0.9 * Short.MAX_VALUE).toInt().toShort()
                        t += 1.0 / rate
                    }
                    track.write(pcm, 0, block)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    track?.stop()
                    track?.release()
                } catch (_: Exception) {
                }
                endLoud(app)
            }
        }.start()
    }

    /**
     * Plays an audio file (e.g. a Telegram voice note) after a short chime. The file is deleted
     * afterwards unless [keep] (the owner's adhan recording stays for the next time).
     */
    fun playFile(ctx: Context, file: File, keep: Boolean = false, chime: Boolean = true, onDone: ((Boolean) -> Unit)? = null) {
        val app = ctx.applicationContext
        val start = {
            beginLoud(app)
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(mediaAttrs)
                mp.setDataSource(file.absolutePath)
                mp.setOnCompletionListener {
                    it.release()
                    endLoud(app)
                    if (!keep) file.delete()
                    onDone?.invoke(true)
                }
                mp.setOnErrorListener { p, _, _ ->
                    p.release()
                    endLoud(app)
                    if (!keep) file.delete()
                    onDone?.invoke(false)
                    true
                }
                mp.prepare()
                mp.start()
            } catch (_: Exception) {
                endLoud(app)
                if (!keep) file.delete()
                onDone?.invoke(false)
            }
        }
        if (chime) ringBell(app, times = 1) { start() } else main.post { start() }
    }

    /**
     * Reads [text] out loud after a chime: with Gemini's clear Egyptian man's voice when the
     * owner has a Gemini key (kept on the phone after the first time), else with the phone's
     * own Arabic voice. [onDone] gets null for Gemini, or why the phone's voice was used.
     */
    fun say(ctx: Context, text: String, chime: Boolean = true, onDone: ((String?) -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread {
            var pcm: GeminiVoice.Pcm? = null
            val gen = Thread { pcm = try { GeminiVoice.get(app, text) } catch (_: Exception) { null } }
            gen.start()
            // The chime plays while Gemini makes the voice, so people look up first.
            if (chime) {
                val chimed = java.util.concurrent.CountDownLatch(1)
                ringBell(app, times = 1) { chimed.countDown() }
                chimed.await(6, java.util.concurrent.TimeUnit.SECONDS)
            }
            gen.join(30_000)
            val p = pcm
            if (p != null) {
                android.util.Log.i("FlipGuard", "say: Gemini voice (${p.data.size / 1024} KB)")
                playPcm(app, p)
                onDone?.invoke(null)
            } else {
                val why = GeminiVoice.lastError ?: "مفيش رد"
                // The phone's own voice is off unless the owner turns it on (it sounded silly in the shop).
                if (CctvPrefs.phoneVoice(app)) {
                    android.util.Log.i("FlipGuard", "say: phone voice ($why)")
                    phoneSay(app, text, bell = false)
                } else {
                    android.util.Log.i("FlipGuard", "say: nothing said, Gemini voice failed ($why)")
                }
                onDone?.invoke(why)
            }
        }.start()
    }

    /**
     * Blocking: reads [text] out loud (no chime) and returns once it has been heard, so a
     * recording can start right after it without catching the phone's own voice.
     */
    fun sayAndWait(ctx: Context, text: String) {
        val done = java.util.concurrent.CountDownLatch(1)
        var why: String? = "?"
        say(ctx, text, chime = false) { why = it; done.countDown() }
        done.await(45, java.util.concurrent.TimeUnit.SECONDS)
        if (why == null) return // Gemini's voice: say() already waited for it to finish
        // The phone's voice returns before it speaks: wait for it to start, then to stop.
        val until = System.currentTimeMillis() + 20_000
        Thread.sleep(700)
        while (System.currentTimeMillis() < until && (tts?.isSpeaking == true || pendingSay.isNotEmpty())) Thread.sleep(150)
        Thread.sleep(200)
    }

    /** Blocking: a rising "now talk" beep. */
    fun beepStart(ctx: Context) = tones(ctx.applicationContext, doubleArrayOf(880.0, 1320.0), intArrayOf(150, 380))

    /** Blocking: a falling "time's up" beep. */
    fun beepEnd(ctx: Context) = tones(ctx.applicationContext, doubleArrayOf(1320.0, 880.0, 587.0), intArrayOf(160, 160, 520))

    private fun tones(app: Context, freqs: DoubleArray, ms: IntArray) {
        val rate = 22050
        val gap = rate * 40 / 1000
        val pcm = ShortArray(freqs.indices.sumOf { rate * ms[it] / 1000 + gap })
        var off = 0
        for (k in freqs.indices) {
            val n = rate * ms[k] / 1000
            for (i in 0 until n) {
                val env = (i / 200.0).coerceAtMost(1.0) * ((n - i) / 600.0).coerceAtMost(1.0)
                pcm[off + i] = (sin(2 * PI * freqs[k] * i / rate) * env * 0.75 * Short.MAX_VALUE).toInt().toShort()
            }
            off += n + gap
        }
        beginLoud(app)
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(mediaAttrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(pcm.size * 1000L / rate + 120)
            track.stop()
            track.release()
        } catch (_: Exception) {
        } finally {
            endLoud(app)
        }
    }

    /** Plays 16-bit mono PCM out loud at the talk volume, in one piece (no stutter). */
    private fun playPcm(app: Context, p: GeminiVoice.Pcm) {
        // A little silence first: some speakers clip the start of a sound.
        val lead = (p.rate * 0.15).toInt() * 2
        val bytes = ByteArray(lead + p.data.size + (p.rate * 0.1).toInt() * 2)
        System.arraycopy(p.data, 0, bytes, lead, p.data.size)
        beginLoud(app)
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(mediaAttrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(p.rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bytes.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(bytes, 0, bytes.size)
            track.play()
            Thread.sleep(bytes.size / 2 * 1000L / p.rate + 200)
        } catch (_: Exception) {
        } finally {
            try {
                track?.stop()
                track?.release()
            } catch (_: Exception) {
            }
            endLoud(app)
        }
    }

    /** The phone's own Arabic text-to-speech voice (no Gemini key, or no internet). */
    private fun phoneSay(app: Context, text: String, bell: Boolean) {
        main.post {
            val engine = tts
            if (engine == null) {
                pendingSay.add(text)
                tts = TextToSpeech(app) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (ttsReady) {
                        tts?.language = Locale("ar")
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {}
                            override fun onDone(utteranceId: String?) = endLoud(app)
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) = endLoud(app)
                        })
                        val queued = ArrayList(pendingSay)
                        pendingSay.clear()
                        queued.forEach { speakNow(app, it, bell) }
                    }
                }
            } else if (ttsReady) {
                speakNow(app, text, bell)
            } else {
                pendingSay.add(text)
            }
        }
    }

    private fun speakNow(app: Context, text: String, bell: Boolean) {
        val speak = {
            beginLoud(app)
            val ok = tts?.speak(text.take(400), TextToSpeech.QUEUE_ADD, null, "say_${System.nanoTime()}")
            if (ok != TextToSpeech.SUCCESS) endLoud(app)
        }
        if (bell) ringBell(app, times = 1) { speak() } else main.post { speak() }
    }

    fun shutdown() {
        main.post {
            try {
                tts?.shutdown()
            } catch (_: Exception) {
            }
            tts = null
            ttsReady = false
        }
    }
}
