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
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File

// One short progressive file. No WebView or VK session required.
@UnstableApi
class NativePlayerActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var cache: SimpleCache
    private lateinit var info: TextView
    private lateinit var offline: Button
    private lateinit var toggle: Button
    private lateinit var seek: SeekBar
    private var player: ExoPlayer? = null
    private var mode = "Ожидание"
    private var failure = ""
    private val key = "poc6-ruen-brothers-free-as-the-birds-v1"
    private val source = "http://127.0.0.1:18965/track.mp3"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        cache = SimpleCache(File(filesDir, "poc6"), NoOpCacheEvictor(), StandaloneDatabaseProvider(this))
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
        label("POC 6  /  Media3 ExoPlayer", 16f)
        label("Free As the Birds", 28f)
        label("Ruen Brothers · MP3 · 320 кбит/с", 17f)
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
        offline = button("Только из кеша") { play(true) }
        button("Поток с Mac + кеш") { play(false) }
        button("Очистить кеш этого трека") {
            releasePlayer()
            cache.removeResource(key)
            mode = "Ожидание"
            failure = ""
        }
        button("Назад") { finish() }
        setContentView(ScrollView(this).apply { addView(content) })
        handler.post(tick)
    }

    private fun releasePlayer() {
        player?.release()
        player = null
    }

    private fun play(local: Boolean) {
        releasePlayer()
        failure = ""
        mode = if (local) "Кеш без сети" else "HTTP + кеш"
        val data = CacheDataSource.Factory().setCache(cache)
        if (local) {
            data.setUpstreamDataSourceFactory(null).setCacheWriteDataSinkFactory(null)
        } else {
            data.setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory())
        }
        // Buffer the entire 159 s test track while playing. Not for arbitrary playlists.
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(180000, 190000, 800, 1500)
            .setPrioritizeTimeOverSizeThresholds(true).build()
        player = ExoPlayer.Builder(this)
            .setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(data)).build().apply {
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                setHandleAudioBecomingNoisy(true)
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Journal.add(Journal.Event.CACHE_ERROR,error.errorCode)
                        failure = if (local) "Кеш недоступен" else "Проверьте сервер и ADB reverse"
                    }
                })
                setMediaItem(MediaItem.Builder().setUri(source).setCustomCacheKey(key).build())
                prepare()
                playWhenReady = true
            }
    }

    private fun time(ms: Long): String = "%d:%02d".format(ms/60000, ms/1000%60)
    private val tick = object : Runnable {
        override fun run() {
            val p = player
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            val saved = cache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong())
            val full = length > 0 && cache.isCached(key, 0, length)
            val duration = (p?.duration ?: 0L).coerceAtLeast(0)
            val pos = p?.currentPosition ?: 0L
            val status = when {
                failure.isNotEmpty() -> failure
                p == null -> "Готов"
                p.isPlaying -> "Играет"
                p.playbackState == Player.STATE_ENDED -> "Завершено"
                p.playbackState == Player.STATE_BUFFERING -> "Буферизация"
                else -> "Пауза"
            }
            offline.isEnabled = full
            toggle.isEnabled = p != null && failure.isEmpty()
            toggle.text = if (p?.isPlaying == true) "Пауза" else "Продолжить"
            seek.max = duration.toInt()
            seek.progress = pos.toInt()
            info.text = "$mode · $status\n${time(pos)} / ${time(duration)}\nКеш $saved / ${if(length>0) length else "?"} байт · ${if(full) "100%" else "неполный"}"
            handler.postDelayed(this, 500)
        }
    }
    override fun onStop() {
        player?.pause()
        super.onStop()
    }
    override fun onDestroy() {
        handler.removeCallbacks(tick)
        releasePlayer()
        cache.release()
        super.onDestroy()
    }
}
