package com.mellow.feature.library

import androidx.compose.runtime.Immutable
import com.mellow.core.model.Playlist
import com.mellow.core.model.Track

@Immutable
data class LibraryUiState(
    /** Null until they have been read. */
    val playlists: List<Playlist>? = null,
    /** The playlist whose page is showing, if one is. */
    val open: OpenPlaylist? = null,
    /** Whether the player is set to shuffle. The playlist page's toggle shows and sets this. */
    val shuffle: Boolean = false,
    /** The track that is loaded in the player, playing or paused. */
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * @property tracks the playlist's tracks as far as they have been read: the page grows it
 *   as the user scrolls toward its end. Null until the first of them arrive.
 * @property moreTracks false once the last track has been read.
 * @property playing true while the track that is sounding belongs to this playlist.
 */
@Immutable
data class OpenPlaylist(
    val playlist: Playlist,
    val tracks: List<Track>?,
    val moreTracks: Boolean = false,
    val playing: Boolean = false,
)

/** A question the Library is asking in a sheet. One at a time. */
sealed interface LibrarySheet {

    /** Which playlist should these tracks go into? */
    data class AddTo(val trackIds: Set<String>) : LibrarySheet

    /**
     * What should the playlist be called?
     *
     * @property renaming the playlist being renamed, or null when a new one is being made.
     * @property trackIds tracks to put straight into a new playlist.
     */
    data class Name(val renaming: Playlist?, val trackIds: Set<String> = emptySet()) : LibrarySheet

    /** Really delete this playlist? */
    data class ConfirmDelete(val playlist: Playlist) : LibrarySheet

    /** What should this playlist's cover be? */
    data class Cover(val playlistId: String) : LibrarySheet

    /** What should be changed about these songs: their names (one song) or their cover (any number)? */
    data class EditSongs(val trackIds: Set<String>) : LibrarySheet

    /**
     * The things that can be done with the selected songs that are not on the bar itself:
     * the ones that change the songs, which deserve a moment's thought and a line saying
     * what they do.
     *
     * @property inPlaylist true when the songs were picked inside a playlist, where they can be taken out of it.
     */
    data class More(val trackIds: Set<String>, val inPlaylist: Boolean) : LibrarySheet

    /**
     * Names and covers that Mellow has been keeping to itself can be written into their songs. Shall it?
     *
     * @property count how many songs have something waiting to be written.
     * @property unfinished how many of those are songs a write to which was cut short,
     *   which is a different thing to tell the user about.
     */
    data class MovePictures(val count: Int, val unfinished: Int = 0) : LibrarySheet
}

/**
 * The songs being edited, read when the sheet opens.
 *
 * @property tracks as they are shown now, in the order they were picked.
 * @property asFiled the same songs as their files describe them, for showing what a
 *   change kept in Mellow is covering up.
 * @property albumMates for one song: how many other songs share its album.
 * @property pictureFromMellow those of them wearing a cover that Mellow keeps over their
 *   file. It can be dropped, and the file's own shows again.
 * @property changedInMellow those of them with anything, names or cover, that Mellow keeps
 *   over their file. What was written into a file is not among these: that is for good.
 */
@Immutable
data class EditingSongs(
    val tracks: List<Track>,
    val asFiled: List<Track>,
    val albumMates: Int,
    val pictureFromMellow: Set<String> = emptySet(),
    val changedInMellow: Set<String> = emptySet(),
) {
    /** The song, when there is exactly one. */
    val single: Track? = tracks.singleOrNull()

    private val filedById = asFiled.associateBy(Track::id)

    /** True if any of them wears a cover that Mellow keeps over its file, hiding the file's own. */
    val anyOwnPicture: Boolean = tracks.any { it.id in pictureFromMellow }

    /** True if Mellow keeps anything over any of their files, which is all that can be undone. */
    val anyEdited: Boolean = tracks.any { it.id in changedInMellow }

    /** The albums they come from, each once. */
    val albums: List<String> = tracks.map(Track::album).distinct()

    fun asFiled(track: Track): Track? = filedById[track.id]
}

/** What to do about a song's cover when its edit is saved. */
sealed interface PictureChange {
    data object Keep : PictureChange

    /** Drop the cover Mellow keeps over the song, so the one in its file shows again. */
    data object UseItsOwn : PictureChange

    /** A picture from the phone, as handed over by the system's picker. */
    data class Use(val pictureUri: String) : PictureChange
}

/**
 * Something the Library did that the rest of the app should hear about.
 *
 * @property message what happened, to show the user for a moment.
 * @property selectionUsed true when it was done to the selected tracks, which should now be let go.
 */
data class LibraryEvent(
    val message: String,
    val selectionUsed: Boolean = false,
)
