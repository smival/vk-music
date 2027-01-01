package com.smival.vk_music

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

internal object CoverLinks {
    private val roots=listOf("userapi.com","vkuseraudio.net","vk-cdn.net","vk.com","vk.ru","vk.me","vkuserphoto.ru","vk-cdn.ru","vkuser.net","vkuseraudio.ru")
    fun read(value:Any?):List<String> {
        val parts=when(value){
            is String -> value.replace("\\/","/").split(Regex(",(?=\\s*https://)"))
            is JSONArray -> (0 until value.length()).map{value.optString(it)}
            else -> emptyList()
        }
        return parts.map{it.trim().replace("&amp;","&")}.filter { raw ->
            val u=runCatching { URI(raw) }.getOrNull() ?: return@filter false
            val host=u.host?.lowercase() ?: return@filter false
            u.scheme=="https" && u.port in listOf(-1,443) && u.rawUserInfo==null &&
                roots.any{host==it || host.endsWith(".$it")}
        }.distinct().takeLast(3).reversed()
    }
}

// Aggregate shapes only. Epoch-like numbers may also be IDs or release dates.
internal class TrackFields(private val now:Long=System.currentTimeMillis()/1000) {
    private val counts=sortedMapOf<Int,IntArray>()
    private val previous=mutableMapOf<Int,Long>()
    private val names=listOf("date","added_at","date_added","add_date","added","release_date","album","genre","lyrics","subtitle","artists","explicit")
    private val present=IntArray(names.size)
    fun inspect(item:JSONArray){
        val seen=mutableSetOf<Int>()
        for(slot in 6 until item.length()){
            val v=item.opt(slot)
            if(v==null || v==JSONObject.NULL || v=="") continue
            val row=counts.getOrPut(slot){IntArray(7)}
            val type=when(v){is Number->0;is JSONObject->1;is JSONArray->2;else->3}
            row[type]++
            if(v is JSONObject) {
                names.forEachIndexed { i,key -> if(!v.isNull(key))seen.add(i) }
            }
            val number=when(v){is Number->v.toLong();is String->v.toLongOrNull();else->null} ?:continue
            val epoch=if(number>999999999999L)number/1000 else number
            if(epoch !in 1136073600L..now) continue
            row[4]++
            previous.put(slot,epoch)?.let{if(epoch<it)row[5]++ else if(epoch>it)row[6]++}
        }
        seen.forEach{present[it]++}
    }
    fun summary()=counts.map{(slot,row)->intArrayOf(slot,*row)}
    fun log(){
        summary().forEach{ Journal.add(Journal.Event.SHAPE,*it) }
        Journal.add(Journal.Event.TAGS,*present)
    }
}
