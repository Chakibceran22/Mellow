package com.mellow.feature.library.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.component.Button
import com.mellow.core.designsystem.component.Icon
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.component.TrackRowSkeleton
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.ContinuousCornerShape
import com.mellow.core.designsystem.theme.MellowSpacing
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.Album
import com.mellow.core.model.Artist
import com.mellow.core.model.Playlist
import com.mellow.feature.library.LibrarySegment

/**
 * The Library's front page: one of three lists, and the control that picks which. The
 * playlists the user has made, the albums on the phone two to a row, or its artists.
 *
 * Albums and artists are read a page at a time. Nearing the end of what has been read
 * calls for more, and a few placeholders stand in if the scroll gets there first.
 *
 * @param list how far the list that is showing is scrolled. It is the caller's to keep,
 *   one for each of the three, so that coming back from an album finds the list where it
 *   was left.
 * @param playlists null while they are being read. [albums] and [artists] likewise, and
 *   those two are not read at all until their list is first asked for.
 * @param access false while Mellow may not read the phone's music, which is then why
 *   there are no albums or artists to list.
 */
@Composable
internal fun LibraryFront(
    segment: LibrarySegment,
    list: LazyListState,
    playlists: List<Playlist>?,
    albums: List<Album>?,
    moreAlbums: Boolean,
    artists: List<Artist>?,
    moreArtists: Boolean,
    access: Boolean,
    contentPadding: PaddingValues,
    onSegment: (LibrarySegment) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onCreatePlaylist: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onAlbumsNearEnd: () -> Unit,
    onArtistsNearEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MellowTheme.spacing
    val gutter = Modifier.padding(horizontal = spacing.gutter)
    val albumRows = remember(albums) { albums?.chunked(2) }

    // Ask for the next page well before the last row is on screen.
    val nearEnd by remember(list) {
        derivedStateOf {
            val total = list.layoutInfo.totalItemsCount
            val lastVisible = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            // Not before the list has been laid out: until then it has no rows, and "no
            // rows left" would be taken for the end of it.
            total > 0 && lastVisible >= total - LoadAhead
        }
    }
    LaunchedEffect(nearEnd, segment, albums?.size, artists?.size, moreAlbums, moreArtists) {
        if (nearEnd && segment == LibrarySegment.Albums && moreAlbums) onAlbumsNearEnd()
        if (nearEnd && segment == LibrarySegment.Artists && moreArtists) onArtistsNearEnd()
    }

    LazyColumn(modifier = modifier.fillMaxSize(), state = list, contentPadding = contentPadding) {
        item(key = "header") {
            Text(
                text = "Library",
                style = MellowTheme.type.display,
                modifier = gutter.padding(top = spacing.lg, bottom = spacing.md).semantics { heading() },
            )
        }
        item(key = "segments") {
            Segments(chosen = segment, onChoose = onSegment, modifier = gutter.padding(bottom = spacing.md))
        }

        when (segment) {
            LibrarySegment.Playlists -> playlistRows(playlists, spacing, onOpenPlaylist, onCreatePlaylist)
            LibrarySegment.Albums -> albumRows(albumRows, moreAlbums, access, spacing, onOpenAlbum)
            LibrarySegment.Artists -> artistRows(artists, moreArtists, access, spacing, onOpenArtist)
        }
    }
}

/** The playlists, under a row that makes a new one; or, with none yet, what a playlist is and how to make the first. */
private fun LazyListScope.playlistRows(
    playlists: List<Playlist>?,
    spacing: MellowSpacing,
    onOpen: (String) -> Unit,
    onCreate: () -> Unit,
) {
    when {
        playlists == null -> items(3, key = { "loading-$it" }) { TrackRowSkeleton(index = it) }

        playlists.isEmpty() -> item(key = "no-playlists") {
            Column(Modifier.padding(horizontal = spacing.gutter).padding(top = spacing.xs)) {
                Text(
                    text = "A playlist is a list of songs you put together. Press and hold any song to pick it, " +
                        "pick as many as you like, then choose Add to playlist.",
                    color = MellowTheme.colors.inkMuted,
                    modifier = Modifier.widthIn(max = 340.dp),
                )
                Spacer(Modifier.height(spacing.lg))
                Button("Create playlist", onClick = onCreate, icon = MellowIcons.Add)
            }
        }

        else -> {
            item(key = "new-playlist") { NewPlaylistRow(onClick = onCreate) }
            items(playlists, key = { it.id }, contentType = { "playlist" }) { playlist ->
                PlaylistRow(playlist, onClick = { onOpen(playlist.id) })
            }
        }
    }
}

/** The albums, two to a row. [rows] is null while the first of them are being read. */
private fun LazyListScope.albumRows(
    rows: List<List<Album>>?,
    more: Boolean,
    access: Boolean,
    spacing: MellowSpacing,
    onOpen: (Album) -> Unit,
) {
    val row = Modifier.fillMaxWidth().padding(horizontal = spacing.gutter).padding(bottom = spacing.lg)
    val between = Arrangement.spacedBy(spacing.md)
    when {
        rows == null -> items(2, key = { "loading-$it" }) { index ->
            Row(row, horizontalArrangement = between) {
                AlbumTileSkeleton(Modifier.weight(1f), index = index * 2)
                AlbumTileSkeleton(Modifier.weight(1f), index = index * 2 + 1)
            }
        }

        rows.isEmpty() -> item(key = "no-albums") {
            NothingHere(if (access) "No albums on this phone yet." else "Allow access to music on Home, and your albums will be listed here.")
        }

        else -> {
            items(rows, key = { it.first().id }, contentType = { "album-row" }) { pair ->
                Row(row, horizontalArrangement = between) {
                    for (album in pair) {
                        AlbumTile(album, onClick = { onOpen(album) }, modifier = Modifier.weight(1f))
                    }
                    // An odd one out keeps to its own half of the row.
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            if (more) {
                item(key = "albums-more", contentType = "album-skeleton") {
                    Row(row, horizontalArrangement = between) {
                        AlbumTileSkeleton(Modifier.weight(1f), index = 0)
                        AlbumTileSkeleton(Modifier.weight(1f), index = 1)
                    }
                }
            }
        }
    }
}

/** The artists, by name. */
private fun LazyListScope.artistRows(
    artists: List<Artist>?,
    more: Boolean,
    access: Boolean,
    spacing: MellowSpacing,
    onOpen: (Artist) -> Unit,
) {
    when {
        artists == null -> items(4, key = { "loading-$it" }) { ArtistRowSkeleton(index = it) }

        artists.isEmpty() -> item(key = "no-artists") {
            NothingHere(if (access) "No artists on this phone yet." else "Allow access to music on Home, and your artists will be listed here.")
        }

        else -> {
            items(artists, key = { it.id }, contentType = { "artist" }) { artist ->
                ArtistRow(artist, onClick = { onOpen(artist) })
            }
            if (more) {
                items(TailSkeletons, key = { "artists-more-$it" }, contentType = { "artist-skeleton" }) { ArtistRowSkeleton(index = it) }
            }
        }
    }
}

/**
 * The three lists, side by side: one of them is always chosen. Each is a piece of glass,
 * and the chosen one fills with green, the way the shuffle switch does when it is on.
 */
@Composable
private fun Segments(chosen: LibrarySegment, onChoose: (LibrarySegment) -> Unit, modifier: Modifier = Modifier) {
    val colors = MellowTheme.colors
    val glass = MellowTheme.glass
    Row(
        modifier = modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (segment in LibrarySegment.entries) {
            val isChosen = segment == chosen
            GlassSurface(
                modifier = Modifier
                    .weight(1f)
                    .height(SegmentHeight)
                    .semantics { selected = isChosen },
                shape = GlassShape.Capsule,
                style = if (isChosen) glass.accent else glass.regular,
                onClick = { onChoose(segment) },
                role = Role.Tab,
                pressScale = 1.05f,
                contentColor = if (isChosen) colors.onAccent else colors.ink,
            ) {
                Text(
                    text = when (segment) {
                        LibrarySegment.Playlists -> "Playlists"
                        LibrarySegment.Albums -> "Albums"
                        LibrarySegment.Artists -> "Artists"
                    },
                    style = MellowTheme.type.callout,
                    maxLines = 1,
                )
            }
        }
    }
}

/** The first row of the playlists: the way to make another, shaped like the rows under it. */
@Composable
private fun NewPlaylistRow(onClick: () -> Unit) {
    val colors = MellowTheme.colors
    val tile = remember { ContinuousCornerShape(LibraryDimens.RowCoverRadius) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressable(onClick = onClick, pressedScale = 0.98f)
            .padding(horizontal = MellowTheme.spacing.gutter, vertical = LibraryDimens.RowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(LibraryDimens.RowCover)
                .drawBehind { drawOutline(tile.createOutline(size, layoutDirection, this), colors.wash) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(MellowIcons.Add, contentDescription = null, tint = colors.accent, size = 22.dp)
        }
        Spacer(Modifier.width(LibraryDimens.RowGap))
        Text("New playlist", style = MellowTheme.type.headline, color = colors.accent, maxLines = 1)
    }
}

/** What a list says when the phone has nothing for it. */
@Composable
private fun NothingHere(text: String) {
    val spacing = MellowTheme.spacing
    Text(text, color = MellowTheme.colors.inkMuted, modifier = Modifier.padding(horizontal = spacing.gutter).padding(top = spacing.xs))
}

private val SegmentHeight = 46.dp

/** How many rows from the end of what is loaded the next page is asked for. */
private const val LoadAhead = 8
private const val TailSkeletons = 3
