package com.mellow.core.data.device.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class Id3LengthTest {

    @Test
    fun `the length is written over the one that was there`() {
        val tag = tagOf(3, frame("TIT2", text("Song")), frame("TLEN", text("90000")), frame("TALB", text("Album")))
        val set = Id3Length.set(tag, 58_227)
        assertEquals(tag.size, set.size)
        assertEquals("58227", lengthIn(set))
        // Everything else is as it was.
        assertEquals("Song", textOf(set, "TIT2"))
        assertEquals("Album", textOf(set, "TALB"))
    }

    @Test
    fun `a shorter figure leaves nothing of the longer one behind`() {
        val set = Id3Length.set(tagOf(4, frame("TLEN", text("240000"))), 9_500)
        assertEquals("9500", lengthIn(set))
    }

    @Test
    fun `a figure that will not fit has its frame passed over instead`() {
        val tag = tagOf(3, frame("TLEN", text("9000")), frame("TIT2", text("Song")))
        val set = Id3Length.set(tag, 1_234_567)
        assertEquals(tag.size, set.size)
        assertEquals(null, textOf(set, "TLEN"))
        assertEquals("9000", textOf(set, "XLEN"))
        assertEquals("Song", textOf(set, "TIT2"))
    }

    @Test
    fun `a tag with no length in it comes back as it was`() {
        val tag = tagOf(3, frame("TIT2", text("Song")))
        assertSame(tag, Id3Length.set(tag, 1000))
    }

    @Test
    fun `what is not a tag, or not one that is understood, comes back as it was`() {
        val none = ByteArray(0)
        assertSame(none, Id3Length.set(none, 1000))
        val old = tagOf(2, frame("TLEN", text("90000")))
        assertSame(old, Id3Length.set(old, 1000))
        val flagged = tagOf(3, frame("TLEN", text("90000"))).also { it[5] = 0x80.toByte() }
        assertArrayEquals(flagged, Id3Length.set(flagged, 1000))
    }

    // ── Making and reading tags ─────────────────────────────────────────────

    private fun text(value: String): ByteArray = byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1)

    private fun frame(name: String, body: ByteArray): ByteArray =
        name.toByteArray() + byteArrayOf(0, 0, 0, body.size.toByte(), 0, 0) + body

    /** A whole tag of version 2.[version], with a little padding after its frames. */
    private fun tagOf(version: Int, vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArray(0), ByteArray::plus) + ByteArray(16)
        return byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), version.toByte(), 0, 0, 0, 0, 0, body.size.toByte()) + body
    }

    private fun lengthIn(tag: ByteArray): String? = textOf(tag, "TLEN")

    private fun textOf(tag: ByteArray, name: String): String? {
        var at = 10
        while (at + 10 <= tag.size && tag[at].toInt() != 0) {
            val length = tag[at + 7].toInt()
            if (String(tag, at, 4) == name) return String(tag, at + 11, length - 1, Charsets.ISO_8859_1).trimEnd('\u0000')
            at += 10 + length
        }
        return null
    }
}
