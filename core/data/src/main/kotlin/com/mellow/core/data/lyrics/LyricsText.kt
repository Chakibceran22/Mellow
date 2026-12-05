package com.mellow.core.data.lyrics

import com.mellow.core.model.LyricLine
import com.mellow.core.model.Lyrics
import com.mellow.core.model.LyricsSource
import com.mellow.core.model.WordTimes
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
 * digits after the dot, lines out of order, and lines with no time among timed ones.
 *
 * Some files go further and time each word, with a time in angle brackets before it:
 * `[00:12.00] <00:12.00> first <00:12.48> second <00:13.10>`. Those times are kept, as
 * the line's [WordTimes], when they hold up (see [WordMarks]); a last time with no word
 * after it is when the line is over. A line whose word times do not hold up is still
 * shown, by its own time. This is also the form in which Mellow keeps the word times it
 * fetched, so one reader serves the files and the store.
 *
 * The same text is often found where plain lyrics are expected (inside a song's tag), so
 * everything is read this way, and counts as timed only if most of its lines are.
 */
internal object LrcParser {

    /** The lines of [text], or null if there is not a word in it. */
    fun parse(text: String, source: LyricsSource): Lyrics? {
        class Entry(val times: List<Long>, val words: String, val marks: List<WordMark>, val endMs: Long?)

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
            val read = sung(rest)
            // Some files time a line by its words alone. It begins when its first word does.
            if (times.isEmpty() && read.marks.isNotEmpty()) times += read.marks.first().ms
            if (label && times.isEmpty() && read.text.isEmpty()) continue
            entries += Entry(times, read.text, read.marks, read.endMs)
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
                    // Word times say where in the song they fall, so they can only belong to a line sung once.
                    val once = entry.times.size == 1
                    for (time in entry.times) {
                        // A plus brings the words in sooner, as the format's own description has it.
                        val start = (time - offsetMs).coerceAtLeast(0L)
                        val over = if (once) entry.endMs?.minus(offsetMs) else null
                        val words = if (once) WordMarks.read(entry.words, entry.marks, offsetMs, start, over) else null
                        // An end that comes before the line's last word has begun says nothing that can be used.
                        val end = over?.takeIf { it > start && (words == null || it > words.startsMs.last()) }
                        lines += LyricLine(start, entry.words, end, words)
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

    /**
     * What is left of a line once the times at its front are off it.
     *
     * @property text the words, tidied: a run of blanks is one space, and none at either end.
     * @property marks the times that stood before words, each with where its word begins in [text].
     * @property endMs the time that stood after the last word, if one did.
     */
    private class Sung(val text: String, val marks: List<WordMark>, val endMs: Long?)

    private fun sung(rest: String): Sung {
        if ('<' !in rest) return Sung(rest.replace(Spaces, " ").trim(), emptyList(), null)

        // The line with its word times lifted out, and where each of them stood in it.
        val bare = StringBuilder(rest.length)
        val places = ArrayList<Int>()
        val times = ArrayList<Long>()
        var from = 0
        for (tag in WordTime.findAll(rest)) {
            bare.append(rest, from, tag.range.first)
            from = tag.range.last + 1
            val time = timeOf(tag.value.substring(1, tag.value.length - 1)) ?: continue
            places += bare.length
            times += time
        }
        bare.append(rest, from, rest.length)

        // Tidied exactly as a line without word times is, and each place carried along to
        // where it stands in the tidied text.
        val moved = IntArray(bare.length + 1)
        val tidy = StringBuilder(bare.length)
        var index = 0
        while (index < bare.length) {
            val char = bare[index]
            if (char != ' ' && char != '\t') {
                moved[index] = tidy.length
                tidy.append(char)
                index++
                continue
            }
            var end = index + 1
            while (end < bare.length && (bare[end] == ' ' || bare[end] == '\t')) end++
            // A place at the front of a run of blanks stays before the space; one inside it goes after.
            moved[index] = tidy.length
            tidy.append(if (end - index > 1) ' ' else char)
            for (inside in index + 1 until end) moved[inside] = tidy.length
            index = end
        }
        moved[bare.length] = tidy.length
        var lead = 0
        while (lead < tidy.length && tidy[lead].isWhitespace()) lead++
        var tail = tidy.length
        while (tail > lead && tidy[tail - 1].isWhitespace()) tail--
        val text = tidy.substring(lead, tail)

        val marks = ArrayList<WordMark>(places.size)
        var endMs: Long? = null
        for (which in places.indices) {
            val at = (moved[places[which]] - lead).coerceAtLeast(0)
            // A time with no word after it says when the line is over.
            if (at >= text.length) endMs = times[which] else marks += WordMark(at, times[which])
        }
        return Sung(text, marks, endMs)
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

/** A time that stood before a word: the word begins at [at] in its line's text, [ms] into the song. */
internal class WordMark(val at: Int, val ms: Long)

/**
 * Makes a line's [WordTimes] out of the times its source put before its words, if they
 * can be believed.
 *
 * Word times in the wild are worse than line times: some were set by hand and some by a
 * program that lined the words up with the sound, and a program that lost its place puts
 * a handful of words on top of one another and then waits. A line lit by such times is
 * worse than a line lit as a whole. So a line keeps its word times only if they run
 * forwards, begin with the line and not before it, and do not crowd. A line that fails
 * is not lost: it is shown by its own time, as any line was before words were timed.
 */
internal object WordMarks {

    /**
     * @param text the line, as it will be shown.
     * @param marks in the order they stood in the line.
     * @param shiftMs taken off every mark's time: the file's own `[offset:]`, which the
     *   line's time has had taken off it already.
     * @param startMs when the line begins, and [endMs] when it is over, if that is known.
     */
    fun read(text: String, marks: List<WordMark>, shiftMs: Long, startMs: Long, endMs: Long?): WordTimes? {
        if (text.isEmpty() || marks.isEmpty()) return null
        val at = IntArray(marks.size + 1)
        val ms = LongArray(marks.size + 1)
        var count = 0
        // Words that stand before the first mark begin when the line does.
        if (marks.first().at > 0) {
            ms[0] = startMs
            count = 1
        }
        for (mark in marks) {
            if (mark.at < 0 || mark.at >= text.length) continue
            val time = (mark.ms - shiftMs).coerceAtLeast(0L)
            if (count > 0 && mark.at < at[count - 1]) return null
            if (count > 0 && mark.at == at[count - 1]) {
                // Two times for one place. The later is the one that stood right before the word.
                ms[count - 1] = time
                continue
            }
            at[count] = mark.at
            ms[count] = time
            count++
        }
        // One time for the whole line says no more than the line's own time does.
        if (count < 2) return null
        if (ms[0] < startMs - SlackMs || ms[count - 1] > LongestMs) return null
        if (endMs != null && ms[count - 1] > endMs + SlackMs) return null

        var crowded = 0
        for (index in 1 until count) {
            val gap = ms[index] - ms[index - 1]
            if (gap < 0L) return null
            if (gap < CrowdedMs) crowded++
        }
        if (crowded * 3 > count - 1) return null

        return WordTimes(
            ends = IntArray(count) { if (it < count - 1) at[it + 1] else text.length },
            startsMs = IntArray(count) { ms[it].toInt() },
        )
    }

    /** How far outside its line a word's time may fall and still be taken for that line's. */
    private const val SlackMs = 250L

    /**
     * Words closer together than this cannot be sung apart. When more than a third of the
     * gaps in a line are this short, the times were not set to the voice. A starting value.
     */
    private const val CrowdedMs = 60L

    /** No song is a day long. A time past that is a mistake, and would not fit the numbers kept. */
    private const val LongestMs = 24L * 60 * 60 * 1000
}
