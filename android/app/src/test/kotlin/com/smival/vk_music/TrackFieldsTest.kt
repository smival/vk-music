package com.smival.vk_music

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class TrackFieldsTest {
    @Test fun covers() {
        val a="https://sun1.userapi.com/photo.jpg?w=80&amp;h=80"
        val b="https://sun2.userapi.com/b.jpg?size=300,300"
        assertEquals(listOf(b,a.replace("&amp;","&")),CoverLinks.read("$a,$b"))
        assertEquals(listOf(b),CoverLinks.read(JSONArray().put(b).put(b)))
        for(url in listOf("http://sun1.userapi.com/a","https://userapi.com.evil.test/x",
            "https://x@vk.ru/a","https://vk.ru:8443/b","file:///abc",""))assertTrue(CoverLinks.read(url).isEmpty())
    }

    @Test fun aggregateOnly() {
        val d=TrackFields(1800000000)
        for(n in listOf(1700000000L,1600000000000L,1650000000L,42L)){
            d.inspect(JSONArray().put(9,n).put(10,JSONObject().put("added_at",n)))
        }
        assertArrayEquals(intArrayOf(9,4,0,0,0,3,1,1),d.summary()[0])
        assertArrayEquals(intArrayOf(10,0,4,0,0,0,0,0),d.summary()[1])
    }
}
