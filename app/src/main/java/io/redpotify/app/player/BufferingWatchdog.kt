package io.redpotify.app.player

/**
 * Pure JVM-testable watchdog detecting endless ExoPlayer `STATE_BUFFERING` stalls:
 * - Initial stall at `currentPositionMs <= 0L` after [initialThresholdTicks] seconds.
 * - Mid-playback rebuffer stall with no forward progress after [rebufferThresholdTicks] seconds.
 */
class BufferingWatchdog(
    private val initialThresholdTicks: Int = 10,
    private val rebufferThresholdTicks: Int = 12
) {
    private var initialStallTicks = 0
    private var rebufferStallTicks = 0
    private var lastObservedPositionMs = -1L

    fun reset() {
        initialStallTicks = 0
        rebufferStallTicks = 0
        lastObservedPositionMs = -1L
    }

    /**
     * Call once per second while checking buffering state.
     * Returns `true` when the player is stalled past the configured threshold.
     */
    fun onTick(
        isBuffering: Boolean,
        playWhenReady: Boolean,
        isPlaying: Boolean,
        isOffline: Boolean,
        hasStream: Boolean,
        hasError: Boolean,
        currentPositionMs: Long
    ): Boolean {
        if (isPlaying || isOffline || !hasStream || hasError || !playWhenReady || !isBuffering) {
            reset()
            return false
        }

        if (currentPositionMs <= 0L) {
            rebufferStallTicks = 0
            lastObservedPositionMs = 0L
            initialStallTicks++
            if (initialStallTicks >= initialThresholdTicks) {
                reset()
                return true
            }
            return false
        }

        initialStallTicks = 0
        if (currentPositionMs != lastObservedPositionMs) {
            lastObservedPositionMs = currentPositionMs
            rebufferStallTicks = 1
            return false
        }
        rebufferStallTicks++
        if (rebufferStallTicks >= rebufferThresholdTicks) {
            reset()
            return true
        }
        return false
    }
}
