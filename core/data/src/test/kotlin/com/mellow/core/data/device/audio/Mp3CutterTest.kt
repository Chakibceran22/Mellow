package com.mellow.core.data.device.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * The frames here are not sound anyone could listen to. They are frames as far as their
 * shape goes (a true header, a true length, the bytes that say how far back the sound
 * begins), filled with bytes that say which frame they belong to, so that what was copied
 * where can be told exactly.
 */
class Mp3CutterTest {

    // ── Reading a file's layout ─────────────────────────────────────────────

    @Test
    fun `a file of plain frames is followed from the first to the last`() {
        val layout = layoutOf(song(frames = 10))
        assertNotNull(layout)
        assertEquals(10, layout!!.frames)
        assertEquals(0L, layout.tagEnd)
        assertEquals(-1L, layout.tail)
        assertEquals(44_100, layout.shape.sampleRate)
        assertEquals(1152, layout.shape.samplesPerFrame)
        assertEquals(2, layout.shape.channels)
        assertEquals(0L, layout.offsets[0])
        assertEquals(FrameSize.toLong(), layout.offsets[1])
        assertTrue(layout.sizes.all { it == FrameSize })
    }

    @Test
    fun `the tags at both ends are told from the sound`() {
        val bytes = frontTag(300) + song(frames = 6) + oldTag()
        val layout = layoutOf(bytes)!!
        assertEquals(310L, layout.tagEnd)
        assertEquals(bytes.size - 128L, layout.tail)
        assertEquals(6, layout.frames)
        assertEquals(310L, layout.offsets[0])
    }

    @Test
    fun `the frame that describes the file is not counted as sound`() {
        val describing = frame(0).also { "Info".toByteArray().copyInto(it, 4 + SideInfo) }
        val layout = layoutOf(describing + song(frames = 5))!!
        assertEquals(5, layout.frames)
        assertEquals(FrameSize.toLong(), layout.offsets[0])
    }

    @Test
    fun `a last frame that is cut short is left out`() {
        val bytes = song(frames = 4)
        val layout = layoutOf(bytes.copyOf(bytes.size - 100))!!
        assertEquals(3, layout.frames)
    }

    @Test
    fun `what is not sound in the middle is stepped over`() {
        val bytes = song(frames = 3) + ByteArray(50) { 0x11 } + song(frames = 3, firstIndex = 3)
        val layout = layoutOf(bytes)!!
        assertEquals(6, layout.frames)
        assertEquals(3L * FrameSize + 50, layout.offsets[3])
    }

    @Test
    fun `a large stretch that is not sound does not cut the song short`() {
        val bytes = song(frames = 4) + ByteArray(200_000) { 0x33 } + song(frames = 5, firstIndex = 4)
        val layout = layoutOf(bytes)!!
        assertEquals(9, layout.frames)
        assertEquals(4L * FrameSize + 200_000, layout.offsets[4])
    }

    @Test
    fun `what lies after the sound is not taken for sound`() {
        val bytes = song(frames = 4) + ByteArray(50_000) { (it * 7).toByte() }
        val layout = layoutOf(bytes)!!
        assertEquals(4, layout.frames)
        assertEquals(4L * FrameSize, layout.soundEnd)
    }

    @Test
    fun `a file with no frames in it is not an MP3`() {
        assertNull(layoutOf(ByteArray(5000) { 0x22 }))
        assertNull(layoutOf(frontTag(100)))
    }

    @Test
    fun `padded frames and other bitrates are measured rightly`() {
        val bytes = frame(0, padded = true) + frame(1, bitrate = 14) + frame(2) + frame(3)
        val layout = layoutOf(bytes)!!
        assertEquals(4, layout.frames)
        assertEquals(FrameSize + 1, layout.sizes[0])
        // 320 kilobits a second at 44.1 kHz.
        assertEquals(1044, layout.sizes[1])
    }

    // ── Writing ─────────────────────────────────────────────────────────────

    @Test
    fun `a whole song written out is the same frames behind a new describing frame`() {
        val bytes = frontTag(40) + song(frames = 8) + oldTag()
        val source = sourceOf(bytes)
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(source, 0, 8)))
        assertEquals(8, plan.frames)
        assertEquals(0, plan.silences.size)

        val written = write(plan, tag = bytes.copyOf(50), tail = oldTag())
        val layout = layoutOf(written)!!
        assertEquals(8, layout.frames)
        assertEquals(50L, layout.tagEnd)
        assertEquals(written.size - 128L, layout.tail)
        // The frames themselves, untouched and in order.
        val sound = written.copyOfRange(layout.offsets[0].toInt(), written.size - 128)
        assertArrayEquals(song(frames = 8), sound)
    }

    @Test
    fun `the describing frame says how many frames and bytes follow`() {
        val source = sourceOf(song(frames = 200))
        val written = write(Mp3Cutter.plan(listOf(Mp3Stretch(source, 0, 200))))
        val at = 4 + SideInfo
        assertEquals("Info", String(written, at, 4))
        assertEquals(7, int(written, at + 4))
        assertEquals(200, int(written, at + 8))
        assertEquals(written.size, int(written, at + 12))
        // The hundred places climb, and begin just past the describing frame.
        val places = (0 until 100).map { written[at + 16 + it].toInt() and 0xFF }
        assertTrue(places.zipWithNext().all { (one, next) -> next >= one })
        assertTrue(places.first() <= 2)
        assertTrue(places.last() >= 250)
    }

    @Test
    fun `frames of differing bitrates are described as such`() {
        val bytes = frame(0) + frame(1, bitrate = 14) + frame(2) + frame(3)
        val written = write(Mp3Cutter.plan(listOf(Mp3Stretch(sourceOf(bytes), 0, 4))))
        assertEquals("Xing", String(written, 4 + SideInfo, 4))
    }

    @Test
    fun `a stretch whose first frames stand on their own gets no silence`() {
        val source = sourceOf(song(frames = 10))
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(source, 4, 9)))
        assertEquals(5, plan.frames)
        assertEquals(0, plan.silences.size)
    }

    @Test
    fun `a stretch that reaches back only into itself gets no silence`() {
        // The second frame of the stretch begins its sound in the room of the first.
        val bytes = frame(0) + frame(1) + frame(2) + frame(3, reach = 200) + frame(4)
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(sourceOf(bytes), 2, 5)))
        assertEquals(0, plan.silences.size)
    }

    @Test
    fun `a stretch that reaches back past its start is given the bytes it reaches for`() {
        val bytes = (0 until 10).map { frame(it, reach = if (it == 6) 300 else 0) }.reduce(ByteArray::plus)
        val source = sourceOf(bytes)
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(source, 6, 10)))
        assertArrayEquals(intArrayOf(0), plan.silences)
        assertEquals(5, plan.frames)

        val written = write(plan)
        val layout = layoutOf(written)!!
        assertEquals(5, layout.frames)
        // The silence: nothing in the part that describes its sound, and at the very end
        // of its room the bytes that came just before the stretch.
        val silence = written.copyOfRange(layout.offsets[0].toInt(), layout.offsets[0].toInt() + layout.sizes[0])
        assertTrue(silence.copyOfRange(4, 4 + SideInfo).all { it == 0.toByte() })
        val before = bytes.copyOfRange(6 * FrameSize - 300, 6 * FrameSize)
        assertArrayEquals(before, silence.copyOfRange(silence.size - 300, silence.size))
        // And then the stretch itself, as it was.
        assertArrayEquals(
            bytes.copyOfRange(6 * FrameSize, 10 * FrameSize),
            written.copyOfRange(layout.offsets[1].toInt(), written.size),
        )
    }

    @Test
    fun `the bytes reached for are gathered across more than one frame`() {
        // Frame 3 reaches back 500 bytes, and each frame before it has 381 of room.
        val bytes = (0 until 6).map { frame(it, reach = if (it == 3) 500 else 0) }.reduce(ByteArray::plus)
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(sourceOf(bytes), 3, 6)))
        val written = write(plan)
        val layout = layoutOf(written)!!
        val silence = written.copyOfRange(layout.offsets[0].toInt(), layout.offsets[0].toInt() + layout.sizes[0])
        // All of the room of frame 2, and before it the end of the room of frame 1.
        val room = FrameSize - 4 - SideInfo
        val expected = bytes.copyOfRange(2 * FrameSize - (500 - room), 2 * FrameSize) +
            bytes.copyOfRange(3 * FrameSize - room, 3 * FrameSize)
        assertArrayEquals(expected, silence.copyOfRange(silence.size - 500, silence.size))
    }

    @Test
    fun `two songs joined keep their own frames and say where the silences fell`() {
        val one = sourceOf(song(frames = 5))
        val other = sourceOf((0 until 5).map { frame(100 + it, reach = if (it == 2) 50 else 0) }.reduce(ByteArray::plus))
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(one, 0, 3), Mp3Stretch(other, 2, 5), Mp3Stretch(one, 3, 5)))
        // Only the middle stretch begins with a frame that reaches back.
        assertArrayEquals(intArrayOf(3), plan.silences)
        assertEquals(9, plan.frames)
        assertEquals(9, layoutOf(write(plan))!!.frames)
    }

    @Test
    fun `a song that begins in the middle of a stream is silenced where it reaches for what was never there`() {
        val one = sourceOf(song(frames = 4))
        // Its first frame begins its sound 300 bytes before the file does. Its second begins in the room of the first.
        val rip = (0 until 5).map { frame(200 + it, reach = if (it == 0) 300 else if (it == 1) 100 else 0) }.reduce(ByteArray::plus)
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(one, 0, 4), Mp3Stretch(sourceOf(rip), 0, 5)))
        // Nothing is added: the frame is there already, and is only made silent.
        assertEquals(0, plan.silences.size)
        assertEquals(9, plan.frames)

        val written = write(plan)
        val layout = layoutOf(written)!!
        assertEquals(9, layout.frames)
        val at = layout.offsets[4].toInt()
        val made = written.copyOfRange(at, at + FrameSize)
        assertTrue(made.copyOfRange(4, 4 + SideInfo).all { it == 0.toByte() })
        // Its own room keeps its bytes, for the frame after it to begin in.
        assertArrayEquals(rip.copyOfRange(4 + SideInfo, FrameSize), made.copyOfRange(4 + SideInfo, FrameSize))
        assertArrayEquals(rip.copyOfRange(FrameSize, 5 * FrameSize), written.copyOfRange(layout.offsets[5].toInt(), written.size))
    }

    @Test
    fun `the same song standing first is left exactly as it was`() {
        val rip = (0 until 5).map { frame(200 + it, reach = if (it == 0) 300 else 0) }.reduce(ByteArray::plus)
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(sourceOf(rip), 0, 5)))
        val written = write(plan)
        assertArrayEquals(rip, written.copyOfRange(layoutOf(written)!!.offsets[0].toInt(), written.size))
    }

    @Test
    fun `empty stretches are passed over`() {
        val source = sourceOf(song(frames = 5))
        val plan = Mp3Cutter.plan(listOf(Mp3Stretch(source, 2, 2), Mp3Stretch(source, 0, 2)))
        assertEquals(2, plan.frames)
    }

    // ── Making frames ───────────────────────────────────────────────────────

    private fun layoutOf(bytes: ByteArray): Mp3Layout? = Mp3Layout.read(ArrayBytes(bytes))

    private fun sourceOf(bytes: ByteArray): Mp3Source = ArrayBytes(bytes).let { Mp3Source(it, Mp3Layout.read(it)!!) }

    private fun write(plan: Mp3Cutter.Plan, tag: ByteArray = ByteArray(0), tail: ByteArray? = null): ByteArray =
        ByteArrayOutputStream().also { Mp3Cutter.write(plan, tag, tail, it) }.toByteArray()

    private fun song(frames: Int, firstIndex: Int = 0): ByteArray =
        (firstIndex until firstIndex + frames).map { frame(it) }.reduce(ByteArray::plus)

    /**
     * One frame: MPEG 1, layer three, 44.1 kHz, stereo, no check.
     *
     * @param reach how many bytes back, before the frame, its sound is said to begin.
     * @param bitrate which of the format's bitrates: 9 is 128 kilobits a second.
     */
    private fun frame(index: Int, reach: Int = 0, bitrate: Int = 9, padded: Boolean = false): ByteArray {
        val header = (0xFFFB shl 16) or (bitrate shl 12) or (if (padded) 1 shl 9 else 0)
        val frame = ByteArray(Mp3Header.size(header)) { at -> (index * 31 + at).toByte() }
        Mp3Header.bytes(header).copyInto(frame)
        for (at in 4 until 4 + SideInfo) frame[at] = 0
        frame[4] = (reach ushr 1).toByte()
        frame[5] = ((reach and 1) shl 7).toByte()
        // No byte of the filling may look like the start of a frame.
        for (at in 4 + SideInfo until frame.size) if (frame[at] == 0xFF.toByte()) frame[at] = 0x7F
        return frame
    }

    private fun frontTag(length: Int): ByteArray =
        byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0) +
            byteArrayOf((length ushr 21).toByte(), ((length ushr 14) and 0x7F).toByte(), ((length ushr 7) and 0x7F).toByte(), (length and 0x7F).toByte()) +
            ByteArray(length)

    private fun oldTag(): ByteArray = ByteArray(128).also {
        it[0] = 'T'.code.toByte()
        it[1] = 'A'.code.toByte()
        it[2] = 'G'.code.toByte()
    }

    private fun int(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)

    private companion object {
        /** A frame of 128 kilobits a second at 44.1 kHz. */
        const val FrameSize = 417

        /** The part of a stereo frame that describes its sound. */
        const val SideInfo = 32
    }
}
