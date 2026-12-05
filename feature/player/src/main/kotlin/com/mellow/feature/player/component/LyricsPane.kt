package com.mellow.feature.player.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.mellow.core.data.NoLyrics
import com.mellow.core.designsystem.component.Button
import com.mellow.core.designsystem.component.ButtonKind
import com.mellow.core.designsystem.component.SkeletonTextLine
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.LyricLine
import com.mellow.core.model.Lyrics
import com.mellow.core.model.LyricsSource
import com.mellow.feature.player.LyricsView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * The words of the song that is on, where its cover was.
 *
 * Words that say when they are sung are followed as the song plays: the line being sung
 * stands out in full ink, the rest wait in a quieter one, and the list keeps that line a
 * third of the way down. A tap on a line plays from it. If the user scrolls for
 * themselves, the list lets them, and takes up following again a few seconds after they
 * stop. Words with no times are simply there to be read and scrolled.
 *
 * Each line is laid out in the direction of its own first letter, so a line of Arabic or
 * Hebrew runs from the right although the app around it runs from the left.
 *
 * When there are no words to show, it says which of the reasons it is, each in a line or
 * two, with whatever can be done about it.
 *
 * Nothing here is glass and nothing moves by itself: it is plain text over the lit room,
 * and the only thing that changes from one line to the next is a colour.
 *
 * @param view what there is to show.
 * @param position how far into the song the player is, in milliseconds. Read only to work
 *   out which line is being sung, which changes every few seconds, not every time it does.
 * @param awake keep the screen from going dark: while words are showing and the music
 *   plays, when the screen is being read and not touched.
 * @param onSeek a line was tapped: play from this many milliseconds in.
 * @param onPullDown the words were pulled down past their own top. That is the pull that
 *   closes the player from anywhere else on it, and it should close it from here too.
 * @param onAllowOnline the user chose to let Mellow look for words online.
 * @param onLookAgain the user asked for another look.
 */
@Composable
internal fun LyricsPane(
    view: LyricsView,
    position: State<Long>,
    awake: Boolean,
    onSeek: (Long) -> Unit,
    onPullDown: () -> Unit,
    onAllowOnline: () -> Unit,
    onLookAgain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val screen = LocalView.current
    DisposableEffect(screen, awake) {
        screen.keepScreenOn = awake
        onDispose { screen.keepScreenOn = false }
    }

    Box(modifier.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        when (view) {
            LyricsView.Looking -> Looking()

            is LyricsView.Showing ->
                if (view.lyrics.synced) Followed(view.lyrics, position, onSeek, onPullDown) else Plain(view.lyrics, onPullDown)

            LyricsView.Instrumental -> Message(
                title = "Instrumental",
                body = "This one has no words.",
            )

            is LyricsView.Missing -> when (view.why) {
                NoLyrics.OnlineOff -> Message(
                    title = "No lyrics with this song",
                    body = "Mellow can look for them at lrclib.net. That sends the song's title, artist, album and length.",
                    action = "Find lyrics online",
                    onAction = onAllowOnline,
                )

                NoLyrics.NotFound -> Message(
                    title = "No lyrics found",
                    body = "None in the song's file or beside it, and none online.",
                    action = "Look again",
                    quiet = true,
                    onAction = onLookAgain,
                )

                NoLyrics.Unreachable -> Message(
                    title = "Mellow could not reach lrclib.net",
                    body = "Check the connection, then try again.",
                    action = "Try again",
                    onAction = onLookAgain,
                )

                NoLyrics.Busy -> Message(
                    title = "The lyrics service is busy",
                    body = "It asked for a wait. Try again in a little while.",
                    action = "Try again",
                    onAction = onLookAgain,
                )

                NoLyrics.Failed -> Message(
                    title = "The lyrics service gave no usable answer",
                    body = "Nothing was changed. Try again later.",
                    action = "Try again",
                    onAction = onLookAgain,
                )
            }
        }
    }
}

/**
 * Words with their times. The line being sung is worked out from the position where it
 * is read, so the list is only redone when that line changes.
 */
@Composable
private fun Followed(lyrics: Lyrics, position: State<Long>, onSeek: (Long) -> Unit, onPullDown: () -> Unit) {
    val lines = lyrics.lines
    // A list of its own for each song's words, so that the next song's open at their top.
    val list = remember(lyrics) { LazyListState() }
    val pullDown = rememberPullDown(onPullDown)
    val current by remember(lyrics) { derivedStateOf { lineAt(lines, position.value) } }

    // The user's own scrolling comes first. A few seconds after they let go, the song is followed again.
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var following by remember(lyrics) { mutableStateOf(true) }
    LaunchedEffect(dragged) {
        if (dragged) {
            following = false
        } else {
            delay(FollowAgainAfterMs)
            following = true
        }
    }
    LaunchedEffect(lyrics, current, following) {
        if (following && current >= 0) {
            // A third of the way down, so the lines still to come can be read ahead. The
            // list has no height until it has been laid out once, which is waited for.
            val height = snapshotFlow { list.layoutInfo.viewportSize.height }.first { it > 0 }
            list.animateScrollToItem(current, scrollOffset = -(height / 3))
        } else if (following) {
            // Before the first line: the song was started over. Back to the top with it.
            list.animateScrollToItem(0)
        }
    }

    // The player's title size, with one thing changed: each line reads in the direction of its own letters.
    val title = MellowTheme.type.title
    val style = remember(title) { title.copy(textDirection = TextDirection.Content) }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().nestedScroll(pullDown),
        // Room under the last line for it to come up to where the sung line sits.
        contentPadding = PaddingValues(top = 8.dp, bottom = 180.dp),
    ) {
        items(count = lines.size, key = { it }, contentType = { "line" }) { index ->
            val line = lines[index]
            if (line.text.isEmpty()) {
                // A stretch with no singing.
                Spacer(Modifier.height(GapHeight))
            } else {
                val sung = index == current
                val ink by animateColorAsState(
                    targetValue = if (sung) MellowTheme.colors.ink else MellowTheme.colors.inkFaint,
                    // The spring with no bounce in it: a colour has nowhere to overshoot to.
                    animationSpec = MellowMotion.settle(),
                    label = "lyricLine",
                )
                Text(
                    text = line.text,
                    style = style,
                    color = ink,
                    textAlign = TextAlign.Start,
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressable(
                            onClick = {
                                line.startMs?.let(onSeek)
                                // Whoever picks a line wants to go on from it.
                                following = true
                            },
                            onClickLabel = "Play from this line",
                            pressedScale = 0.98f,
                        )
                        .padding(vertical = 7.dp),
                )
            }
        }
        item(key = "source", contentType = "source") { SourceLine(lyrics.source) }
    }
}

/** Words with no times: there to be read, at the reader's own pace. */
@Composable
private fun Plain(lyrics: Lyrics, onPullDown: () -> Unit) {
    val lines = lyrics.lines
    val list = remember(lyrics) { LazyListState() }
    val pullDown = rememberPullDown(onPullDown)
    val headline = MellowTheme.type.headline
    val style = remember(headline) { headline.copy(textDirection = TextDirection.Content) }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().nestedScroll(pullDown),
        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
    ) {
        items(count = lines.size, key = { it }, contentType = { "line" }) { index ->
            val line = lines[index]
            if (line.text.isEmpty()) {
                // The space between two verses.
                Spacer(Modifier.height(GapHeight))
            } else {
                Text(
                    text = line.text,
                    style = style,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
            }
        }
        item(key = "source", contentType = "source") { SourceLine(lyrics.source) }
    }
}

/**
 * Lets a pull downwards on words that are already at their top close the player, as a
 * pull anywhere else on the player does. The list is what is under the finger, and by
 * itself it would swallow the pull and do nothing with it.
 */
@Composable
private fun rememberPullDown(onPullDown: () -> Unit): NestedScrollConnection {
    val pulledDown by rememberUpdatedState(onPullDown)
    val far = with(LocalDensity.current) { PullToClose.toPx() }
    return remember(far) {
        object : NestedScrollConnection {
            private var pulled = 0f

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // What the list had no use for of a downward drag: it is at its top, and the finger is still going.
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    pulled += available.y
                    if (pulled > far) {
                        pulled = 0f
                        pulledDown()
                    }
                } else {
                    pulled = 0f
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                pulled = 0f
                return Velocity.Zero
            }
        }
    }
}

/** Under the words, where they came from. */
@Composable
private fun SourceLine(source: LyricsSource) {
    Text(
        text = when (source) {
            LyricsSource.File -> "From the song's file"
            LyricsSource.FileBeside -> "From a lyrics file beside the song"
            LyricsSource.Online -> "From lrclib.net"
        },
        style = MellowTheme.type.caption,
        color = MellowTheme.colors.inkMuted,
        modifier = Modifier.padding(top = 20.dp),
    )
}

/**
 * While the words are being looked for. Words on the phone are found faster than the eye
 * can tell, so for the first moment nothing is shown; only a look that goes on, which
 * means it has gone online, gets lines standing in for the ones to come.
 */
@Composable
private fun Looking() {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(ShownAfterMs)
        slow = true
    }
    if (slow) {
        Column(
            modifier = Modifier.fillMaxSize().semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        ) {
            for (width in StandInWidths) SkeletonTextLine(width = width.dp, lineHeight = 30.dp, ink = 18.dp)
        }
    }
}

/**
 * What is said when there are no words to show: what is the case, a line on why or what
 * can be done, and the one thing to press if there is one.
 *
 * @param quiet for an action that is there if wanted, not the thing to do next.
 */
@Composable
private fun Message(
    title: String,
    body: String,
    action: String? = null,
    quiet: Boolean = false,
    onAction: () -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MellowTheme.type.title,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = body,
            color = MellowTheme.colors.inkMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 300.dp),
        )
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            Button(text = action, onClick = onAction, kind = if (quiet) ButtonKind.Quiet else ButtonKind.Primary)
        }
    }
}

/** Which line is being sung at [positionMs]: the last one that has begun. -1 before the first. */
private fun lineAt(lines: List<LyricLine>, positionMs: Long): Int {
    var low = 0
    var high = lines.lastIndex
    var found = -1
    while (low <= high) {
        val middle = (low + high) ushr 1
        if ((lines[middle].startMs ?: 0L) <= positionMs) {
            found = middle
            low = middle + 1
        } else {
            high = middle - 1
        }
    }
    return found
}

/** How long after the user stops scrolling the list goes back to following the song. */
/** How far the words have to be pulled down past their top for the player to close. */
private val PullToClose = 56.dp

private const val FollowAgainAfterMs = 4_000L

/** How long a look may take before anything is shown for it. */
private const val ShownAfterMs = 150L

private val GapHeight = 16.dp

/** The lines standing in for words that are on their way, each a different length as real lines are. */
private val StandInWidths = listOf(212, 164, 236, 148, 196)
