package com.mellow.feature.home.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.theme.MellowTheme
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The date, then a title that changes with the time of day. */
@Composable
internal fun HomeHeader(modifier: Modifier = Modifier) {
    // Read again each time the app is come back to. With music playing it can stay open
    // for days, and would go on saying the morning it was opened in.
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LifecycleResumeEffect(Unit) {
        now = LocalDateTime.now()
        onPauseOrDispose { }
    }
    val date = remember(now) { now.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())) }

    Column(modifier) {
        Text(date, style = MellowTheme.type.callout, color = MellowTheme.colors.inkMuted)
        Spacer(Modifier.height(2.dp))
        Text(
            text = titleFor(now.hour),
            style = MellowTheme.type.display,
            modifier = Modifier.semantics { heading() },
        )
    }
}

private fun titleFor(hour: Int): String = when (hour) {
    in 5..11 -> "Slow morning"
    in 12..16 -> "Easy afternoon"
    in 17..21 -> "Quiet evening"
    else -> "Late hours"
}
