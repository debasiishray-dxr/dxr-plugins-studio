package studio.dxr.pluginstudio.playback

import android.app.ForegroundServiceStartNotAllowedException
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
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import studio.dxr.pluginstudio.audio.WavAudioPlayerController
import kotlin.math.abs
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Android Foreground Media Playback Service (`foregroundServiceType="mediaPlayback"`).
 *
 * - Keeps active audio playback (Instrument DSP, PCM WAV playback, MIDI sequencer) alive across
 *   Home press, app switching, screen lock, and Activity recreation/destruction.
 * - Integrates Android [MediaSession] and [Notification.MediaStyle] for persistent notification
 *   and lock-screen controls (Play/Pause, Stop, track/project metadata).
 * - Handles headphone/Bluetooth audio disconnection (`ACTION_AUDIO_BECOMING_NOISY`).
 * - Coordinates with [StudioPlaybackHost] without duplicating AudioTrack instances.
 */
class DxrPlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): DxrPlaybackService = this@DxrPlaybackService
        val playbackHost: StudioPlaybackHost
            get() = this@DxrPlaybackService.playbackHost
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var playbackHost: StudioPlaybackHost
    private lateinit var notificationManager: NotificationManager
    private var mediaSession: MediaSession? = null

    private var isInForeground = false
    private var noisyReceiverRegistered = false

    private data class NotificationVisualKey(
        val title: String,
        val subtitle: String,
        val isPlaying: Boolean,
        val isPaused: Boolean,
        val isSessionActive: Boolean
    )

    private data class MediaMetadataKey(
        val title: String,
        val subtitle: String,
        val durationMs: Long,
        val isSeekable: Boolean
    )

    private var lastNotificationKey: NotificationVisualKey? = null
    private var lastMetadataKey: MediaMetadataKey? = null
    private var lastPublishedIsPlaying: Boolean? = null
    private var lastPublishedIsPaused: Boolean? = null
    private var lastPublishedIsSeekable: Boolean? = null
    private var lastPublishedPositionMs: Long = -1L
    private var lastPublishedElapsedRealtimeMs: Long = 0L

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                playbackHost.onAudioBecomingNoisy()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        playbackHost = StudioPlaybackHost.getInstance(applicationContext)
        notificationManager = getSystemService(NotificationManager::class.java)

        ensureNotificationChannel()
        setupMediaSession()
        registerNoisyReceiver()
        observePlaybackState()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /**
     * Reconciles foreground status, MediaSession playback state, and notification visuals
     * immediately upon Activity reconnection so no stale transport state is ever shown.
     */
    fun syncTransportStateNow() {
        val current = playbackHost.playbackSessionState.value
        playbackHost.setForegroundServiceRunning(isInForeground)
        updateMediaSession(current, force = true)
        if (current.isPlaying && !isInForeground) {
            promoteToForeground(current)
        } else if (current.isPaused && current.isSessionActive) {
            try {
                notificationManager.notify(NOTIFICATION_ID, buildMediaNotification(current))
            } catch (_: SecurityException) {
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START_FOREGROUND
        val startedViaForegroundApi = intent?.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false) == true ||
            action == ACTION_START_FOREGROUND

        // Honor Android 12+ 5-second startForeground contract immediately when launched via startForegroundService
        if (startedViaForegroundApi && !isInForeground) {
            promoteToForeground(playbackHost.playbackSessionState.value)
        }

        when (action) {
            ACTION_START_FOREGROUND -> {
                promoteToForeground(playbackHost.playbackSessionState.value)
            }
            ACTION_PLAY -> {
                playbackHost.playOrResumeFromMediaControl()
                promoteToForeground(playbackHost.playbackSessionState.value)
            }
            ACTION_PAUSE -> {
                playbackHost.pauseFromMediaControl(reason = "Paused from notification")
                handlePausedNotificationState(playbackHost.playbackSessionState.value)
            }
            ACTION_TOGGLE_PLAY_PAUSE -> {
                if (playbackHost.playbackSessionState.value.isPlaying) {
                    playbackHost.pauseFromMediaControl(reason = "Paused from notification")
                    handlePausedNotificationState(playbackHost.playbackSessionState.value)
                } else {
                    playbackHost.playOrResumeFromMediaControl()
                    promoteToForeground(playbackHost.playbackSessionState.value)
                }
            }
            ACTION_STOP -> {
                playbackHost.stopAllPlaybackFromUser()
                stopForegroundAndShutdown()
                return START_NOT_STICKY
            }
            ACTION_STOP_IF_IDLE -> {
                if (!playbackHost.playbackSessionState.value.isPlaying) {
                    stopForegroundAndShutdown()
                    return START_NOT_STICKY
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val state = playbackHost.playbackSessionState.value
        if (!state.isPlaying || !state.backgroundPlaybackEnabled) {
            stopForegroundAndShutdown()
        }
    }

    override fun onDestroy() {
        unregisterNoisyReceiver()
        playbackHost.setForegroundServiceRunning(false)
        serviceScope.cancel()
        mediaSession?.let { session ->
            session.isActive = false
            session.release()
        }
        mediaSession = null
        super.onDestroy()
    }

    private fun setupMediaSession() {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession(this, MEDIA_SESSION_TAG).apply {
            setSessionActivity(contentPendingIntent)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    playbackHost.playOrResumeFromMediaControl()
                    promoteToForeground(playbackHost.playbackSessionState.value)
                }

                override fun onPause() {
                    playbackHost.pauseFromMediaControl(reason = "Paused from media controls")
                    handlePausedNotificationState(playbackHost.playbackSessionState.value)
                }

                override fun onStop() {
                    playbackHost.stopAllPlaybackFromUser()
                    stopForegroundAndShutdown()
                }

                override fun onSeekTo(pos: Long) {
                    val current = playbackHost.playbackSessionState.value
                    if (!current.isSeekable) return
                    val clamped = GlobalTransportMath.clampSeekPositionMs(pos, current.durationMs)
                    playbackHost.seekTo(clamped)
                    val refreshed = playbackHost.playbackSessionState.value
                    // Immediately reflect sought position to Android SystemUI scrubber without restarting service
                    updateMediaSession(refreshed.copy(positionMs = clamped), force = true)
                }
            })
            isActive = true
        }
    }

    private fun observePlaybackState() {
        serviceScope.launch {
            playbackHost.playbackSessionState.collectLatest { state ->
                updateMediaSession(state)

                val visualKey = NotificationVisualKey(
                    title = state.title,
                    subtitle = state.subtitle,
                    isPlaying = state.isPlaying,
                    isPaused = state.isPaused,
                    isSessionActive = state.isSessionActive
                )

                when {
                    state.isPlaying -> {
                        if (isInForeground) {
                            if (visualKey != lastNotificationKey) {
                                try {
                                    notificationManager.notify(NOTIFICATION_ID, buildMediaNotification(state))
                                    lastNotificationKey = visualKey
                                } catch (e: SecurityException) {
                                    Log.w(TAG, "Notification permission not granted for update: ${e.message}")
                                }
                            }
                        } else if (state.isForegroundServiceRunning) {
                            promoteToForeground(state)
                        }
                    }
                    state.isPaused && state.isSessionActive -> {
                        if (isInForeground || visualKey != lastNotificationKey) {
                            handlePausedNotificationState(state)
                        }
                    }
                    !state.isSessionActive && isInForeground -> {
                        stopForegroundAndShutdown()
                    }
                }
            }
        }
    }

    private fun promoteToForeground(state: BackgroundPlaybackState) {
        updateMediaSession(state, force = true)
        val notification = buildMediaNotification(state)
        try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isInForeground = true
            lastNotificationKey = NotificationVisualKey(
                title = state.title,
                subtitle = state.subtitle,
                isPlaying = state.isPlaying,
                isPaused = state.isPaused,
                isSessionActive = state.isSessionActive
            )
            playbackHost.setForegroundServiceRunning(true)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to promote mediaPlayback foreground service: ${e.message}")
            isInForeground = false
            playbackHost.setForegroundServiceRunning(false)
        }
    }

    private fun handlePausedNotificationState(state: BackgroundPlaybackState) {
        updateMediaSession(state, force = true)
        if (isInForeground) {
            // Detach foreground status so paused notification remains visible & resumable, yet dismissible
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            isInForeground = false
        }
        if (state.isSessionActive) {
            try {
                notificationManager.notify(NOTIFICATION_ID, buildMediaNotification(state))
                lastNotificationKey = NotificationVisualKey(
                    title = state.title,
                    subtitle = state.subtitle,
                    isPlaying = state.isPlaying,
                    isPaused = state.isPaused,
                    isSessionActive = state.isSessionActive
                )
            } catch (e: SecurityException) {
                Log.w(TAG, "Notification permission not granted for paused update: ${e.message}")
            }
        }
    }

    private fun stopForegroundAndShutdown() {
        mediaSession?.let { session ->
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(PlaybackState.STATE_STOPPED, 0L, 0f, SystemClock.elapsedRealtime())
                    .build()
            )
            session.isActive = false
        }
        if (isInForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isInForeground = false
        }
        lastNotificationKey = null
        lastMetadataKey = null
        lastPublishedIsPlaying = null
        lastPublishedIsPaused = null
        lastPublishedIsSeekable = null
        lastPublishedPositionMs = -1L
        lastPublishedElapsedRealtimeMs = 0L
        notificationManager.cancel(NOTIFICATION_ID)
        playbackHost.setForegroundServiceRunning(false)
        stopSelf()
    }

    private fun updateMediaSession(state: BackgroundPlaybackState, force: Boolean = false) {
        val session = mediaSession ?: return
        val metadataKey = MediaMetadataKey(
            title = state.title,
            subtitle = state.subtitle,
            durationMs = if (state.isSeekable) state.durationMs else 0L,
            isSeekable = state.isSeekable
        )
        if (force || metadataKey != lastMetadataKey) {
            val metadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.app_name))
                .putString(MediaMetadata.METADATA_KEY_ALBUM, state.subtitle)
                .apply {
                    if (state.isSeekable && state.durationMs > 0L) {
                        putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs)
                    }
                }
                .build()
            session.setMetadata(metadata)
            lastMetadataKey = metadataKey
        }

        val nowElapsedMs = SystemClock.elapsedRealtime()
        val shouldPublishState = shouldPublishPlaybackState(
            force = force,
            isPlaying = state.isPlaying,
            isPaused = state.isPaused,
            isSeekable = state.isSeekable,
            positionMs = state.positionMs,
            lastIsPlaying = lastPublishedIsPlaying,
            lastIsPaused = lastPublishedIsPaused,
            lastIsSeekable = lastPublishedIsSeekable,
            lastPositionMs = lastPublishedPositionMs,
            elapsedSinceLastPublishMs = (nowElapsedMs - lastPublishedElapsedRealtimeMs).coerceAtLeast(0L)
        )

        if (shouldPublishState) {
            val pbState = when {
                state.isPlaying -> PlaybackState.STATE_PLAYING
                state.isPaused -> PlaybackState.STATE_PAUSED
                else -> PlaybackState.STATE_STOPPED
            }
            val actions = computeMediaSessionActions(isSeekable = state.isSeekable)
            val safePosMs = if (state.isSeekable) {
                WavAudioPlayerController.clampSeekPositionMs(state.positionMs, state.durationMs)
            } else {
                0L
            }
            val playbackSpeed = if (state.isPlaying) 1.0f else 0.0f

            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(actions)
                    .setState(pbState, safePosMs, playbackSpeed, nowElapsedMs)
                    .build()
            )
            lastPublishedIsPlaying = state.isPlaying
            lastPublishedIsPaused = state.isPaused
            lastPublishedIsSeekable = state.isSeekable
            lastPublishedPositionMs = safePosMs
            lastPublishedElapsedRealtimeMs = nowElapsedMs
        }
        session.isActive = state.isSessionActive || state.isPlaying
    }

    private fun buildMediaNotification(state: BackgroundPlaybackState): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, DxrPlaybackService::class.java).apply {
            action = ACTION_TOGGLE_PLAY_PAUSE
            putExtra(EXTRA_STARTED_AS_FOREGROUND, !state.isPlaying)
        }
        val togglePendingIntent = if (!state.isPlaying) {
            PendingIntent.getForegroundService(
                this,
                REQ_TOGGLE,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                this,
                REQ_TOGGLE,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val stopIntent = Intent(this, DxrPlaybackService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIcon = if (state.isPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play
        val playPauseLabel = if (state.isPlaying) "Pause" else "Play"

        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(this, playPauseIcon),
            playPauseLabel,
            togglePendingIntent
        ).build()

        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_media_stop),
            "Stop",
            stopPendingIntent
        ).build()

        val style = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1)
            .apply {
                mediaSession?.sessionToken?.let { setMediaSession(it) }
            }

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_audio)
            .setContentTitle(state.title)
            .setContentText("${getString(R.string.app_name)} · ${state.subtitle}")
            .setSubText(getString(R.string.app_name))
            .setContentIntent(openPendingIntent)
            .setDeleteIntent(stopPendingIntent)
            .setOngoing(state.isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(playPauseAction)
            .addAction(stopAction)
            .setStyle(style)
            .build()
    }

    private fun ensureNotificationChannel() {
        val existing = notificationManager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Audio & MIDI Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent media playback controls for DXR Plugin Studio"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        try {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register ACTION_AUDIO_BECOMING_NOISY receiver: ${e.message}")
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        try {
            unregisterReceiver(becomingNoisyReceiver)
        } catch (_: Exception) {
        } finally {
            noisyReceiverRegistered = false
        }
    }

    companion object {
        private const val TAG = "DxrPlaybackService"
        const val CHANNEL_ID = "dxr_media_playback_channel"
        const val NOTIFICATION_ID = 4201
        private const val MEDIA_SESSION_TAG = "DXRPluginStudioMediaSession"

        private const val REQ_OPEN_APP = 100
        private const val REQ_TOGGLE = 101
        private const val REQ_STOP = 102

        const val ACTION_START_FOREGROUND = "studio.dxr.pluginstudio.action.START_FOREGROUND"
        const val ACTION_PLAY = "studio.dxr.pluginstudio.action.PLAY"
        const val ACTION_PAUSE = "studio.dxr.pluginstudio.action.PAUSE"
        const val ACTION_TOGGLE_PLAY_PAUSE = "studio.dxr.pluginstudio.action.TOGGLE_PLAY_PAUSE"
        const val ACTION_STOP = "studio.dxr.pluginstudio.action.STOP"
        const val ACTION_STOP_IF_IDLE = "studio.dxr.pluginstudio.action.STOP_IF_IDLE"
        private const val EXTRA_STARTED_AS_FOREGROUND = "extra_started_as_foreground"

        /**
         * Starts the foreground `mediaPlayback` service from a user-initiated foreground action.
         * Guards defensively against Android 12+ background start restrictions.
         */
        fun startForPlayback(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, DxrPlaybackService::class.java).apply {
                action = ACTION_START_FOREGROUND
                putExtra(EXTRA_STARTED_AS_FOREGROUND, true)
            }
            try {
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "Foreground service launch blocked by OS background restrictions: ${e.message}")
                } else {
                    Log.w(TAG, "Unable to start DxrPlaybackService: ${e.message}")
                }
            }
        }

        fun stopIfIdle(context: Context) {
            val appCtx = context.applicationContext
            val host = StudioPlaybackHost.getInstance(appCtx)
            if (!host.playbackSessionState.value.isForegroundServiceRunning) return
            val intent = Intent(appCtx, DxrPlaybackService::class.java).apply {
                action = ACTION_STOP_IF_IDLE
            }
            try {
                appCtx.startService(intent)
            } catch (_: Exception) {
            }
        }

        internal fun computeMediaSessionActions(isSeekable: Boolean): Long {
            var actions = PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP
            if (isSeekable) {
                actions = actions or PlaybackState.ACTION_SEEK_TO
            }
            return actions
        }

        internal fun shouldPublishPlaybackState(
            force: Boolean,
            isPlaying: Boolean,
            isPaused: Boolean,
            isSeekable: Boolean,
            positionMs: Long,
            lastIsPlaying: Boolean?,
            lastIsPaused: Boolean?,
            lastIsSeekable: Boolean?,
            lastPositionMs: Long,
            elapsedSinceLastPublishMs: Long
        ): Boolean {
            if (force) return true
            if (lastIsPlaying != isPlaying || lastIsPaused != isPaused || lastIsSeekable != isSeekable) return true
            if (!isSeekable) return false
            if (!isPlaying) {
                return positionMs != lastPositionMs
            }
            val expectedPos = lastPositionMs + elapsedSinceLastPublishMs.coerceAtLeast(0L)
            val driftMs = abs(positionMs - expectedPos)
            return driftMs > 350L || elapsedSinceLastPublishMs >= 1000L
        }
    }
}
