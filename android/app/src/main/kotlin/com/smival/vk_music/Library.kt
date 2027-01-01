package com.smival.vk_music

import android.webkit.CookieManager
import org.json.*
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import com.smival.vk_music.Journal.Event

class SyncFailure(val event: Event) : Exception()
data class Song(val name:String,val artist:String,val duration:String,val seconds:Int,val options:List<String>,var url:String="",var mp4:Boolean=false,val id:String="",val number:Int=0,val covers:List<String> = emptyList())
data class Snapshot(val rows:String,val queue:List<Song>)

class Library {
    private fun fetch(path:String,post:String?=null):String {
        val url="https://m.vk.ru/$path"
        val c=URL(url).openConnection() as HttpsURLConnection
        try {
            c.connectTimeout=12000
            c.readTimeout=30000
            c.instanceFollowRedirects=false
            c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36")
            val manager=CookieManager.getInstance()
            val session=manager.getCookie(url)
            if(session.isNullOrEmpty()) throw SyncFailure(Event.SESSION)
            c.setRequestProperty("Cookie",session)
            if(post!=null){
                c.setRequestProperty("X-Requested-With","XMLHttpRequest")
                c.setRequestProperty("Content-Type","application/x-www-form-urlencoded")
                c.doOutput=true
                c.outputStream.use{it.write(post.toByteArray())}
            }
            val code=c.responseCode
            Journal.add(Event.HTTP,code)
            c.headerFields.entries.filter{it.key.equals("Set-Cookie",true)}.flatMap{it.value}.forEach{manager.setCookie(url,it)}
            if(code in 300..399 || code==401 || code==403) throw SyncFailure(Event.SESSION)
            if(code!=200)throw SyncFailure(Event.NETWORK)
            return c.inputStream.bufferedReader().use{it.readText()}
        } finally {c.disconnect()}
    }

    fun sync(onRow: (Song) -> Unit = {}): Snapshot {
        Journal.add(Event.SYNC)
        val page=fetch("music?section=my").replace("&quot;","\"").replace("\\\"","\"")
        val owner=Regex(""""statsMeta"\s*:\s*\{[^}]{0,200}?"id"\s*:\s*"?([1-9]\d*)""").find(page)?.groupValues?.get(1)
            ?: throw SyncFailure(Event.SESSION)
        val rows=JSONArray()
        val queue=mutableListOf<Song>()
        var offset=0
        var expected=-1
        val diagnostics=TrackFields()
        val shapes=mutableMapOf<Int,IntArray>()
        do {
            val json=fetch("audio","act=load_section&owner_id=$owner&playlist_id=-1&offset=$offset&type=playlist&is_loading_all=1")
            val block=JSONObject(json).optJSONArray("data")?.optJSONObject(0) ?: throw SyncFailure(Event.FORMAT)
            if(block.optString("ownerId")!=owner) throw SyncFailure(Event.SESSION)
            val list=block.getJSONArray("list")
            val total=block.getInt("totalCount")
            if(expected<0)expected=total
            if(total!=expected)throw SyncFailure(Event.INCOMPLETE)
            Journal.add(Event.PAGE,offset,list.length())
            for(i in 0 until list.length()){
                val item=list.getJSONArray(i)
                val seconds=item.getInt(5)
                val duration=if(seconds>=3600)"%d:%02d:%02d".format(java.util.Locale.ROOT,seconds/3600,seconds/60%60,seconds%60)
                  else "%d:%02d".format(java.util.Locale.ROOT,seconds/60,seconds%60)
                val name=trackText(item.getString(3))
                val artist=trackText(item.getString(4))
                val id="${item.getLong(1)}_${item.getLong(0)}"
                for(slot in 0 until item.length()){
                    val value=item.optString(slot)
                    if(!value.contains("https",true) && !value.contains("dash",true))continue
                    val counts=shapes.getOrPut(slot){IntArray(4)}
                    if(value.contains("okcdn.ru") || value.contains("mycdn.me"))counts[0]++
                    if(value.contains("dash",true))counts[1]++
                    if(value.contains("m3u8",true))counts[2]++
                    if(value.contains("https",true))counts[3]++
                }
                diagnostics.inspect(item)
                val source=StreamFinder.candidates(item)
                queue.add(Song(name,artist,duration,seconds,source,id=id,number=queue.size+1,covers=CoverLinks.read(item.opt(14))))
                onRow(queue.last())
                rows.put(JSONArray().put(rows.length()+1).put(artist).put(name).put(duration).put(id).put(""))
            }
            if(rows.length()>=expected || !block.optBoolean("hasMore"))break
            val next=block.getInt("nextOffset")
            if(next<=offset || list.length()==0)throw SyncFailure(Event.INCOMPLETE)
            offset=next
        }while(true)
        Journal.add(Event.TOTAL,rows.length(),expected)
        if(expected!=rows.length())throw SyncFailure(Event.INCOMPLETE)
        shapes.forEach{(slot,counts)->Journal.add(Event.FIELD,slot,*counts)}
        diagnostics.log()
        Journal.add(Event.ART,queue.count{it.covers.isNotEmpty()})
        Journal.add(Event.SOURCE,queue.count{it.options.isNotEmpty()})
        return Snapshot(rows.toString(),queue)
    }

}
