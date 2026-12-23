package com.mellow.feature.editor.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mellow.core.data.millisOf
import com.mellow.core.designsystem.component.Button
import com.mellow.core.designsystem.component.ButtonKind
import com.mellow.core.designsystem.component.Icon
import com.mellow.core.designsystem.component.SearchField
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.component.TrackRow
import com.mellow.core.designsystem.component.formatDuration
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.component.GlassSheet
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.ContinuousCornerShape
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.Track
import com.mellow.feature.editor.EditorSheet
import com.mellow.feature.editor.EditorViewModel
import com.mellow.feature.editor.JoinAt

/**
 * Whatever the editor has to ask before going on: how to save, whether to split, whether
 * to leave, which song to join on and where. One sheet of glass, with what is in it
 * changing to suit.
 */
@Composable
internal fun BoxScope.EditorSheets(viewModel: EditorViewModel) {
    val sheet = viewModel.sheet
    // A sheet that is sliding away still has to show what it was showing.
    var last by remember { mutableStateOf<EditorSheet?>(null) }
    if (sheet != null) last = sheet

    GlassSheet(visible = sheet != null, onDismiss = viewModel::dismissSheet) {
        when (val shown = last) {
            EditorSheet.Save -> SaveChoices(viewModel)
            EditorSheet.Split -> SplitQuestion(viewModel)
            EditorSheet.Discard -> DiscardQuestion(viewModel)
            EditorSheet.More -> MoreChoices(viewModel)
            is EditorSheet.AddSong -> if (shown.picked == null) SongList(viewModel) else WhereToJoin(viewModel, shown.picked)
            null -> Unit
        }
    }
}

@Composable
private fun SaveChoices(viewModel: EditorViewModel) {
    val title = viewModel.track?.title.orEmpty()
    SheetTitle(if (viewModel.saving) "Saving" else "Save the edit")
    Spacer(Modifier.height(10.dp))
    Column(Modifier.graphicsLayer { alpha = if (viewModel.saving) 0.4f else 1f }) {
        Choice(
            icon = MellowIcons.AddSong,
            title = "Save as a new song",
            subtitle = "Called \"${viewModel.newTitle}\". \"$title\" stays as it is.",
            onClick = { if (!viewModel.saving) viewModel.saveAsNew() },
        )
        if (viewModel.canReplace) {
            Choice(
                icon = MellowIcons.SaveFile,
                title = "Replace this song",
                subtitle = "Writes over its file. The sound it has now cannot be brought back.",
                onClick = { if (!viewModel.saving) viewModel.askToReplace() },
                tint = MellowTheme.colors.danger,
            )
        }
    }
}

/** What is done now and then, kept off the page so that the page is the song and little else. */
@Composable
private fun MoreChoices(viewModel: EditorViewModel) {
    val at = viewModel.shape?.millisOf(viewModel.playhead) ?: 0L
    SheetTitle("More")
    Spacer(Modifier.height(10.dp))
    Choice(
        icon = MellowIcons.AddSong,
        title = "Add a song",
        subtitle = "Join another song on, at the start, the end or the playhead",
        onClick = viewModel::askToAdd,
    )
    Choice(
        icon = MellowIcons.Split,
        title = "Split into two songs",
        subtitle = if (viewModel.canSplit) {
            "At the playhead, ${clock(at, tenths = true)}"
        } else {
            "Tap the song where it should be split first"
        },
        onClick = viewModel::askToSplit,
    )
}

@Composable
private fun SplitQuestion(viewModel: EditorViewModel) {
    val title = viewModel.track?.title.orEmpty()
    val at = viewModel.shape?.millisOf(viewModel.playhead) ?: 0L
    SheetTitle(if (viewModel.saving) "Splitting" else "Split into two songs")
    Spacer(Modifier.height(8.dp))
    Text(
        text = "Everything before ${clock(at, tenths = true)} becomes \"$title (1)\" and everything after it \"$title (2)\". " +
            "Both are new songs. \"$title\" stays as it is.",
        style = MellowTheme.type.body,
        color = MellowTheme.colors.inkMuted,
    )
    Spacer(Modifier.height(18.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button("Not now", onClick = viewModel::dismissSheet, kind = ButtonKind.Quiet, modifier = Modifier.weight(1f))
        Button(
            text = "Split",
            onClick = viewModel::split,
            kind = ButtonKind.Primary,
            icon = MellowIcons.Split,
            modifier = Modifier.weight(1f).graphicsLayer { alpha = if (viewModel.saving) 0.4f else 1f },
        )
    }
}

@Composable
private fun DiscardQuestion(viewModel: EditorViewModel) {
    SheetTitle("Leave without saving?")
    Spacer(Modifier.height(8.dp))
    Text(
        text = "What you did to this song has not been saved, and will be lost. The song itself has not been touched.",
        style = MellowTheme.type.body,
        color = MellowTheme.colors.inkMuted,
    )
    Spacer(Modifier.height(18.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button("Leave", onClick = viewModel::close, kind = ButtonKind.Quiet, modifier = Modifier.weight(1f))
        Button("Keep editing", onClick = viewModel::dismissSheet, kind = ButtonKind.Primary, modifier = Modifier.weight(1f))
    }
}

/** The songs on the phone, to choose one to join on. */
@Composable
private fun SongList(viewModel: EditorViewModel) {
    SheetTitle("Join another song on")
    Spacer(Modifier.height(12.dp))
    SearchField(
        query = viewModel.songQuery,
        onQueryChange = viewModel::searchSongs,
        placeholder = "Search your songs",
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    val songs = viewModel.songs
    if (songs.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(ListHeight), contentAlignment = Alignment.Center) {
            Text(
                text = if (viewModel.songQuery.isBlank()) "No songs on this phone." else "No song is called that.",
                style = MellowTheme.type.body,
                color = MellowTheme.colors.inkMuted,
            )
        }
    } else {
        // The sheet scrolls what is in it, and a list inside it needs a height of its own.
        LazyColumn(Modifier.fillMaxWidth().height(ListHeight)) {
            items(songs, key = Track::id) { song ->
                TrackRow(
                    title = song.title,
                    subtitle = song.artist,
                    artworkUri = song.artwork.uri,
                    onClick = { viewModel.pick(song) },
                    trailing = formatDuration(song.durationMs),
                )
            }
        }
    }
}

@Composable
private fun WhereToJoin(viewModel: EditorViewModel, song: Track) {
    val at = viewModel.shape?.millisOf(viewModel.playhead) ?: 0L
    SheetTitle("Where does it go?")
    Spacer(Modifier.height(4.dp))
    Text("\"${song.title}\" by ${song.artist}", style = MellowTheme.type.callout, color = MellowTheme.colors.inkMuted, maxLines = 1)
    Spacer(Modifier.height(10.dp))
    Choice(
        icon = MellowIcons.Previous,
        title = "At the start",
        subtitle = "It plays first, then this song",
        onClick = { viewModel.addPicked(JoinAt.Start) },
    )
    Choice(
        icon = MellowIcons.Split,
        title = "At the playhead",
        subtitle = "It comes in at ${clock(at, tenths = true)}, and this song carries on after it",
        onClick = { viewModel.addPicked(JoinAt.Playhead) },
    )
    Choice(
        icon = MellowIcons.Next,
        title = "At the end",
        subtitle = "This song plays first, then it",
        onClick = { viewModel.addPicked(JoinAt.End) },
    )
    Spacer(Modifier.height(8.dp))
    Button("Choose another song", onClick = viewModel::pickAnother, kind = ButtonKind.Quiet, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, style = MellowTheme.type.title, maxLines = 2, modifier = Modifier.semantics { heading() })
}

/** A tappable line in a sheet: a square with an icon, what it is, and a line saying what it will do. */
@Composable
private fun Choice(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit, tint: Color = MellowTheme.colors.accent) {
    val colors = MellowTheme.colors
    val tile = remember { ContinuousCornerShape(14.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressable(onClick = onClick, pressedScale = 0.98f)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .drawBehind { drawOutline(tile.createOutline(size, layoutDirection, this), colors.wash) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tint, size = 22.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MellowTheme.type.headline, color = if (tint == colors.danger) colors.danger else colors.ink, maxLines = 1)
            Text(subtitle, style = MellowTheme.type.caption, color = colors.inkMuted, maxLines = 2)
        }
    }
}

private val ListHeight = 380.dp
