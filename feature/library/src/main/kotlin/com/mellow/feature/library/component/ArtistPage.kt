package com.mellow.feature.library.component

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.component.CoverArt
import com.mellow.core.designsystem.component.GlassIconButton
import com.mellow.core.designsystem.component.SelectionState
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.component.TrackRow
import com.mellow.core.designsystem.component.TrackRowSkeleton
import com.mellow.core.designsystem.component.formatDuration
import com.mellow.core.designsystem.component.pickedOrNull
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.Album
import com.mellow.feature.library.OpenArtist
import com.mellow.feature.library.songs

/**
 * One artist, opened: who they are, the two controls that play everything of theirs,
 * their albums side by side, and then every song, album by album.
 *
 * An album opens its own page. Songs are selected the same way as everywhere else, by
 * pressing and holding one.
 *
 * @param open the artist, or null while they are still being found.
 * @param playingHere true while what is sounding was started from this artist.
 * @param currentTrackId the track loaded in the player, playing or paused.
 */
@Composable
internal fun ArtistPage(
    open: OpenArtist?,
    shuffle: Boolean,
    currentTrackId: String?,
    isPlaying: Boolean,
    playingHere: Boolean,
    selection: SelectionState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onPlay: () -> Unit,
    onShuffleToggle: () -> Unit,
    onTrackClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MellowTheme.spacing
    val colors = MellowTheme.colors
    val gutter = Modifier.padding(horizontal = spacing.gutter)
    val albums = open?.albums
    val tracks = open?.tracks

    LazyColumn(modifier = modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "bar") {
            Row(gutter.fillMaxWidth().padding(top = spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(MellowIcons.Back, contentDescription = "Back", onClick = onBack)
            }
        }

        if (open != null) {
            item(key = "hero") {
                val artist = open.artist
                Column(
                    modifier = gutter.fillMaxWidth().padding(top = spacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CoverArt(
                        uri = artist.artwork?.uri,
                        modifier = Modifier.size(ArtistPicture),
                        shape = CircleShape,
                        elevation = 18.dp,
                        emptyIcon = MellowIcons.Artist,
                    )
                    Spacer(Modifier.height(spacing.lg))
                    Text(
                        text = artist.name,
                        style = MellowTheme.type.title,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(holdings(artist), style = MellowTheme.type.callout, color = colors.inkMuted)
                }
            }

            item(key = "controls") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = spacing.lg, bottom = spacing.md),
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShuffleSwitch(on = shuffle, onToggle = onShuffleToggle)
                    PlayButton(playing = playingHere && isPlaying, what = "everything by this artist", onClick = onPlay)
                }
            }
        }

        // Their albums, on a shelf that scrolls sideways. Left out for an artist who has
        // only loose songs, and while the albums are still being read.
        if (!albums.isNullOrEmpty()) {
            item(key = "albums-title") {
                Text(
                    text = "Albums",
                    style = MellowTheme.type.title,
                    modifier = gutter.padding(top = spacing.xs, bottom = spacing.sm).semantics { heading() },
                )
            }
            item(key = "albums") {
                LazyRow(
                    // Room above and below for the covers' shadows, which a row would otherwise cut off.
                    contentPadding = PaddingValues(horizontal = spacing.gutter, vertical = spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(spacing.md),
                ) {
                    items(albums, key = { it.id }, contentType = { "album" }) { album ->
                        AlbumTile(
                            album = album,
                            onClick = { onOpenAlbum(album) },
                            modifier = Modifier.width(ShelfTile),
                            subtitle = songs(album.trackCount),
                        )
                    }
                }
            }
            item(key = "songs-title") {
                Text(
                    text = "Songs",
                    style = MellowTheme.type.title,
                    modifier = gutter.padding(top = spacing.md, bottom = spacing.xs).semantics { heading() },
                )
            }
        }

        when {
            tracks == null -> items(5, key = { "loading-$it" }) { TrackRowSkeleton(index = it) }

            tracks.isEmpty() -> item(key = "empty") {
                Text(
                    text = "None of this artist's songs are on the phone any more.",
                    color = colors.inkMuted,
                    modifier = gutter.padding(top = spacing.xs),
                )
            }

            else -> items(tracks, key = { it.id }, contentType = { "track" }) { track ->
                TrackRow(
                    title = track.title,
                    // Everything here is by the same artist; which album is what tells the songs apart.
                    subtitle = track.album,
                    artworkUri = track.artwork.uri,
                    onClick = { if (selection.active) selection.toggle(track.id) else onTrackClick(track.id) },
                    trailing = formatDuration(track.durationMs),
                    current = track.id == currentTrackId,
                    playing = isPlaying,
                    selected = selection.pickedOrNull(track.id),
                    onLongClick = { selection.toggle(track.id) },
                )
            }
        }
    }
}

private val ArtistPicture = 168.dp
private val ShelfTile = 148.dp
