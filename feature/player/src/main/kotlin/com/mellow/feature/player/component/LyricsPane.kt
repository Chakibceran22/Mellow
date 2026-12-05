package com.mellow.feature.player.component

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mellow.core.data.NoLyrics
import com.mellow.core.designsystem.component.Button
import com.mellow.core.designsystem.component.ButtonKind
import com.mellow.core.designsystem.component.SkeletonTextLine
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.light.prefersReducedMotion
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.designsystem.theme.tabular
import com.mellow.core.model.Lyrics
import com.mellow.core.model.LyricsSource
import com.mellow.feature.player.FurthestLyricsNudgeMs
import com.mellow.feature.player.LyricsView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs

/**
 * The words of the song that is on, where its cover was.
 *
 * Words that say when they are sung are followed as the song plays. Where the lyrics time
 * each word, the line being sung fills with full ink word by word, as the voice reaches
 * each; where they only time the line, the whole line is lit, and is fully lit by the
 * time it is sung. The rest wait in a fainter ink, and the list keeps the line being sung
 * a third of the way down. A tap on a line plays from it. If the user scrolls for
 * themselves, the list lets them, and takes up following again a few seconds after they
 * stop. Words with no times are simply there to be read and scrolled.
 *
 * Each line is laid out in the direction of its own first letter, so a line of Arabic or
 * Hebrew runs from the right although the app around it runs from the left.
 *
 * When there are no words to show, it says which of the reasons it is, each in a line or
 * two, with whatever can be done about it.
 *
 * Nothing here is glass: it is plain text over the lit room, and the only thing that
 * changes from one line to the next, or from one word to the next, is a colour.
 *
 * @param song which song this is, by its id. The list keeps its place for as long as it is the same one.
 * @param view what there is to show.
 * @param position how far into the song the player is, in milliseconds, as it is sampled
 *   for the bar. The words go by it only while the music stands still.
 * @param now asks the player how far into the song it is at this very moment. The words
 *   go by this while the music plays, asked once for each frame that is drawn.
 * @param playing whether the music is playing and the player is on screen. Nothing here
 *   is redrawn from one frame to the next unless it is.
 * @param awake keep the screen from going dark: while words are showing and the music
 *   plays, when the screen is being read and not touched.
 * @param offsetMs how far the user has moved this song's words against its music, in
 *   milliseconds: more than nothing and every line and word comes that much later.
 * @param onSeek a line was tapped: play from this many milliseconds into the music.
 * @param onNudge the user moved the words by this many milliseconds, later or earlier.
 * @param onOnTime the user put the words back on their own times.
 * @param onPullDown the words were pulled down past their own top. That is the pull that
 *   closes the player from anywhere else on it, and it should close it from here too.
 * @param onAllowOnline the user chose to let Mellow look for words online.
 * @param onLookAgain the user asked for another look.
 */
@Composable
internal fun LyricsPane(
    song: String,
    view: LyricsView,
    position: State<Long>,
    now: () -> Long,
    playing: Boolean,
    awake: Boolean,
    offsetMs: Long,
    onSeek: (Long) -> Unit,
    onNudge: (Long) -> Unit,
    onOnTime: () -> Unit,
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
                if (view.lyrics.synced) {
                    Followed(song, view.lyrics, position, now, playing, offsetMs, onSeek, onNudge, onOnTime, onPullDown)
                } else {
                    Plain(song, view.lyrics, onPullDown)
                }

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
 * Words with their times. Which lines are being sung, and how far through them the voice
 * is, are worked out from the player's position where they are read: a line is only
 * composed again when it starts or stops being sung, and the list only when the line to
 * keep in view changes. What moves between those moments is drawn and nothing more.
 */
@Composable
private fun Followed(
    song: String,
    lyrics: Lyrics,
    position: State<Long>,
    now: () -> Long,
    playing: Boolean,
    offsetMs: Long,
    onSeek: (Long) -> Unit,
    onNudge: (Long) -> Unit,
    onOnTime: () -> Unit,
    onPullDown: () -> Unit,
) {
    val lines = lyrics.lines
    // A list of its own for each song, so that the next song's words open at their top.
    // By the song and not by the words: when the same song's words come again with a time
    // for each word, the list stays where the reader has it.
    val list = remember(song) { LazyListState() }
    val pullDown = rememberPullDown(onPullDown)

    // Whether animations are off. Read again each time the app is come back to: the setting is changed outside it.
    val context = LocalContext.current
    var still by remember { mutableStateOf(context.prefersReducedMotion()) }
    LifecycleResumeEffect(context) {
        still = context.prefersReducedMotion()
        onPauseOrDispose { }
    }
    // Where the song is as the words are to take it. Moved later by the user, the words
    // are told a time that much behind the player's, so each line and word comes that much
    // after its own time; moved earlier, a time ahead of it.
    val wordsNow = remember(now, offsetMs) { { now() - offsetMs } }
    val askNow = rememberUpdatedState(wordsNow)
    // Read where it is needed and not before, so that moving the words composes no line again.
    val offsetNow = rememberUpdatedState(offsetMs)
    // Told where the song is as it is made, so that the first frame already has the right lines lit.
    val clock = remember(lyrics, still) {
        LyricsClock(lines, askNow, still).also { it.moveTo(wordsNow(), playing) }
    }
    // While the music plays the clock is told where the song is once for each frame, and
    // only then: with the music stopped, or the words away, no frame is asked for. While
    // it stands still the clock hears of it when the player reports a new place, or when
    // the words are moved: then the lines change under the finger, music or no music.
    LaunchedEffect(clock, playing) {
        if (playing) {
            while (true) withFrameNanos { clock.moveTo(askNow.value(), playing = true) }
        } else {
            snapshotFlow { position.value - offsetNow.value }.collect { clock.moveTo(askNow.value(), playing = false) }
        }
    }
    val current = clock.leading
    // Read as the line changes: whether the song played its way here or was moved here.
    val steady = clock.steady

    // The user's own scrolling comes first. A few seconds after they let go, the song is followed again.
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var following by remember(song) { mutableStateOf(true) }
    LaunchedEffect(dragged) {
        if (dragged) {
            following = false
        } else {
            delay(FollowAgainAfterMs)
            following = true
        }
    }
    LaunchedEffect(clock, current, following) {
        if (!following) return@LaunchedEffect
        // The list has no height until it has been laid out once, which is waited for.
        val height = snapshotFlow { list.layoutInfo.viewportSize.height }.first { it > 0 }
        if (current < 0) {
            // Before the first line: the song was started over. Back to the top with it.
            list.animateScrollToItem(0)
            return@LaunchedEffect
        }
        // A third of the way down, so the lines still to come can be read ahead.
        val third = height / 3
        val onScreen = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == current }
        if (still || (onScreen == null && !steady)) {
            // Animations are off, or the song was moved to somewhere far from here: the list is simply put there.
            list.scrollToItem(current, scrollOffset = -third)
        } else if (onScreen == null) {
            list.animateScrollToItem(current, scrollOffset = -third)
        } else {
            // The usual case, a line taken up as the song plays: it starts for its place
            // the moment it is taken up, on the app's own spring, and is there before it is sung.
            list.animateScrollBy((onScreen.offset - third).toFloat(), MellowMotion.settle())
        }
    }

    // The player's title size, with one thing changed: each line reads in the direction of its own letters.
    val title = MellowTheme.type.title
    val style = remember(title) { title.copy(textDirection = TextDirection.Content, textAlign = TextAlign.Start) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().nestedScroll(pullDown),
            // Room under the last line for it to come up to where the sung line sits.
            contentPadding = PaddingValues(top = 8.dp, bottom = 180.dp),
        ) {
            items(
                count = lines.size,
                key = { it },
                contentType = { if (lines[it].text.isEmpty()) "gap" else if (lines[it].words != null) "words" else "line" },
            ) { index ->
                val line = lines[index]
                if (line.text.isEmpty()) {
                    // A stretch with no singing.
                    Spacer(Modifier.height(GapHeight))
                } else {
                    TimedLine(
                        line = line,
                        index = index,
                        clock = clock,
                        style = style,
                        onClick = {
                            // To where this line is sung in the music, which is not its own time once the words are moved.
                            line.startMs?.let { onSeek(it + offsetNow.value) }
                            // Whoever picks a line wants to go on from it.
                            following = true
                        },
                    )
                }
            }
            item(key = "source", contentType = "source") { SourceLine(lyrics.source) }
        }
        Timing(offsetMs, onNudge, onOnTime)
    }
}

/**
 * Moves the words against the music, a tenth of a second at a time. Words are timed on
 * one recording of a song, and the file on the phone may be another: the same song with a
 * longer opening, or with the silence before it cut. They are then early or late by the
 * same amount all the way through, and this is how that amount is taken out.
 *
 * Quiet, under the words: two words to press and, between them, how far things stand
 * from where they started. That turns green once the words are moved, and a press on it
 * puts them back.
 */
@Composable
private fun Timing(offsetMs: Long, onNudge: (Long) -> Unit, onOnTime: () -> Unit) {
    val colors = MellowTheme.colors
    val moved = offsetMs != 0L
    val standing = timingOf(offsetMs)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TimingStep(
            text = "Earlier",
            label = "Show the words earlier",
            standing = standing,
            enabled = offsetMs > -FurthestLyricsNudgeMs,
            alignment = Alignment.CenterStart,
            onClick = { onNudge(-NudgeMs) },
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .then(if (moved) Modifier.pressable(onClick = onOnTime, onClickLabel = "Put the words back on time", pressedScale = 0.97f) else Modifier)
                .heightIn(min = StepHeight),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = standing,
                style = MellowTheme.type.caption.tabular,
                color = if (moved) colors.accent else colors.inkFaint,
                maxLines = 1,
            )
        }
        TimingStep(
            text = "Later",
            label = "Show the words later",
            standing = standing,
            enabled = offsetMs < FurthestLyricsNudgeMs,
            alignment = Alignment.CenterEnd,
            onClick = { onNudge(NudgeMs) },
        )
    }
}

/**
 * One of the two words that move the lyrics. As large to the finger as any button, with
 * the word itself kept against the edge the lyrics are set to.
 *
 * @param standing how far the words stand from their own times, said after the word to
 *   someone who is listening to the screen and not looking at it, each time it changes.
 * @param enabled false once the words are as far this way as they go: the word goes
 *   faint and does not take a press.
 */
@Composable
private fun TimingStep(
    text: String,
    label: String,
    standing: String,
    enabled: Boolean,
    alignment: Alignment,
    onClick: () -> Unit,
) {
    val colors = MellowTheme.colors
    Box(
        modifier = Modifier
            .pressable(onClick = onClick, onClickLabel = label, enabled = enabled, pressedScale = 0.94f)
            .sizeIn(minWidth = StepWidth, minHeight = StepHeight)
            .semantics { stateDescription = standing },
        contentAlignment = alignment,
    ) {
        Text(
            text = text,
            style = MellowTheme.type.callout,
            color = if (enabled) colors.inkMuted else colors.inkFaint,
            maxLines = 1,
        )
    }
}

/** How far the words stand from their own times, in words: "On time", "0.3 s later", "1.2 s earlier". */
private fun timingOf(offsetMs: Long): String {
    if (offsetMs == 0L) return "On time"
    val tenths = abs(offsetMs) / 100L
    return "${tenths / 10L}.${tenths % 10L} s " + if (offsetMs > 0L) "later" else "earlier"
}

/** Words with no times: there to be read, at the reader's own pace. */
@Composable
private fun Plain(song: String, lyrics: Lyrics, onPullDown: () -> Unit) {
    val lines = lyrics.lines
    val list = remember(song) { LazyListState() }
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

/** How far the words have to be pulled down past their top for the player to close. */
private val PullToClose = 56.dp

/** How far one press of Earlier or Later moves the words. */
private const val NudgeMs = 100L

/** The least room Earlier and Later take up under the finger. */
private val StepWidth = 72.dp
private val StepHeight = 48.dp

/** How long after the user stops scrolling the list goes back to following the song. */
private const val FollowAgainAfterMs = 4_000L

/** How long a look may take before anything is shown for it. */
private const val ShownAfterMs = 150L

private val GapHeight = 16.dp

/** The lines standing in for words that are on their way, each a different length as real lines are. */
private val StandInWidths = listOf(212, 164, 236, 148, 196)
