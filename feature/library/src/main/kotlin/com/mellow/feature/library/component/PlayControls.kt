package com.mellow.feature.library.component

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.component.Icon
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.theme.MellowTheme

/*
 * The two controls at the top of anything in the Library that can be played whole: a
 * playlist, an album, an artist. They work as a pair. Shuffle is a switch, not a command:
 * it only says how the list should be played. The round button does the playing, in order
 * or shuffled according to the switch.
 */

/**
 * Shuffle, as a switch. Plain glass while off; it fills with green when on, so its state
 * can be read without reading the word.
 */
@Composable
internal fun ShuffleSwitch(on: Boolean, onToggle: () -> Unit) {
    val colors = MellowTheme.colors
    val glass = MellowTheme.glass
    GlassSurface(
        modifier = Modifier
            .height(LibraryDimens.ShuffleHeight)
            .semantics { stateDescription = if (on) "On" else "Off" },
        shape = GlassShape.Capsule,
        style = if (on) glass.accent else glass.regular,
        onClick = onToggle,
        onClickLabel = if (on) "Turn shuffle off" else "Turn shuffle on",
        role = Role.Switch,
        pressScale = 1.05f,
        contentColor = if (on) colors.onAccent else colors.ink,
    ) {
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(MellowIcons.Shuffle, contentDescription = null, size = 20.dp)
            Spacer(Modifier.width(10.dp))
            Text("Shuffle", style = MellowTheme.type.headline)
        }
    }
}

/**
 * The one green disc on the page: plays the list, or pauses it when it is what is on.
 *
 * @param what the list it plays, for a screen reader: "playlist", "album".
 */
@Composable
internal fun PlayButton(playing: Boolean, what: String, onClick: () -> Unit) {
    GlassSurface(
        modifier = Modifier.size(LibraryDimens.PlayButton),
        shape = GlassShape.Capsule,
        style = MellowTheme.glass.accent,
        onClick = onClick,
        role = Role.Button,
        pressScale = 1.08f,
        contentColor = MellowTheme.colors.onAccent,
    ) {
        Icon(
            icon = if (playing) MellowIcons.Pause else MellowIcons.Play,
            contentDescription = if (playing) "Pause" else "Play $what",
            size = 28.dp,
        )
    }
}
