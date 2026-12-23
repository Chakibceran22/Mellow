package com.mellow.feature.editor.component

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.mellow.core.data.Waveform
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.designsystem.theme.tabular
import com.mellow.feature.editor.EditPeaks
import com.mellow.feature.editor.EditorViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The song laid out from left to right as how loud it is, with the part that is marked
 * framed between two handles and a line where the playhead stands.
 *
 * - Drag a handle to move that end of the marked part.
 * - Tap anywhere to put the playhead there.
 * - Drag anywhere else to move along the song, and let go while moving to keep gliding.
 * - Pinch to see more of the song or more closely.
 *
 * It shows the whole song each time the song changes: what was just done to it is then
 * all there to see.
 *
 * @param frames how long the edit is, in frames.
 * @param joins where two stretches meet, as places in the edit.
 * @param position where the playhead is at this moment. Asked while drawing, on every
 *   frame while [playing].
 * @param millisOf how far into the edit a frame is, for the times along the top.
 */
@Composable
internal fun WaveformView(
    frames: Int,
    peaks: EditPeaks,
    joins: IntArray,
    selectionStart: Int,
    selectionEnd: Int,
    playing: Boolean,
    position: () -> Int,
    millisOf: (Int) -> Long,
    onSelect: (start: Int, end: Int) -> Unit,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MellowTheme.colors
    val timeline = remember { Timeline() }
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()
    val measurer = rememberTextMeasurer()
    val label = MellowTheme.type.label.tabular.copy(color = colors.inkMuted)

    val start = rememberUpdatedState(selectionStart)
    val end = rememberUpdatedState(selectionEnd)
    val select = rememberUpdatedState(onSelect)
    val seek = rememberUpdatedState(onSeek)
    val where = rememberUpdatedState(position)

    // A new length is a new song as far as the view goes: all of it is shown.
    LaunchedEffect(frames) { timeline.show(frames) }

    // While it plays the view is drawn again on every frame, for the playhead, and is
    // moved along when the playhead is about to run off the edge of it.
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        while (true) {
            withFrameNanos { now ->
                tick = now
                if (!timeline.held) timeline.keepInView(where.value())
            }
        }
    }

    Canvas(
        modifier
            .fillMaxSize()
            // Looked at closely the song is far wider than the view, and what is drawn of it must stop at the view's edge.
            .clipToBounds()
            .onSizeChanged { timeline.resize(it.width) }
            .semantics { contentDescription = "The song's sound, with the marked part between two handles" }
            .pointerInput(Unit) {
                val reach = HandleReach.toPx()
                val grip = HandleWidth.toPx()
                val edge = EdgeZone.toPx()
                val closest = MaxScale.toPx()
                var gliding: Job? = null
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    gliding?.cancel()
                    timeline.held = true
                    try {
                        val x = down.position.x
                        // Each handle is taken hold of by its own body, which lies outside the marked part.
                        val toStart = abs(x - (timeline.x(start.value) - grip / 2))
                        val toEnd = abs(x - (timeline.x(end.value) + grip / 2))
                        val handle = when {
                            toStart <= reach && toStart <= toEnd -> Handle.Start
                            toEnd <= reach -> Handle.End
                            else -> null
                        }
                        if (handle != null) {
                            val off = x - timeline.x(if (handle == Handle.Start) start.value else end.value)
                            down.consume()
                            drag(down.id) { change ->
                                val at = change.position.x
                                // Near an edge of the view the song slides along under the finger.
                                if (at < edge) timeline.scrollBy((at - edge) * EdgePull)
                                if (at > size.width - edge) timeline.scrollBy((at - (size.width - edge)) * EdgePull)
                                val frame = timeline.frame(at - off)
                                if (handle == Handle.Start) {
                                    select.value(frame.coerceAtMost(end.value - EditorViewModel.MinMarked), end.value)
                                } else {
                                    select.value(start.value, frame.coerceAtLeast(start.value + EditorViewModel.MinMarked))
                                }
                                change.consume()
                            }
                        } else {
                            val speed = VelocityTracker()
                            speed.addPosition(down.uptimeMillis, down.position)
                            var moved = false
                            var pinched = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val fingers = event.changes.filter { it.pressed }
                                if (fingers.isEmpty()) break
                                if (fingers.size >= 2) {
                                    pinched = true
                                    val centre = event.calculateCentroid(useCurrent = false)
                                    if (centre.isSpecified) timeline.zoomBy(event.calculateZoom(), centre.x, closest)
                                    timeline.scrollBy(-event.calculatePan().x)
                                    event.changes.forEach { it.consume() }
                                } else {
                                    val finger = fingers.first()
                                    if (!moved && abs(finger.position.x - x) > viewConfiguration.touchSlop) moved = true
                                    if (moved) {
                                        timeline.scrollBy(-finger.positionChange().x)
                                        speed.addPosition(finger.uptimeMillis, finger.position)
                                        finger.consume()
                                    }
                                }
                            }
                            if (pinched) {
                                // Nothing more: the fingers were about how much to see, not where to be.
                            } else if (moved) {
                                val velocity = -speed.calculateVelocity().x
                                gliding = scope.launch {
                                    var last = 0f
                                    AnimationState(initialValue = 0f, initialVelocity = velocity).animateDecay(decay) {
                                        timeline.scrollBy(value - last)
                                        last = value
                                    }
                                }
                            } else {
                                seek.value(timeline.frame(x))
                            }
                        }
                    } finally {
                        timeline.held = false
                    }
                }
            },
    ) {
        tick // Drawn again on every frame the music plays through.
        if (frames <= 0 || timeline.scale <= 0f) return@Canvas
        val ruler = RulerHeight.toPx()
        val top = ruler
        val bottom = size.height
        val middle = (top + bottom) / 2
        val reachUp = (bottom - top) / 2 - FramePad.toPx()
        val from = timeline.x(selectionStart)
        val until = timeline.x(selectionEnd)

        times(measurer, label, timeline, millisOf, ruler)

        // The marked part, washed with the accent so that it reads as one thing.
        if (until > 0f && from < size.width) {
            drawRect(colors.accent.copy(alpha = 0.10f), Offset(from, top), Size(until - from, bottom - top))
        }

        bars(timeline, peaks, selectionStart, selectionEnd, middle, reachUp, marked = colors.accent, rest = colors.inkFaint)

        // Where two stretches meet.
        val dashes = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
        for (join in joins) {
            val x = timeline.x(join)
            if (x < 0f || x > size.width) continue
            drawLine(colors.inkMuted, Offset(x, top), Offset(x, bottom), strokeWidth = 1.dp.toPx(), pathEffect = dashes)
        }

        frame(from, until, top, bottom, colors.accent, colors.onAccent)

        // The playhead.
        val at = timeline.x(position())
        if (at >= 0f && at <= size.width) {
            drawLine(colors.ink, Offset(at, 0f), Offset(at, bottom), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(colors.ink, radius = 4.dp.toPx(), center = Offset(at, 4.dp.toPx()))
        }
    }
}

private enum class Handle { Start, End }

/** How the song is laid over the view: how many pixels a frame takes, and how far along it has been moved. */
@Stable
private class Timeline {
    private var width by mutableIntStateOf(0)
    private var frames by mutableIntStateOf(0)

    /** Pixels to a frame. */
    var scale by mutableFloatStateOf(0f)
        private set
    private var scroll by mutableFloatStateOf(0f)

    /** A finger is on the view. It is not moved from under it. */
    var held = false

    /** Room kept at either end, so that a handle at the very start or end can still be taken hold of. */
    private var margin = 0f

    private val whole: Float get() = if (frames > 0 && width > 0) (width - 2 * margin) / frames else 0f

    fun resize(pixels: Int) {
        val fitted = scale == whole
        width = pixels
        margin = pixels * MarginShare
        if (fitted || scale < whole) show(frames) else settle()
    }

    /** Shows all [count] frames, from edge to edge. */
    fun show(count: Int) {
        frames = count
        scale = whole
        scroll = 0f
    }

    fun x(frame: Int): Float = margin + frame * scale - scroll

    /** The frame under [x], or the first or last if [x] is off either end. */
    fun frame(x: Float): Int = if (scale <= 0f) 0 else ((x - margin + scroll) / scale).roundToInt().coerceIn(0, frames)

    /** Where a place of the song is as a number of frames, not rounded. */
    fun frameAt(x: Float): Float = if (scale <= 0f) 0f else (x - margin + scroll) / scale

    fun scrollBy(pixels: Float) {
        scroll += pixels
        settle()
    }

    /** Shows more or less of the song, keeping what is under [around] where it is. */
    fun zoomBy(factor: Float, around: Float, closest: Float) {
        if (scale <= 0f || factor <= 0f) return
        val under = frameAt(around)
        scale = (scale * factor).coerceIn(whole, max(whole, closest))
        scroll = margin + under * scale - around
        settle()
    }

    /** Moves along so that [frame] is in view: it has run off the far edge, or been put somewhere out of sight. */
    fun keepInView(frame: Int) {
        if (scale <= whole) return
        val at = x(frame)
        if (at > width * 0.92f || at < 0f) {
            scroll = margin + frame * scale - width * 0.12f
            settle()
        }
    }

    private fun settle() {
        scroll = scroll.coerceIn(0f, max(0f, frames * scale + 2 * margin - width))
    }

    private companion object {
        const val MarginShare = 0.06f
    }
}

/** The times along the top: as many as fit without crowding, at round numbers. */
private fun DrawScope.times(measurer: TextMeasurer, style: TextStyle, timeline: Timeline, millisOf: (Int) -> Long, height: Float) {
    val first = timeline.frameAt(0f).coerceAtLeast(0f)
    val last = timeline.frameAt(size.width)
    if (last <= first) return
    val shown = millisOf(ceil(last).toInt()) - millisOf(floor(first).toInt())
    if (shown <= 0L) return
    val room = (size.width / TimeGap.toPx()).coerceAtLeast(1f)
    val step = TimeSteps.firstOrNull { shown / it <= room } ?: TimeSteps.last()
    val perFrame = millisOf(1000) / 1000.0
    if (perFrame <= 0.0) return
    var time = (millisOf(floor(first).toInt()) / step) * step
    while (true) {
        val x = timeline.x((time / perFrame).roundToInt())
        if (x > size.width) break
        if (x >= 0f) {
            val text = measurer.measure(clock(time, tenths = step < 1000L), style)
            // A time that would run off the edge is left to its mark.
            if (x + 3.dp.toPx() + text.size.width <= size.width) {
                drawText(text, topLeft = Offset(x + 3.dp.toPx(), (height - text.size.height) / 2))
            }
            drawLine(style.color.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, height * 0.7f), strokeWidth = 1.dp.toPx())
        }
        time += step
    }
}

/** The song as bars, each as tall as the loudest moment it covers. */
private fun DrawScope.bars(
    timeline: Timeline,
    peaks: EditPeaks,
    selectionStart: Int,
    selectionEnd: Int,
    middle: Float,
    reachUp: Float,
    marked: Color,
    rest: Color,
) {
    val pitch = BarPitch.toPx()
    val thickness = BarWidth.toPx()
    val least = 1.dp.toPx()
    val levels = peaks.levels
    val perFrame = if (timeline.scale > 0f) pitch / timeline.scale else return
    // Bars stand at fixed places along the song, not along the view, so that moving
    // along the song slides them and does not make them shimmer.
    val origin = timeline.x(0)
    var bar = floor(-origin / pitch).toInt().coerceAtLeast(0)
    while (true) {
        val x = origin + bar * pitch
        if (x > size.width) break
        val from = bar * perFrame
        val until = from + perFrame
        val low = (from * Waveform.PerFrame).toInt()
        if (low >= levels.size) break
        val high = ceil(until * Waveform.PerFrame).toInt().coerceIn(low + 1, levels.size)
        var loudest = 0
        for (index in low until high) {
            val level = levels[index].toInt() and 0xFF
            if (level > loudest) loudest = level
        }
        val half = max(least, reachUp * loudest / peaks.loudest)
        val centre = from + perFrame / 2
        val inside = centre >= selectionStart && centre < selectionEnd
        drawLine(
            color = if (inside) marked else rest,
            start = Offset(x + pitch / 2, middle - half),
            end = Offset(x + pitch / 2, middle + half),
            strokeWidth = thickness,
            cap = StrokeCap.Round,
        )
        bar++
    }
}

/** The frame round the marked part: a handle at each end, joined along the top and the bottom. */
private fun DrawScope.frame(from: Float, until: Float, top: Float, bottom: Float, color: Color, notch: Color) {
    val grip = HandleWidth.toPx()
    val edge = FrameEdge.toPx()
    val corner = CornerRadius(6.dp.toPx())
    if (until + grip < 0f || from - grip > size.width) return
    drawRect(color, Offset(from, top), Size(until - from, edge))
    drawRect(color, Offset(from, bottom - edge), Size(until - from, edge))
    drawRoundRect(color, Offset(from - grip, top), Size(grip, bottom - top), corner)
    drawRoundRect(color, Offset(until, top), Size(grip, bottom - top), corner)
    // Each handle squared off on the side that meets the frame.
    drawRect(color, Offset(from - grip / 2, top), Size(grip / 2, bottom - top))
    drawRect(color, Offset(until, top), Size(grip / 2, bottom - top))
    val middle = (top + bottom) / 2
    val half = 9.dp.toPx()
    for (x in floatArrayOf(from - grip / 2, until + grip / 2)) {
        drawLine(notch, Offset(x, middle - half), Offset(x, middle + half), strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
    }
}

/** A time as minutes and seconds, with tenths of a second when looking closely. */
internal fun clock(millis: Long, tenths: Boolean): String {
    val total = millis.coerceAtLeast(0L)
    val minutes = total / 60_000L
    val seconds = total / 1000L % 60L
    val whole = "$minutes:${seconds.toString().padStart(2, '0')}"
    return if (tenths) "$whole.${total / 100L % 10L}" else whole
}

private val RulerHeight = 20.dp
private val BarPitch = 3.dp
private val BarWidth = 2.dp
private val FramePad = 10.dp
private val FrameEdge = 3.dp
private val HandleWidth = 16.dp

/** How far from a handle a touch still takes hold of it. */
private val HandleReach = 26.dp

/** How close to an edge a handle has to be dragged for the song to slide along. */
private val EdgeZone = 36.dp
private const val EdgePull = 0.35f

/** The closest look there is: this much of the view to one frame of sound. */
private val MaxScale = 8.dp

/** The least room between two times along the top. */
private val TimeGap = 76.dp
private val TimeSteps = longArrayOf(100, 200, 500, 1_000, 2_000, 5_000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000)
