package com.smival.vk_music

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import io.flutter.plugin.common.MethodChannel

class PlaybackService : Service() {
    companion object {
        var seek: ((Long) -> Unit)? = null
        var artwork: Pair<String,android.graphics.Bitmap>?=null
        var controls: MethodChannel? = null

        // All requests and service callbacks run on the main thread.
        private const val REQUEST = "playbackRequest"
        private var latestRequest = 0
        private var pendingStart = false
        private var stopRequested = false

        fun update(context: Context, intent: Intent) {
            val request = latestRequest + 1
            context.startForegroundService(intent.putExtra(REQUEST, request))
            latestRequest = request
            pendingStart = true
            stopRequested = false
        }

        fun stop(context: Context) {
            // Stopping before onStartCommand can leave Android waiting for startForeground.
            if (pendingStart) stopRequested = true
            else context.stopService(Intent(context, PlaybackService::class.java))
        }
    }
    private lateinit var session: MediaSession
    private val channel = "playback"
    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Музыка", NotificationManager.IMPORTANCE_LOW))
        session = MediaSession(this, "VKtest")
        session.setCallback(object : MediaSession.Callback() {
            override fun onSeekTo(pos: Long) { seek?.invoke(pos) }
            override fun onPlay() { controls?.invokeMethod("play", null) }
            override fun onPause() { controls?.invokeMethod("pause", null) }
            override fun onSkipToPrevious() { controls?.invokeMethod("previous", null) }
            override fun onSkipToNext() { controls?.invokeMethod("next", null) }
        })
        session.isActive = true
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val latest = intent?.getIntExtra(REQUEST, 0) == latestRequest
        val playing = intent?.getBooleanExtra("playing", false) == true
        val title = intent?.getStringExtra("title").orEmpty()
        val artist = intent?.getStringExtra("artist").orEmpty()
        val duration = intent?.getLongExtra("duration",0L) ?: 0L
        val position = intent?.getLongExtra("position",0L) ?: 0L
        val moving = intent?.getBooleanExtra("moving",false) == true
        val seekAction = if (intent?.getBooleanExtra("seekable",false) == true)
            PlaybackState.ACTION_SEEK_TO else 0L
        val cover=artwork?.takeIf{it.first==intent?.getStringExtra("artId")}?.second
        session.setMetadata(MediaMetadata.Builder()
            .apply {
                if(cover!=null) {
                    putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,cover)
                    putBitmap(MediaMetadata.METADATA_KEY_ART,cover)
                }
            }
            .putLong(MediaMetadata.METADATA_KEY_DURATION,duration)
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist).build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(seekAction or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_PLAY_PAUSE)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                position, if (moving) 1f else 0f, intent?.getLongExtra("time",0L) ?: 0L).build())
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, channel)
            .setContentIntent(launch).setSmallIcon(android.R.drawable.ic_media_play)
            .apply { if(cover!=null)setLargeIcon(cover) }
            .setContentTitle(title).setContentText(artist)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken))
            .setOnlyAlertOnce(true).build()
        startForeground(41, note)
        if (latest) {
            pendingStart = false
            if (stopRequested) {
                stopRequested = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        if (!playing) stopForeground(STOP_FOREGROUND_DETACH)
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        session.release()
        getSystemService(NotificationManager::class.java).cancel(41)
        super.onDestroy()
    }
}
