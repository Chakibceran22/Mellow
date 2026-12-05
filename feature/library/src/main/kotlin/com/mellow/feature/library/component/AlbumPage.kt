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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.feature.library.OpenAlbum
import com.mellow.feature.library.songs

/**
 * One album, opened: its cover and name, whose it is, the two controls that play it, and
 * its songs in the order the album plays them.
 *
 * The artist's name is a way through to everything else of theirs. Songs are selected the
 * same way as everywhere else, by pressing and holding one.
 *
 * @param open the album, or null while it is still being found: the page then holds its
 *   place with rows that have not arrived.
 * @param playingHere true while what is sounding was started from this album.
 * @param currentTrackId the track loaded in the player, playing or paused.
 */
@Composable
internal fun AlbumPage(
    open: OpenAlbum?,
    shuffle: Boolean,
    currentTrackId: String?,
    isPlaying: Boolean,
    playingHere: Boolean,
    selection: SelectionState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenArtist: () -> Unit,
    onPlay: () -> Unit,
    onShuffleToggle: () -> Unit,
    onTrackClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MellowTheme.spacing
    val colors = MellowTheme.colors
    val gutter = Modifier.padding(horizontal = spacing.gutter)
    val tracks = open?.tracks

    LazyColumn(modifier = modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "bar") {
            Row(gutter.fillMaxWidth().padding(top = spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(MellowIcons.Back, contentDescription = "Back", onClick = onBack)
            }
        }

        if (open != null) {
            item(key = "hero") {
                val album = open.album
                Column(
                    modifier = gutter.fillMaxWidth().padding(top = spacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CoverArt(album.artwork.uri, Modifier.size(LibraryDimens.HeroCover), elevation = 18.dp)
                    Spacer(Modifier.height(spacing.lg))
                    Text(
                        text = album.title,
                        style = MellowTheme.type.title,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        modifier = Modifier.semantics { heading() },
                    )
                    // Green and pressable once it is known who the artist is; plain until then.
                    if (open.artistId != null) {
                        Text(
                            text = album.artist,
                            style = MellowTheme.type.headline,
                            color = colors.accent,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier
                                .pressable(onClick = onOpenArtist, onClickLabel = "Open ${album.artist}", pressedScale = 0.97f)
                                .padding(vertical = 4.dp),
                        )
                    } else {
                        Text(
                            text = album.artist,
                            style = MellowTheme.type.headline,
                            color = colors.inkMuted,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    val count = tracks?.size ?: album.trackCount
                    val length = playingTime(open.durationMs)
                    Text(
                        text = if (length == null) songs(count) else "${songs(count)}, $length",
                        style = MellowTheme.type.callout,
                        color = colors.inkMuted,
                    )
                }
            }

            item(key = "controls") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = spacing.lg, bottom = spacing.md),
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShuffleSwitch(on = shuffle, onToggle = onShuffleToggle)
                    PlayButton(playing = playingHere && isPlaying, what = "album", onClick = onPlay)
                }
            }
        }

        when {
            tracks == null -> items(5, key = { "loading-$it" }) { TrackRowSkeleton(index = it) }

            tracks.isEmpty() -> item(key = "empty") {
                Text(
                    text = "None of this album's songs are on the phone any more.",
                    color = colors.inkMuted,
                    modifier = gutter.padding(top = spacing.xs),
                )
            }

            else -> items(tracks, key = { it.id }, contentType = { "track" }) { track ->
                TrackRow(
                    title = track.title,
                    subtitle = track.artist,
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
