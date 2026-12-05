package com.mellow.feature.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mellow.core.designsystem.component.SelectionState
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.playback.QueueSource
import com.mellow.feature.library.component.AlbumPage
import com.mellow.feature.library.component.ArtistPage
import com.mellow.feature.library.component.LibraryFront
import com.mellow.feature.library.component.PlaylistPage

/**
 * The Library tab: the user's playlists and the phone's albums and artists, and whichever
 * one of them is open.
 *
 * Opening something does not leave the tab. Its page slides in over what was showing, and
 * the arrow on the page slides it away again. So does the system back button, which the
 * shell routes here: to [BrowseViewModel.back] for an album or an artist, and to
 * [LibraryViewModel.closePlaylist] for a playlist.
 *
 * Albums and artists open from one another, and from a song anywhere in the app, so they
 * can lie several deep and can lie over an open playlist. What shows is always the last
 * thing opened; going back uncovers what was under it.
 *
 * Like every page it draws no background of its own. The sheets it asks questions in are
 * not in here either: see [LibrarySheets], which the shell floats over the whole app.
 *
 * @param selection the app's one selection. Songs on any of these pages are picked into it.
 * @param contentPadding room to leave for the status bar above and the floating bars below.
 */
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    browse: BrowseViewModel,
    selection: SelectionState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val browsing by browse.uiState.collectAsStateWithLifecycle()

    // The page that is sliding away still has to show the playlist it was showing.
    val lastOpen = remember { Kept<OpenPlaylist>() }
    state.open?.let { lastOpen.value = it }

    // How far each of the front page's lists is scrolled. Kept out here, where it outlives
    // the front page being covered by an album: coming back finds the list as it was left.
    val frontLists = remember { LibrarySegment.entries.associateWith { LazyListState() } }

    val place = browsing.place
    val showing: Showing = when {
        place != null -> Showing.Place(place)
        state.open != null -> Showing.Playlist
        else -> Showing.Front
    }
    // How many pages deep this is. Going deeper comes in from the right; coming back
    // leaves the way it came.
    val depth = browsing.trail.size * 2 + if (state.open != null) 1 else 0
    val before = remember { Depth() }
    val forward = depth >= before.value
    SideEffect { before.value = depth }

    AnimatedContent(
        targetState = showing,
        modifier = modifier.fillMaxSize(),
        transitionSpec = {
            val direction = if (forward) 1 else -1
            (fadeIn(MellowMotion.glide()) + slideInHorizontally(MellowMotion.glide()) { direction * it / 6 }) togetherWith
                (fadeOut(MellowMotion.glide()) + slideOutHorizontally(MellowMotion.glide()) { -direction * it / 6 })
        },
        label = "library",
    ) { shown ->
        when (shown) {
            Showing.Front -> LibraryFront(
                segment = browse.segment,
                list = frontLists.getValue(browse.segment),
                playlists = state.playlists,
                albums = browsing.albums,
                moreAlbums = browsing.moreAlbums,
                artists = browsing.artists,
                moreArtists = browsing.moreArtists,
                access = browsing.access,
                contentPadding = contentPadding,
                onSegment = browse::show,
                onOpenPlaylist = viewModel::openPlaylist,
                onCreatePlaylist = { viewModel.askToCreate() },
                onOpenAlbum = { browse.openAlbum(it.id, known = it) },
                onOpenArtist = { browse.openArtist(it.id, known = it) },
                onAlbumsNearEnd = browse::onAlbumsNearEnd,
                onArtistsNearEnd = browse::onArtistsNearEnd,
            )

            Showing.Playlist -> {
                val open = state.open ?: lastOpen.value
                if (open != null) {
                    PlaylistPage(
                        open = open,
                        shuffle = state.shuffle,
                        currentTrackId = state.currentTrackId,
                        isPlaying = state.isPlaying,
                        selection = selection,
                        contentPadding = contentPadding,
                        onBack = viewModel::closePlaylist,
                        onChangeCover = viewModel::askToChangeCoverOfOpen,
                        onRename = viewModel::askToRenameOpen,
                        onDelete = viewModel::askToDeleteOpen,
                        onPlay = viewModel::onPlayClick,
                        onShuffleToggle = viewModel::onShuffleToggle,
                        onTrackClick = viewModel::onTrackClick,
                        onNearEnd = viewModel::onPlaylistNearEnd,
                    )
                }
            }

            is Showing.Place -> when (val at = shown.place) {
                is BrowsePlace.OfAlbum -> {
                    val open = browsing.openAlbums[at.albumId]
                    AlbumPage(
                        open = open,
                        shuffle = browsing.shuffle,
                        currentTrackId = browsing.currentTrackId,
                        isPlaying = browsing.isPlaying,
                        playingHere = browsing.playingFrom == QueueSource.album(at.albumId),
                        selection = selection,
                        contentPadding = contentPadding,
                        onBack = { browse.back() },
                        onOpenArtist = { open?.artistId?.let { browse.openArtist(it) } },
                        onPlay = { browse.onAlbumPlay(at.albumId) },
                        onShuffleToggle = browse::onShuffleToggle,
                        onTrackClick = { browse.onAlbumTrackClick(at.albumId, it) },
                    )
                }

                is BrowsePlace.OfArtist -> ArtistPage(
                    open = browsing.openArtists[at.artistId],
                    shuffle = browsing.shuffle,
                    currentTrackId = browsing.currentTrackId,
                    isPlaying = browsing.isPlaying,
                    playingHere = browsing.playingFrom == QueueSource.artist(at.artistId),
                    selection = selection,
                    contentPadding = contentPadding,
                    onBack = { browse.back() },
                    onOpenAlbum = { browse.openAlbum(it.id, known = it) },
                    onPlay = { browse.onArtistPlay(at.artistId) },
                    onShuffleToggle = browse::onShuffleToggle,
                    onTrackClick = { browse.onArtistTrackClick(at.artistId, it) },
                )
            }
        }
    }
}

/** What the tab is showing. Two of these are equal when they are the same page. */
private sealed interface Showing {
    data object Front : Showing

    data object Playlist : Showing

    data class Place(val place: BrowsePlace) : Showing
}

/** Holds on to the last value it was given. Not state: reading it never causes a redraw. */
internal class Kept<T : Any> {
    var value: T? = null
}

/** How deep the tab was the last time it was drawn, for telling forwards from back. */
private class Depth {
    var value = 0
}
