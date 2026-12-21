package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Video
import com.hanestl.flule34.storage.storageId
import kotlin.random.Random

internal enum class QueueMode(val label: Int) {
    STOP(R.string.queue_stop), ALL(R.string.queue_all), ONE(R.string.queue_one), RANDOM(R.string.queue_random);

    val advances get() = this == ALL || this == RANDOM

    companion object {
        const val KEY = "queueMode"
        fun restore(value: String?) = entries.firstOrNull { it.name == value } ?: ALL
    }
}

internal enum class QueueMove { PICK, FORWARD, BACK }

internal sealed interface QueueStep {
    data object End : QueueStep
    data object Append : QueueStep
    data class Select(val index: Int) : QueueStep
}

// One cursor per session, kept in the same ViewModel as the actual playing item. IDs are
// site-qualified. Inspecting the next step never consumes a choice or reorders the shelf.
internal class QueueTraversal(private val random: Random = Random.Default) {
    private val visited = hashSetOf<String>()
    private val back = ArrayDeque<String>()
    private val forward = ArrayDeque<String>()
    private var reserved: String? = null
    private var newRound = false

    fun reset() {
        visited.clear()
        back.clear()
        forward.clear()
        reserved = null
        newRound = false
    }

    fun step(
        videos: List<Video>, index: Int, mode: QueueMode, complete: Boolean, invalid: Set<String>,
        backwards: Boolean = false,
    ): QueueStep {
        if (index !in videos.indices) return QueueStep.End
        if (mode == QueueMode.RANDOM) return randomStep(videos, index, complete, invalid, backwards)
        var target = index
        repeat(videos.size) {
            target += if (backwards) -1 else 1
            if (target !in videos.indices) {
                if (!backwards && !complete) return QueueStep.Append
                if (!complete || mode != QueueMode.ALL) return QueueStep.End
                target = if (backwards) videos.lastIndex else 0
            }
            if (videos[target].storageId !in invalid) return QueueStep.Select(target)
        }
        return QueueStep.End
    }

    fun preload(videos: List<Video>, index: Int, mode: QueueMode, complete: Boolean, invalid: Set<String>): Video? {
        if (!mode.advances) return null
        val step = step(videos, index, mode, complete, invalid) as? QueueStep.Select ?: return null
        return videos[step.index].takeUnless { step.index == index }
    }

    private fun randomStep(
        videos: List<Video>, index: Int, complete: Boolean, invalid: Set<String>, backwards: Boolean,
    ): QueueStep {
        val history = if (backwards) back else forward
        while (history.isNotEmpty()) {
            val id = history.last()
            val at = if (id in invalid) -1 else videos.indexOfFirst { it.storageId == id }
            if (at >= 0 && at != index) return QueueStep.Select(at)
            history.removeLast()
        }
        if (backwards) return QueueStep.End
        // An append must not reroll an already warmed candidate.
        reserved?.let { id ->
            val at = if (id in invalid) -1 else videos.indexOfFirst { it.storageId == id }
            if (at >= 0 && at != index) return QueueStep.Select(at)
            reserved = null
        }
        fun choose(restart: Boolean): Int {
            var count = 0
            var selected = -1
            for ((at, item) in videos.withIndex()) {
                if (at == index) continue
                val id = item.storageId
                if (id in invalid || (!restart && id in visited)) continue
                if (random.nextInt(++count) == 0) selected = at
            }
            return selected
        }
        var candidate = choose(false)
        newRound = candidate < 0
        if (newRound) {
            if (!complete) return QueueStep.Append
            candidate = choose(true)
            if (candidate < 0) return if (videos[index].storageId in invalid) QueueStep.End else QueueStep.Select(index)
        }
        reserved = videos[candidate].storageId
        return QueueStep.Select(candidate)
    }

    // Commit only after detail resolution. A rejected or cancelled request leaves both stacks intact.
    fun played(previous: Video?, current: Video, move: QueueMove) {
        val id = current.storageId
        val old = previous?.storageId
        if (old == id) return
        if (old == null) {
            visited.add(id)
            return
        }
        if (move == QueueMove.BACK && back.lastOrNull() == id) {
            back.removeLast()
            forward.addLast(old)
            return
        }
        // Keep the reservation when walking back, then forward to the original cursor.
        if (move == QueueMove.FORWARD && forward.lastOrNull() == id) {
            forward.removeLast()
        } else {
            forward.clear()
            if (move == QueueMove.FORWARD && reserved == id && newRound) visited.clear()
            else visited.add(old)
            visited.add(id)
            reserved = null
            newRound = false
        }
        back.addLast(old)
        if (back.size > 512) back.removeFirst()
    }
}
