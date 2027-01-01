package com.smival.vk_music

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import com.smival.vk_music.Journal.Event
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object Mp4Probe {
    fun matches(expected: Int, durationMs: Long, audio: Boolean, video: Boolean, drm: Boolean) =
        expected > 0 && durationMs > 0 && kotlin.math.abs(durationMs - expected * 1000L) <= 2000 &&
            audio && !video && !drm

    // Called on the resolver worker. Prepare without playback or audio focus.
    fun check(context: Context, url: String, expected: Int, index: Int): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper())
        val handler = Handler(Looper.getMainLooper())
        val done = CountDownLatch(1)
        var player: ExoPlayer? = null
        var accepted = false
        handler.post {
            try {
                val p = ExoPlayer.Builder(context.applicationContext).build()
                player = p
                p.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Journal.add(Event.MP4_ERROR, index, error.errorCode)
                        done.countDown()
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state != Player.STATE_READY || done.count == 0L) return
                        val groups = p.currentTracks.groups
                        val audio = groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                        val video = groups.any { it.type == C.TRACK_TYPE_VIDEO }
                        val drm = groups.any { group ->
                            (0 until group.length).any { group.getTrackFormat(it).drmInitData != null }
                        }
                        val duration = p.duration
                        Journal.add(Event.MP4_INFO, index, expected, if (duration > 0) (duration / 1000).toInt() else -1,
                            audio.compareTo(false), video.compareTo(false), drm.compareTo(false))
                        accepted = matches(expected, duration, audio, video, drm)
                        done.countDown()
                    }
                })
                p.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.AUDIO_MP4).build())
                p.prepare()
            } catch (_: Exception) {
                Journal.add(Event.MP4_ERROR, index, -1)
                done.countDown()
            }
        }
        try {
            if (done.await(10, TimeUnit.SECONDS)) return accepted
            Journal.add(Event.TIMEOUT, index)
            return false
        } finally {
            handler.post { player?.release() }
        }
    }
}
