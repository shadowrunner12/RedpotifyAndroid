package io.redpotify.app.player

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

data class EqBandInfo(
    val index: Int,
    val centerFreqHz: Int,
    val levelMb: Int,
    val minMb: Int,
    val maxMb: Int
)

/**
 * Manages hardware/software Android Equalizer and LoudnessEnhancer attached to ExoPlayer's audio session.
 */
class AudioEffectsManager {
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var attachedSessionId: Int = 0

    fun attach(sessionId: Int, eqEnabled: Boolean, savedLevelsMb: List<Int>, loudnessEnabled: Boolean) {
        if (sessionId <= 0) return
        if (attachedSessionId != sessionId) {
            release()
            attachedSessionId = sessionId
            equalizer = runCatching { Equalizer(0, sessionId) }.getOrNull()
            loudnessEnhancer = runCatching { LoudnessEnhancer(sessionId) }.getOrNull()
        }
        applySettings(eqEnabled, savedLevelsMb, loudnessEnabled)
    }

    fun applySettings(eqEnabled: Boolean, levelsMb: List<Int>, loudnessEnabled: Boolean) {
        runCatching {
            equalizer?.let { eq ->
                eq.enabled = eqEnabled
                val count = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val min = range[0].toInt()
                val max = range[1].toInt()
                for (i in 0 until count) {
                    val target = levelsMb.getOrNull(i)?.coerceIn(min, max) ?: 0
                    eq.setBandLevel(i.toShort(), target.toShort())
                }
            }
        }
        runCatching {
            loudnessEnhancer?.let { le ->
                le.enabled = loudnessEnabled
                le.setTargetGain(if (loudnessEnabled) 350 else 0)
            }
        }
    }

    fun getBands(): List<EqBandInfo> {
        val eq = equalizer ?: return defaultVirtualBands()
        return runCatching {
            val range = eq.bandLevelRange
            val min = range[0].toInt()
            val max = range[1].toInt()
            (0 until eq.numberOfBands.toInt()).map { i ->
                EqBandInfo(
                    index = i,
                    centerFreqHz = eq.getCenterFreq(i.toShort()) / 1000,
                    levelMb = eq.getBandLevel(i.toShort()).toInt(),
                    minMb = min,
                    maxMb = max
                )
            }
        }.getOrElse { defaultVirtualBands() }
    }

    fun setBandLevel(bandIndex: Int, levelMb: Int) {
        runCatching {
            equalizer?.let { eq ->
                val range = eq.bandLevelRange
                val clamped = levelMb.coerceIn(range[0].toInt(), range[1].toInt())
                eq.setBandLevel(bandIndex.toShort(), clamped.toShort())
            }
        }
    }

    fun release() {
        runCatching { equalizer?.release() }
        runCatching { loudnessEnhancer?.release() }
        equalizer = null
        loudnessEnhancer = null
        attachedSessionId = 0
    }

    private fun defaultVirtualBands(): List<EqBandInfo> = listOf(60, 230, 910, 3600, 14000).mapIndexed { i, hz ->
        EqBandInfo(index = i, centerFreqHz = hz, levelMb = 0, minMb = -1500, maxMb = 1500)
    }
}
