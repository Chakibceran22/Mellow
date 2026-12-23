package com.mellow.feature.editor

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mellow.core.data.millisOf
import com.mellow.core.designsystem.component.Button
import com.mellow.core.designsystem.component.ButtonKind
import com.mellow.core.designsystem.component.GlassIconButton
import com.mellow.core.designsystem.component.GlassToast
import com.mellow.core.designsystem.component.Icon
import com.mellow.core.designsystem.component.SkeletonTextLine
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.glass.GlassScene
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.light.LightField
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.designsystem.theme.tabular
import com.mellow.feature.editor.component.EditorSheets
import com.mellow.feature.editor.component.WaveformView
import com.mellow.feature.editor.component.clock

/**
 * The editor for a song's sound, filling the screen.
 *
 * From the top: a way out, the things done now and then behind three dots, and a way to
 * save; the song drawn as its sound, with the part that is marked between two handles;
 * the times of the marks; undo, play and redo. What can be done with a marked part comes
 * up under those once a part is marked, and not before: a page of buttons that do nothing
 * yet is a page that has to be read.
 *
 * It is a scene of its own in the app's glass, like the player: the page lies under, and
 * the sheets that ask something rise over it.
 */
@Composable
fun EditorScreen(viewModel: EditorViewModel, modifier: Modifier = Modifier) {
    // Writing over a song is something Android asks the user about itself.
    val confirmWrite = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onWriteAnswered(result.resultCode == Activity.RESULT_OK)
    }
    val question = viewModel.writeQuestion
    LaunchedEffect(question) {
        if (question != null) {
            // Taken before it is put, so that a rebuilt screen does not put it twice.
            viewModel.onWriteQuestionShown()
            confirmWrite.launch(IntentSenderRequest.Builder(question).build())
        }
    }

    GlassScene(
        modifier = modifier
            .fillMaxSize()
            // The app is still there underneath. A touch on a part of this page that does
            // nothing must end here, and not go through to whatever lies under it.
            .pointerInput(Unit) { detectTapGestures { } },
        backdrop = { Page(viewModel) },
    ) {
        EditorSheets(viewModel)
        GlassToast(
            message = viewModel.notice,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
        )
    }
}

@Composable
private fun Page(viewModel: EditorViewModel) {
    GlassScene(
        modifier = Modifier.fillMaxSize(),
        backdrop = { LightField(Modifier.fillMaxSize(), vividness = 1.1f) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = MellowTheme.spacing.gutter),
        ) {
            Spacer(Modifier.height(8.dp))
            TopBar(viewModel)
            Spacer(Modifier.height(MellowTheme.spacing.lg))
            when (viewModel.stage) {
                EditorStage.Opening -> Opening()
                EditorStage.Ready -> Editing(viewModel)
                EditorStage.NotSupported -> Message(
                    title = "This song cannot be cut",
                    body = "Only MP3 songs can be edited for now, and this one is another kind of file.",
                )
                EditorStage.CannotRead -> Message(
                    title = "The song could not be opened",
                    body = "Its file is no longer on the phone, or cannot be read.",
                )
            }
        }
    }
}

@Composable
private fun TopBar(viewModel: EditorViewModel) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(MellowIcons.Close, contentDescription = "Close the editor", onClick = viewModel::askToClose)
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Edit audio", style = MellowTheme.type.caption, color = MellowTheme.colors.inkMuted, maxLines = 1)
            Text(
                text = viewModel.track?.title.orEmpty(),
                style = MellowTheme.type.headline,
                maxLines = 1,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (viewModel.stage == EditorStage.Ready) {
            GlassIconButton(MellowIcons.More, contentDescription = "More: add a song, split", onClick = viewModel::showMore)
            Spacer(Modifier.width(10.dp))
        }
        // There is nothing to save until something has been done.
        val ready = viewModel.stage == EditorStage.Ready && viewModel.changed
        Button(
            text = "Save",
            onClick = { if (ready) viewModel.askToSave() },
            kind = ButtonKind.Primary,
            modifier = Modifier.graphicsLayer { alpha = if (ready) 1f else FadedAlpha },
        )
    }
}

/** The editor proper, once the song has been read. */
@Composable
private fun Editing(viewModel: EditorViewModel) {
    val edit = viewModel.edit ?: return
    val shape = viewModel.shape ?: return
    val joins = remember(edit) { edit.joins() }

    Column(Modifier.fillMaxSize()) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = GlassShape.Continuous(MellowTheme.radii.card),
            style = MellowTheme.glass.regular,
            contentAlignment = Alignment.TopStart,
        ) {
            WaveformView(
                frames = edit.frames,
                peaks = viewModel.peaks,
                joins = joins,
                selectionStart = viewModel.selectionStart,
                selectionEnd = viewModel.selectionEnd,
                playing = viewModel.playing,
                position = viewModel::positionFrame,
                millisOf = { shape.millisOf(it) },
                onSelect = viewModel::select,
                onSeek = viewModel::seek,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }

        Spacer(Modifier.height(MellowTheme.spacing.sm))
        Times(viewModel)
        Spacer(Modifier.height(MellowTheme.spacing.md))

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Faded(enabled = viewModel.canUndo) {
                GlassIconButton(MellowIcons.Undo, contentDescription = "Undo", onClick = viewModel::undo)
            }
            Spacer(Modifier.weight(1f))
            GlassIconButton(
                icon = if (viewModel.playing) MellowIcons.Pause else MellowIcons.Play,
                contentDescription = if (viewModel.playing) "Pause" else "Play from the playhead",
                onClick = viewModel::togglePlay,
                size = 68.dp,
                iconSize = 28.dp,
            )
            Spacer(Modifier.weight(1f))
            Faded(enabled = viewModel.canRedo) {
                GlassIconButton(MellowIcons.Redo, contentDescription = "Redo", onClick = viewModel::redo)
            }
        }

        Spacer(Modifier.height(MellowTheme.spacing.md))
        ForTheMarkedPart(viewModel)
        Spacer(Modifier.height(MellowTheme.spacing.md))
    }
}

/**
 * What can be done with the marked part, once there is one: keep it, or cut it out.
 * Until then, in the same room so that nothing moves when they come, a line saying how a
 * part is marked.
 */
@Composable
private fun ForTheMarkedPart(viewModel: EditorViewModel) {
    Box(Modifier.fillMaxWidth().height(ActionsHeight), contentAlignment = Alignment.Center) {
        Crossfade(targetState = viewModel.canKeep, label = "marked") { marked ->
            if (marked) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MellowTheme.spacing.sm)) {
                    Action(
                        icon = MellowIcons.KeepPart,
                        title = "Keep",
                        subtitle = "The marked part",
                        does = "Keep only the marked part",
                        onClick = viewModel::keepMarked,
                        modifier = Modifier.weight(1f),
                    )
                    Action(
                        icon = MellowIcons.CutOut,
                        title = "Cut out",
                        subtitle = "The marked part",
                        does = "Cut the marked part out",
                        onClick = viewModel::cutOutMarked,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Box(Modifier.fillMaxWidth().height(ActionsHeight), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Drag the two handles to mark a part of the song",
                        style = MellowTheme.type.callout,
                        color = MellowTheme.colors.inkMuted,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** Where the marks are, how long the marked part is, and where the playhead stands. */
@Composable
private fun Times(viewModel: EditorViewModel) {
    val edit = viewModel.edit ?: return
    val shape = viewModel.shape ?: return
    val colors = MellowTheme.colors
    val figures = MellowTheme.type.callout.tabular

    // The playhead's time is read on every frame while it plays, and only its own text is done again for that.
    var playheadFrame by remember { mutableIntStateOf(viewModel.playhead) }
    val playing = viewModel.playing
    val resting = viewModel.playhead
    LaunchedEffect(playing, resting) {
        playheadFrame = viewModel.positionFrame()
        while (playing) withFrameNanos { playheadFrame = viewModel.positionFrame() }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Marked", style = MellowTheme.type.label, color = colors.inkMuted, maxLines = 1)
            Text(
                text = clock(shape.millisOf(viewModel.selectionStart), tenths = true) + " to " +
                    clock(shape.millisOf(viewModel.selectionEnd), tenths = true),
                style = figures,
                color = colors.accent,
                maxLines = 1,
            )
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Playhead", style = MellowTheme.type.label, color = colors.inkMuted, maxLines = 1)
            Text(clock(shape.millisOf(playheadFrame), tenths = true), style = figures, maxLines = 1)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(if (viewModel.measuring) "Reading the sound" else "Length", style = MellowTheme.type.label, color = colors.inkMuted, maxLines = 1)
            Text(clock(shape.millisOf(edit.frames), tenths = true), style = figures, maxLines = 1)
        }
    }
}

/**
 * One of the things that can be done with the marked part: a tile of glass with what it is and what it acts on.
 *
 * @param subtitle a few words, short enough to fit half the width of a phone.
 * @param does the whole of what a press will do, for someone who is told and does not see.
 */
@Composable
private fun Action(icon: ImageVector, title: String, subtitle: String, does: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    GlassSurface(
        modifier = modifier,
        shape = GlassShape.Continuous(MellowTheme.radii.card),
        onClick = onClick,
        onClickLabel = does,
        role = Role.Button,
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MellowTheme.colors.accent, size = 22.dp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MellowTheme.type.headline, maxLines = 1)
                Text(subtitle, style = MellowTheme.type.caption, color = MellowTheme.colors.inkMuted, maxLines = 1)
            }
        }
    }
}

/** A control that is there but has nothing to act on is shown faint, and left in place. */
@Composable
private fun Faded(enabled: Boolean, content: @Composable () -> Unit) {
    Box(Modifier.graphicsLayer { alpha = if (enabled) 1f else FadedAlpha }) { content() }
}

/** While the song's sound is being read: the shape of what is coming. */
@Composable
private fun Opening() {
    Column(Modifier.fillMaxWidth()) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth().height(260.dp),
            shape = GlassShape.Continuous(MellowTheme.radii.card),
        ) {}
        Spacer(Modifier.height(MellowTheme.spacing.md))
        SkeletonTextLine(width = 180.dp, lineHeight = 22.dp, ink = 12.dp)
        Spacer(Modifier.height(MellowTheme.spacing.xs))
        SkeletonTextLine(width = 120.dp, lineHeight = 22.dp, ink = 12.dp)
    }
}

/** When there is nothing to edit: why, in the middle of the page. */
@Composable
private fun Message(title: String, body: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 12.dp)) {
            Icon(MellowIcons.EditAudio, contentDescription = null, tint = MellowTheme.colors.inkFaint, modifier = Modifier.size(44.dp), size = 44.dp)
            Spacer(Modifier.height(MellowTheme.spacing.md))
            Text(title, style = MellowTheme.type.title, textAlign = TextAlign.Center)
            Spacer(Modifier.height(MellowTheme.spacing.xs))
            Text(body, style = MellowTheme.type.body, color = MellowTheme.colors.inkMuted, textAlign = TextAlign.Center)
        }
    }
}

private const val FadedAlpha = 0.38f

/** The room kept under the transport for what can be done with a marked part. */
private val ActionsHeight = 72.dp
