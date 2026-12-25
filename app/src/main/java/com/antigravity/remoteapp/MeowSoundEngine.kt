package com.antigravity.remoteapp

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Synthesizes purr/snap PCM via AudioTrack and drives vibration for the Meow cat. */
class MeowSoundEngine(context: Context) {
    private val appContext = context.applicationContext
    private val sampleRate = 44100
    private val mainHandler = Handler(Looper.getMainLooper())
    private var purrTrack: AudioTrack? = null
    private var snapTrack: AudioTrack? = null
    private var purrPlaying = false
    private val purrSamples: ShortArray by lazy { generatePurr() }
    private val snapSamples: ShortArray by lazy { generateSnap() }

    private fun audioAllowed(): Boolean {
        return try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am == null || am.ringerMode == AudioManager.RINGER_MODE_NORMAL
        } catch (_: Throwable) {
            true
        }
    }

    private fun buildStaticTrack(samples: ShortArray): AudioTrack {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(samples.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(samples, 0, samples.size)
        return track
    }

    @Synchronized
    fun startPurr() {
        if (purrPlaying || !audioAllowed()) return
        try {
            val samples = purrSamples
            var track = purrTrack
            if (track == null) {
                track = buildStaticTrack(samples)
                purrTrack = track
            } else {
                try {
                    track.reloadStaticData()
                } catch (_: Throwable) {
                }
            }
            track.setLoopPoints(0, samples.size, -1)
            track.setVolume(0.85f)
            track.play()
            purrPlaying = true
        } catch (_: Throwable) {
            purrPlaying = false
        }
    }

    @Synchronized
    fun stopPurr() {
        purrPlaying = false
        try {
            val track = purrTrack ?: return
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun playSnap() {
        if (!audioAllowed()) return
        try {
            val samples = snapSamples
            val track = buildStaticTrack(samples)
            track.setVolume(0.9f)
            track.play()
            val previous = snapTrack
            snapTrack = track
            if (previous != null && previous !== track) {
                try {
                    previous.stop()
                    previous.release()
                } catch (_: Throwable) {
                }
            }
            mainHandler.postDelayed({
                synchronized(this@MeowSoundEngine) {
                    if (snapTrack === track) {
                        try {
                            track.stop()
                            track.release()
                        } catch (_: Throwable) {
                        }
                        snapTrack = null
                    }
                }
            }, 450L)
        } catch (_: Throwable) {
        }
    }

    private fun vibrator(): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
    }

    @Synchronized
    fun vibratePurr() {
        vibrate(longArrayOf(0L, 18L, 52L, 18L, 52L, 18L))
    }

    @Synchronized
    fun vibrateSnap() {
        vibrate(longArrayOf(0L, 28L))
    }

    private fun vibrate(pattern: LongArray) {
        try {
            val v = vibrator() ?: return
            if (!v.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, -1)
            }
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun release() {
        purrPlaying = false
        try {
            purrTrack?.stop()
        } catch (_: Throwable) {
        }
        try {
            purrTrack?.release()
        } catch (_: Throwable) {
        }
        purrTrack = null
        try {
            snapTrack?.stop()
            snapTrack?.release()
        } catch (_: Throwable) {
        }
        snapTrack = null
        try {
            vibrator()?.cancel()
        } catch (_: Throwable) {
        }
    }

    private fun generatePurr(): ShortArray {
        val durationSec = 2.0
        val n = (sampleRate * durationSec).toInt()
        val out = ShortArray(n)
        val twoPi = 2.0 * PI
        val alpha = (twoPi * 165.0 / sampleRate) / (1.0 + twoPi * 165.0 / sampleRate)
        var lp = 0.0
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val cyclePos = (t / durationSec) % 1.0
            val freq = 50.0 - 5.0 * (0.5 - 0.5 * cos(twoPi * cyclePos))
            phase += freq / sampleRate
            if (phase >= 1.0) phase -= 1.0
            val saw = 2.0 * phase - 1.0
            val lfo = 0.55 + 0.45 * sin(twoPi * 23.0 * t)
            lp += alpha * (saw * lfo - lp)
            val s = (lp * 0.75).coerceIn(-1.0, 1.0)
            out[i] = (s * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun generateSnap(): ShortArray {
        val n = (sampleRate * 0.18).toInt()
        val out = ShortArray(n)
        val rnd = Random(42)
        val twoPi = 2.0 * PI
        var prevNoise = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val env = exp(-t * 38.0)
            val noise = rnd.nextDouble() * 2.0 - 1.0
            val hp = noise - prevNoise
            prevNoise = noise
            val pulseFreq = (1800.0 - 6000.0 * t).coerceAtLeast(300.0)
            val pulse = sin(twoPi * pulseFreq * t) * exp(-t * 55.0)
            val s = ((hp * 0.45 + pulse * 0.55) * env).coerceIn(-1.0, 1.0)
            out[i] = (s * Short.MAX_VALUE * 0.8).toInt().toShort()
        }
        return out
    }
}
