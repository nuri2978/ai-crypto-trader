package com.duru.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/** What the sounding page is playing. Times are in milliseconds. */
data class NowPlaying(
    val playing: Boolean,
    val title: String,
    val artist: String,
    val position: Long,
    val duration: Long,
)

/**
 * Keeps the app alive while a page plays in the background, and shows the media controls in
 * the notification, on the lock screen and to headsets. The sound itself stays in the WebView:
 * MainActivity supplies [now] and carries out [onCommand]. Main thread only.
 */
class PlaybackService : Service() {
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiLock: WifiManager.WifiLock
    private val handler = Handler(Looper.getMainLooper())
    private val releaseLocks = Runnable { holdLocks(false) }
    private val giveUp = Runnable { stopSelf() }

    /** Headphones unplugged: do not carry on through the loudspeaker. */
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = send("pause")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION") // The replacement Wi-Fi mode only works with the screen on.
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL, getString(R.string.playback), NotificationManager.IMPORTANCE_LOW
            )
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "duru:playback")
            .apply { setReferenceCounted(false) }
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "duru:playback")
            .apply { setReferenceCounted(false) }
        session = MediaSession(this, "yTube").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = send("play")
                override fun onPause() = send("pause")
                override fun onStop() = send("pause")
                override fun onSkipToNext() = send("next")
                override fun onSkipToPrevious() = send("previous")
                override fun onSeekTo(pos: Long) = send("seek", pos / 1000)
            })
            isActive = true
        }
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        service = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires startForeground() after every startForegroundService().
        refresh()
        when (val action = intent?.action) {
            null -> Unit
            ACTION_CLOSE -> {
                send("pause")
                stopSelf()
            }
            else -> send(action)
        }
        return START_NOT_STICKY
    }

    private fun refresh() {
        val state = now
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, state.artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, state.duration)
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                )
                .setState(
                    if (state.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    state.position,
                    if (state.playing) 1f else 0f,
                )
                .build()
        )
        val notification = notification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(ID, notification)
        }

        handler.removeCallbacks(releaseLocks)
        handler.removeCallbacks(giveUp)
        if (state.playing) {
            holdLocks(true)
        } else {
            // Songs pause briefly while the next one loads, so do not let go at once.
            handler.postDelayed(releaseLocks, 60_000)
            handler.postDelayed(giveUp, IDLE_LIMIT)
        }
    }

    private fun holdLocks(hold: Boolean) {
        if (hold) {
            wakeLock.acquire(MAX_WITHOUT_NEWS)
            wifiLock.acquire()
        } else {
            if (wakeLock.isHeld) wakeLock.release()
            if (wifiLock.isHeld) wifiLock.release()
        }
    }

    private fun notification(): Notification {
        val state = now
        fun action(icon: Int, label: Int, command: String) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), getString(label), command(command)
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(state.title)
            .setContentText(state.artist)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java)
                        .setAction(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .setDeleteIntent(command(ACTION_CLOSE))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setOngoing(state.playing)
            .addAction(action(android.R.drawable.ic_media_previous, R.string.previous, "previous"))
            .addAction(
                if (state.playing) {
                    action(android.R.drawable.ic_media_pause, R.string.pause, "pause")
                } else {
                    action(android.R.drawable.ic_media_play, R.string.play, "play")
                }
            )
            .addAction(action(android.R.drawable.ic_media_next, R.string.next, "next"))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun command(action: String) = PendingIntent.getForegroundService(
        this, 0, Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun send(command: String, value: Long = 0) {
        onCommand?.invoke(command, value)
    }

    /** Swiping the app away in the recent apps list ends playback. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        send("pause")
        stopSelf()
    }

    override fun onDestroy() {
        service = null
        handler.removeCallbacksAndMessages(null)
        holdLocks(false)
        unregisterReceiver(noisy)
        session.release()
        onStopped?.invoke()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "playback"
        private const val ID = 1
        private const val ACTION_CLOSE = "close"
        private const val IDLE_LIMIT = 10 * 60_000L

        /** Safety net: the lock ends by itself if a page never reports again. */
        private const val MAX_WITHOUT_NEWS = 6 * 60 * 60_000L

        private var service: PlaybackService? = null
        private var now = NowPlaying(false, "", "", 0, 0)

        var onCommand: ((String, Long) -> Unit)? = null
        var onStopped: (() -> Unit)? = null

        /** Starts the service if needed. Returns false if Android did not allow it. */
        fun update(context: Context, state: NowPlaying): Boolean {
            now = state
            service?.let {
                it.refresh()
                return true
            }
            if (!state.playing) return false
            return try {
                context.startForegroundService(Intent(context, PlaybackService::class.java))
                true
            } catch (_: IllegalStateException) {
                false // Started from the background without permission.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }
}
