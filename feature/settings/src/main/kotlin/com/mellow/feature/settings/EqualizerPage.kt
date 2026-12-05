package com.mellow.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.component.GlassIconButton
import com.mellow.core.designsystem.component.GlassSwitch
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.playback.EqualizerPreset
import com.mellow.core.playback.EqualizerState
import com.mellow.feature.settings.component.EqualizerGraph

/**
 * The equalizer: a switch, a row of shapes to pick from, and the bands themselves on a
 * pane of glass, to be moved by hand.
 *
 * It opens over Settings and the arrow at the top closes it again. Nothing on it needs
 * saving: whatever is touched is heard at once and kept.
 *
 * Off, nothing on it is lit, but all of it still answers. Picking a shape or moving a
 * band is asking to hear it, so either one turns the equalizer on.
 *
 * @param contentPadding room to leave for the status bar above and the floating bars below.
 * @param onMoveBand a finger is moving a band, to this many decibels.
 * @param onSettle the finger has lifted.
 */
@Composable
internal fun EqualizerPage(
    state: EqualizerState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onEnabled: (Boolean) -> Unit,
    onPreset: (EqualizerPreset) -> Unit,
    onMoveBand: (band: Int, level: Float) -> Unit,
    onSettle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MellowTheme.spacing
    val gutter = Modifier.padding(horizontal = spacing.gutter)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        GlassIconButton(
            icon = MellowIcons.Back,
            contentDescription = "Back to Settings",
            onClick = onBack,
            modifier = gutter.padding(top = spacing.xs),
        )
        Row(
            modifier = gutter.fillMaxWidth().padding(top = spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Equalizer",
                style = MellowTheme.type.display,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (state.available) GlassSwitch(on = state.enabled, onToggle = onEnabled, label = "Equalizer")
        }

        if (state.available) {
            Presets(chosen = if (state.enabled) state.preset else null, onChoose = onPreset)
            GlassSurface(
                modifier = gutter.fillMaxWidth().height(GraphHeight),
                shape = GlassShape.Continuous(MellowTheme.radii.card),
            ) {
                EqualizerGraph(
                    frequencies = state.frequencies,
                    levels = state.levels,
                    range = state.range,
                    lit = state.enabled,
                    onMove = onMoveBand,
                    onSettle = onSettle,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Text(
                text = "This phone has no equalizer.",
                color = MellowTheme.colors.inkMuted,
                modifier = gutter.padding(top = spacing.sm),
            )
        }
    }
}

/**
 * The shapes, side by side: a row that runs off the edge of the screen and scrolls. The
 * chosen one fills with green, as the chosen look does on Settings.
 *
 * @param chosen the shape in use, or null while the equalizer is off and none is.
 */
@Composable
private fun Presets(chosen: EqualizerPreset?, onChoose: (EqualizerPreset) -> Unit) {
    val presets = EqualizerPreset.entries
    // Open with the chosen shape in view, not somewhere off to the right.
    val chosenAt = if (chosen == null) 0 else presets.indexOf(chosen)
    val row = rememberLazyListState(initialFirstVisibleItemIndex = (chosenAt - 1).coerceAtLeast(0))
    // Moving a band by hand makes the shape Custom, which lives at the far end of the
    // row: bring it into view, so the hand can see what it did.
    LaunchedEffect(chosen) {
        if (chosen == EqualizerPreset.Custom) row.animateScrollToItem(presets.lastIndex)
    }

    LazyRow(
        state = row,
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        // Glass throws a soft shadow past its own edge, and a row cuts off whatever
        // leaves it. The room above and below is so the shadows are not cut.
        contentPadding = PaddingValues(
            start = MellowTheme.spacing.gutter,
            end = MellowTheme.spacing.gutter,
            top = ShadowRoomAbove,
            bottom = ShadowRoomBelow,
        ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(presets, key = { it.name }) { preset ->
            Preset(name = preset.title(), chosen = preset == chosen, onClick = { onChoose(preset) })
        }
    }
}

@Composable
private fun Preset(name: String, chosen: Boolean, onClick: () -> Unit) {
    val colors = MellowTheme.colors
    val glass = MellowTheme.glass
    GlassSurface(
        modifier = Modifier
            .height(PresetHeight)
            .semantics { selected = chosen },
        shape = GlassShape.Capsule,
        style = if (chosen) glass.accent else glass.regular,
        onClick = onClick,
        role = Role.RadioButton,
        pressScale = 1.05f,
        contentColor = if (chosen) colors.onAccent else colors.ink,
    ) {
        Text(name, style = MellowTheme.type.callout, maxLines = 1, modifier = Modifier.padding(horizontal = 20.dp))
    }
}

/** What a shape is called on screen. */
internal fun EqualizerPreset.title(): String = when (this) {
    EqualizerPreset.Flat -> "Flat"
    EqualizerPreset.Bass -> "Bass"
    EqualizerPreset.Vocal -> "Vocal"
    EqualizerPreset.Treble -> "Treble"
    EqualizerPreset.Rock -> "Rock"
    EqualizerPreset.Pop -> "Pop"
    EqualizerPreset.Jazz -> "Jazz"
    EqualizerPreset.Classical -> "Classical"
    EqualizerPreset.Custom -> "Custom"
}

private val PresetHeight = 44.dp
private val GraphHeight = 304.dp

// How far a capsule's shadow reaches: a little above it, further below.
private val ShadowRoomAbove = 20.dp
private val ShadowRoomBelow = 30.dp
