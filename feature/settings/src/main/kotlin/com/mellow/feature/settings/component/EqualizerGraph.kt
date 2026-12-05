package com.mellow.feature.settings.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.designsystem.theme.tabular
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The bands of the equalizer: a fader to each, lowest notes on the left, with one line
 * drawn through all of them so the shape given to the sound reads at a glance. Above each
 * fader is how far it is raised or lowered, below it the pitch it works on.
 *
 * A finger anywhere in a band's column takes hold of that band and carries it up and
 * down. It keeps hold of it wherever the finger wanders, so reaching for one band never
 * drags its neighbour, and never turns into a swipe to the next page. Near the middle the
 * fader settles on the middle and the phone ticks: flat is the one level worth being able
 * to find again by feel.
 *
 * Picking a shape elsewhere changes [levels], and the faders glide to it.
 *
 * It is all one drawing. Where the faders stand is read only while drawing, so following
 * a finger, or gliding to a new shape, redraws this and builds nothing again. The words
 * are laid out once and only painted after that.
 *
 * @param frequencies the middle of each band, in hertz, lowest first.
 * @param levels where each band stands, in decibels. Not expected to change while a
 *   finger is on a fader; it is told the result when [onSettle] is called.
 * @param range how far a band can go either way, in decibels.
 * @param lit true while the equalizer is on. Off, the drawing loses its colour.
 * @param onMove called for every movement of a finger, with the band and its new level.
 * @param onSettle called once when the finger lifts.
 */
@Composable
internal fun EqualizerGraph(
    frequencies: List<Int>,
    levels: List<Float>,
    range: Float,
    lit: Boolean,
    onMove: (band: Int, level: Float) -> Unit,
    onSettle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = frequencies.size
    if (count == 0) return

    val colors = MellowTheme.colors
    val type = MellowTheme.type
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val faders = remember(count) { Faders(levels, count) }
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnSettle by rememberUpdatedState(onSettle)

    // A shape was picked: glide to it. A fader under a finger stays under the finger.
    LaunchedEffect(faders, levels) {
        for (band in 0 until min(count, levels.size)) {
            val fader = faders.shown[band]
            val underFinger = faders.touching && faders.held == band
            // By where it is, not where it was last sent: picking a second shape before
            // the first has been reached stops the glide, and it has to be set off again.
            if (!underFinger && fader.value != levels[band]) {
                launch { fader.animateTo(levels[band], MellowMotion.glide()) }
            }
        }
    }

    // The words, laid out once: every pitch, and every whole number of decibels a fader can show.
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val words = type.label
    val figures = remember(words) { words.tabular }
    val steps = range.roundToInt().coerceAtLeast(1)
    val pitchLabels = remember(measurer, words, frequencies) { frequencies.map { measurer.measure(hertz(it), words) } }
    val levelLabels = remember(measurer, figures, steps) { List(steps * 2 + 1) { measurer.measure(decibels(it - steps), figures) } }
    val hertzLabel = remember(measurer, words) { measurer.measure("Hz", words) }
    val decibelLabel = remember(measurer, words) { measurer.measure("dB", words) }

    // Green while the equalizer is on, and a plain grey of the page's own while it is off.
    val glow = animateFloatAsState(if (lit) 1f else 0f, MellowMotion.ease(), label = "equalizerLit")
    val unlit = remember(colors) { lerp(colors.surface, colors.ink, 0.5f) }
    val rail = colors.ink.copy(alpha = 0.12f)
    val curve = remember(density) { Stroke(width = with(density) { CurveWidth.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val line = remember { Path() }
    val area = remember { Path() }

    Box(modifier) {
        Canvas(
            modifier = Modifier
                .matchParentSize()
                // A layer of its own. The glass it sits on redraws with every step of the
                // light, and this then does not have to be drawn again with it.
                .graphicsLayer()
                .clearAndSetSemantics { }
                .pointerInput(faders, range) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val left = BandsStart.toPx()
                        val pitch = (size.width - left - BandsEnd.toPx()) / count
                        val top = RailTop.toPx()
                        val bottom = size.height - RailBottom.toPx()
                        val middle = (top + bottom) / 2f
                        val reach = (bottom - top) / 2f
                        // Too small to hold any faders: there is nothing to take hold of.
                        if (pitch <= 0f || reach <= 0f) return@awaitEachGesture
                        val band = ((down.position.x - left) / pitch).toInt().coerceIn(0, count - 1)
                        val fader = faders.shown[band]

                        // The level a finger at this height is asking for.
                        fun levelAt(y: Float): Float {
                            val level = ((middle - y) / reach * range).coerceIn(-range, range)
                            return if (abs(level) < SnapDecibels) 0f else level
                        }

                        fun carryTo(level: Float) {
                            scope.launch { fader.snapTo(level) }
                            currentOnMove(band, level)
                        }

                        faders.held = band
                        faders.touching = true
                        scope.launch { faders.grip.animateTo(1f, MellowMotion.press()) }
                        var flat = levelAt(down.position.y) == 0f
                        carryTo(levelAt(down.position.y))
                        try {
                            drag(down.id) { change ->
                                change.consume()
                                val level = levelAt(change.position.y)
                                // Arriving on the middle is felt as well as seen.
                                if (level == 0f && !flat) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                flat = level == 0f
                                carryTo(level)
                            }
                        } finally {
                            // Also when the drag is cut short, by the page closing under
                            // the finger: what the hand made is still let go of and kept.
                            faders.touching = false
                            scope.launch { faders.grip.animateTo(0f, MellowMotion.press()) }
                            currentOnSettle()
                        }
                    }
                },
        ) {
            val left = BandsStart.toPx()
            val right = size.width - BandsEnd.toPx()
            val pitch = (right - left) / count
            val top = RailTop.toPx()
            val bottom = size.height - RailBottom.toPx()
            // Too small to hold any faders: draw none.
            if (right <= left || bottom <= top) return@Canvas
            val middle = (top + bottom) / 2f
            val reach = (bottom - top) / 2f
            val power = glow.value
            val tone = lerp(unlit, colors.accent, power)
            val grip = faders.grip.value
            val held = faders.held
            val xs = faders.xs
            val ys = faders.ys

            // Where each fader is. A glide may carry one a hair past the end of its rail and back.
            for (band in 0 until count) {
                xs[band] = left + pitch * (band + 0.5f)
                ys[band] = middle - (faders.shown[band].value / range).coerceIn(-Overshoot, Overshoot) * reach
            }

            // The rails the faders run on, and the level that changes nothing.
            val railWidth = RailWidth.toPx()
            for (band in 0 until count) {
                drawLine(rail, Offset(xs[band], top), Offset(xs[band], bottom), strokeWidth = railWidth, cap = StrokeCap.Round)
            }
            drawLine(rail, Offset(left, middle), Offset(right, middle), strokeWidth = MiddleWidth.toPx())

            // The shape of the sound: one line through every fader, and a wash between it and the middle.
            trace(line, area, xs, ys, faders.slopes, count, from = left, to = right, base = middle)
            drawPath(area, tone, alpha = 0.10f + 0.06f * power)
            drawPath(line, tone, style = curve)

            // The faders themselves. The one under a finger swells, with a soft ring about it.
            val bead = BeadRadius.toPx()
            val swell = (HeldRadius - BeadRadius).toPx()
            val halo = HaloWidth.toPx()
            for (band in 0 until count) {
                val hold = if (band == held) grip else 0f
                val centre = Offset(xs[band], ys[band])
                val radius = bead + swell * hold
                if (hold > 0f) drawCircle(tone, radius = radius + halo * hold, center = centre, alpha = (0.18f * hold).coerceIn(0f, 1f))
                drawCircle(tone, radius = radius, center = centre)
                drawCircle(colors.onAccent, radius = bead * 0.34f, center = centre)
            }

            // How far each is raised or lowered, above it; the pitch it works on, below.
            val ink = lerp(colors.inkMuted, colors.ink, power)
            val levelTop = LevelTop.toPx()
            val pitchTop = bottom + PitchGap.toPx()
            for (band in 0 until count) {
                val level = levelLabels[(faders.shown[band].value.roundToInt() + steps).coerceIn(0, levelLabels.lastIndex)]
                drawText(
                    textLayoutResult = level,
                    color = if (band == held && grip > 0.5f) tone else ink,
                    topLeft = Offset(xs[band] - level.size.width / 2f, levelTop),
                )
                val name = pitchLabels[band]
                drawText(name, color = colors.inkMuted, topLeft = Offset(xs[band] - name.size.width / 2f, pitchTop))
            }
            val unitLeft = UnitLeft.toPx()
            drawText(decibelLabel, color = colors.inkFaint, topLeft = Offset(unitLeft, levelTop))
            drawText(hertzLabel, color = colors.inkFaint, topLeft = Offset(unitLeft, pitchTop))
        }

        // For a screen reader the drawing says nothing, so each band is also a slider of
        // its own lying over its column. These take no touches; the drawing under them does.
        Row(Modifier.matchParentSize().padding(start = BandsStart, end = BandsEnd)) {
            for (band in 0 until count) {
                val level = levels.getOrElse(band) { 0f }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics {
                            contentDescription = "${frequencies[band]} hertz"
                            stateDescription = "${level.roundToInt()} decibels"
                            progressBarRangeInfo = ProgressBarRangeInfo(level, -range..range)
                            setProgress { target ->
                                currentOnMove(band, target.coerceIn(-range, range))
                                currentOnSettle()
                                true
                            }
                        },
                )
            }
        }
    }
}

/** Where the faders are. Kept between drawings, so that a drawing allocates nothing. */
private class Faders(levels: List<Float>, count: Int) {

    /** Where each fader is drawn, in decibels. It glides to a new shape and jumps to a finger. */
    val shown = List(count) { band -> Animatable(levels.getOrElse(band) { 0f }) }

    /** How firmly a finger has hold of a fader: 0 at rest, 1 held. */
    val grip = Animatable(0f)

    /** The fader a finger last took hold of. */
    var held by mutableIntStateOf(-1)

    /** Whether a finger still has hold of it. */
    var touching = false

    // The points the line goes through, and how steeply it passes through each.
    val xs = FloatArray(count)
    val ys = FloatArray(count)
    val slopes = FloatArray(count)
}

/**
 * Draws one smooth line through the points ([xs], [ys]), running level from [from] to the
 * first and from the last on to [to]. [line] is that line; [area] is the same line closed
 * down to [base], for filling in.
 *
 * The line never bulges past a point on its way to the next. A curve that did would show
 * the sound being raised where no fader raises it. So each point is passed at a slope that
 * its neighbours agree on, and flat wherever it is a peak or a dip.
 */
private fun trace(
    line: Path,
    area: Path,
    xs: FloatArray,
    ys: FloatArray,
    slopes: FloatArray,
    count: Int,
    from: Float,
    to: Float,
    base: Float,
) {
    line.rewind()
    area.rewind()

    for (point in 0 until count) {
        slopes[point] = if (point == 0 || point == count - 1) {
            0f
        } else {
            val before = (ys[point] - ys[point - 1]) / (xs[point] - xs[point - 1])
            val after = (ys[point + 1] - ys[point]) / (xs[point + 1] - xs[point])
            if (before * after <= 0f) 0f else (before + after) / 2f
        }
    }
    // Rein in any slope too steep for the step it leads into.
    for (point in 0 until count - 1) {
        val step = (ys[point + 1] - ys[point]) / (xs[point + 1] - xs[point])
        if (step == 0f) {
            slopes[point] = 0f
            slopes[point + 1] = 0f
        } else {
            val leaving = slopes[point] / step
            val arriving = slopes[point + 1] / step
            val steepness = leaving * leaving + arriving * arriving
            if (steepness > 9f) {
                val rein = 3f / sqrt(steepness)
                slopes[point] = rein * leaving * step
                slopes[point + 1] = rein * arriving * step
            }
        }
    }

    line.moveTo(from, ys[0])
    line.lineTo(xs[0], ys[0])
    area.moveTo(from, base)
    area.lineTo(from, ys[0])
    area.lineTo(xs[0], ys[0])
    for (point in 0 until count - 1) {
        val third = (xs[point + 1] - xs[point]) / 3f
        val x1 = xs[point] + third
        val y1 = ys[point] + slopes[point] * third
        val x2 = xs[point + 1] - third
        val y2 = ys[point + 1] - slopes[point + 1] * third
        line.cubicTo(x1, y1, x2, y2, xs[point + 1], ys[point + 1])
        area.cubicTo(x1, y1, x2, y2, xs[point + 1], ys[point + 1])
    }
    line.lineTo(to, ys[count - 1])
    area.lineTo(to, ys[count - 1])
    area.lineTo(to, base)
    area.close()
}

/** A pitch in a few characters: "60", "910", "3.6k", "14k". */
private fun hertz(frequency: Int): String = when {
    frequency < 1_000 -> frequency.toString()
    frequency >= 10_000 -> "${(frequency / 1_000f).roundToInt()}k"
    else -> {
        val tenths = (frequency / 100f).roundToInt()
        if (tenths % 10 == 0) "${tenths / 10}k" else "${tenths / 10}.${tenths % 10}k"
    }
}

/** A level with its sign always said, because the sign is the point: "+4", "0", "−7". */
private fun decibels(level: Int): String = when {
    level > 0 -> "+$level"
    level < 0 -> "−${-level}"
    else -> "0"
}

/** Where the first band's column starts: the units ("dB", "Hz") are written in the margin before it. */
private val BandsStart = 38.dp
private val BandsEnd = 14.dp
private val UnitLeft = 18.dp

private val LevelTop = 16.dp
private val RailTop = 50.dp
private val RailBottom = 48.dp
private val PitchGap = 20.dp

private val RailWidth = 4.dp
private val MiddleWidth = 1.dp
private val CurveWidth = 2.5.dp
private val BeadRadius = 9.dp
private val HeldRadius = 13.dp
private val HaloWidth = 9.dp

/** Closer to the middle than this, in decibels, a fader is on the middle. */
private const val SnapDecibels = 0.6f

/** How far past the end of its rail a gliding fader may be drawn, as a share of the rail's half length. */
private const val Overshoot = 1.05f
