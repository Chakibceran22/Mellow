package com.mellow.core.data.lyrics

import com.mellow.core.model.LyricLine
import com.mellow.core.model.Lyrics
import com.mellow.core.model.LyricsSource
import java.io.IOException
import java.io.InputStream

/**
 * Reads the words a song carries inside its own file.
 *
 * Two kinds of file are understood. An MP3 keeps its words in the tag at its front, in a
 * frame of plain text (USLT) or one of lines with their times (SYLT). A FLAC keeps them in
 * its list of comments, under LYRICS or a name like it.
 *
 * This only reads, and it is forgiving where the tag writer in this app is strict: a tag
 * it does not fully understand costs nothing but "no lyrics here". It takes the part of
 * the file before the sound and never the sound itself. Other kinds of file (M4A among
 * them) are not looked into yet, and simply have no words as far as this goes.
 */
internal object EmbeddedLyrics {

    /**
     * The words in the file that [input] reads from its first byte, or null if it has
     * none that can be read. The stream is left open; it is the caller's to close.
     */
    fun read(input: InputStream): Lyrics? = try {
        val head = ByteArray(4)
        when {
            !input.fill(head) -> null
            head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() -> fromId3(head[3].toInt() and 0xFF, input)
            head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte() -> fromFlac(input)
            else -> null
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        // A tag that says one thing about its lengths and holds another. There is nothing to be had from it.
        null
    }

    // ── MP3: the ID3 tag at the front of the file ───────────────────────────

    /** @param version the tag's version, 2, 3 or 4, which is the fourth byte of the file and already read. */
    private fun fromId3(version: Int, input: InputStream): Lyrics? {
        val rest = ByteArray(6)
        if (version !in 2..4 || !input.fill(rest)) return null
        val flags = rest[1].toInt() and 0xFF
        val size = syncsafe(rest, 2) ?: return null
        if (size <= 0 || size > MaxTag) return null
        var tag = ByteArray(size)
        if (!input.fill(tag)) return null
        // Before version 4 the whole tag could be written with a zero after every 0xFF.
        if (version < 4 && flags and 0x80 != 0) tag = withoutFalseSyncs(tag)

        var at = 0
        // A further header some tags carry before their frames. Nothing in it is wanted.
        if (flags and 0x40 != 0) {
            at = when (version) {
                3 -> 4 + int32(tag, 0)
                4 -> syncsafe(tag, 0) ?: return null
                else -> return null
            }
        }

        val nameLength = if (version == 2) 3 else 4
        val headerLength = if (version == 2) 6 else 10
        var plain: String? = null
        var timed: List<LyricLine>? = null
        while (at >= 0 && at + headerLength <= tag.size && tag[at].toInt() != 0) {
            val name = String(tag, at, nameLength, Charsets.ISO_8859_1)
            val length = when (version) {
                2 -> int24(tag, at + 3)
                3 -> int32(tag, at + 4)
                else -> syncsafe(tag, at + 4) ?: break
            }
            val formatFlags = if (version == 2) 0 else tag[at + 9].toInt() and 0xFF
            val start = at + headerLength
            if (length <= 0 || length > tag.size - start) break
            at = start + length

            val isPlain = name == "USLT" || name == "ULT"
            val isTimed = name == "SYLT" || name == "SLT"
            if (!isPlain && !isTimed) continue

            var body = tag.copyOfRange(start, start + length)
            if (version == 4) {
                // Squeezed or locked: not opened.
                if (formatFlags and 0x0C != 0) continue
                if (formatFlags and 0x02 != 0) body = withoutFalseSyncs(body)
                // Four bytes saying how long the frame is once unpacked, ahead of what it holds.
                if (formatFlags and 0x01 != 0) {
                    if (body.size <= 4) continue
                    body = body.copyOfRange(4, body.size)
                }
            } else if (version == 3 && formatFlags and 0xC0 != 0) {
                continue
            }

            if (isPlain && plain == null) plain = plainWords(body)
            if (isTimed && timed == null) timed = timedLines(body)
        }

        // Lines with their own times first. Plain text second, though it is often timed text in disguise.
        timed?.let { return Lyrics(it, synced = true, source = LyricsSource.File) }
        return plain?.let { LrcParser.parse(it, LyricsSource.File) }
    }

    /** A frame of plain words: how the text is encoded, three letters of language, a title for the text, then the text. */
    private fun plainWords(body: ByteArray): String? {
        if (body.size < 5) return null
        val encoding = body[0].toInt() and 0xFF
        val titleEnd = endOfText(body, 4, encoding)
        // No title and no end to it: some writers leave both out, and the words begin at once.
        val wordsAt = if (titleEnd < 0) 4 else titleEnd + width(encoding)
        if (wordsAt >= body.size) return null
        return LyricsDecoder.id3Text(body, wordsAt, body.size, encoding).takeIf { it.isNotBlank() }
    }

    /**
     * A frame of timed words: as [plainWords], with two bytes after the language saying
     * what the times count in and what kind of text this is, and then, instead of one
     * text, a run of pieces each followed by its time.
     */
    private fun timedLines(body: ByteArray): List<LyricLine>? {
        if (body.size < 7) return null
        val encoding = body[0].toInt() and 0xFF
        // Times counted in milliseconds only. The other way counts frames of sound, which this cannot turn into time.
        if (body[4].toInt() and 0xFF != 2) return null
        // Lyrics, or text of no stated kind. Not a list of chords, events or trivia.
        if (body[5].toInt() and 0xFF > 1) return null
        val width = width(encoding)
        val titleEnd = endOfText(body, 6, encoding)
        if (titleEnd < 0) return null

        class Piece(val text: String, val time: Long)

        val pieces = ArrayList<Piece>()
        var at = titleEnd + width
        while (at < body.size) {
            val end = endOfText(body, at, encoding)
            if (end < 0 || end + width + 4 > body.size) break
            val time = int32(body, end + width).toLong() and 0xFFFFFFFFL
            pieces += Piece(LyricsDecoder.id3Text(body, at, end, encoding), time)
            at = end + width + 4
        }
        if (pieces.size < 2) return null

        // A piece may be a whole line or a single syllable. Where the writer marked line
        // ends, those decide; where it did not, each piece is taken for a line.
        val marked = pieces.any { '\n' in it.text }
        val lines = ArrayList<LyricLine>(pieces.size)
        if (!marked) {
            for (piece in pieces) lines += LyricLine(piece.time, piece.text.trim())
        } else {
            val line = StringBuilder()
            val marks = ArrayList<WordMark>()
            var lineAt = pieces.first().time
            var open = false
            for (piece in pieces) {
                val parts = piece.text.split('\n')
                for ((index, part) in parts.withIndex()) {
                    // Every part after the first follows a line end, and so starts a new line.
                    if (index > 0) {
                        if (open) lines += lineOfPieces(lineAt, line, marks)
                        line.setLength(0)
                        marks.clear()
                        open = false
                    }
                    if (part.isNotEmpty()) {
                        if (!open) lineAt = piece.time
                        // A piece within a line is a word of it, or a syllable, with a time of its own.
                        marks += WordMark(line.length, piece.time)
                        line.append(part)
                        open = true
                    }
                }
            }
            if (open) lines += lineOfPieces(lineAt, line, marks)
        }
        lines.sortBy { it.startMs }
        return lines.takeIf { found -> found.count { it.text.isNotEmpty() } >= 2 }
    }

    /**
     * A line that was written as several pieces. The time of each piece is kept as the
     * time of a word, where those times hold up; the line is whole either way.
     *
     * @param marks where each piece begins in [pieces], and when.
     */
    private fun lineOfPieces(startMs: Long, pieces: CharSequence, marks: List<WordMark>): LyricLine {
        val whole = pieces.toString()
        val text = whole.trim()
        if (marks.size < 2 || text.isEmpty()) return LyricLine(startMs, text)
        // The blanks taken off the front moved every letter after them. The marks move too.
        val lead = whole.length - whole.trimStart().length
        val moved = marks.map { WordMark((it.at - lead).coerceAtLeast(0), it.ms) }
        return LyricLine(startMs, text, words = WordMarks.read(text, moved, 0L, startMs, null))
    }

    /** Where the text starting at [from] ends: the index of the zero that closes it (two zeros for UTF-16), or -1. */
    private fun endOfText(bytes: ByteArray, from: Int, encoding: Int): Int {
        var at = from
        if (width(encoding) == 2) {
            while (at + 1 < bytes.size) {
                if (bytes[at].toInt() == 0 && bytes[at + 1].toInt() == 0) return at
                at += 2
            }
            return -1
        }
        while (at < bytes.size) {
            if (bytes[at].toInt() == 0) return at
            at++
        }
        return -1
    }

    /** How many zero bytes close a text in this encoding. */
    private fun width(encoding: Int): Int = if (encoding == 1 || encoding == 2) 2 else 1

    /** Takes out the zero that was put after each 0xFF to keep the tag from looking like sound. */
    private fun withoutFalseSyncs(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size)
        var length = 0
        var index = 0
        while (index < bytes.size) {
            val byte = bytes[index]
            out[length++] = byte
            if (byte == 0xFF.toByte() && index + 1 < bytes.size && bytes[index + 1].toInt() == 0) index++
            index++
        }
        return out.copyOf(length)
    }

    // ── FLAC: the list of comments ──────────────────────────────────────────

    private fun fromFlac(input: InputStream): Lyrics? {
        val header = ByteArray(4)
        // A file has a handful of these blocks before its sound. Far more than that is not a file to trust.
        repeat(MaxBlocks) {
            if (!input.fill(header)) return null
            val last = header[0].toInt() and 0x80 != 0
            val kind = header[0].toInt() and 0x7F
            val length = int24(header, 1)
            if (kind == CommentBlock) {
                if (length <= 0 || length > MaxTag) return null
                val block = ByteArray(length)
                if (!input.fill(block)) return null
                return wordsInComments(block)?.let { LrcParser.parse(it, LyricsSource.File) }
            }
            if (!input.pass(length.toLong()) || last) return null
        }
        return null
    }

    /** The value of the first comment whose name is one of those lyrics are kept under. Comments are `NAME=value`, in UTF-8. */
    private fun wordsInComments(block: ByteArray): String? {
        var at = 0
        val vendor = littleInt32(block, at) ?: return null
        at += 4 + vendor
        val count = littleInt32(block, at) ?: return null
        at += 4
        repeat(count) {
            val length = littleInt32(block, at) ?: return null
            at += 4
            if (length < 0 || length > block.size - at) return null
            val equals = (at until at + length).firstOrNull { block[it] == '='.code.toByte() }
            if (equals != null) {
                val name = String(block, at, equals - at, Charsets.US_ASCII).uppercase()
                if (name in CommentNames) {
                    val words = LyricsDecoder.id3Text(block, equals + 1, at + length, encoding = 3)
                    if (words.isNotBlank()) return words
                }
            }
            at += length
        }
        return null
    }

    // ── Reading numbers and bytes ───────────────────────────────────────────

    /** Four bytes holding seven bits each, which is how ID3 writes lengths. Null if a byte uses its eighth. */
    private fun syncsafe(bytes: ByteArray, at: Int): Int? {
        if (at < 0 || at + 4 > bytes.size) return null
        var value = 0
        for (index in at until at + 4) {
            val byte = bytes[index].toInt() and 0xFF
            if (byte >= 0x80) return null
            value = (value shl 7) or byte
        }
        return value
    }

    private fun int32(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)

    private fun int24(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 16) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or (bytes[at + 2].toInt() and 0xFF)

    /** Four bytes, smallest first, as FLAC's comments write lengths. Null past the end, or for a length no block could hold. */
    private fun littleInt32(bytes: ByteArray, at: Int): Int? {
        if (at < 0 || at + 4 > bytes.size) return null
        val value = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or ((bytes[at + 3].toInt() and 0xFF) shl 24)
        return value.takeIf { it >= 0 && it <= bytes.size }
    }

    /** Fills [into] from the stream. False if the stream ends first. */
    private fun InputStream.fill(into: ByteArray): Boolean {
        var at = 0
        while (at < into.size) {
            val count = read(into, at, into.size - at)
            if (count < 0) return false
            at += count
        }
        return true
    }

    /** Passes over [count] bytes without keeping them. False if the stream ends first. */
    private fun InputStream.pass(count: Long): Boolean {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped > 0) {
                left -= skipped
            } else if (read() < 0) {
                return false
            } else {
                left--
            }
        }
        return true
    }

    /** A tag or a block of comments larger than this is mostly pictures, or is not what it claims to be. */
    private const val MaxTag = 12 * 1024 * 1024
    private const val MaxBlocks = 64
    private const val CommentBlock = 4

    private val CommentNames = setOf("LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS", "SYNCEDLYRICS", "LYRICS-XXX")
}
