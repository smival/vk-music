package com.smival.vk_music

internal enum class Mode { LOOP, SHUFFLE, ONE }

// Positions, not song IDs: duplicate rows are independent queue entries.
internal class PlaybackOrder(private val random: kotlin.random.Random = kotlin.random.Random.Default) {
    var mode = Mode.LOOP
        set(value) {
            if (field != value) reset()
            field = value
        }
    private val failed = mutableSetOf<Int>()
    private val history = mutableListOf<Int>()
    private val remaining = mutableSetOf<Int>()

    fun reset() {
        history.clear()
        remaining.clear()
        failed.clear()
    }

    fun playing() = failed.clear()

    fun step(rows: List<Int>, current: Int, direction: Int = 1,
             ended: Boolean = false, broken: Boolean = false): Int? {
        if (broken) {
            failed.add(current)
            if (mode == Mode.ONE) return null
        } else if (ended && mode == Mode.ONE) return current
        val available = rows.filterNot { it in failed }
        if (available.isEmpty()) return null
        if (mode != Mode.SHUFFLE) {
            return if (direction < 0) available.lastOrNull { it < current } ?: available.last()
                   else available.firstOrNull { it > current } ?: available.first()
        }
        if (direction < 0) {
            while (history.isNotEmpty()) {
                val prior = history.removeAt(history.lastIndex)
                if (prior in available) return prior
            }
        }
        remaining.retainAll(available.toSet())
        remaining.remove(current)
        if (remaining.isEmpty()) remaining.addAll(available.filter { it != current })
        if (remaining.isEmpty()) return available.first()
        if (current !in failed) {
            history.add(current)
            if (history.size > rows.size) history.removeAt(0)
        }
        return remaining.random(random).also { remaining.remove(it) }
    }
}
