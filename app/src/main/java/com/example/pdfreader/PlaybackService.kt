package com.example.pdfreader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps reading with the screen off, and provides lock screen, headset and notification controls. */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private lateinit var wake: PowerManager.WakeLock

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        Library.init(this); Player.init(this)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pdfreader:playback")
        wake.setReferenceCounted(false)
        session = MediaSession(this, "PDFReader").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = Player.play()
                override fun onPause() = Player.pause()
                override fun onStop() = Player.pause()
                override fun onSkipToNext() = Player.skip(1)
                override fun onSkipToPrevious() = Player.skip(-1)
                override fun onFastForward() = Player.skip(1)
                override fun onRewind() = Player.skip(-1)
            })
            isActive = true
        }
        scope.launch {
            Player.state.map { it.playing to it.bookId }.distinctUntilChanged().collect { (playing, book) ->
                if (book == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } else show(playing)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PLAY_PAUSE -> Player.toggle()
            NEXT -> Player.skip(1)
            PREVIOUS -> Player.skip(-1)
        }
        // A started service must enter the foreground, even if playback was paused again already.
        show(Player.state.value.playing, starting = true)
        if (Player.state.value.bookId == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        return START_NOT_STICKY
    }

    private fun show(playing: Boolean, starting: Boolean = false) {
        val book = Library.books.value.find { it.id == Player.state.value.bookId }
        val title = book?.title ?: getString(R.string.app_name)
        val cover = book?.let { Library.cover(it.id) }?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, Tts.voices[Player.state.value.voice].name)
            .apply { if (cover != null) putBitmap(MediaMetadata.METADATA_KEY_ART, cover) }.build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())

        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_play).setContentTitle(title)
            .setContentText("Reading aloud").setLargeIcon(cover).setOngoing(playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action(R.drawable.ic_previous, "Previous", PREVIOUS))
            .addAction(if (playing) action(R.drawable.ic_pause, "Pause", PLAY_PAUSE) else action(R.drawable.ic_play, "Play", PLAY_PAUSE))
            .addAction(action(R.drawable.ic_next, "Next", NEXT))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
        if (playing) wake.acquire(12 * 60 * 60 * 1000L)
        if (playing || starting) {
            try { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }
            catch (e: IllegalStateException) { Log.w("PlaybackService", "Foreground start refused", e); Player.pause() }
        }
        if (!playing) {
            if (wake.isHeld) wake.release()
            stopForeground(STOP_FOREGROUND_DETACH)
            getSystemService(NotificationManager::class.java).notify(ID, n)
        }
    }

    private fun action(icon: Int, label: String, what: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), label,
        PendingIntent.getService(this, what.hashCode(), Intent(this, PlaybackService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)).build()

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Player.state.value.playing) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    }

    override fun onDestroy() {
        getSystemService(NotificationManager::class.java).cancel(ID)
        if (wake.isHeld) wake.release()
        session.release(); scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "playback"
        private const val ID = 1
        private const val PLAY_PAUSE = "play_pause"
        private const val NEXT = "next"
        private const val PREVIOUS = "previous"

        fun start(ctx: Context) {
            // Playback is started by the user from the app or its media controls.
            runCatching { ctx.startForegroundService(Intent(ctx, PlaybackService::class.java)) }
                .onFailure { Log.w("PlaybackService", "Service not started", it) }
        }
    }
}
