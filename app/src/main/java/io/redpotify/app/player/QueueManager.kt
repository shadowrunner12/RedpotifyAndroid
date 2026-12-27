package io.redpotify.app.player

import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.serialization.Serializable
import kotlin.random.Random

@Serializable
enum class RepeatMode {
    OFF,
    ALL,
    ONE
}

@Serializable
data class QueueSnapshot(
    val tracks: List<SpotifyTrack> = emptyList(),
    val currentIndex: Int = -1,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF
) {
    val currentTrack: SpotifyTrack?
        get() = tracks.getOrNull(currentIndex)
}

/**
 * Pure Kotlin queue state machine supporting shuffle/unshuffle, repeat (OFF/ALL/ONE),
 * play-next, append, remove, reorder, and gapless next-track peeking.
 */
class QueueManager(
    private val random: Random = Random.Default
) {
    private var originalOrder: MutableList<SpotifyTrack> = mutableListOf()
    private var activeQueue: MutableList<SpotifyTrack> = mutableListOf()
    private var currentIndex: Int = -1
    private var shuffleEnabled: Boolean = false
    private var repeatMode: RepeatMode = RepeatMode.OFF

    fun snapshot(): QueueSnapshot = QueueSnapshot(
        tracks = activeQueue.toList(),
        currentIndex = currentIndex,
        shuffleEnabled = shuffleEnabled,
        repeatMode = repeatMode
    )

    fun setQueue(tracks: List<SpotifyTrack>, startIndex: Int = 0, shuffle: Boolean = shuffleEnabled): SpotifyTrack? {
        originalOrder = tracks.toMutableList()
        shuffleEnabled = shuffle
        if (tracks.isEmpty()) {
            activeQueue.clear()
            currentIndex = -1
            return null
        }
        val clamped = startIndex.coerceIn(0, tracks.lastIndex)
        if (shuffle) {
            val first = tracks[clamped]
            val rest = tracks.filterIndexed { i, _ -> i != clamped }.shuffled(random)
            activeQueue = (listOf(first) + rest).toMutableList()
            currentIndex = 0
        } else {
            activeQueue = tracks.toMutableList()
            currentIndex = clamped
        }
        return currentTrack()
    }

    fun restore(snapshot: QueueSnapshot) {
        originalOrder = snapshot.tracks.toMutableList()
        activeQueue = snapshot.tracks.toMutableList()
        currentIndex = if (activeQueue.isEmpty()) -1 else snapshot.currentIndex.coerceIn(0, activeQueue.lastIndex)
        shuffleEnabled = snapshot.shuffleEnabled
        repeatMode = snapshot.repeatMode
    }

    fun currentTrack(): SpotifyTrack? = activeQueue.getOrNull(currentIndex)

    fun peekNext(): SpotifyTrack? {
        if (activeQueue.isEmpty()) return null
        return when {
            repeatMode == RepeatMode.ONE -> currentTrack()
            currentIndex + 1 < activeQueue.size -> activeQueue[currentIndex + 1]
            repeatMode == RepeatMode.ALL -> activeQueue.firstOrNull()
            else -> null
        }
    }

    fun next(fromAutoEnd: Boolean = false): SpotifyTrack? {
        if (activeQueue.isEmpty()) return null
        if (fromAutoEnd && repeatMode == RepeatMode.ONE) {
            return currentTrack()
        }
        return when {
            currentIndex + 1 < activeQueue.size -> {
                currentIndex++
                currentTrack()
            }
            repeatMode == RepeatMode.ALL -> {
                currentIndex = 0
                currentTrack()
            }
            else -> null
        }
    }

    fun previous(): SpotifyTrack? {
        if (activeQueue.isEmpty()) return null
        return when {
            currentIndex > 0 -> {
                currentIndex--
                currentTrack()
            }
            repeatMode == RepeatMode.ALL -> {
                currentIndex = activeQueue.lastIndex
                currentTrack()
            }
            else -> currentTrack()
        }
    }

    fun jumpTo(index: Int): SpotifyTrack? {
        if (index !in activeQueue.indices) return null
        currentIndex = index
        return currentTrack()
    }

    fun toggleShuffle(): QueueSnapshot {
        val current = currentTrack()
        shuffleEnabled = !shuffleEnabled
        if (activeQueue.isNotEmpty() && current != null) {
            if (shuffleEnabled) {
                val rest = activeQueue.filterIndexed { i, _ -> i != currentIndex }.shuffled(random)
                activeQueue = (listOf(current) + rest).toMutableList()
                currentIndex = 0
            } else {
                activeQueue = originalOrder.toMutableList()
                currentIndex = activeQueue.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
            }
        }
        return snapshot()
    }

    fun cycleRepeatMode(): RepeatMode {
        repeatMode = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        return repeatMode
    }

    fun playNext(track: SpotifyTrack) {
        if (activeQueue.isEmpty()) {
            setQueue(listOf(track), 0, shuffle = false)
            return
        }
        val insertAt = (currentIndex + 1).coerceAtMost(activeQueue.size)
        activeQueue.add(insertAt, track)
        originalOrder.add(track)
    }

    fun addToEnd(tracks: List<SpotifyTrack>) {
        if (tracks.isEmpty()) return
        if (activeQueue.isEmpty()) {
            setQueue(tracks, 0, shuffle = false)
            return
        }
        val existingIds = activeQueue.map { it.id }.toHashSet()
        val fresh = tracks.filter { it.id !in existingIds }
        activeQueue.addAll(fresh)
        originalOrder.addAll(fresh)
    }

    fun removeAt(index: Int) {
        if (index !in activeQueue.indices) return
        val removed = activeQueue.removeAt(index)
        originalOrder.remove(removed)
        when {
            activeQueue.isEmpty() -> currentIndex = -1
            index < currentIndex -> currentIndex--
            index == currentIndex -> currentIndex = currentIndex.coerceAtMost(activeQueue.lastIndex)
        }
    }

    fun move(fromIndex: Int, toIndex: Int) {
        if (fromIndex !in activeQueue.indices || toIndex !in activeQueue.indices || fromIndex == toIndex) return
        val item = activeQueue.removeAt(fromIndex)
        activeQueue.add(toIndex, item)
        currentIndex = when (currentIndex) {
            fromIndex -> toIndex
            in (fromIndex + 1)..toIndex -> currentIndex - 1
            in toIndex until fromIndex -> currentIndex + 1
            else -> currentIndex
        }
    }
}
