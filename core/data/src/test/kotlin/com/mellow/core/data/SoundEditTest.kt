package com.mellow.core.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SoundEditTest {

    private val shape = SoundShape(sampleRate = 44_100, samplesPerFrame = 1152, channels = 2)
    private val song = EditableSong("a", frames = 100, shape = shape)
    private val other = EditableSong("b", frames = 40, shape = shape)

    @Test
    fun `a whole song is one stretch`() {
        val edit = SoundEdit.of(song)
        assertEquals(listOf(SoundPart("a", 0, 100)), edit.parts)
        assertEquals(100, edit.frames)
        assertEquals(0, edit.joins().size)
    }

    @Test
    fun `keeping a part leaves only that part`() {
        assertEquals(listOf(SoundPart("a", 20, 60)), SoundEdit.of(song).slice(20, 60).parts)
    }

    @Test
    fun `taking a part out leaves what was on either side, with a join between`() {
        val edit = SoundEdit.of(song).without(20, 60)
        assertEquals(listOf(SoundPart("a", 0, 20), SoundPart("a", 60, 100)), edit.parts)
        assertEquals(60, edit.frames)
        assertArrayEquals(intArrayOf(20), edit.joins())
    }

    @Test
    fun `taking out from the start or to the end leaves one stretch`() {
        assertEquals(listOf(SoundPart("a", 30, 100)), SoundEdit.of(song).without(0, 30).parts)
        assertEquals(listOf(SoundPart("a", 0, 70)), SoundEdit.of(song).without(70, 100).parts)
    }

    @Test
    fun `another song goes in at the start, in the middle or at the end`() {
        val edit = SoundEdit.of(song)
        val added = SoundEdit.of(other)
        assertEquals(listOf(SoundPart("b", 0, 40), SoundPart("a", 0, 100)), edit.with(added, 0).parts)
        assertEquals(listOf(SoundPart("a", 0, 100), SoundPart("b", 0, 40)), edit.with(added, 100).parts)
        assertEquals(
            listOf(SoundPart("a", 0, 25), SoundPart("b", 0, 40), SoundPart("a", 25, 100)),
            edit.with(added, 25).parts,
        )
    }

    @Test
    fun `places are counted across stretches`() {
        // a 0..20, b 0..40, a 20..100
        val edit = SoundEdit.of(song).with(SoundEdit.of(other), 20)
        assertEquals(140, edit.frames)
        assertEquals(listOf(SoundPart("a", 10, 20), SoundPart("b", 0, 40), SoundPart("a", 20, 30)), edit.slice(10, 70).parts)
        assertEquals(listOf(SoundPart("b", 5, 15)), edit.slice(25, 35).parts)
        assertEquals(listOf(SoundPart("a", 0, 20), SoundPart("b", 0, 10), SoundPart("a", 30, 100)), edit.without(30, 70).parts)
    }

    @Test
    fun `stretches that follow on in the same song become one`() {
        val edit = SoundEdit.of(song).without(20, 60)
        // Putting back exactly what was taken out leaves no join.
        val mended = edit.with(SoundEdit.of(song).slice(20, 60), 20)
        assertEquals(listOf(SoundPart("a", 0, 100)), mended.parts)
        assertEquals(SoundEdit.of(song), mended)
    }

    @Test
    fun `places past either end are brought back inside`() {
        val edit = SoundEdit.of(song)
        assertEquals(listOf(SoundPart("a", 90, 100)), edit.slice(90, 500).parts)
        assertEquals(0, edit.slice(-5, 0).frames)
        assertEquals(0, edit.slice(60, 20).frames)
    }

    @Test
    fun `frames and time agree`() {
        // 38 frames and a bit to the second at this shape.
        assertEquals(26L, shape.millisOf(1))
        assertEquals(992L, shape.millisOf(38))
        assertEquals(38, shape.frameAt(1000))
        assertEquals(2612L, song.durationMs)
    }
}
