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
)

/**
 * One line of a song's words.
 *
 * @property startMs how far into the song the line begins, in milliseconds. Null when the
 *   lyrics do not say.
 */
data class LyricLine(
    val startMs: Long?,
    val text: String,
)

/** Where a song's words came from. */
enum class LyricsSource {
    /** Inside the song's own file. */
    File,

    /** A lyrics file lying beside the song, with the same name. */
    FileBeside,

    /** Looked up online. */
    Online,
}
