package com.smival.vk_music

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup.LayoutParams
import android.widget.*
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.util.concurrent.Executors

@UnstableApi
class VkOfflineActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val meta by lazy { getSharedPreferences("vk_offline", MODE_PRIVATE) }
    private lateinit var cache: SimpleCache
    private lateinit var info: TextView
    private lateinit var title: TextView
    private lateinit var toggle: Button
    private lateinit var seek: SeekBar
    private lateinit var play: Button
    private lateinit var clear: Button
    private var player: ExoPlayer? = null
    private var loading = false
    @Volatile private var downloader: Downloader? = null
    @Volatile private var closed = false
    private var state = ""
    private fun media(url: String, mp4: Boolean) = MediaItem.Builder().setUri(url)
        .setMimeType(if(mp4) MimeTypes.AUDIO_MP4 else MimeTypes.APPLICATION_MPD).build()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        cache = SimpleCache(File(filesDir, "vk-dash"), NoOpCacheEvictor(), StandaloneDatabaseProvider(this))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad*3, pad, pad*2)
        }
        fun label(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 12, 0, 22)
            content.addView(this)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value
            isAllCaps = false
            setOnClickListener { action() }
            content.addView(this, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        label("ВК  /  Media3 · DASH / MP4", 17f)
        title = label(meta.getString("title", null) ?: "Пока нет сохранённого трека", 23f)
        info = label("", 16f)
        seek = SeekBar(this).apply {
            content.addView(this, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                    if (user) player?.seekTo(value.toLong())
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        toggle = button("Пауза") { player?.let { if (it.isPlaying) it.pause() else it.play() } }
        play = button("Играть только из кеша") { playOffline() }
        clear = button("Удалить кеш ВК") {
            releasePlayer()
            clearCache()
            title.text = "Пока нет сохранённого трека"
            state = ""
        }
        button("Назад") { finish() }
        setContentView(ScrollView(this).apply { addView(content) })
        handler.post(tick)
        val source = intent.getStringExtra("playlist")
        if(source != null) download(source, intent.getStringExtra("track").orEmpty())
    }


    private fun download(url: String, name: String) {
        if (meta.contains("playlist")) {
            state = "Для замены удалите сохранённый трек"
            return
        }
        loading = true
        title.text = name
        state = "Загружаю из ВК…"
        io.execute {
            try {
                clearCache()
                val http = DefaultHttpDataSource.Factory()
                val mp4 = intent.getBooleanExtra("mp4",false)
                if (!mp4) {
                    val uri = android.net.Uri.parse(url)
                    val manifest = DataSourceInputStream(http.createDataSource(), DataSpec(uri)).use {
                        DashManifestParser().parse(uri, it)
                    }
                    val expected = intent.getStringExtra("duration").orEmpty().split(":")
                        .fold(0L) { value, part -> value*60 + part.toLong() }
                    if (manifest.dynamic || kotlin.math.abs(manifest.durationMs/1000 - expected)>2) {
                        handler.post { state = "Длительность не совпала"; loading = false }
                        return@execute
                    }
                    for (i in 0 until manifest.periodCount) {
                        val sets = manifest.getPeriod(i).adaptationSets
                        if (sets.isEmpty() || sets.any { set -> set.type != C.TRACK_TYPE_AUDIO ||
                            set.representations.any { it.format.drmInitData != null } }) {
                            handler.post { state = "Нужен обычный аудиопоток без DRM"; loading = false }
                            return@execute
                        }
                    }
                }
                val data = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(http)
                val task: Downloader = if(mp4) ProgressiveDownloader(media(url,true), data)
                    else DashDownloader(media(url,false), data)
                downloader = task
                if (closed) return@execute
                task.download { _, _, percent ->
                    if (percent >= 0) handler.post { state = "Загрузка · ${percent.toInt()}%" }
                }
                if (closed) return@execute
                check(cache.cacheSpace > 0)
                Journal.add(Journal.Event.CACHE)
                check(meta.edit().putBoolean("mp4",mp4).putString("playlist",url).putString("title",name).commit())
                handler.post {
                    if(!closed) {
                        loading = false
                        state = "Сохранено"
                    }
                }
            } catch (e: Exception) {
                val cause = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is HttpDataSource.InvalidResponseCodeException }
                Journal.add(Journal.Event.CACHE_ERROR,(cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0)
                val problem = if (cause is HttpDataSource.InvalidResponseCodeException) "HTTP ${cause.responseCode}" else e.javaClass.simpleName
                if(!closed) handler.post { loading = false; state = "Ошибка · $problem" }
            } finally {
                downloader = null
            }
        }
    }

    private fun releasePlayer() {
        player?.release()
        player = null
    }

    private fun clearCache() {
        meta.edit().clear().commit()
        cache.keys.toList().forEach { cache.removeResource(it) }
    }

    private fun playOffline() {
        val url = meta.getString("playlist",null) ?: return
        releasePlayer()
        val data = CacheDataSource.Factory().setCache(cache)
            .setUpstreamDataSourceFactory(null).setCacheWriteDataSinkFactory(null)
        state = "Только кеш"
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(data)).build().apply {
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                setHandleAudioBecomingNoisy(true)
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Journal.add(Journal.Event.CACHE_ERROR,error.errorCode)
                        state = "Ошибка кеша · ${error.errorCode}"
                    }
                })
                setMediaItem(media(url,meta.getBoolean("mp4",false)))
                prepare()
                playWhenReady = true
            }
    }
    private fun time(ms: Long): String = "%d:%02d".format(ms/60000, ms/1000%60)
    private val tick = object : Runnable {
        override fun run() {
            val p = player
            val duration = (p?.duration ?: 0L).coerceAtLeast(0)
            val pos = p?.currentPosition ?: 0L
            val status = when {
                p == null -> ""
                p.isPlaying -> "Играет"
                p.playbackState == Player.STATE_ENDED -> "Завершено"
                p.playbackState == Player.STATE_BUFFERING -> "Подготовка"
                else -> "Пауза"
            }
            play.isEnabled = !loading && meta.contains("playlist")
            clear.isEnabled = !loading && cache.cacheSpace>0
            toggle.isEnabled = p != null
            toggle.text = if (p?.isPlaying == true) "Пауза" else "Продолжить"
            seek.max = duration.toInt()
            seek.progress = pos.toInt()
            info.text = "$state  $status\n${time(pos)} / ${time(duration)}\nКеш ВК · ${cache.cacheSpace} байт"
            handler.postDelayed(this, 500)
        }
    }
    override fun onStop() {
        player?.pause()
        super.onStop()
    }
    override fun onDestroy() {
        closed = true
        handler.removeCallbacks(tick)
        releasePlayer()
        downloader?.cancel()
        io.execute { cache.release() }
        io.shutdown()
        super.onDestroy()
    }
}
