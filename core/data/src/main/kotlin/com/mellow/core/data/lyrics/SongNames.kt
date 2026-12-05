package com.mellow.core.data.lyrics

import com.mellow.core.model.Track
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * A song's names, made fit for looking it up. A title as a file has it often carries more
 * than the title ("Song (feat. X)", "Song - Remastered 2011"), and an artist more than
 * one name. A lyrics database knows the song by its plain title and its first artist.
 */
internal object SongNames {

    /** [raw] without what was added after the title itself: a bracketed remark, a "- Remastered" tail, a guest. */
    fun plainTitle(raw: String): String {
        var title = raw.trim()
        while (true) {
            val remark = TrailingBrackets.find(title) ?: break
            title = title.substring(0, remark.range.first).trimEnd()
        }
        Tail.find(title)?.let { title = title.substring(0, it.range.first) }
        Guest.find(title)?.let { title = title.substring(0, it.range.first) }
        return title.trim().ifEmpty { raw.trim() }
    }

    /** The first of the artists [raw] names. */
    fun mainArtist(raw: String): String = raw.split(Joined, limit = 2).first().trim().ifEmpty { raw.trim() }

    /**
     * [text] with everything that differs between two spellings of one name taken out:
     * case, accents written two ways, spaces and punctuation. For comparing, never for showing.
     */
    fun folded(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private val TrailingBrackets = Regex("""\s*[(\[][^()\[\]]*[)\]]\s*$""")
    private val Tail = Regex("""\s+[-–]\s+[^-–]*\b(remaster(ed)?|version|edit|live|mono|stereo|mix|bonus|single|deluxe)\b.*$""", RegexOption.IGNORE_CASE)
    private val Guest = Regex("""\s+(feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val Joined = Regex("""\s+(feat\.?|ft\.?|featuring|&)\s+|\s*[,;]\s*""", RegexOption.IGNORE_CASE)
}

/**
 * The name a song goes by in Mellow's own lyrics store.
 *
 * Not the number the phone gives it: that changes when the phone looks through its music
 * again, and words fetched for one song would turn up under another. A song is known
 * instead by what it is, its title, its artist and its length to the second, folded so
 * that small differences in spelling do not matter, and then shortened to a fingerprint
 * so that no song's name is written into the store.
 */
internal object LyricsKey {

    fun of(track: Track): String {
        val said = SongNames.folded(track.title) + "\u0000" + SongNames.folded(track.artist) + "\u0000" + track.durationMs / 1_000L
        val print = MessageDigest.getInstance("SHA-256").digest(said.toByteArray(Charsets.UTF_8))
        return buildString(KeyBytes * 2) {
            for (index in 0 until KeyBytes) {
                val byte = print[index].toInt() and 0xFF
                append(Hex[byte ushr 4])
                append(Hex[byte and 0x0F])
            }
        }
    }

    /** Twelve bytes is far more than enough to keep the songs of one phone apart. */
    private const val KeyBytes = 12
    private const val Hex = "0123456789abcdef"
}
