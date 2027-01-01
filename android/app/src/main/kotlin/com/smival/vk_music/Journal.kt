package com.smival.vk_music

import android.content.Context
import android.os.Build
import android.webkit.WebView
import java.io.File
import java.time.Instant

// Only fixed event names and numeric counters. No exception text, media URLs or account details.
object Journal {
    enum class Event { START, LOGIN, LOGIN_ERROR, LOGOUT, SYNC, HTTP, PAGE, TOTAL, SAVED, RESTORED, EMPTY, SESSION, FORMAT, INCOMPLETE, NETWORK, TIMEOUT, PLAYER, PLAYING, PAUSE, ENDED, PLAYER_ERROR, SOURCE, NO_SOURCE, CACHE, CACHE_ERROR, EXPORT, EXPORT_ERROR, WEBVIEW, FIELD, CANDIDATES, MEDIA_HTTP, DURATION_MISMATCH, DASH_READY, MP4_INFO, MP4_ERROR, MP4_READY, CACHE_PLAY, SEEK, UNSUPPORTED, SHAPE, TAGS, ART, ART_ERROR }
    private lateinit var file: File
    @Synchronized fun init(c:Context) {
        file=File(c.filesDir,"diagnostics.txt")
        val code=c.packageManager.getPackageInfo(c.packageName,0).versionCode
        add(Event.START,code,Build.VERSION.SDK_INT)
        add(Event.WEBVIEW,WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull() ?: 0)
    }
    @Synchronized fun add(event:Event,vararg numbers:Int) {
        if(!::file.isInitialized)return
        runCatching {
            if(file.length()>64000) file.writeText(file.readLines().takeLast(500).joinToString("\n",postfix="\n"))
            file.appendText("${Instant.now()} ${event.name} ${numbers.joinToString(" ")}\n")
        }
    }
    @Synchronized fun read():String = "VKtest · UTC\nSTART = build, Android API · PAGE = offset, count · PLAYER = index\nFIELD = slot, CDN, DASH, HLS, HTTPS · SOURCE = tracks with candidates\nMEDIA_HTTP = index, HTTP status, type (1 DASH, 2 XML, 3 binary, 4 MP4, 5 HLS, 0 other)\nART = tracks with accepted cover links; ART_ERROR = failed cover request\nSHAPE = slot, numbers, objects, arrays, other, possible timestamps, descending, ascending\nTAGS = date, added_at, date_added, add_date, added, release_date, album, genre, lyrics, subtitle, artists, explicit (counts in objects)\nMP4_INFO = index, expected seconds, measured seconds, audio, video, DRM\n"+
        runCatching{file.readText()}.getOrDefault("")
    @Synchronized fun clear(){ file.writeText("") }
}
