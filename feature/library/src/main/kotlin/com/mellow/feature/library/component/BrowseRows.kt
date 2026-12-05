package com.mellow.feature.library.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.component.CoverArt
import com.mellow.core.designsystem.component.Skeleton
import com.mellow.core.designsystem.component.SkeletonTextLine
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.ContinuousCornerShape
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.Album
import com.mellow.core.model.Artist
import com.mellow.feature.library.songs

/**
 * An album as a tile: its cover, as wide as the tile is given, then its name and whose it
 * is. Used two to a row in the list of albums, and side by side on an artist's page.
 */
@Composable
internal fun AlbumTile(album: Album, onClick: () -> Unit, modifier: Modifier = Modifier, subtitle: String = album.artist) {
    Column(modifier.pressable(onClick = onClick, onClickLabel = "Open ${album.title}", pressedScale = 0.97f)) {
        CoverArt(album.artwork.uri, Modifier.fillMaxWidth().aspectRatio(1f), elevation = 10.dp)
        Spacer(Modifier.height(MellowTheme.spacing.sm))
        Text(album.title, style = MellowTheme.type.headline, maxLines = 1)
        Text(subtitle, style = MellowTheme.type.caption, color = MellowTheme.colors.inkMuted, maxLines = 1)
    }
}

/** An [AlbumTile] that has not arrived yet: the same cover, bars where the words will be. */
@Composable
internal fun AlbumTileSkeleton(modifier: Modifier = Modifier, index: Int = 0) {
    val radii = MellowTheme.radii
    val cover = remember(radii) { ContinuousCornerShape(radii.cover) }
    Column(modifier) {
        Skeleton(Modifier.fillMaxWidth().aspectRatio(1f), cover)
        Spacer(Modifier.height(MellowTheme.spacing.sm))
        SkeletonTextLine(width = (96 + (index * 29) % 40).dp, lineHeight = 22.dp, ink = 14.dp)
        SkeletonTextLine(width = 72.dp, lineHeight = 18.dp, ink = 11.dp)
    }
}

/**
 * One artist in the list: a round picture borrowed from one of their albums, their name,
 * and how much of theirs is on the phone.
 */
@Composable
internal fun ArtistRow(artist: Artist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .pressable(onClick = onClick, onClickLabel = "Open ${artist.name}", pressedScale = 0.98f)
            .padding(horizontal = MellowTheme.spacing.gutter, vertical = LibraryDimens.RowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(
            uri = artist.artwork?.uri,
            modifier = Modifier.size(LibraryDimens.RowCover),
            shape = CircleShape,
            elevation = 4.dp,
            emptyIcon = MellowIcons.Artist,
        )
        Spacer(Modifier.width(LibraryDimens.RowGap))
        Column(Modifier.weight(1f)) {
            Text(artist.name, style = MellowTheme.type.headline, maxLines = 1)
            Text(holdings(artist), style = MellowTheme.type.caption, color = MellowTheme.colors.inkMuted, maxLines = 1)
        }
    }
}

/** An [ArtistRow] that has not arrived yet. */
@Composable
internal fun ArtistRowSkeleton(modifier: Modifier = Modifier, index: Int = 0) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MellowTheme.spacing.gutter, vertical = LibraryDimens.RowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Skeleton(Modifier.size(LibraryDimens.RowCover), CircleShape)
        Spacer(Modifier.width(LibraryDimens.RowGap))
        Column(Modifier.weight(1f)) {
            SkeletonTextLine(width = (104 + (index * 41) % 72).dp, lineHeight = 22.dp, ink = 14.dp)
            SkeletonTextLine(width = 92.dp, lineHeight = 18.dp, ink = 11.dp)
        }
    }
}

/** How much of an artist's music is on the phone, in words: "3 albums, 41 songs". */
internal fun holdings(artist: Artist): String {
    val albums = if (artist.albumCount == 1) "1 album" else "${artist.albumCount} albums"
    return "$albums, ${songs(artist.trackCount)}"
}

/** How long something plays for, to the minute: "43 min", "1 hr 12 min". Nothing for a length not known yet. */
internal fun playingTime(millis: Long): String? {
    if (millis <= 0L) return null
    val minutes = ((millis + 30_000L) / 60_000L).coerceAtLeast(1L)
    return if (minutes < 60L) "$minutes min" else "${minutes / 60L} hr ${minutes % 60L} min"
}
