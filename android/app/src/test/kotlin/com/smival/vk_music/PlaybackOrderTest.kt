package com.smival.vk_music

import org.junit.Test
import org.junit.Assert.*

class PlaybackOrderTest {
    private val order = PlaybackOrder(kotlin.random.Random(7))
    private val rows = listOf(0, 2, 3, 6)
    @Test fun loopAndBroken() {
        assertEquals(0,order.step(rows,6,ended=true))
        assertEquals(6,order.step(rows,0,-1))
        assertEquals(2,order.step(rows,0))
        assertEquals(3,order.step(rows,2,broken=true))
        assertEquals(6,order.step(rows,3,broken=true))
        order.playing()
        assertEquals(3,order.step(rows,6,-1))
    }
    @Test fun shuffleDoesNotStall() {
        order.mode=Mode.SHUFFLE
        val visited=mutableSetOf<Int>()
        var i:Int?=2
        while(i!=null){
            assertTrue(visited.add(i))
            i=order.step(rows,i,broken=true)
        }
        assertEquals(rows.toSet(),visited)
    }
    @Test fun historyAndCycle() {
        order.mode=Mode.SHUFFLE
        val next=order.step(rows,0)!!
        assertNotEquals(0,next)
        assertEquals(0,order.step(rows,next,-1))
    }
    @Test fun shuffleRetracesBothDirectionsAcrossWrap() {
        order.mode = Mode.SHUFFLE
        val path = mutableListOf(rows.first())
        repeat(rows.size) { path.add(order.step(rows, path.last())!!) }
        assertEquals(rows.first(), path.last())
        assertEquals(rows.toSet(), path.dropLast(1).toSet())
        for (i in path.lastIndex downTo 1) assertEquals(path[i-1], order.step(rows, path[i], -1))
        for (i in 1..path.lastIndex) assertEquals(path[i], order.step(rows, path[i-1]))
    }
    @Test fun stopOnFailure() {
        order.mode=Mode.ONE
        assertEquals(3,order.step(rows,3,ended=true))
        assertNull(order.step(rows,3,broken=true))
        assertEquals(6,order.step(rows,3))
    }
    @Test fun allBroken() {
        assertEquals(0,order.step(listOf(0),0,ended=true))
        for (i in rows.dropLast(1)) assertNotNull(order.step(rows,i,broken=true))
        assertNull(order.step(rows,6,broken=true))
    }
}
