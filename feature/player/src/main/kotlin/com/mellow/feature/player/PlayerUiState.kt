package com.mellow.feature.player

import androidx.compose.runtime.Immutable
import com.mellow.core.data.NoLyrics
import com.mellow.core.model.Lyrics
import com.mellow.core.model.RepeatMode
import com.mellow.core.model.Track

@Immutable
data class PlayerUiState(
    /** The track loaded in the player. Null when nothing has been played yet. */
    val track: Track? = null,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.Off,
    /** Whether there is a track to skip on to, and one to skip back to. A swipe that has nowhere to go gives a little and springs back. */
    val canSkipNext: Boolean = false,
    val canSkipPrevious: Boolean = false,
)

/** What the player has to show of the words of the song that is on. */
@Immutable
sealed interface LyricsView {

    /** They are being looked for. */
    data object Looking : LyricsView

    data class Showing(val lyrics: Lyrics) : LyricsView

    /** The song is known to have no words. */
    data object Instrumental : LyricsView

    /** None were found. [why] decides what is said and what is offered. */
    data class Missing(val why: NoLyrics) : LyricsView
}
