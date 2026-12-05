package com.mellow.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mellow.core.data.LyricsRepository
import com.mellow.core.data.LyricsResult
import com.mellow.core.playback.PlaybackController
import com.mellow.core.playback.UpNext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Backs both faces of the player: the mini player and the full Now Playing screen.
 *
 * Everything it shows comes from the player itself, which carries each track's details
 * with it. Nothing is looked up in the library, so the player works the same whichever
 * screen started the music.
 *
 * The one thing it asks elsewhere for is a song's words, and only when they are wanted:
 * while the full player is on screen with its lyrics open, for the song that is on.
 */
class PlayerViewModel(
    private val playback: PlaybackController,
    private val lyrics: LyricsRepository,
) : ViewModel() {

    val uiState: StateFlow<PlayerUiState> =
        playback.state.map { playback ->
            PlayerUiState(
                track = playback.track,
                isPlaying = playback.isPlaying,
                // The player only learns a file's length once it has opened it; until
                // then the library's figure keeps the scrubber from collapsing to zero.
                durationMs = playback.durationMs.takeIf { it > 0 } ?: playback.track?.durationMs ?: 0L,
                shuffle = playback.shuffle,
                repeat = playback.repeat,
                canSkipNext = playback.hasNext,
                canSkipPrevious = playback.hasPrevious,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState())

    /** Milliseconds into the current track. Collect only while it is on screen. */
    val position: Flow<Long> = playback.position

    /**
     * Milliseconds into the current track at this very moment. For the words of the song,
     * which light as they are sung and are drawn many times between two values of
     * [position]. See [PlaybackController.positionNow].
     */
    fun positionNow(): Long = playback.positionNow()

    /** What plays after the current track: the user's own queue, then the rest of what was put on. */
    val upNext: StateFlow<UpNext> = playback.upNext

    /**
     * Whether the sheet of what is coming up is open. Compose state rather than a flow,
     * like the Library's sheets, and kept here so the shell's back button can close it.
     */
    var upNextOpen: Boolean by mutableStateOf(false)
        private set

    fun showUpNext() {
        upNextOpen = true
    }

    fun hideUpNext() {
        upNextOpen = false
    }

    // ── Lyrics ──────────────────────────────────────────────────────────────

    /**
     * Whether the cover has given way to the song's words. Compose state, like
     * [upNextOpen]: the button that sets it shows it, and has to read it back at once.
     */
    var lyricsOpen: Boolean by mutableStateOf(false)
        private set

    /** What there is to show of the words. Only kept up to date while they are open and the player is on screen. */
    var lyricsView: LyricsView by mutableStateOf(LyricsView.Looking)
        private set

    /** The track [lyricsView] is about. */
    private var lyricsOf: String? = null

    /**
     * What to show of the words of the track with this id: [lyricsView] when it is about
     * that track, and still looking when it is about the one before, so that one song's
     * words are never shown over another.
     */
    fun lyricsViewOf(trackId: String): LyricsView = lyricsView.takeIf { lyricsOf == trackId } ?: LyricsView.Looking
    private var lyricsJob: Job? = null
    private var playerOnScreen = false

    init {
        // A new song under open lyrics: its words are looked for in their turn.
        viewModelScope.launch {
            playback.state.map { it.track?.id }.distinctUntilChanged().collect { lookForLyrics(again = false) }
        }
        // Looking online was allowed, or stopped being. What was found under the old rule is not the answer now.
        viewModelScope.launch {
            lyrics.online.drop(1).collect {
                lyricsOf = null
                lookForLyrics(again = false)
            }
        }
    }

    fun toggleLyrics() {
        lyricsOpen = !lyricsOpen
        lookForLyrics(again = false)
    }

    /** The full player came on screen with the app in front, or stopped being. Nothing is looked for while it is away. */
    fun onPlayerShown(shown: Boolean) {
        playerOnScreen = shown
        lookForLyrics(again = false)
    }

    /** The user asked again, after nothing was found or the lyrics service could not be reached. */
    fun lookAgainForLyrics() = lookForLyrics(again = true)

    /**
     * The user chose, on the lyrics view itself and with what is sent spelled out beside
     * the button, to let Mellow look online. The look that follows comes of the setting changing.
     */
    fun allowLyricsOnline() = lyrics.setOnline(true)

    /**
     * Looks for the words of the song that is on, if they are wanted: the lyrics are open
     * and the player is on screen. Not otherwise, and that matters: a look can go online,
     * and songs that merely play past are nobody's business but the user's.
     */
    private fun lookForLyrics(again: Boolean) {
        if (!lyricsOpen || !playerOnScreen) return
        val now = playback.state.value
        val track = now.track ?: return
        // Already found, already known not to be there, or already being looked for:
        // starting over would only put the same questions to the service a second time.
        if (!again && lyricsOf == track.id && (lyricsView !is LyricsView.Looking || lyricsJob?.isActive == true)) return
        lyricsOf = track.id
        lyricsView = LyricsView.Looking
        lyricsJob?.cancel()
        lyricsJob = viewModelScope.launch {
            val result = lyrics.find(track, now.durationMs, again)
            if (lyricsOf != track.id) return@launch
            lyricsView = when (result) {
                is LyricsResult.Found -> LyricsView.Showing(result.lyrics)
                LyricsResult.Instrumental -> LyricsView.Instrumental
                is LyricsResult.Missing -> LyricsView.Missing(result.why)
            }
            // The words are up. If they were kept from an earlier look online with a time
            // for each line only, the service is asked, now and then, whether it has since
            // got them timed word by word. What is showing does not wait for the answer.
            if (result is LyricsResult.Found) {
                val wordByWord = lyrics.wordTimes(track, now.durationMs) ?: return@launch
                if (lyricsOf == track.id) lyricsView = LyricsView.Showing(wordByWord)
            }
        }
    }

    // ── The queue and the transport ─────────────────────────────────────────

    /** A row of the queue was dropped in a new place. Positions count from 0 at the front of the queue. */
    fun moveQueued(from: Int, to: Int) = playback.moveQueued(from, to)

    fun removeQueued(key: String) = playback.removeQueued(key)

    fun clearQueued() = playback.clearQueued()

    /** Plays a song from the line-up now. */
    fun playQueued(key: String) = playback.skipTo(key)

    fun togglePlayPause() = playback.togglePlayPause()

    fun next() = playback.next()

    fun previous() = playback.previous()

    /** The track before this one, however far into this one it is. What a swipe back means. */
    fun previousTrack() = playback.previousTrack()

    /** The sound as it is right now, band by band. See [PlaybackController.audioSpectrum]. */
    fun audioSpectrum(into: FloatArray): Boolean = playback.audioSpectrum(into)

    fun seekTo(positionMs: Long) = playback.seekTo(positionMs)

    fun toggleShuffle() = playback.toggleShuffle()

    fun cycleRepeat() = playback.cycleRepeat()

    companion object {
        fun factory(playback: PlaybackController, lyrics: LyricsRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { PlayerViewModel(playback, lyrics) } }
    }
}
