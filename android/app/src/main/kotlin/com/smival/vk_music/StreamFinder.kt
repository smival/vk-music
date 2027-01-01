package com.smival.vk_music

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Plain media references only. Never export the metadata or request arbitrary links. */
internal object StreamFinder {
    private val excluded = Regex("cover|thumb|image|banner|tracking|click|pixel|preview|advert|preroll|album|poster|avatar|lyrics", RegexOption.IGNORE_CASE)
    private val media = Regex("dash|manifest|playback|stream|audio|playlist|source|mpd", RegexOption.IGNORE_CASE)
    private val embedded = Regex("""https://[^\s"'<>|\\]+""")
    private val ignored = Regex("""\.(?:png|webp|jpe?g|gif|m4s|ts|m3u8|mp3)$""",RegexOption.IGNORE_CASE)

    fun candidates(item:JSONArray):List<String> {
        val found=linkedMapOf<String,Int>()
        fun visit(value:Any?,slot:Int,field:String,depth:Int) {
            if(depth>7 || excluded.containsMatchIn(field))return
            when(value){
                is JSONObject -> for(key in value.keys()) visit(value.opt(key),slot,"$field/$key",depth+1)
                is JSONArray -> for(j in 0 until value.length()) visit(value.opt(j),slot,field,depth+1)
                is String -> {
                    val s=value.trim()
                    if(!s.contains("https",true))return
                    if(s.startsWith("{") || s.startsWith("[")){
                        val nested=runCatching{JSONTokener(s).nextValue()}.getOrNull()
                        if(nested is JSONArray || nested is JSONObject){
                            visit(nested,slot,field,depth+1)
                            return
                        }
                    }
                    val plain=s.replace("\\/","/").replace("&amp;","&")
                    for(match in embedded.findAll(plain)){
                        val url=match.value
                        val uri=runCatching{URI(url)}.getOrNull() ?:continue
                        val host=uri.host?.lowercase() ?:continue
                        if(uri.userInfo!=null || uri.port !in listOf(-1,443) ||
                            !(host.endsWith(".okcdn.ru") || host.endsWith(".mycdn.me")))continue
                        val path=uri.path.orEmpty()
                        if(ignored.containsMatchIn(path) || excluded.containsMatchIn(path))continue
                        val priority=when {
                            field.contains("dash",true) || path.endsWith(".mpd",true) -> 0
                            media.containsMatchIn(path) || media.containsMatchIn(field) -> 1
                            slot==2 || slot==12 && !field.contains("/ads/",true) -> 2
                            else -> continue
                        }
                        found[url]=minOf(priority,found[url]?:priority)
                    }
                }
            }
        }
        // Rank addresses for one track. The library itself is never sorted or deduplicated.
        for(i in 0 until item.length())if(i !in listOf(3,4,14))visit(item.opt(i),i,"",0)
        return found.keys.sortedBy{found[it]}.take(3)
    }
}
