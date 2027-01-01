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
    private var shuffled = emptyList<Int>()

    fun reset() {
        shuffled = emptyList()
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
        if (shuffled.size != rows.size || !rows.toSet().containsAll(shuffled)) {
            shuffled = rows.shuffled(random)
        }
        val start = shuffled.indexOf(current)
        for (distance in 1..shuffled.size) {
            val index = Math.floorMod(start + direction * distance, shuffled.size)
            val candidate = shuffled[index]
            if (candidate !in failed) return candidate
        }
        return null
    }
}
