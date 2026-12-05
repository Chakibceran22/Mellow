package com.mellow.core.data.lyrics

import com.mellow.core.model.LyricLine
import com.mellow.core.model.Lyrics
import com.mellow.core.model.LyricsSource
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.Normalizer

/**
 * Turns bytes into text when nothing reliable says how they were written.
 *
 * A lyrics file declares no encoding at all, and a tag's own declaration is often wrong.
 * So the bytes are believed before the label: a mark at the front decides; failing that,
 * bytes that are valid UTF-8 from end to end are UTF-8, which text in any older encoding
 * almost never is by accident; and only what is left is read as the western code page
 * that most of the old files were written in.
 */
internal object LyricsDecoder {

    /** Text from a file that does not say how it is encoded. */
    fun decode(bytes: ByteArray): String = tidy(unlabelled(bytes, 0, bytes.size))

    /**
     * Text from an ID3 frame, between [from] and [until].
     *
     * @param encoding the frame's own first byte: 0 for the western code page, 1 for
     *   UTF-16 with a mark saying which way round, 2 for UTF-16 big end first, 3 for UTF-8.
     */
    fun id3Text(bytes: ByteArray, from: Int, until: Int, encoding: Int): String {
        val length = until - from
        if (length <= 0) return ""
        val text = when (encoding) {
            1 -> when {
                starts(bytes, from, until, 0xFF, 0xFE) -> String(bytes, from + 2, length - 2, Charsets.UTF_16LE)
                starts(bytes, from, until, 0xFE, 0xFF) -> String(bytes, from + 2, length - 2, Charsets.UTF_16BE)
                // The mark is required and often left out. Little end first is what Windows taggers wrote.
                else -> String(bytes, from, length, Charsets.UTF_16LE)
            }
            2 -> String(bytes, from, length, Charsets.UTF_16BE)
            3 -> String(bytes, from, length, Charsets.UTF_8)
            else -> unlabelled(bytes, from, until)
        }
        return tidy(text)
    }

    private fun unlabelled(bytes: ByteArray, from: Int, until: Int): String {
        val length = until - from
        return when {
            starts(bytes, from, until, 0xEF, 0xBB, 0xBF) -> String(bytes, from + 3, length - 3, Charsets.UTF_8)
            starts(bytes, from, until, 0xFF, 0xFE) -> String(bytes, from + 2, length - 2, Charsets.UTF_16LE)
            starts(bytes, from, until, 0xFE, 0xFF) -> String(bytes, from + 2, length - 2, Charsets.UTF_16BE)
            else -> strictUtf8(bytes, from, length) ?: String(bytes, from, length, Western)
        }
    }

    /** The bytes as UTF-8, or null if anywhere in them they are not UTF-8. */
    private fun strictUtf8(bytes: ByteArray, from: Int, length: Int): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, from, length))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun starts(bytes: ByteArray, from: Int, until: Int, vararg mark: Int): Boolean {
        if (until - from < mark.size) return false
        for (index in mark.indices) if ((bytes[from + index].toInt() and 0xFF) != mark[index]) return false
        return true
    }

    /** One kind of line end, no stray marks or zero bytes, and letters with their accents joined the standard way. */
    private fun tidy(text: String): String {
        val clean = text.replace("\r\n", "\n").replace('\r', '\n').replace("﻿", "").replace("\u0000", "")
        return Normalizer.normalize(clean, Normalizer.Form.NFC)
    }

    private val Western: Charset = try {
        Charset.forName("windows-1252")
    } catch (_: Exception) {
        Charsets.ISO_8859_1
    }
}

/**
 * Reads lyrics text, timed or not, into lines.
 *
 * Timed lyrics are in the LRC form: each line led by the time it is sung, `[mm:ss.xx]`. A
 * line may carry several times (a chorus that comes round again), and the text may carry
 * a few labelled lines of its own, `[ar:...]`, `[ti:...]`, of which only `[offset:...]`
 * matters here. Files in the wild are untidy, so this takes what it can: one to three
 * digits after the dot, lines out of order, lines with no time among timed ones, and the
 * word-by-word times some files add inside a line, which are dropped.
 *
 * The same text is often found where plain lyrics are expected (inside a song's tag), so
 * everything is read this way, and counts as timed only if most of its lines are.
 */
internal object LrcParser {

    /** The lines of [text], or null if there is not a word in it. */
    fun parse(text: String, source: LyricsSource): Lyrics? {
        class Entry(val times: List<Long>, val words: String)

        val entries = ArrayList<Entry>()
        var offsetMs = 0L
        for (raw in text.lineSequence()) {
            var rest = raw.trim()
            val times = ArrayList<Long>(1)
            var label = false
            // Whatever stands in square brackets at the front: times, labels, or the words themselves.
            while (rest.startsWith("[")) {
                val close = rest.indexOf(']')
                if (close < 0) break
                val tag = rest.substring(1, close).trim()
                val time = timeOf(tag)
                val name = tag.substringBefore(':', "").trim().lowercase()
                if (time != null) {
                    times += time
                } else if (name == "offset") {
                    offsetMs = tag.substringAfter(':').trim().toLongOrNull() ?: offsetMs
                    label = true
                } else if (name in Labels) {
                    label = true
                } else {
                    // A bracket that is part of the song, such as [Chorus]. It stays.
                    break
                }
                rest = rest.substring(close + 1).trimStart()
            }
            val words = rest.replace(WordTime, "").replace(Spaces, " ").trim()
            if (label && times.isEmpty() && words.isEmpty()) continue
            entries += Entry(times, words)
        }

        val worded = entries.count { it.words.isNotEmpty() || it.times.isNotEmpty() }
        val timed = entries.count { it.times.isNotEmpty() }
        if (entries.none { it.words.isNotEmpty() }) return null

        if (timed >= 2 && timed * 10 >= worded * 6) {
            val lines = ArrayList<LyricLine>(entries.size)
            var last = 0L
            for (entry in entries) {
                if (entry.times.isEmpty()) {
                    // A line with no time among timed ones belongs with the line before it.
                    if (entry.words.isNotEmpty()) lines += LyricLine(last, entry.words)
                } else {
                    for (time in entry.times) {
                        // A plus brings the words in sooner, as the format's own description has it.
                        val start = (time - offsetMs).coerceAtLeast(0L)
                        lines += LyricLine(start, entry.words)
                        last = start
                    }
                }
            }
            lines.sortBy { it.startMs }
            // Two silences running are one silence, and a song does not end on one.
            val kept = ArrayList<LyricLine>(lines.size)
            for (line in lines) {
                if (line.text.isEmpty() && (kept.isEmpty() || kept.last().text.isEmpty())) continue
                kept += line
            }
            while (kept.isNotEmpty() && kept.last().text.isEmpty()) kept.removeAt(kept.lastIndex)
            return Lyrics(kept, synced = true, source = source)
        }

        // Not timed: the words as they stand, a blank line between verses kept as one blank line.
        val lines = ArrayList<LyricLine>(entries.size)
        for (entry in entries) {
            if (entry.words.isEmpty() && (lines.isEmpty() || lines.last().text.isEmpty())) continue
            lines += LyricLine(null, entry.words)
        }
        while (lines.isNotEmpty() && lines.last().text.isEmpty()) lines.removeAt(lines.lastIndex)
        return Lyrics(lines, synced = false, source = source)
    }

    /** `mm:ss`, `mm:ss.x`, `mm:ss.xx` or `mm:ss.xxx` as milliseconds, or null if [tag] is not a time. */
    private fun timeOf(tag: String): Long? {
        val match = Time.matchEntire(tag) ?: return null
        val minutes = match.groupValues[1].toLong()
        val seconds = match.groupValues[2].toLong()
        val fraction = match.groupValues[3]
        val millis = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100L
            2 -> fraction.toLong() * 10L
            else -> fraction.toLong()
        }
        return minutes * 60_000L + seconds * 1_000L + millis
    }

    private val Time = Regex("""(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?""")

    /** The times some files put before each word, in angle brackets. */
    private val WordTime = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
    private val Spaces = Regex("""[ \t]{2,}""")

    /** The labelled lines a lyrics file may carry about itself. They are not words of the song. */
    private val Labels = setOf("ti", "ar", "al", "au", "lr", "by", "re", "tool", "ve", "length", "la", "id", "#")
}
