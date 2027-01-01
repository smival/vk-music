package com.smival.vk_music

import org.json.JSONArray
import org.junit.Test
import org.junit.Assert.*

class TrackExportTest {
    @Test fun fullLibraryWithoutPrivateFields() {
        val t=Song("Трек \"Mix\"","Artist, A","3:14",194,listOf("private"),"private",true,"private",1,listOf("private"))
        val text=exportTracks((1..413).map{t.copy(number=it)})
        assertFalse(text.contains("private"))
        val rows=JSONArray(text)
        assertEquals(413,rows.length())
        for(i in 0 until rows.length()){
            val r=rows.getJSONArray(i)
            assertEquals(4,r.length())
            assertEquals(i+1,r.getInt(0))
            assertEquals(t.artist,r.getString(1))
            assertEquals(t.name,r.getString(2))
            assertEquals(t.duration,r.getString(3))
        }
    }
}
