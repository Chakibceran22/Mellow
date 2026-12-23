package com.mellow.core.data

import kotlinx.coroutines.flow.Flow
import java.io.File

/**
 * Cuts songs up and joins them: the sound itself, not what the song is called.
 *
 * Only MP3, and without ever decoding it. An MP3 is a chain of small frames, each a
 * fraction of a second of sound that stands almost on its own, so a song can be cut
 * between any two of them and joined to another by writing the frames out in a new order.
 * Nothing is encoded again, which is why it loses no quality and takes no time. The price
 * is that a cut falls on a frame's edge, about a fortieth of a second apart, which no ear
 * can tell from the exact spot.
 *
 * An edit is described as a [SoundEdit] and nothing is written until it is saved.
 */
interface SongAudioEditor {

    /** False on versions of Android where an app has no way to add a song to the phone's music (before Android 10). */
    val canEditAudio: Boolean

    /** Reads how this song's sound is laid out, which is what makes it possible to cut. */
    suspend fun openForEditing(trackId: String): OpenedSong

    /**
     * How loud this song is along its length, for drawing it. Worked out by playing the
     * song through silently, which takes a few seconds the first time, so it comes in
     * stages: each value covers more of the song than the last, and the last one has
     * [Waveform.complete] set. A song that was worked out before comes at once.
     */
    fun waveform(trackId: String): Flow<Waveform>

    /**
     * Writes [edit] out as a file in the app's own storage, to be listened to before
     * anything is saved. It is the same sound, byte for byte, that saving would write.
     *
     * @param tagFrom the song whose title and cover the file is to carry.
     * @return null if any of the songs in the edit can no longer be read.
     */
    suspend fun render(edit: SoundEdit, tagFrom: String): RenderedSound?

    /** Removes the files [render] has made. For when the editing is over and nothing is listening to them. */
    suspend fun forgetRendered()

    /**
     * Saves [edit] as a new song on the phone, beside the song it was made from where
     * Android allows that and in the Music folder otherwise.
     *
     * @param basedOn the song it was made from: the new one takes its artist, album and cover.
     * @param title what the new song is called.
     */
    suspend fun saveAsNewSong(edit: SoundEdit, basedOn: String, title: String): SoundSaved

    /**
     * Writes [edit] over the song [trackId]. For good: nothing of the sound it had is
     * kept. Call after the user has said yes to [LibraryRepository.writeRequest] for it.
     */
    suspend fun replaceSound(trackId: String, edit: SoundEdit): SoundSaved
}

/**
 * How a song's sound is made up, as far as joining goes. Frames of two songs can follow
 * one another in one file only if these are the same for both.
 */
data class SoundShape(val sampleRate: Int, val samplesPerFrame: Int, val channels: Int)

/**
 * A song as the editor sees it: a number of frames, all of one shape.
 *
 * @property frames how many frames of sound the song has.
 */
data class EditableSong(val trackId: String, val frames: Int, val shape: SoundShape) {
    val durationMs: Long get() = shape.millisOf(frames)
}

/** How long [frames] frames of this shape play for. */
fun SoundShape.millisOf(frames: Int): Long = frames.toLong() * samplesPerFrame * 1000L / sampleRate

/** The frame that is sounding [millis] into a run of frames of this shape. */
fun SoundShape.frameAt(millis: Long): Int = (millis * sampleRate / (samplesPerFrame * 1000L)).toInt()

sealed interface OpenedSong {
    data class Ready(val song: EditableSong) : OpenedSong

    /** Not an MP3, or not one whose frames could be followed from start to end. */
    data object NotSupported : OpenedSong

    /** The file is no longer on the phone, or cannot be opened. */
    data object CannotRead : OpenedSong
}

/**
 * How loud a song is along its length.
 *
 * @property peaks the loudest moment in each stretch of the song, 0 to 255, [PerFrame]
 *   stretches to a frame. Only the first [known] are worked out.
 * @property complete all of the song has been gone through.
 */
class Waveform(val peaks: ByteArray, val known: Int, val complete: Boolean) {
    companion object {
        /** How many values there are for each frame of sound. */
        const val PerFrame = 2
    }
}

/**
 * An edit written out as a file.
 *
 * @property silences where a moment of silence one frame long had to be put in for the
 *   join to play cleanly, as places in the edit: each is the frame it comes before. The
 *   file is longer than the edit by one frame for each.
 */
class RenderedSound(val file: File, val frames: Int, val silences: IntArray)

sealed interface SoundSaved {
    /** @property trackId the song that now holds the edit. Null if the phone has not listed the new file yet. */
    data class Done(val trackId: String?) : SoundSaved

    /** Android would not let the file be written: the user has not allowed it. Nothing was changed. */
    data object NotAllowed : SoundSaved

    /** Something went wrong. Nothing was changed, or the song was put back as it was. */
    data object Failed : SoundSaved
}

/**
 * A stretch of one song's sound: its frames from [from] up to, not including, [until].
 */
data class SoundPart(val trackId: String, val from: Int, val until: Int) {
    val frames: Int get() = until - from
}

/**
 * An edit: stretches of sound to be played one after another. Places in it are counted in
 * frames from its start.
 *
 * It never changes. Each thing done to it gives a new one, so the one before can be gone
 * back to.
 */
class SoundEdit private constructor(val parts: List<SoundPart>) {

    val frames: Int = parts.sumOf { it.frames }

    /** The edit from [from] up to, not including, [until]. */
    fun slice(from: Int, until: Int): SoundEdit {
        val start = from.coerceIn(0, frames)
        val end = until.coerceIn(start, frames)
        val kept = ArrayList<SoundPart>()
        var at = 0
        for (part in parts) {
            val partEnd = at + part.frames
            val low = maxOf(start, at)
            val high = minOf(end, partEnd)
            if (low < high) kept += SoundPart(part.trackId, part.from + (low - at), part.from + (high - at))
            at = partEnd
            if (at >= end) break
        }
        return of(kept)
    }

    /** The edit without what lies from [from] up to [until]. */
    fun without(from: Int, until: Int): SoundEdit = of(slice(0, from).parts + slice(until, frames).parts)

    /** The edit with [other] put in before the frame [at]. */
    fun with(other: SoundEdit, at: Int): SoundEdit = of(slice(0, at).parts + other.parts + slice(at, frames).parts)

    /** Where one stretch ends and the next begins, as places in the edit. */
    fun joins(): IntArray {
        val joins = IntArray((parts.size - 1).coerceAtLeast(0))
        var at = 0
        for (index in 0 until parts.size - 1) {
            at += parts[index].frames
            joins[index] = at
        }
        return joins
    }

    override fun equals(other: Any?): Boolean = other is SoundEdit && other.parts == parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String = "SoundEdit($parts)"

    companion object {

        /** A whole song, untouched. */
        fun of(song: EditableSong): SoundEdit = of(listOf(SoundPart(song.trackId, 0, song.frames)))

        /**
         * These stretches one after another. Empty ones are dropped, and two that follow
         * on in the same song are made one: there is no join between them.
         */
        fun of(parts: List<SoundPart>): SoundEdit {
            val tidy = ArrayList<SoundPart>(parts.size)
            for (part in parts) {
                if (part.frames <= 0) continue
                val last = tidy.lastOrNull()
                if (last != null && last.trackId == part.trackId && last.until == part.from) {
                    tidy[tidy.lastIndex] = SoundPart(last.trackId, last.from, part.until)
                } else {
                    tidy += part
                }
            }
            return SoundEdit(tidy)
        }
    }
}
