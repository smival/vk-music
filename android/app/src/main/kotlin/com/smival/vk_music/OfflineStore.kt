package com.smival.vk_music

import android.content.Context
import androidx.media3.common.*
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.json.JSONArray
import java.io.File

internal fun Song.media() = MediaItem.Builder().setUri(url)
    .setMimeType(if (mp4) MimeTypes.AUDIO_MP4 else MimeTypes.APPLICATION_MPD).build()

// One cache per process. Keep the v5 directory and read its single entry in place.
internal class OfflineStore private constructor(context: Context) {
    companion object {
        @Volatile private var instance: OfflineStore? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: OfflineStore(context.applicationContext).also { instance = it }
        }
    }
    private val meta = context.getSharedPreferences("vk_offline", Context.MODE_PRIVATE)
    private val cache by lazy {
        SimpleCache(File(context.filesDir,"vk-dash"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
    }
    private val entries = mutableListOf<Song>()
    init {
        val old = meta.getString("playlist",null)
        if (old != null) {
            val label = trackText(meta.getString("title",null).orEmpty())
            val number = label.substringBefore(" · ").toIntOrNull() ?: 1
            entries.add(Song(label.substringBefore('\n').substringAfter(" · "),label.substringAfter('\n',""),
                "",0,emptyList(),old,meta.getBoolean("mp4",false),"",number))
        }
        val data = JSONArray(meta.getString("records","[]")!!)
        for (i in 0 until data.length()) {
            val r = data.getJSONArray(i)
            entries.add(Song(trackText(r.getString(2)),trackText(r.getString(1)),r.getString(3),r.getInt(5),
                emptyList(),r.getString(6),r.getBoolean(7),r.getString(4),r.getInt(0)))
        }
    }
    @Synchronized fun find(t: Song) = entries.firstOrNull {
        if (it.id.isEmpty()) it.name==t.name && it.artist==t.artist && it.number==t.number
        else it.id==t.id
    }
    // Reuse the stored audio for repeated occurrences, retaining every library position.
    @Synchronized fun list(library: List<Song>): List<Song> {
        if (library.isEmpty()) return entries.toList()
        val used = mutableSetOf<Song>()
        val rows = library.mapNotNull { t -> find(t)?.let {
            used.add(it)
            t.copy(url=it.url,mp4=it.mp4)
        } }
        return rows + entries.filterNot { it in used }
    }
    fun bytes() = cache.cacheSpace
    fun exportSource(cached: Boolean) = if (cached) {
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(null)
            .setCacheWriteDataSinkFactory(null)
    } else DefaultHttpDataSource.Factory()

    fun source(t: Song) = DefaultMediaSourceFactory(CacheDataSource.Factory().setCache(cache)
        .setUpstreamDataSourceFactory(null).setCacheWriteDataSinkFactory(null)).createMediaSource(t.media())

    fun save(t: Song, progress: (Int)->Unit) {
        if (find(t)!=null) return
        val data = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory())
        val task: Downloader = if (t.mp4) ProgressiveDownloader(t.media(),data) else DashDownloader(t.media(),data)
        task.download { _, _, percent -> if (percent >= 0) progress(percent.toInt()) }
        synchronized(this) {
            if (find(t)!=null) return
            val records = JSONArray(meta.getString("records","[]")!!)
            records.put(JSONArray().put(t.number).put(t.artist).put(t.name).put(t.duration).put(t.id)
                .put(t.seconds).put(t.url).put(t.mp4))
            check(meta.edit().putString("records",records.toString()).commit())
            entries.add(t.copy(options=emptyList(),covers=emptyList()))
        }
    }
    @Synchronized fun clear() {
        cache.keys.toList().forEach { cache.removeResource(it) }
        meta.edit().clear().commit()
        entries.clear()
    }
}
