package com.mellow.core.data.device.audio

/**
 * The length a song's tag says it has.
 *
 * A tag may hold a frame that gives the song's playing time in milliseconds. Players go
 * by the sound itself and few look at it, but one that does would believe it, and a song
 * that has been cut is no longer the length its tag was written with.
 */
internal object Id3Length {

    /**
     * [tag] with its playing time set to [millis]. The tag is the whole of a file's front
     * tag, header included, and comes back the same size: the new figure is written over
     * the old, and where it will not fit, the frame is renamed to one that players pass
     * over. A tag of a kind that is not fully understood comes back as it was.
     */
    fun set(tag: ByteArray, millis: Long): ByteArray {
        if (tag.size < Header || tag[0] != 'I'.code.toByte() || tag[1] != 'D'.code.toByte() || tag[2] != '3'.code.toByte()) return tag
        val version = tag[3].toInt()
        // Each flag asks for the tag to be read in a special way. None is handled.
        if ((version != 3 && version != 4) || tag[5].toInt() != 0) return tag
        var at = Header
        while (at + Header <= tag.size && tag[at].toInt() != 0) {
            val length = if (version == 4) {
                syncsafe(tag, at + 4) ?: return tag
            } else {
                val plain = ((tag[at + 4].toLong() and 0xFF) shl 24) or ((tag[at + 5].toLong() and 0xFF) shl 16) or
                    ((tag[at + 6].toLong() and 0xFF) shl 8) or (tag[at + 7].toLong() and 0xFF)
                if (plain > tag.size) return tag
                plain.toInt()
            }
            if (length <= 0 || at + Header + length > tag.size) return tag
            if (named(tag, at, "TLEN")) {
                val out = tag.copyOf()
                val figures = millis.coerceAtLeast(0L).toString()
                val plainFrame = tag[at + 8].toInt() == 0 && tag[at + 9].toInt() == 0
                if (plainFrame && 1 + figures.length <= length) {
                    // One byte to say plain letters, the figures, and nothing to the end.
                    val body = at + Header
                    out.fill(0, body, body + length)
                    for (index in figures.indices) out[body + 1 + index] = figures[index].code.toByte()
                } else {
                    // A name beginning with X is one that readers are told to pass over.
                    out[at] = 'X'.code.toByte()
                }
                return out
            }
            at += Header + length
        }
        return tag
    }

    private fun named(tag: ByteArray, at: Int, name: String): Boolean {
        for (index in name.indices) if (tag[at + index] != name[index].code.toByte()) return false
        return true
    }

    private fun syncsafe(bytes: ByteArray, at: Int): Int? {
        var value = 0
        for (index in at until at + 4) {
            val part = bytes[index].toInt()
            if (part and 0x80 != 0) return null
            value = (value shl 7) or part
        }
        return value
    }

    private const val Header = 10
}
