package com.smival.vk_music

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** One job per audio ID, one outcome per original library position. */
internal class CacheBatch(
    rows: List<Song>,
    cached: (Song) -> Boolean,
    private val spaceAvailable: () -> Boolean,
    private val fetch: (Song) -> Boolean
) {
    private val pending = rows.filterNot(cached)
    private val jobs = pending.groupBy { it.id.ifEmpty { "#${it.number}" } }.values.iterator()
    private val workers = AtomicInteger(3)
    private val failed = AtomicInteger()
    private val unavailable = AtomicInteger()
    @Volatile private var reason = 0
    val running get() = workers.get() > 0
    @Synchronized fun stop() { if (running && reason == 0) reason = 1 }
    fun status() = listOf(if (running) 1 else 0, failed.get(), unavailable.get(), reason)

    @Synchronized private fun next(): List<Song>? {
        if (reason != 0 || !jobs.hasNext()) return null
        if (!spaceAvailable()) {
            reason = 2
            return null
        }
        return jobs.next()
    }

    fun start(executor: Executor) {
        repeat(workers.get()) {
            executor.execute {
                try {
                    while (true) {
                        val group = next() ?: break
                        val song = group.firstOrNull { it.options.isNotEmpty() || it.url.isNotEmpty() }
                        if (song == null) unavailable.addAndGet(group.size)
                        else if (!runCatching { fetch(song) }.getOrDefault(false)) failed.addAndGet(group.size)
                    }
                } finally {
                    workers.decrementAndGet()
                }
            }
        }
    }
}
