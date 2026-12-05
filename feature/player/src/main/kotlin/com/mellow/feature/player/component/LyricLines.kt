package com.mellow.feature.player.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.component.pressable
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.model.LyricLine
import com.mellow.core.model.WordTimes
import kotlin.math.max
import kotlin.math.min

/**
 * Where a song is among its words: which lines are being sung, which one the list should
 * be keeping in view, and what a line being sung should draw by.
 *
 * It is told where the song is ([moveTo]), once for each frame while the music plays and
 * each time the player reports a new place while it does not. Almost every time, that
 * costs two comparisons and changes nothing: between the moment one line starts or stops
 * and the next such moment no line's standing changes, and the clock knows where those
 * two moments are. Only when the song crosses one of them does it look through the lines
 * again and let those who asked know. So a line is composed again when it starts or
 * stops being sung, and at no other time.
 *
 * What moves between those moments, the light running through a word, is drawn straight
 * from the player's position ([timeToDraw]) and involves nothing but the drawing.
 *
 * A line is taken up a little before the voice reaches it, since a change that is seen
 * to arrive late reads as lagging and one that is there just ahead reads as ready. How
 * much ahead depends on what the line does next. See the times at the foot of this file.
 *
 * @param lines the song's lines, in order of when they begin.
 * @param now asks the player where it is at this very moment.
 * @param still true when the user has turned animations off: every change is then made
 *   at once and at its time, with nothing gliding or filling.
 */
@Stable
internal class LyricsClock(
    private val lines: List<LyricLine>,
    private val now: State<() -> Long>,
    private val still: Boolean,
) {
    /** For each line, when it is taken up and when it is over. */
    private val wakeAt = LongArray(lines.size)
    private val endAt = LongArray(lines.size)

    /** Stepped each time some line starts or stops. What is read through it is asked again then. */
    private var turn by mutableIntStateOf(0)
    private var turns = 0

    /** The line the list should be keeping in view: the last one to have been taken up. -1 before the first. */
    var leading by mutableIntStateOf(-1)
        private set

    /**
     * True while the song is simply playing on. False when it stands still, and for the
     * moment after it was moved by hand: what changes then is put right at once, and not
     * shown changing.
     */
    var steady = false
        private set

    /** Whether changes may be shown happening, or are to be made at once. */
    val moves: Boolean get() = !still

    private var running by mutableStateOf(false)

    /** Where the song stands while it is not playing. */
    private var resting by mutableLongStateOf(0L)

    private var at = 0L
    private var told = false

    /**
     * Stepped on every frame the music plays through. A line being sung reads it where
     * it draws, and so is drawn again on each of them. The app's light keeps frames of
     * its own, but only while the app has the screen to itself; the words go on being
     * sung with a dialog over them.
     */
    private var frame by mutableIntStateOf(0)
    private var frames = 0

    /** No line starts or stops while the song is between these two. */
    private var quietFrom = 0L
    private var quietUntil = 0L

    init {
        for (index in lines.indices) wakeAt[index] = (lines[index].startMs ?: 0L) - lead(lines[index])
        for (index in lines.indices) endAt[index] = end(index)
    }

    /**
     * Tells the clock where the song is.
     *
     * @param playing whether the music is moving, and there is someone to see the words.
     */
    fun moveTo(positionMs: Long, playing: Boolean) {
        steady = playing && told && positionMs - at in -BackMs..JumpMs
        told = true
        at = positionMs
        running = playing
        // Set from a count of its own, never read here: this is also called as the clock
        // is made, and reading it there would have the whole list remade on every frame.
        if (playing) frame = ++frames else resting = positionMs
        if (positionMs < quietFrom || positionMs >= quietUntil) turnOver()
    }

    /** Whether this line is being sung, counting the moment before it in which it is taken up. */
    fun isLive(index: Int): Boolean {
        turn // Asked again when a line somewhere starts or stops.
        return at >= wakeAt[index] && at < endAt[index]
    }

    /** When this line is over. */
    fun endOf(index: Int): Long = endAt[index]

    /**
     * Where the song is, for a line being sung to draw by. Call it from a draw block and
     * nowhere else: while the music plays, that block is run again on the app's next
     * frame, and gets the player's position as it is then; while it does not, the block
     * is run again when the song is moved.
     */
    fun timeToDraw(): Long {
        if (!running) return resting
        frame // Drawn again with every frame the clock is told of.
        return now.value()
    }

    /** The song has crossed a moment at which some line starts or stops. Where things stand is worked out afresh. */
    private fun turnOver() {
        var from = Long.MIN_VALUE
        var until = Long.MAX_VALUE
        var last = -1
        for (index in lines.indices) {
            val wake = wakeAt[index]
            if (wake <= at) {
                last = index
                if (wake > from) from = wake
            } else if (wake < until) {
                until = wake
            }
            // A stretch with no singing is never lit, so when it is over is nobody's concern.
            if (lines[index].text.isNotEmpty()) {
                val end = endAt[index]
                if (end <= at) {
                    if (end > from) from = end
                } else if (end < until) {
                    until = end
                }
            }
        }
        quietFrom = from
        quietUntil = until
        leading = last
        turns += 1
        turn = turns
    }

    /** How long before its own time a line is taken up. */
    private fun lead(line: LyricLine): Long = when {
        // A stretch with no singing lights nothing. It only ends the line before it.
        line.text.isEmpty() -> 0L
        line.words != null -> ReadyLeadMs
        still -> FillLeadMs
        else -> LineLeadMs
    }

    /**
     * When a line is over. Its own end where the lyrics give one. Otherwise a line
     * filling word by word lasts until the next begins, and a line lit as a whole hands
     * over at the moment the next is taken up, so that two are never lit together.
     */
    private fun end(index: Int): Long {
        val line = lines[index]
        val given = line.endMs
        if (given != null) return given
        val words = line.words
        val next = index + 1
        return when {
            // The last line of a song stays lit to the end of it, as a line lit as a whole
            // always has. One filling word by word lets go once its last word has had its time.
            next > lines.lastIndex -> if (words != null) words.startsMs[words.size - 1] + LastWordMs else Long.MAX_VALUE
            // Not before its own last word has had a moment, should the next line come in over it.
            words != null -> max(lines[next].startMs ?: 0L, words.startsMs[words.size - 1] + OverlapWordMs)
            else -> wakeAt[next]
        }
    }
}

/**
 * One line of words that say when they are sung.
 *
 * A line with a time and nothing more is lit as a whole: full ink while it is sung, faint
 * before and after. It starts to light a little before its time and is fully lit by it.
 *
 * A line that times each word is filled as it is sung. It comes up from faint to the
 * quieter ink just ahead of its first word, so the eye is on it; then full ink runs
 * through it, word by word, each word filling from its first letter to its last in the
 * time the voice spends on it. Words already sung stay lit, the front of the light is in
 * the word being sung, and the words to come wait in the quieter ink. When the line is
 * over, all of it lets go to faint.
 *
 * The fill is drawn, not composed: the line is laid out once, drawn in its quiet ink, and
 * drawn again in full ink cut to the part that has been sung. Nothing above the drawing
 * is redone as the light moves, and only a line being sung draws more than once.
 *
 * @param index which line of the song this is, as [clock] counts them.
 * @param style the line's type, already set to read in the direction of its own letters.
 */
@Composable
internal fun TimedLine(line: LyricLine, index: Int, clock: LyricsClock, style: TextStyle, onClick: () -> Unit) {
    val colors = MellowTheme.colors
    // Asked again only when some line starts or stops, and this is only redone when the answer for this one changes.
    val live by remember(clock, index) { derivedStateOf { clock.isLive(index) } }
    val words = line.words
    // Read as the line changes: a change the song played its way to is shown, one it was moved to is simply made.
    val shown = clock.steady && clock.moves

    val ink = animateColorAsState(
        targetValue = when {
            !live -> colors.inkFaint
            words != null -> colors.inkMuted
            else -> colors.ink
        },
        animationSpec = when {
            !shown -> snap<Color>()
            // Begun ahead of the line's time, and quick enough to be done by it.
            live && words == null -> Arrive
            // The spring with no bounce in it: a colour has nowhere to overshoot to.
            else -> MellowMotion.settle<Color>()
        },
        label = "lyricLine",
    )
    // The colour is taken where the line is drawn, so a line changing colour is not laid out or composed again.
    val tint = remember(ink) { ColorProducer { ink.value } }
    val place = Modifier
        .fillMaxWidth()
        .pressable(onClick = onClick, onClickLabel = "Play from this line", pressedScale = 0.98f)
        .padding(vertical = 7.dp)

    if (words == null) {
        BasicText(text = line.text, modifier = place, style = style, color = tint)
    } else {
        // How strongly the sung part stands out. On at once, as there is nothing sung yet
        // to show; off gently, when the song has played its way out of the line.
        val glow = animateFloatAsState(
            targetValue = if (live) 1f else 0f,
            animationSpec = if (shown && !live) MellowMotion.settle<Float>() else snap<Float>(),
            label = "lyricGlow",
        )
        val fill = remember { Fill() }
        val laidOut = remember(fill) { { result: TextLayoutResult -> fill.layout = result } }
        val full = colors.ink
        BasicText(
            text = line.text,
            modifier = place.drawWithContent {
                // The whole line in its quiet ink, then what has been sung of it over that in full ink.
                drawContent()
                val layout = fill.layout
                val lit = glow.value
                if (layout != null && lit > 0.01f && layout.layoutInput.text.length == line.text.length) {
                    val over = if (lit < 1f) full.copy(alpha = full.alpha * lit) else full
                    if (live) {
                        drawSung(layout, line.text, words, fill, clock.timeToDraw() + FillLeadMs, clock.endOf(index), clock.moves, over)
                    } else {
                        // Sung through, and letting go.
                        drawText(layout, color = over)
                    }
                }
            },
            style = style,
            onTextLayout = laidOut,
            color = tint,
        )
    }
}

/**
 * Draws, in [ink], as much of a laid-out line as has been sung by [atMs].
 *
 * Two parts. The words the voice is past: their outline as the layout gives it, which is
 * right whichever way the line reads and however many rows it wraps to. And the word it
 * is in: that word's own box, cut where the voice has got to, measured from the side the
 * word is read from. A word lasts until the next begins, the last until the line is
 * over; one held longer than a second is taken to be lit by then, since the lyrics do not
 * say where a held note ends and a silence begins. The edge of the light is hard.
 *
 * @param lineEndMs when the line is over, which is when its last word is.
 * @param moves false when the user has turned animations off: a word is then lit whole as it begins.
 */
private fun DrawScope.drawSung(
    layout: TextLayoutResult,
    text: String,
    words: WordTimes,
    fill: Fill,
    atMs: Long,
    lineEndMs: Long,
    moves: Boolean,
    ink: Color,
) {
    val starts = words.startsMs
    // The word being sung is the last that has begun. None has: nothing to light yet.
    var word = -1
    while (word + 1 < starts.size && starts[word + 1] <= atMs) word++
    if (word < 0) return

    val from = starts[word].toLong()
    val next = if (word + 1 < starts.size) starts[word + 1].toLong() else lineEndMs
    val until = min(next, from + WordCapMs)
    val part = if (!moves || until <= from) 1f else ((atMs - from).toFloat() / (until - from)).coerceIn(0f, 1f)

    // Every word before this one, and this one too once the voice is through it.
    val through = fill.sung(layout, words.ends, if (part >= 1f) word + 1 else word)
    if (through != null) clipPath(through) { drawText(layout, color = ink) }
    if (part >= 1f) return

    fill.measure(layout, text, words.ends, word)
    // A word broken over two rows is lit along the first, then along the second.
    var toLight = part * fill.width
    var row = 0
    while (row < fill.rows && toLight > 0f) {
        val at = row * BoxSize
        val lit = min(fill.boxes[at + 2] - fill.boxes[at], toLight)
        toLight -= lit
        val fromRight = fill.boxes[at + 4] != 0f
        // A hair into what is already lit, so that no seam shows between the two parts.
        val start = if (fromRight) fill.boxes[at + 2] - lit else fill.boxes[at] - Seam
        val end = if (fromRight) fill.boxes[at + 2] + Seam else fill.boxes[at] + lit
        clipRect(left = start, top = fill.boxes[at + 1], right = end, bottom = fill.boxes[at + 3]) {
            drawText(layout, color = ink)
        }
        row++
    }
}

/**
 * What one line keeps from frame to frame so as to draw its fill: how it was laid out,
 * the outline of what has been sung, and where the word being sung lies. The outline and
 * the word's place are worked out again only when the voice moves on to another word, a
 * few times a second. In between, a frame makes no new object.
 */
private class Fill {

    /** The line as it was last laid out. Set when it is measured, read when it is drawn. */
    var layout: TextLayoutResult? = null

    private var sungIn: TextLayoutResult? = null
    private var sungOf: IntArray? = null
    private var sungWords = -1
    private var sungPath: Path? = null

    private var wordIn: TextLayoutResult? = null
    private var wordOf: IntArray? = null
    private var wordAt = -1

    /** For each row the word lies on: left, top, right, bottom, and 1 where it is read from the right. */
    var boxes = FloatArray(BoxSize)
        private set
    var rows = 0
        private set

    /** How wide the word is, its rows put end to end. */
    var width = 0f
        private set

    /** The outline of the first [count] words, or null when that is none of them. */
    fun sung(layout: TextLayoutResult, ends: IntArray, count: Int): Path? {
        if (sungIn !== layout || sungOf !== ends || sungWords != count) {
            sungIn = layout
            sungOf = ends
            sungWords = count
            val end = if (count <= 0) 0 else min(ends[count - 1], layout.layoutInput.text.length)
            sungPath = if (end > 0) layout.getPathForRange(0, end) else null
        }
        return sungPath
    }

    /** Finds where word number [word] lies: one box for each row it is on. */
    fun measure(layout: TextLayoutResult, text: String, ends: IntArray, word: Int) {
        if (wordIn === layout && wordOf === ends && wordAt == word) return
        wordIn = layout
        wordOf = ends
        wordAt = word
        rows = 0
        width = 0f

        var first = if (word == 0) 0 else ends[word - 1]
        var last = min(ends[word], text.length) - 1
        // The blanks on either side of a word are not sung.
        while (first < last && text[first].isWhitespace()) first++
        while (last > first && text[last].isWhitespace()) last--
        if (first > last) return

        val firstRow = layout.getLineForOffset(first)
        val lastRow = layout.getLineForOffset(last)
        val needed = (lastRow - firstRow + 1) * BoxSize
        if (boxes.size < needed) boxes = FloatArray(needed)
        for (row in firstRow..lastRow) {
            val from = max(first, layout.getLineStart(row))
            val until = min(last + 1, layout.getLineEnd(row, visibleEnd = true))
            if (until <= from) continue
            // The outline's own bounds: right for joined letters, and for either direction.
            val bounds = layout.getPathForRange(from, until).getBounds()
            if (bounds.width <= 0f) continue
            val at = rows * BoxSize
            boxes[at] = bounds.left
            boxes[at + 1] = bounds.top
            boxes[at + 2] = bounds.right
            boxes[at + 3] = bounds.bottom
            boxes[at + 4] = if (layout.getBidiRunDirection(from) == ResolvedTextDirection.Rtl) 1f else 0f
            rows++
            width += bounds.width
        }
    }
}

/**
 * How long before its time a line that is lit as a whole starts to light. The light takes
 * about a tenth of a second to arrive, and a frame takes a few hundredths to reach the
 * screen; the rest is the margin by which being early is kinder than being late. One
 * number, to be set by ear against songs that are known well: between 150 and 300.
 */
private const val LineLeadMs = 200L

/**
 * How long before its first word a line that fills word by word is taken up: it comes
 * forward in the quieter ink and the list starts to bring it into place, both done by
 * the time the first word lights.
 */
private const val ReadyLeadMs = 300L

/**
 * How far ahead of the player the fill is drawn, to make up for the time a frame takes
 * to reach the screen. Also how far ahead a change is made that is made all at once.
 */
private const val FillLeadMs = 50L

/** The longest a word takes to fill. A word held longer is lit by then, and stays lit. */
private const val WordCapMs = 1_000L

/** How long the last word of a song's last line is given, when nothing says when the line is over. */
private const val LastWordMs = 1_500L

/** How long a line's last word is given at the least, when the next line begins before that word does. */
private const val OverlapWordMs = 400L

/** A step forward longer than this between two frames is the song being moved, not playing. */
private const val JumpMs = 1_000L

/** A step back no longer than this is the player correcting itself, not the song being moved. */
private const val BackMs = 250L

/** In pixels. */
private const val Seam = 1f

/** How many numbers are kept for each row of a word. */
private const val BoxSize = 5

/** For a line lit as a whole: about a tenth of a second from faint to full, with no overshoot. */
private val Arrive = spring<Color>(dampingRatio = 1f, stiffness = 1500f)
