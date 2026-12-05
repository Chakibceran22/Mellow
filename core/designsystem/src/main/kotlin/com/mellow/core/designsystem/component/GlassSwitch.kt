package com.mellow.core.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.designsystem.theme.MellowTheme

/**
 * An on/off switch: a glass capsule with a bead that slides from one end to the other.
 * Off, it is plain glass; on, it fills with green, the way every switch in the app does,
 * so its state can be read from across the room.
 *
 * The bead is moved while drawing, not by laying the switch out again, so flicking it
 * costs one redraw a frame and nothing else.
 *
 * @param label what the switch turns on and off, for a screen reader: "Equalizer".
 */
@Composable
fun GlassSwitch(
    on: Boolean,
    onToggle: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = MellowTheme.colors
    val glass = MellowTheme.glass
    // Where the bead is, from 0 (off) to 1 (on), and what it is made of. Both are read
    // only where they are drawn.
    val slide = animateFloatAsState(if (on) 1f else 0f, MellowMotion.glide(), label = "switchSlide")
    val bead = animateColorAsState(if (on) colors.onAccent else colors.ink, label = "switchBead")

    GlassSurface(
        modifier = modifier
            .size(width = SwitchWidth, height = SwitchHeight)
            .semantics {
                contentDescription = label
                stateDescription = if (on) "On" else "Off"
            },
        shape = GlassShape.Capsule,
        style = if (on) glass.accent else glass.regular,
        onClick = { onToggle(!on) },
        onClickLabel = if (on) "Turn off" else "Turn on",
        role = Role.Switch,
        pressScale = 1.08f,
    ) {
        Box(
            Modifier
                .size(BeadSize)
                .graphicsLayer {
                    // It starts in the middle, where the glass puts it, and is carried
                    // half the free run to either side.
                    translationX = (slide.value - 0.5f) * (SwitchWidth - BeadSize - BeadInset * 2).toPx()
                }
                .drawBehind { drawCircle(bead.value) },
        )
    }
}

private val SwitchWidth = 58.dp
private val SwitchHeight = 34.dp
private val BeadSize = 24.dp

/** The gap between the bead and the end of the capsule it rests against. */
private val BeadInset = 5.dp
