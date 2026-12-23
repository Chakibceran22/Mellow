package com.mellow.core.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Plays one file, for hearing an edit to a song before it is saved.
 *
 * It is a player of its own and has nothing to do with the music that is on: no queue, no
 * notification, nothing remembered. While it plays, the music gives way to it as it would
 * to any other app that starts to play.
 *
 * It finds a moment in a file exactly, by counting the file's frames, where the music
 * player is content with nearly. A cut that is heard a tenth of a second from where it is
 * shown is a cut made in the wrong place.
 *
 * Make it, use it and [release] it on the main thread.
 */
@OptIn(UnstableApi::class)
class SoundPreview(context: Context) {

    private val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                context.applicationContext,
                DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING),
            ),
        )
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            /* handleAudioFocus = */ true,
        )
        .build()

    private val _playing = MutableStateFlow(false)

    /** Whether sound is coming out. False again when the file has played to its end. */
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    init {
        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    _playing.value = isPlaying
                }
            },
        )
    }

    /** Whether the file has played to its end and stopped there. */
    val ended: Boolean get() = player.playbackState == Player.STATE_ENDED

    /**
     * Puts [file] on in place of whatever was on, standing at [positionMs].
     *
     * @param play whether to start playing at once.
     */
    fun load(file: File, positionMs: Long, play: Boolean) {
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), positionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = play
    }

    fun play() {
        player.play()
    }

    fun pause() {
        player.pause()
    }

    fun seekTo(positionMs: Long) {
        player.seekTo(positionMs.coerceAtLeast(0L))
    }

    /** How far into the file it is at this moment, in milliseconds. Cheap enough to ask every frame. */
    fun positionMs(): Long = player.currentPosition.coerceAtLeast(0L)

    /** Lets go of the file and of everything else. It cannot be used afterwards. */
    fun release() {
        player.release()
    }
}
