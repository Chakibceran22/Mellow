package com.mellow.core.data.device.audio

import java.io.IOException
import java.io.OutputStream

/** An MP3 file that is open, with where everything is in it. */
internal class Mp3Source(val bytes: Bytes, val layout: Mp3Layout)

/** Frames [from] up to, not including, [until] of [source]. */
internal class Mp3Stretch(val source: Mp3Source, val from: Int, val until: Int)

/**
 * Writes stretches of MP3 sound out one after another as one file, without decoding any
 * of it.
 *
 * Frames are copied as they are. Two things are made new.
 *
 * The first is the frame at the front that describes the file: how many frames it has,
 * how many bytes, and where in it each hundredth of the playing time begins. Players read
 * the length of a song from it and use it to jump about in one, and the one a song came
 * with describes that song, not what was made from it.
 *
 * The second is what makes a cut clean. A frame's sound does not always begin inside the
 * frame. Where an earlier frame had room to spare, the next one's sound may begin there,
 * up to a few hundred bytes back. Cut the earlier frames away, or put another song's
 * frames before it, and those bytes are gone or are someone else's, and the frame plays
 * as a burst of noise. So where a stretch begins with frames that reach back like this, a
 * frame of silence is put before it that carries, in the room a silent frame does not
 * use, exactly the bytes those frames reach back for. They then decode as they always
 * did. It costs one frame of silence at the join, about a fortieth of a second, and only
 * where it is needed: a stretch whose first frames stand on their own gets none.
 */
internal object Mp3Cutter {

    /**
     * What is to be written, worked out before a byte of it is.
     *
     * @property frames how many frames of sound it comes to, silences included.
     * @property silences where a frame of silence was put in, as places among the frames
     *   that were asked for: each is the frame it comes before.
     */
    class Plan internal constructor(
        internal val pieces: List<Piece>,
        internal val describing: ByteArray,
        val frames: Int,
        val silences: IntArray,
    )

    internal sealed interface Piece {
        /** Frames copied as they are. */
        class Copied(val stretch: Mp3Stretch) : Piece

        /** One frame that was made here: a silence, or a frame put right. */
        class Made(val frame: ByteArray) : Piece
    }

    /** Works out what writing [stretches] one after another comes to. They must all be of one shape, and not all empty. */
    @Throws(IOException::class)
    fun plan(stretches: List<Mp3Stretch>): Plan {
        val pieces = ArrayList<Piece>()
        val silences = ArrayList<Int>()
        var asked = 0
        for (stretch in stretches) {
            if (stretch.until <= stretch.from) continue
            val carrier = carrierFor(stretch)
            // A song that begins in the middle of a stream, put after another: see [opening].
            val opening = if (carrier == null && stretch.from == 0 && pieces.isNotEmpty()) opening(stretch) else null
            if (carrier != null) {
                pieces += Piece.Made(carrier)
                silences += asked
            }
            if (opening != null) {
                opening.forEach { pieces += Piece.Made(it) }
                if (opening.size < stretch.until) pieces += Piece.Copied(Mp3Stretch(stretch.source, opening.size, stretch.until))
            } else {
                pieces += Piece.Copied(stretch)
            }
            asked += stretch.until - stretch.from
        }
        require(pieces.isNotEmpty()) { "nothing to write" }

        // Every frame's length, in the order they will stand, for the frame that describes them.
        val lengths = IntArray(asked + silences.size)
        var at = 0
        for (piece in pieces) {
            when (piece) {
                is Piece.Made -> lengths[at++] = piece.frame.size
                is Piece.Copied -> {
                    val sizes = piece.stretch.source.layout.sizes
                    for (frame in piece.stretch.from until piece.stretch.until) lengths[at++] = sizes[frame]
                }
            }
        }
        val first = when (val piece = pieces.first()) {
            is Piece.Made -> headerOf(piece.frame)
            is Piece.Copied -> piece.stretch.source.header(piece.stretch.from)
        }
        return Plan(pieces, describing(first, lengths), lengths.size, silences.toIntArray())
    }

    /**
     * Writes the file: [tag] first, then the sound, then [tail].
     *
     * @param tag the tag for the front of the file, whole, or nothing.
     * @param tail the old kind of tag for its end, or null.
     */
    @Throws(IOException::class)
    fun write(plan: Plan, tag: ByteArray, tail: ByteArray?, out: OutputStream) {
        out.write(tag)
        out.write(plan.describing)
        val buffer = ByteArray(Chunk)
        for (piece in plan.pieces) {
            when (piece) {
                is Piece.Made -> out.write(piece.frame)
                is Piece.Copied -> copy(piece.stretch, buffer, out)
            }
        }
        if (tail != null) out.write(tail)
    }

    /** Copies a stretch's frames, a run of neighbours at a time. Whatever lay between two frames that was not sound is left behind. */
    private fun copy(stretch: Mp3Stretch, buffer: ByteArray, out: OutputStream) {
        val layout = stretch.source.layout
        var frame = stretch.from
        while (frame < stretch.until) {
            val start = layout.offsets[frame]
            var end = start + layout.sizes[frame]
            frame++
            while (frame < stretch.until && layout.offsets[frame] == end) {
                end += layout.sizes[frame]
                frame++
            }
            var at = start
            while (at < end) {
                val count = minOf(buffer.size.toLong(), end - at).toInt()
                stretch.source.bytes.read(at, buffer, 0, count)
                out.write(buffer, 0, count)
                at += count
            }
        }
    }

    /**
     * The frame of silence to put before [stretch], or null if its frames do not reach
     * back past where it begins.
     */
    private fun carrierFor(stretch: Mp3Stretch): ByteArray? {
        val source = stretch.source
        if (stretch.from == 0) return null
        val header = source.header(stretch.from)
        val furthest = Mp3Header.furthestBack(header)

        // Does any frame reach back past the start of the stretch? Each frame adds its own
        // room to what the next may reach into, so only the first few need looking at.
        var room = 0
        var reaches = false
        for (frame in stretch.from until stretch.until) {
            if (source.reachesBack(frame) > room) {
                reaches = true
                break
            }
            room += source.soundRoom(frame)
            if (room >= furthest) break
        }
        if (!reaches) return null

        // The bytes just before the stretch that a frame could reach: the tail end of the
        // sound in the frames before it, gathered from the nearest backwards.
        val gathered = ByteArray(furthest)
        var have = 0
        var frame = stretch.from - 1
        while (frame >= 0 && have < furthest) {
            val frameHeader = source.header(frame)
            val start = source.layout.offsets[frame] + Mp3Header.soundStart(frameHeader)
            val length = source.layout.sizes[frame] - Mp3Header.soundStart(frameHeader)
            val take = minOf(length, furthest - have)
            if (take > 0) source.bytes.read(start + length - take, gathered, furthest - have - take, take)
            have += take
            frame--
        }

        // A frame with nothing in the part that describes its sound is silence, and none
        // of the room after that part is read for it. The bytes go at the very end of
        // that room, which is where the frames that follow will look for them.
        var silent = 0
        for (index in 1..14) {
            silent = Mp3Header.with(header, index)
            if (Mp3Header.size(silent) - Mp3Header.soundStart(silent) >= have) break
        }
        val carrier = ByteArray(Mp3Header.size(silent))
        Mp3Header.bytes(silent).copyInto(carrier)
        gathered.copyInto(carrier, destinationOffset = carrier.size - have, startIndex = furthest - have, endIndex = furthest)
        return carrier
    }

    /**
     * The first frames of a song that begins in the middle of a stream, put right for
     * standing after another song. Null if the song begins as songs do.
     *
     * A recording taken from a broadcast, or cut out of another file by something that
     * cut blindly, opens with frames whose sound begins before the file does. There are
     * no bytes to give them: what they reach for was never in the file. At the start of
     * a file a player knows that and plays nothing for them. After another song it does
     * not, and would play that song's last bytes as if they were theirs, as a burst of
     * noise. So each such frame is made silent, which is all it ever was. It keeps its
     * length and the bytes of its own room, since the frames after it may begin their
     * sound there.
     *
     * @return the frames from the first up to where no frame can reach back past the
     *   start any more, each either silenced or as it was.
     */
    private fun opening(stretch: Mp3Stretch): List<ByteArray>? {
        val source = stretch.source
        val furthest = Mp3Header.furthestBack(source.header(0))
        val frames = ArrayList<ByteArray>()
        var room = 0
        var silenced = false
        var frame = 0
        while (frame < stretch.until && room < furthest) {
            val header = source.header(frame)
            val whole = ByteArray(source.layout.sizes[frame]).also { source.bytes.read(source.layout.offsets[frame], it, 0, it.size) }
            if (source.reachesBack(frame) > room) {
                // The same frame with nothing in the part that describes its sound, and
                // no check, which would no longer be right. Its room keeps its bytes,
                // set against the end, where the frames after it count back from.
                val own = whole.size - Mp3Header.soundStart(header)
                val silent = ByteArray(whole.size)
                Mp3Header.bytes(header or (1 shl 16)).copyInto(silent)
                whole.copyInto(silent, destinationOffset = silent.size - own, startIndex = whole.size - own, endIndex = whole.size)
                frames += silent
                silenced = true
            } else {
                frames += whole
            }
            room += source.soundRoom(frame)
            frame++
        }
        return if (silenced) frames else null
    }

    /**
     * The frame that describes a file whose frames have these [lengths]: how many there
     * are, how many bytes, and where each hundredth of the playing time begins.
     */
    private fun describing(first: Int, lengths: IntArray): ByteArray {
        val needed = 4 + Mp3Header.sideInfoSize(first) + DescriptionSize
        var header = 0
        for (index in 1..14) {
            header = Mp3Header.with(first, index)
            if (Mp3Header.size(header) >= needed) break
        }
        val frame = ByteArray(Mp3Header.size(header))
        Mp3Header.bytes(header).copyInto(frame)

        var bytes = frame.size.toLong()
        var steady = true
        for (length in lengths) {
            bytes += length
            // Frames of one bitrate differ by a byte at most. More than that and the bitrate varies.
            if (length - lengths[0] > 1 || lengths[0] - length > 1) steady = false
        }

        var at = 4 + Mp3Header.sideInfoSize(header)
        val word = if (steady) "Info" else "Xing"
        for (letter in word) frame[at++] = letter.code.toByte()
        at = put(frame, at, HasFrames or HasBytes or HasPlaces)
        at = put(frame, at, lengths.size)
        at = put(frame, at, bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())

        // Where each hundredth of the playing time begins, as a 256th of the way through the bytes.
        var passed = frame.size.toLong()
        var counted = 0
        for (hundredth in 0 until Places) {
            val target = (hundredth.toLong() * lengths.size / Places).toInt()
            while (counted < target) passed += lengths[counted++]
            frame[at++] = (passed * 256 / bytes).coerceAtMost(255).toByte()
        }
        return frame
    }

    private fun put(into: ByteArray, at: Int, value: Int): Int {
        into[at] = (value ushr 24).toByte()
        into[at + 1] = (value ushr 16).toByte()
        into[at + 2] = (value ushr 8).toByte()
        into[at + 3] = value.toByte()
        return at + 4
    }

    private fun headerOf(frame: ByteArray): Int =
        ((frame[0].toInt() and 0xFF) shl 24) or ((frame[1].toInt() and 0xFF) shl 16) or
            ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)

    /** The four bytes this frame opens with. */
    private fun Mp3Source.header(frame: Int): Int {
        val four = ByteArray(4)
        bytes.read(layout.offsets[frame], four, 0, 4)
        return headerOf(four)
    }

    /** How many bytes back, before its own start, this frame's sound begins. */
    private fun Mp3Source.reachesBack(frame: Int): Int {
        val header = header(frame)
        val two = ByteArray(2)
        bytes.read(layout.offsets[frame] + 4 + (if (Mp3Header.hasCheck(header)) 2 else 0), two, 0, 2)
        val first = two[0].toInt() and 0xFF
        // Nine bits of it in the first version of the format, eight in the later ones.
        return if (Mp3Header.version(header) == 3) (first shl 1) or ((two[1].toInt() and 0xFF) ushr 7) else first
    }

    /** How many bytes of this frame are room for sound. */
    private fun Mp3Source.soundRoom(frame: Int): Int = layout.sizes[frame] - Mp3Header.soundStart(header(frame))

    /** The word, a set of flags, two counts and a hundred places. */
    private const val DescriptionSize = 4 + 4 + 4 + 4 + 100
    private const val Places = 100
    private const val HasFrames = 1
    private const val HasBytes = 2
    private const val HasPlaces = 4
    private const val Chunk = 64 * 1024
}
