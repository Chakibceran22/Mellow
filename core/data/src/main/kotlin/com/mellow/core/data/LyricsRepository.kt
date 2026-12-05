package com.mellow.core.data

import com.mellow.core.model.Lyrics
import com.mellow.core.model.Track
import kotlinx.coroutines.flow.StateFlow

/**
 * The words of the songs on the phone.
 *
 * Nothing is looked for until it is asked for, one song at a time. The places a song's
 * words can be are tried in a fixed order, cheapest and closest first: what Mellow saved
 * from an earlier look online, the song's own file, a lyrics file lying beside it, and
 * only then, if the user has allowed it, the lyrics service online.
 */
interface LyricsRepository {

    /**
     * Whether words that are not on the phone may be looked for online. Off until the
     * user turns it on: looking online tells the service which song is being played.
     */
    val online: StateFlow<Boolean>

    fun setOnline(allowed: Boolean)

    /**
     * Finds the words of [track].
     *
     * @param durationMs how long the song plays for, as the player measures it once the
     *   file is open. More exact than the library's figure, and length is what tells two
     *   recordings of one song apart.
     * @param again look afresh: an earlier "nothing found" is not taken as the answer.
     *   For when the user asks a second time.
     */
    suspend fun find(track: Track, durationMs: Long, again: Boolean = false): LyricsResult

    /**
     * Deletes every set of words that was fetched online, and what is remembered of the
     * looks that found nothing. Words in the songs' own files are not Mellow's to delete.
     *
     * @return how many songs had words deleted.
     */
    suspend fun deleteDownloaded(): Int
}

/** What looking for a song's words came to. */
sealed interface LyricsResult {

    data class Found(val lyrics: Lyrics) : LyricsResult

    /** The song is known to have no words. An answer, not a failure. */
    data object Instrumental : LyricsResult

    /** No words were found. [why] says how far the looking got, which decides what can be offered next. */
    data class Missing(val why: NoLyrics) : LyricsResult
}

/** Why there are no words to show. */
enum class NoLyrics {
    /** Not on the phone, and looking online is switched off. */
    OnlineOff,

    /** Not on the phone, and the lyrics service has none for this song either. */
    NotFound,

    /** Not on the phone, and the lyrics service could not be reached. */
    Unreachable,

    /** The lyrics service asked to be left alone for a while. */
    Busy,

    /** The lyrics service answered with something that could not be used. */
    Failed,
}
