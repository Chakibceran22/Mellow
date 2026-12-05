package com.mellow.core.model

/**
 * The words of a song, line by line.
 *
 * @property lines in the order they are sung. In lyrics that are [synced] every line has
 *   a time and they run in order of it; an empty line there is a stretch with no singing.
 * @property synced true when the lines say when they are sung, so the one being sung can
 *   be told from the rest.
 * @property source where the words were found.
 */
data class Lyrics(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val source: LyricsSource,
) {
    /** True when at least one line says when each of its words is sung. */
    val hasWordTimes: Boolean get() = lines.any { it.words != null }
}

/**
 * One line of a song's words.
 *
 * @property startMs how far into the song the line begins, in milliseconds. Null when the
 *   lyrics do not say.
 * @property endMs how far into the song the line is over. Null when the lyrics do not
 *   say, which is the usual case: the line then lasts until the next one.
 * @property words when each word of the line is sung. Null when the lyrics only time the
 *   line as a whole, or when what they said about its words could not be believed.
 */
data class LyricLine(
    val startMs: Long?,
    val text: String,
    val endMs: Long? = null,
    val words: WordTimes? = null,
)

/**
 * When each word of one line is sung.
 *
 * Two short lists of numbers and no object for each word: a song has a few hundred words,
 * and they are only ever walked in order. A "word" is whatever the lyrics timed as one, a
 * syllable in some, and it covers the space after it. The words cover the whole line: the
 * first begins at the line's first letter and the last ends at its last.
 *
 * @property ends for each word, where it ends in the line's text: the place just past its
 *   last letter. A word begins where the one before it ends.
 * @property startsMs for each word, how far into the song it begins, in milliseconds.
 *   Never earlier than the word before it. When a word ends is not written down anywhere:
 *   it lasts until the next one begins.
 */
class WordTimes(val ends: IntArray, val startsMs: IntArray) {

    init {
        require(ends.size == startsMs.size && ends.isNotEmpty()) { "A time for every word, and at least one word." }
    }

    val size: Int get() = ends.size

    override fun equals(other: Any?): Boolean =
        other is WordTimes && ends.contentEquals(other.ends) && startsMs.contentEquals(other.startsMs)

    override fun hashCode(): Int = 31 * ends.contentHashCode() + startsMs.contentHashCode()
}

/** Where a song's words came from. */
enum class LyricsSource {
    /** Inside the song's own file. */
    File,

    /** A lyrics file lying beside the song, with the same name. */
    FileBeside,

    /** Looked up online. */
    Online,
}
