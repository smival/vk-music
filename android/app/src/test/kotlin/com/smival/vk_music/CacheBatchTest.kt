package com.smival.vk_music

import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class CacheBatchTest {
    private fun song(id: String, number: Int, url: String="url") =
        Song(id,"","",42,emptyList(),url,true,id,number)

    @Test fun countsPositionsAndSkipsSaved() {
        val ids=mutableListOf<String>()
        val job=CacheBatch(listOf(song("a",1),song("b",2),song("a",3),song("c",4,""),song("d",5)),
            {it.id=="b"},{true}) { ids.add(it.id);it.id=="d" }
        job.start(Executor { it.run() })
        assertEquals(listOf("a","d"),ids)
        assertEquals(listOf(0,2,1,0),job.status())
    }

    @Test fun threeWorkersAndStop() {
        val pool=Executors.newFixedThreadPool(6)
        val started=CountDownLatch(3)
        val gate=CountDownLatch(1)
        val count=AtomicInteger()
        val job=CacheBatch((1..12).map{song("s$it",it)},{false},{true}) {
            count.incrementAndGet();started.countDown();gate.await(3,TimeUnit.SECONDS);true
        }
        try {
            job.start(pool)
            assertTrue(started.await(3,TimeUnit.SECONDS))
            job.stop()
        } finally {
            gate.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(4,TimeUnit.SECONDS))
        }
        assertEquals(3,count.get())
        assertEquals(listOf(0,0,0,1),job.status())
    }

    @Test fun lowSpace() {
        val job=CacheBatch(listOf(song("a",1)),{false},{false}) { error("unexpected") }
        job.start(Executor { it.run() })
        assertEquals(listOf(0,0,0,2),job.status())
    }
}
