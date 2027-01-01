package com.smival.vk_music

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class StreamFinderTest {
    private fun record(value:Any,slot:Int=12)=JSONArray().put(slot,value)
    @Test fun nestedAndExtensionless(){
        val url="https://music.okcdn.ru/play?id=1&format=2"
        val meta=JSONObject().put("stream",JSONArray().put(url))
        assertEquals(listOf(url),StreamFinder.candidates(record(meta.toString(),22)))
        assertEquals(listOf(url),StreamFinder.candidates(record("field|$url|end")))
    }
    @Test fun rejectUnrelatedUrls(){
        for(url in listOf("https://a.okcdn.ru.example.com/audio","https://a.okcdn.ru/cover.jpg","http://a.okcdn.ru/audio","https://a.mycdn.me:8080/stream","https://user@a.okcdn.ru/stream")){
            assertTrue(StreamFinder.candidates(record(url)).isEmpty())
        }
        val url="https://a.okcdn.ru/stream"
        assertTrue(StreamFinder.candidates(record(JSONObject().put("tracking",url))).isEmpty())
        assertTrue(StreamFinder.candidates(record(url,3)).isEmpty())
    }
    @Test fun preferDashAndKeepScope(){
        val dash="https://m.mycdn.me/main.mpd"
        val other="https://m.mycdn.me/play"
        assertEquals(listOf(dash,other),StreamFinder.candidates(record(JSONArray().put(other).put(dash).put(dash))))
        assertTrue(StreamFinder.candidates(JSONArray()).isEmpty())
    }
    @Test fun mp4Candidates(){
        val url="https://music.okcdn.ru/audio/file.mp4"
        assertEquals(listOf(url),StreamFinder.candidates(record(url)))
        assertTrue(StreamFinder.candidates(record(JSONObject().put("preview",url))).isEmpty())
    }
    @Test fun requireFullAudio(){
        assertTrue(Mp4Probe.matches(194,194100,true,false,false))
        assertFalse(Mp4Probe.matches(194,30000,true,false,false))
        assertFalse(Mp4Probe.matches(194,-1,true,false,false))
        assertFalse(Mp4Probe.matches(194,194000,true,true,false))
        assertFalse(Mp4Probe.matches(194,194000,false,false,false))
        assertFalse(Mp4Probe.matches(194,194000,true,false,true))
    }
}
