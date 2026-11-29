package local.audiojournal

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    companion object {
        val SLEEP_TIMER = SessionCommand("local.audiojournal.SLEEP_TIMER", Bundle.EMPTY)
        const val TIMER_MINUTES = "minutes"
        const val TIMER_REMAINING = "remaining"
    }

    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private lateinit var store: AudioStore
    private val handler = Handler(Looper.getMainLooper())
    private var listening: Listening? = null
    private var timerRemaining = 0L
    private var timerStarted: Long? = null
    private val timerExpired = Runnable {
        timerRemaining = 0
        timerStarted = null
        player.pause()
    }
    private data class Listening(val trackId: String, val wallStart: Long, val elapsedStart: Long)

    private val checkpoint = object : Runnable {
        override fun run() {
            updateListening()
            handler.postDelayed(this, 3_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = AudioStore(applicationContext)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        val playbackPrefs = getSharedPreferences("player", MODE_PRIVATE)
        player.repeatMode = playbackPrefs.getInt("repeat-mode", Player.REPEAT_MODE_OFF)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                item?.mediaId?.let(store::markCurrentTrack)
                updateListening()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateListening()
                restartTimer()
                if (!isPlaying) savePosition()
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                playbackPrefs.edit().putInt("repeat-mode", repeatMode).apply()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
            ) {
                val oldId = oldPosition.mediaItem?.mediaId
                val completed = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                if (oldId != null && (completed || oldId != newPosition.mediaItem?.mediaId)) {
                    val position = if (completed) 0 else oldPosition.positionMs.coerceAtLeast(0)
                    store.record(oldId, 0, 0, position, completed = completed)
                }
                savePosition()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) savePosition()
            }
        })
        val launch = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(launch)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession, controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    val standard = super.onConnect(session, controller)
                    if (controller.packageName != packageName) return standard
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(
                            standard.availableSessionCommands.buildUpon().add(SLEEP_TIMER).build()
                        ).build()
                }

                override fun onCustomCommand(
                    session: MediaSession, controller: MediaSession.ControllerInfo,
                    command: SessionCommand, args: Bundle
                ): ListenableFuture<SessionResult> {
                    if (command != SLEEP_TIMER || controller.packageName != packageName) {
                        return super.onCustomCommand(session, controller, command, args)
                    }
                    val minutes = args.getInt(TIMER_MINUTES, -1)
                    if (minutes in 0..1440) {
                        timerRemaining = minutes * 60_000L
                        timerStarted = null
                        restartTimer()
                    }
                    val data = Bundle().apply { putLong(TIMER_REMAINING, timerLeft()) }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, data))
                }

                override fun onAddMediaItems(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: List<MediaItem>,
                ): ListenableFuture<List<MediaItem>> {
                    val tracks = store.tracks().associateBy { it.id }
                    val covers = store.albums().associateBy { it.id }
                    val playable = mediaItems.mapNotNull { item ->
                        tracks[item.mediaId]?.let { track ->
                            item.buildUpon()
                                .setUri(Uri.fromFile(store.file(track)))
                                .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title)
                                    .setArtist(track.artist.takeIf { it.isNotBlank() })
                                    .setAlbumTitle(track.albumId?.let(covers::get)?.title)
                                    .build())
                                .build()
                        }
                    }
                    return Futures.immediateFuture(playable)
                }
            }).build()
        handler.postDelayed(checkpoint, 3_000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        if (controllerInfo.isTrusted || controllerInfo.packageName == packageName) session else null

    private fun timerLeft(): Long {
        val elapsed = timerStarted?.let { SystemClock.elapsedRealtime() - it } ?: 0L
        return (timerRemaining - elapsed).coerceAtLeast(0)
    }

    private fun restartTimer() {
        val wasRunning = timerStarted != null
        timerRemaining = timerLeft()
        timerStarted = null
        handler.removeCallbacks(timerExpired)
        if (timerRemaining > 0 && player.isPlaying) {
            timerStarted = SystemClock.elapsedRealtime()
            handler.postDelayed(timerExpired, timerRemaining)
        } else if (timerRemaining == 0L && wasRunning) {
            timerExpired.run()
        }
    }

    private fun savePosition() {
        val id = player.currentMediaItem?.mediaId ?: return
        val completed = player.playbackState == Player.STATE_ENDED
        val position = if (completed) 0L else player.currentPosition
        store.record(id, 0, 0, position.coerceAtLeast(0), player.duration, completed)
    }

    private fun updateListening(allowContinue: Boolean = true) {
        val elapsed = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val currentId = player.currentMediaItem?.mediaId
        listening?.let { interval ->
            val duration = (elapsed - interval.elapsedStart).coerceAtLeast(0)
            val position = when {
                currentId != interval.trackId -> null
                player.playbackState == Player.STATE_ENDED -> 0L
                else -> player.currentPosition.coerceAtLeast(0)
            }
            val sameTrack = currentId == interval.trackId
            store.record(interval.trackId, interval.wallStart, interval.wallStart + duration, position,
                if (sameTrack) player.duration else null, sameTrack && player.playbackState == Player.STATE_ENDED)
        }
        listening = if (allowContinue && player.isPlaying && currentId != null) {
            Listening(currentId, now, elapsed)
        } else {
            null
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(checkpoint)
        handler.removeCallbacks(timerExpired)
        updateListening(allowContinue = false)
        savePosition()
        session.release()
        player.release()
        store.close()
        super.onDestroy()
    }
}
