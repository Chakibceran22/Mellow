package com.mellow.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mellow.core.designsystem.component.Button
import com.mellow.core.designsystem.component.ButtonKind
import com.mellow.core.designsystem.component.GlassSwitch
import com.mellow.core.designsystem.component.Icon
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.Appearance
import com.mellow.core.playback.EqualizerState

/**
 * The Settings tab: the things that are set up once and then left alone, kept off the
 * pages that are used every day. The look of the app first, then its sound, then lyrics, then the backup.
 *
 * It says little. Each part is a heading, one line, and controls whose own words say what
 * they do.
 *
 * The equalizer has a page of its own, which does not leave the tab: it slides in over
 * this one, and its arrow slides it away again. So does the system back button, which is
 * why whether it is open is the shell's to keep.
 *
 * Like every page it draws no background of its own, and its buttons are glass looking
 * through to the lit room.
 *
 * @param contentPadding room to leave for the status bar above and the floating bars below.
 * @param equalizerOpen whether the equalizer's page is the one showing.
 * @param onEqualizerOpen asked to show it (true) or to go back to Settings (false).
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    contentPadding: PaddingValues,
    equalizerOpen: Boolean,
    onEqualizerOpen: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Android's own "save as" and "open" screens. The user picks the place; Mellow is
    // given that one file and nothing else, so no storage permission is involved.
    val chooseWhereToSave = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { chosen ->
        if (chosen != null) viewModel.saveBackupTo(chosen.toString())
    }
    val chooseBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosen ->
        if (chosen != null) viewModel.importBackupFrom(chosen.toString())
    }

    AnimatedContent(
        targetState = equalizerOpen,
        modifier = modifier.fillMaxSize(),
        transitionSpec = {
            // The equalizer comes in from the right and leaves the way it came.
            val direction = if (targetState) 1 else -1
            (fadeIn(MellowMotion.glide()) + slideInHorizontally(MellowMotion.glide()) { direction * it / 6 }) togetherWith
                (fadeOut(MellowMotion.glide()) + slideOutHorizontally(MellowMotion.glide()) { -direction * it / 6 })
        },
        label = "settings",
    ) { showingEqualizer ->
        if (showingEqualizer) {
            EqualizerPage(
                state = state.equalizer,
                contentPadding = contentPadding,
                onBack = { onEqualizerOpen(false) },
                onEnabled = viewModel::setEqualizerEnabled,
                onPreset = viewModel::chooseEqualizerPreset,
                onMoveBand = viewModel::moveEqualizerBand,
                onSettle = viewModel::settleEqualizer,
            )
        } else {
            SettingsContent(
                state = state,
                contentPadding = contentPadding,
                onSave = { chooseWhereToSave.launch(viewModel.backupFileName()) },
                // Any file can be offered: phones disagree about what type a .json file is, and
                // one that is not a backup is told apart by reading it.
                onImport = { chooseBackup.launch(arrayOf("*/*")) },
                onAppearance = viewModel::chooseAppearance,
                onOpenEqualizer = { onEqualizerOpen(true) },
                onLyricsOnline = viewModel::setLyricsOnline,
                onDeleteLyrics = viewModel::deleteDownloadedLyrics,
            )
        }
    }
}

@Composable
private fun SettingsContent(
    state: SettingsUiState,
    contentPadding: PaddingValues,
    onSave: () -> Unit,
    onImport: () -> Unit,
    onAppearance: (Appearance) -> Unit,
    onOpenEqualizer: () -> Unit,
    onLyricsOnline: (Boolean) -> Unit,
    onDeleteLyrics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MellowTheme.spacing
    val colors = MellowTheme.colors
    val gutter = Modifier.padding(horizontal = spacing.gutter)
    val count = state.playlistCount
    val songs = state.editedSongCount
    val anything = count != null && (count > 0 || songs > 0)

    LazyColumn(modifier = modifier.fillMaxSize(), contentPadding = contentPadding) {
        // Where the Library's title sits, so the two do not jump as the pages slide past.
        item(key = "title") {
            Text(
                text = "Settings",
                style = MellowTheme.type.display,
                modifier = gutter.padding(top = spacing.lg, bottom = spacing.md).semantics { heading() },
            )
        }
        item(key = "appearance") {
            Column(gutter.fillMaxWidth().padding(bottom = spacing.xl)) {
                Text("Appearance", style = MellowTheme.type.title, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(spacing.xs))
                Text(
                    text = "Automatic follows your phone. The widget matches.",
                    style = MellowTheme.type.callout,
                    color = colors.inkMuted,
                    modifier = Modifier.widthIn(max = 360.dp),
                )
                Spacer(Modifier.height(spacing.md))
                AppearanceChoice(chosen = state.appearance, onChoose = onAppearance)
            }
        }
        item(key = "sound") {
            Column(gutter.fillMaxWidth().padding(bottom = spacing.xl)) {
                Text("Sound", style = MellowTheme.type.title, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(spacing.md))
                EqualizerRow(equalizer = state.equalizer, onClick = onOpenEqualizer)
            }
        }
        item(key = "lyrics") {
            Column(gutter.fillMaxWidth().padding(bottom = spacing.xl)) {
                Text("Lyrics", style = MellowTheme.type.title, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(spacing.xs))
                // Off until it is turned on, and what it sends is said before it is: this
                // is the one thing in the app that goes out on the network.
                Text(
                    text = "When on, opening a song's lyrics sends its title, artist, album and length to lrclib.net.",
                    style = MellowTheme.type.callout,
                    color = colors.inkMuted,
                    modifier = Modifier.widthIn(max = 360.dp),
                )
                Spacer(Modifier.height(spacing.sm))
                Row(Modifier.fillMaxWidth().heightIn(min = RowHeight), verticalAlignment = Alignment.CenterVertically) {
                    Text("Find lyrics online", style = MellowTheme.type.headline, maxLines = 1, modifier = Modifier.weight(1f))
                    GlassSwitch(on = state.lyricsOnline, onToggle = onLyricsOnline, label = "Find lyrics online")
                }
                Spacer(Modifier.height(spacing.sm))
                Button(
                    text = "Delete downloaded lyrics",
                    onClick = onDeleteLyrics,
                    kind = ButtonKind.Quiet,
                    modifier = Modifier.fillMaxWidth(),
                )
                val note = state.lyricsNote
                if (note != null) {
                    Spacer(Modifier.height(spacing.md))
                    Text(
                        text = note,
                        modifier = Modifier.widthIn(max = 360.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        item(key = "backup") {
            Column(gutter.fillMaxWidth()) {
                Text("Backup", style = MellowTheme.type.title, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(spacing.xs))
                Text(
                    text = "Keeps your playlists when you reinstall Mellow.",
                    style = MellowTheme.type.callout,
                    color = colors.inkMuted,
                    modifier = Modifier.widthIn(max = 360.dp),
                )
                Spacer(Modifier.height(spacing.sm))
                Text(
                    text = when {
                        count == null -> " "
                        !anything -> "Nothing to back up yet."
                        songs == 0 -> if (count == 1) "1 playlist to back up." else "$count playlists to back up."
                        count == 0 -> if (songs == 1) "1 edited song to back up." else "$songs edited songs to back up."
                        else -> (if (count == 1) "1 playlist" else "$count playlists") + " and " +
                            (if (songs == 1) "1 edited song" else "$songs edited songs") + " to back up."
                    },
                    style = MellowTheme.type.callout,
                )
                Spacer(Modifier.height(spacing.lg))
                // Saving nothing would leave a file that looks like a backup and is not one.
                if (anything) {
                    Button(
                        text = if (state.working) "Working" else "Save a backup file",
                        onClick = { if (!state.working) onSave() },
                        icon = MellowIcons.SaveFile,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(spacing.sm))
                }
                Button(
                    text = if (state.working && !anything) "Working" else "Import a backup file",
                    onClick = { if (!state.working) onImport() },
                    kind = if (anything) ButtonKind.Quiet else ButtonKind.Primary,
                    icon = MellowIcons.OpenFile,
                    modifier = Modifier.fillMaxWidth(),
                )

                val result = state.result
                if (result != null) {
                    Spacer(Modifier.height(spacing.md))
                    Text(
                        text = result.message,
                        color = if (result.problem) colors.danger else colors.ink,
                        modifier = Modifier.widthIn(max = 360.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
    }
}

/**
 * The three looks, side by side: one of them is always chosen. Each is a piece of glass,
 * and the chosen one fills with green, the way the shuffle switch does when it is on, so
 * the choice can be read without reading the words.
 */
@Composable
private fun AppearanceChoice(chosen: Appearance, onChoose: (Appearance) -> Unit) {
    val colors = MellowTheme.colors
    val glass = MellowTheme.glass
    Row(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (appearance in Appearance.entries) {
            val isChosen = appearance == chosen
            GlassSurface(
                modifier = Modifier
                    .weight(1f)
                    .height(ChoiceHeight)
                    .semantics { selected = isChosen },
                shape = GlassShape.Capsule,
                style = if (isChosen) glass.accent else glass.regular,
                onClick = { onChoose(appearance) },
                role = Role.RadioButton,
                pressScale = 1.05f,
                contentColor = if (isChosen) colors.onAccent else colors.ink,
            ) {
                Text(
                    text = when (appearance) {
                        Appearance.Automatic -> "Automatic"
                        Appearance.Light -> "Light"
                        Appearance.Dark -> "Dark"
                    },
                    style = MellowTheme.type.callout,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The way in to the equalizer: one row that says whether it is on and, if it is, which
 * shape it is giving the sound.
 */
@Composable
private fun EqualizerRow(equalizer: EqualizerState, onClick: () -> Unit) {
    val colors = MellowTheme.colors
    GlassSurface(
        modifier = Modifier.fillMaxWidth().height(RowHeight),
        shape = GlassShape.Capsule,
        onClick = onClick,
        onClickLabel = "Open the equalizer",
        role = Role.Button,
        pressScale = 1.03f,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MellowIcons.Equalizer, contentDescription = null, size = 20.dp)
            Spacer(Modifier.width(12.dp))
            Text("Equalizer", style = MellowTheme.type.headline, maxLines = 1, modifier = Modifier.weight(1f))
            Text(
                text = when {
                    !equalizer.available -> "Not on this phone"
                    !equalizer.enabled -> "Off"
                    else -> equalizer.preset.title()
                },
                style = MellowTheme.type.callout,
                color = colors.inkMuted,
                maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
            Icon(MellowIcons.Forward, contentDescription = null, tint = colors.inkFaint, size = 16.dp)
        }
    }
}

private val ChoiceHeight = 46.dp
private val RowHeight = 56.dp
