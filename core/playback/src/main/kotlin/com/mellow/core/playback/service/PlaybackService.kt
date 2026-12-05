package com.mellow.core.playback.service

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.mellow.core.playback.NoCoverPicture
import com.mellow.core.playback.R

/**
 * Plays audio independently of the UI.
 *
 * Media3 promotes this to a foreground service while something is playing, which is what
 * keeps music going with the screen off or the app swiped to the background, and gives the
 * system its lock-screen and notification controls. The app's screens never touch the
 * player here; they talk to it through a `MediaController`.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this, MeteredRenderersFactory(this))
            // Music: duck or pause for calls and other apps, and resume afterwards.
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // Pause when headphones are unplugged rather than blaring from the speaker.
            .setHandleAudioBecomingNoisy(true)
            // Keep the CPU awake while playing with the screen off.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        // The spectrum keeps time with the speaker, and has to know when it falls silent.
        AudioSpectrum.setPlaying(false)
        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    AudioSpectrum.setPlaying(isPlaying)
                    // The system can take the equalizer back without a word. Asking again
                    // for the session it is already on costs nothing while it is still there.
                    if (isPlaying) SoundEqualizer.attach(player.audioSessionId)
                }
            },
        )

        // The equalizer works on the player's audio session. The player is only given
        // one a moment after it is built, and says so when it has it.
        SoundEqualizer.start(this)
        SoundEqualizer.attach(player.audioSessionId)
        player.addListener(
            object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) = SoundEqualizer.attach(audioSessionId)
            },
        )

        session = MediaSession.Builder(this, player)
            .setCallback(SessionRules(packageName))
            .setBitmapLoader(CacheBitmapLoader(MarkWhenNoCover(this, DataSourceBitmapLoader(this))))
            .apply { launchApp()?.let(::setSessionActivity) }
            .build()

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply {
                setSmallIcon(R.drawable.ic_stat_mellow)
            },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * Swiping the app away stops the service unless music is actually playing. A player
     * that has stopped, or fallen over on a file it could not read, is not playing either,
     * whatever it was last told to do.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        // The effect belongs to the player's audio session, and goes when the player does.
        SoundEqualizer.detach()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    /** Tapping the notification reopens the app. */
    private fun launchApp(): PendingIntent? {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * What the session does with what its controllers ask of it.
 *
 * Playing. A media item loses its playable URI when it crosses from a controller to the
 * session, so the controller sends it as request metadata and it is restored here. Because
 * the session is exported (the system's media controls need that), this is also the gate:
 * only audio in the phone's own media library is accepted, whoever is asking. Nothing on
 * the network, and no other app's files.
 *
 * Stopping. Taking the player card off the notification shade reaches the session as a
 * plain "stop". Media3 keeps a notification up for a player that was stopped but still has
 * music, so the card came straight back and had to be taken off a second time. A stop
 * from anywhere but the app's own screens is therefore passed on as what it is, the
 * notification being dismissed, and Media3 then leaves it down until something plays.
 * The app's own stop is a different thing (it lets go of a file while that file is
 * rewritten, see MediaPlaybackController.letGo) and keeps its notification.
 *
 * @param ownPackage the app's package name, by which its own controller is known.
 */
@OptIn(UnstableApi::class)
private class SessionRules(private val ownPackage: String) : MediaSession.Callback {

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> {
        val playable = mediaItems.mapNotNull { item ->
            val uri = item.requestMetadata.mediaUri ?: return@mapNotNull null
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != MediaStore.AUTHORITY) return@mapNotNull null
            item.buildUpon().setUri(uri).build()
        }
        return Futures.immediateFuture(playable)
    }

    // Media3 1.8 marks this deprecated in favour of wrapping the player, but still calls
    // it for every command, and it is the one place that is told who is asking.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onPlayerCommandRequest(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        playerCommand: Int,
    ): Int {
        // The system's own controls are handed over under the notification's name, so
        // that name counts as outside too. Only the app's own controller does not.
        val fromOutside = session.isMediaNotificationController(controller) || controller.packageName != ownPackage
        if (playerCommand == Player.COMMAND_STOP && fromOutside) {
            session.mediaNotificationControllerInfo?.let { notification ->
                session.sendCustomCommand(
                    notification,
                    SessionCommand(MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY, Bundle.EMPTY),
                    Bundle.EMPTY,
                )
            }
        }
        return SessionResult.RESULT_SUCCESS
    }
}

/**
 * Loads the picture for the notification and the lock screen. Music with no cover of its
 * own is given the [NoCoverPicture], so the system's player card is never blank.
 */
@OptIn(UnstableApi::class)
private class MarkWhenNoCover(context: Context, private val covers: BitmapLoader) : BitmapLoader {

    private val context = context.applicationContext

    /** Drawn once, the first time it is needed. */
    private val mark: Bitmap by lazy { NoCoverPicture.draw(this.context, MarkSide) }

    override fun supportsMimeType(mimeType: String): Boolean = covers.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = covers.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        Futures.catching(covers.loadBitmap(uri), Exception::class.java, { mark }, MoreExecutors.directExecutor())

    private companion object {
        const val MarkSide = 512
    }
}

/** The stock renderers, with [AudioLevelMeter] listening in on the audio on its way out. */
@OptIn(UnstableApi::class)
private class MeteredRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf(TeeAudioProcessor(AudioLevelMeter)))
        .build()
}
