package com.mellow.feature.player.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.component.Icon
import com.mellow.core.designsystem.component.IconButton
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.RepeatMode

/**
 * Shuffle, previous, play or pause, next, repeat. The play button is the one solid thing
 * on the glass.
 *
 * The row is built outward from the play button: the two toggles are fixed at the ends,
 * and previous and next each take an equal share of what is left and sit in the middle of
 * it. However wide the panel is, the play button is at its exact centre and the gaps on
 * either side match. (Five fixed-width buttons do not fit a 360dp phone, and when they
 * overflowed the whole row slid off-centre.)
 */
@Composable
internal fun Transport(
    isPlaying: Boolean,
    shuffle: Boolean,
    repeat: RepeatMode,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Toggle(
            icon = MellowIcons.Shuffle,
            label = "Shuffle",
            state = if (shuffle) "On" else "Off",
            active = shuffle,
            onClick = onToggleShuffle,
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            IconButton(MellowIcons.Previous, "Previous track", onPrevious, iconSize = 30.dp)
        }
        PlayButton(isPlaying, onTogglePlayPause)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            IconButton(MellowIcons.Next, "Next track", onNext, iconSize = 30.dp)
        }
        Toggle(
            icon = if (repeat == RepeatMode.One) MellowIcons.RepeatOne else MellowIcons.Repeat,
            label = "Repeat",
            state = when (repeat) {
                RepeatMode.Off -> "Off"
                RepeatMode.All -> "All tracks"
                RepeatMode.One -> "This track"
            },
            active = repeat != RepeatMode.Off,
            onClick = onCycleRepeat,
        )
    }
}

/**
 * The row under the transport: the song's words at one end and what is coming up at the
 * other, under shuffle and repeat. With those two they stand at the panel's four corners,
 * and all four are drawn and answer the finger alike, so that one glance reads them all:
 * quiet ink at rest, green with a dot beneath when there is something on.
 *
 * @param lyricsOpen whether the cover has given way to the song's words.
 * @param queued how many songs the user has waiting in their queue. Any at all, and the
 *   button that opens it is lit.
 */
@Composable
internal fun LyricsAndQueue(
    lyricsOpen: Boolean,
    queued: Int,
    onToggleLyrics: () -> Unit,
    onShowUpNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Toggle(
            icon = MellowIcons.Lyrics,
            label = "Lyrics",
            state = if (lyricsOpen) "On" else "Off",
            active = lyricsOpen,
            onClick = onToggleLyrics,
        )
        Spacer(Modifier.weight(1f))
        Toggle(
            icon = MellowIcons.Queue,
            label = "Up next",
            state = when (queued) {
                0 -> "Nothing in your queue"
                1 -> "1 song in your queue"
                else -> "$queued songs in your queue"
            },
            active = queued > 0,
            // It opens the sheet of what is coming up. It is lit by what is in the queue, not by being pressed.
            role = Role.Button,
            onClick = onShowUpNext,
        )
    }
}

@Composable
private fun PlayButton(isPlaying: Boolean, onClick: () -> Unit) {
    val colors = MellowTheme.colors
    // Green glass, like the other main buttons in the app.
    GlassSurface(
        modifier = Modifier.size(72.dp),
        shape = GlassShape.Capsule,
        style = MellowTheme.glass.accent,
        onClick = onClick,
        onClickLabel = if (isPlaying) "Pause" else "Play",
        role = Role.Button,
        pressScale = 1.07f,
        contentColor = colors.onAccent,
    ) {
        AnimatedContent(
            targetState = isPlaying,
            transitionSpec = { (scaleIn(initialScale = 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut()) },
            label = "playPause",
        ) { playing ->
            Icon(
                icon = if (playing) MellowIcons.Pause else MellowIcons.Play,
                contentDescription = if (playing) "Pause" else "Play",
                tint = colors.onAccent,
                size = 32.dp,
            )
        }
    }
}

/**
 * A small control that shows a state. When that state is on, it takes the accent colour
 * and gains a dot beneath it.
 *
 * @param state the state in words, for someone who cannot see the colour.
 * @param role a switch, unless pressing it does something other than turn [active] over.
 */
@Composable
private fun Toggle(
    icon: ImageVector,
    label: String,
    state: String,
    active: Boolean,
    onClick: () -> Unit,
    role: Role = Role.Switch,
) {
    val colors = MellowTheme.colors
    val tint by animateColorAsState(if (active) colors.accent else colors.inkMuted, label = "toggle")
    Box(
        modifier = Modifier
            .size(44.dp)
            .semantics { stateDescription = state }
            .pressable(onClick = onClick, onClickLabel = label, role = role, pressedScale = 0.84f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, size = 22.dp)
        if (active) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 3.dp)
                    .size(4.dp)
                    .background(colors.accent, CircleShape),
            )
        }
    }
}
