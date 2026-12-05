package com.mellow.core.data.lyrics

/**
 * Reads a Lyricsfile, the form in which the lyrics service keeps words that are timed one
 * by one, and writes it out as the timed text [LrcParser] reads.
 *
 * A Lyricsfile is YAML. Android has no reader for YAML and Mellow carries none, so this
 * reads the one way of writing it that the service is seen to use: a key and its value to
 * a line, what belongs to a key set in under it, lists marked with a dash, text plain or
 * in quotes, whole numbers. YAML allows a great deal more. Whatever this does not know
 * how to read (braces and brackets, anchors, text running over several lines, a version
 * other than the one it was written for) is not guessed at: the answer is nothing, and
 * the caller shows the song by the line-timed text that comes in the same record.
 *
 * Of the whole file four things are wanted: its version, which must be exactly "1.0";
 * and for each line its text, when it begins, when it is over, and its words with the
 * time each begins. Everything else is passed over unread, the plain copy of the words
 * at the end included.
 *
 * What a file says about its words is checked twice. Here, that the words of a line put
 * end to end are the line; a line that fails keeps its own time and loses its word times.
 * And again by [WordMarks] when the text is read back, for times that run backwards or
 * crowd, which is the same check a lyrics file from the phone gets.
 */
internal object Lyricsfile {

    /**
     * The file as timed text with a time before each word, or null if it could not be
     * read or times no words. The times are written to the millisecond.
     */
    fun toLrc(yaml: String): String? {
        if (yaml.length > MaxChars) return null
        val lines = read(yaml) ?: return null

        val out = StringBuilder(yaml.length / 2)
        var worded = 0
        for (line in lines.sortedBy { it.startMs }) {
            val text = oneLine(line.text)
            out.append('[')
            time(out, line.startMs)
            out.append(']')
            val words = line.words
            if (!words.isNullOrEmpty() && tidy(words.joinToString("") { it.text }) == tidy(text)) {
                for (word in words) {
                    out.append('<')
                    time(out, word.startMs)
                    out.append('>').append(oneLine(word.text))
                }
                worded++
            } else {
                out.append(text)
            }
            // When the line is over, as a last time with no word after it.
            val end = line.endMs
            if (end != null && end > line.startMs && text.isNotBlank()) {
                out.append('<')
                time(out, end)
                out.append('>')
            }
            out.append('\n')
        }
        return if (worded > 0) out.toString() else null
    }

    /** The file's timed lines, or null if it is not written the way this reads, is cut short, or is of another version. */
    private fun read(yaml: String): List<Item>? = try {
        Reader(yaml).lines()
    } catch (_: RuntimeException) {
        null
    }

    /** One line of the file, or one word of a line. A word has no words of its own. */
    private class Item(val text: String, val startMs: Long, val endMs: Long?, val words: List<Item>?)

    /** Thrown for anything this does not read. Never leaves [toLrc]. */
    private class Unreadable : RuntimeException()

    private fun no(): Nothing = throw Unreadable()

    private class Reader(yaml: String) {

        /** The file's lines, without the empty ones and the comments, which say nothing. */
        private val rows = ArrayList<String>()

        init {
            for (raw in yaml.removePrefix("\uFEFF").lineSequence()) {
                val said = raw.trim()
                if (said.isNotEmpty() && said[0] != '#') rows += raw.trimEnd()
            }
        }

        /** The timed lines, or null if the file is of a version this was not written for. */
        fun lines(): List<Item>? {
            var version: String? = null
            var lines: ArrayList<Item>? = null
            var row = 0
            // A mark that opens the document, which a file may have and need not.
            if (rows.isNotEmpty() && rows[0] == "---") row = 1
            while (row < rows.size) {
                val line = rows[row]
                if (line == "...") break
                if (indentOf(line) != 0) no()
                val colon = keyEnd(line, 0)
                val value = line.substring(colon + 1).trim()
                row++
                when (line.substring(0, colon)) {
                    "version" -> {
                        // The same key twice is refused, not settled by taking one of the two.
                        if (version != null) no()
                        // In quotes, or it is a number that happens to read the same, and not this version.
                        if (value.isEmpty() || (value[0] != '\'' && value[0] != '"')) return null
                        version = textOf(value)
                    }
                    "lines" -> {
                        if (lines != null) no()
                        val found = ArrayList<Item>()
                        lines = found
                        if (value.isEmpty()) {
                            row = list(row, 0, found, withWords = true)
                        } else if (!isNone(value)) {
                            no()
                        }
                    }
                    else -> {
                        row = pass(row, 0, value)
                    }
                }
            }
            return if (version == Version) lines else null
        }

        /**
         * Reads the list that begins at row [from], under a key standing [parent] spaces in.
         * Each thing in it begins with a dash, and the dashes stand one under another.
         *
         * @return the row after the list.
         */
        private fun list(from: Int, parent: Int, into: MutableList<Item>, withWords: Boolean): Int {
            if (from >= rows.size) return from
            val dash = indentOf(rows[from])
            if (dash < parent || !isItem(rows[from], dash)) return from
            var row = from
            while (row < rows.size && indentOf(rows[row]) == dash && isItem(rows[row], dash)) {
                row = item(row, dash, into, withWords)
                if (into.size > MaxItems) no()
            }
            return row
        }

        /** Reads one line or one word: the keys that follow a dash, the first of them on the dash's own row. */
        private fun item(from: Int, dash: Int, into: MutableList<Item>, withWords: Boolean): Int {
            var row = from
            var line = rows[row]
            // Where the first key stands is where the rest of this thing's keys stand.
            var keyAt = dash + 1
            while (keyAt < line.length && line[keyAt] == ' ') keyAt++
            if (keyAt >= line.length) no()

            var text: String? = null
            var startMs = -1L
            var endMs: Long? = null
            var words: ArrayList<Item>? = null
            var seen = 0
            while (true) {
                val colon = keyEnd(line, keyAt)
                val key = line.substring(keyAt, colon)
                val value = line.substring(colon + 1).trim()
                row++
                val bit = when (key) {
                    "text" -> 1
                    "start_ms" -> 2
                    "end_ms" -> 4
                    "words" -> if (withWords) 8 else 0
                    else -> 0
                }
                if (seen and bit != 0) no()
                seen = seen or bit
                if (bit == 1) {
                    text = textOf(value)
                } else if (bit == 2) {
                    startMs = number(value) ?: no()
                } else if (bit == 4) {
                    endMs = number(value)
                } else if (bit == 8) {
                    val found = ArrayList<Item>()
                    words = found
                    if (value.isEmpty()) {
                        row = list(row, keyAt, found, withWords = false)
                    } else if (!isNone(value)) {
                        no()
                    }
                } else {
                    row = pass(row, keyAt, value)
                }
                if (row >= rows.size) break
                line = rows[row]
                if (indentOf(line) != keyAt || isItem(line, keyAt)) break
            }
            // A line has to say when it begins. One with no text at all is a stretch with no singing.
            if (startMs < 0L) no()
            into += Item(text.orEmpty(), startMs, endMs, words)
            return row
        }

        /** Passes over whatever belongs to a key this has no use for. */
        private fun pass(from: Int, indent: Int, value: String): Int {
            var row = from
            while (row < rows.size) {
                val line = rows[row]
                val depth = indentOf(line)
                // Set in further than the key; or, for a key with nothing after it, a list hung straight under it.
                val belongs = depth > indent || (value.isEmpty() && depth == indent && isItem(line, depth))
                if (!belongs) break
                row++
            }
            return row
        }

        private fun indentOf(line: String): Int {
            var count = 0
            while (count < line.length && line[count] == ' ') count++
            return count
        }

        private fun isItem(line: String, at: Int): Boolean =
            line.length > at && line[at] == '-' && (line.length == at + 1 || line[at + 1] == ' ')

        /** Where the colon after the key that begins at [from] is. Only a plain word is taken for a key. */
        private fun keyEnd(line: String, from: Int): Int {
            var at = from
            while (at < line.length && (line[at].isLetterOrDigit() || line[at] == '_')) at++
            if (at == from || at >= line.length || line[at] != ':') no()
            if (at + 1 < line.length && line[at + 1] != ' ') no()
            return at
        }

        /** A value that says "none". */
        private fun isNone(value: String): Boolean {
            val said = plain(value)
            return said == "[]" || said == "~" || said == "null"
        }

        /** A value read as text. */
        private fun textOf(value: String): String = when {
            value.isEmpty() -> ""
            value[0] == '\'' -> singleQuoted(value)
            value[0] == '"' -> doubleQuoted(value)
            // Text over several lines, braces and brackets, anchors and their uses, tags: none of them read here.
            value[0] in "|>{[&*!%@`" -> no()
            else -> plain(value).let { if (it == "~" || it == "null") "" else it }
        }

        /** A value read as a whole number of milliseconds, or null where the file says there is none. */
        private fun number(value: String): Long? {
            val said = plain(value)
            if (said.isEmpty() || said == "~" || said == "null") return null
            val ms = said.toLongOrNull() ?: no()
            if (ms < 0L || ms > LongestMs) no()
            return ms
        }

        /** A value with no quotes round it: all of it, up to a comment if one follows. */
        private fun plain(value: String): String {
            val comment = value.indexOf(" #")
            return if (comment < 0) value else value.substring(0, comment).trimEnd()
        }

        /** Text in single quotes. A quote inside it is written twice. */
        private fun singleQuoted(value: String): String {
            val out = StringBuilder(value.length)
            var at = 1
            while (true) {
                // No closing quote on this row: the text runs on to the next, which is not read.
                if (at >= value.length) no()
                val char = value[at]
                if (char != '\'') {
                    out.append(char)
                    at++
                } else if (at + 1 < value.length && value[at + 1] == '\'') {
                    out.append('\'')
                    at += 2
                } else {
                    break
                }
            }
            nothingAfter(value, at + 1)
            return out.toString()
        }

        /** Text in double quotes, where a backslash begins a character written by name or by number. */
        private fun doubleQuoted(value: String): String {
            val out = StringBuilder(value.length)
            var at = 1
            while (true) {
                if (at >= value.length) no()
                val char = value[at]
                if (char == '"') break
                if (char != '\\') {
                    out.append(char)
                    at++
                    continue
                }
                if (at + 1 >= value.length) no()
                val letter = value[at + 1]
                val digits = when (letter) {
                    'x' -> 2
                    'u' -> 4
                    'U' -> 8
                    else -> 0
                }
                if (digits > 0) {
                    // A character written by its number, in that many hexadecimal digits.
                    if (at + 2 + digits > value.length) no()
                    out.appendCodePoint(value.substring(at + 2, at + 2 + digits).toInt(16))
                } else {
                    out.append(byName(letter))
                }
                at += 2 + digits
            }
            nothingAfter(value, at + 1)
            return out.toString()
        }

        /** The character that a backslash and this letter stand for. */
        private fun byName(letter: Char): Char = when (letter) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            ' ' -> ' '
            'n' -> '\n'
            't' -> '\t'
            'r' -> '\r'
            '0' -> '\u0000'
            'a' -> '\u0007'
            'b' -> '\b'
            'e' -> '\u001B'
            'f' -> '\u000C'
            'v' -> '\u000B'
            '_' -> '\u00A0'
            'N' -> '\u0085'
            'L' -> '\u2028'
            'P' -> '\u2029'
            else -> no()
        }

        /** After a closing quote there may be a comment and nothing else. */
        private fun nothingAfter(value: String, from: Int) {
            val rest = if (from >= value.length) "" else value.substring(from).trim()
            if (rest.isNotEmpty() && rest[0] != '#') no()
        }
    }

    /** `mm:ss.xxx`, the minutes running past two digits for a song that long. */
    private fun time(out: StringBuilder, ms: Long) {
        val minutes = ms / 60_000L
        val seconds = ms / 1_000L % 60L
        val millis = ms % 1_000L
        if (minutes < 10L) out.append('0')
        out.append(minutes).append(':')
        if (seconds < 10L) out.append('0')
        out.append(seconds).append('.')
        if (millis < 100L) out.append('0')
        if (millis < 10L) out.append('0')
        out.append(millis)
    }

    /** Text that may hold a line break, made fit to stand on one line. */
    private fun oneLine(text: String): String = text.replace('\n', ' ').replace('\r', ' ')

    /** Text with what differs between two ways of spacing the same words taken out. */
    private fun tidy(text: String): String = text.replace(Blanks, " ").trim()

    private val Blanks = Regex("""\s+""")

    /** The one version of the format this was written for. A file of any other is not read as if it were this one. */
    private const val Version = "1.0"

    /** The service's whole answer is held to a size already. This is a second line, for the file alone. */
    private const val MaxChars = 2_000_000

    /** More lines in a song, or words in a line, than any song has. */
    private const val MaxItems = 4_000

    /** Twelve hours. A time past that is a mistake, and would not fit the way times are written out. */
    private const val LongestMs = 12L * 60 * 60 * 1000
}
