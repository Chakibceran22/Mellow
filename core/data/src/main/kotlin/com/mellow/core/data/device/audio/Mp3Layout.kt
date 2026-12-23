package com.mellow.core.data.device.audio

import com.mellow.core.data.SoundShape
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Bytes that can be read from any place in them: a file, or an array when it is a test. */
internal interface Bytes {
    val size: Long

    /** Fills [into] from [offset] with the [length] bytes that begin at [position]. Throws if they are not all there. */
    @Throws(IOException::class)
    fun read(position: Long, into: ByteArray, offset: Int, length: Int)
}

internal class ArrayBytes(private val array: ByteArray) : Bytes {
    override val size: Long get() = array.size.toLong()

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int) {
        if (position < 0 || position + length > array.size) throw EOFException()
        System.arraycopy(array, position.toInt(), into, offset, length)
    }
}

internal class FileBytes(private val channel: FileChannel) : Bytes {
    override val size: Long = channel.size()

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int) {
        val buffer = ByteBuffer.wrap(into, offset, length)
        var at = position
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, at)
            if (count < 0) throw EOFException()
            at += count
        }
    }
}

/**
 * The four bytes every frame of MP3 sound opens with, read as one number. They say what
 * kind of frame it is, and from that how long it is and where its sound begins.
 */
internal object Mp3Header {

    /** A frame of the third layer (which is what "MP3" means) of a kind that has a known length. */
    fun isFrame(header: Int): Boolean =
        (header ushr 21) == 0x7FF && version(header) != 1 && ((header ushr 17) and 3) == 1 &&
            bitrateIndex(header) in 1..14 && ((header ushr 10) and 3) != 3

    /** 3 for MPEG 1, 2 for MPEG 2, 0 for what is called MPEG 2.5. */
    fun version(header: Int): Int = (header ushr 19) and 3

    fun hasCheck(header: Int): Boolean = ((header ushr 16) and 1) == 0

    fun bitrateIndex(header: Int): Int = (header ushr 12) and 15

    fun isMono(header: Int): Boolean = ((header ushr 6) and 3) == 3

    fun sampleRate(header: Int): Int {
        val base = SampleRates[(header ushr 10) and 3]
        return when (version(header)) {
            3 -> base
            2 -> base / 2
            else -> base / 4
        }
    }

    fun samplesPerFrame(header: Int): Int = if (version(header) == 3) 1152 else 576

    /** How many bytes the whole frame takes, header included. */
    fun size(header: Int): Int {
        val first = version(header) == 3
        val kilobits = (if (first) BitratesFirst else BitratesLater)[bitrateIndex(header)]
        val padding = (header ushr 9) and 1
        return (if (first) 144_000 else 72_000) * kilobits / sampleRate(header) + padding
    }

    /** How many bytes after the header (and its check) describe the sound that follows, before the sound itself. */
    fun sideInfoSize(header: Int): Int = if (version(header) == 3) {
        if (isMono(header)) 17 else 32
    } else {
        if (isMono(header)) 9 else 17
    }

    /** Where in the frame its sound begins. */
    fun soundStart(header: Int): Int = 4 + (if (hasCheck(header)) 2 else 0) + sideInfoSize(header)

    /**
     * How far back a frame may reach for its sound. A frame's sound need not begin inside
     * the frame: it may begin up to this many bytes back, in room that earlier frames
     * left unused.
     */
    fun furthestBack(header: Int): Int = if (version(header) == 3) 511 else 255

    /** Whether two frames can stand in the same stream: same version, same rate, both mono or neither. */
    fun sameStream(one: Int, other: Int): Boolean = (one and StreamMask) == (other and StreamMask) && isMono(one) == isMono(other)

    /** This header as it would be for a frame with no check, no padding, and another bitrate. */
    fun with(header: Int, bitrateIndex: Int): Int =
        (header or (1 shl 16)) and (1 shl 9).inv() and (15 shl 12).inv() or (bitrateIndex shl 12)

    fun bytes(header: Int): ByteArray =
        byteArrayOf((header ushr 24).toByte(), (header ushr 16).toByte(), (header ushr 8).toByte(), header.toByte())

    private val SampleRates = intArrayOf(44_100, 48_000, 32_000, 0)
    private val BitratesFirst = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BitratesLater = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

    /** The marker, the version, the layer and the sample rate. */
    private const val StreamMask = 0xFFFE0C00.toInt()
}

/**
 * Where everything is in an MP3 file: the tag at its front, each frame of sound, and the
 * old tag at its end.
 *
 * @property tagEnd where the front tag ends and the sound begins. Zero when there is no tag.
 * @property tail where the old tag at the end begins, or -1 if the file has none.
 * @property offsets where each frame of sound begins. The frame that only describes the
 *   file (its length, and where to find a given moment), if the file opens with one, is
 *   not among them: it holds no sound, and is written afresh for whatever is made.
 * @property sizes how long each frame is.
 */
internal class Mp3Layout private constructor(
    val tagEnd: Long,
    val tail: Long,
    val offsets: LongArray,
    val sizes: IntArray,
    val firstHeader: Int,
) {
    val frames: Int get() = offsets.size

    /** Where the last frame of sound ends. Whatever the file holds after that is not sound: tags of one kind or another. */
    val soundEnd: Long get() = offsets[offsets.size - 1] + sizes[sizes.size - 1]

    val shape: SoundShape = SoundShape(
        sampleRate = Mp3Header.sampleRate(firstHeader),
        samplesPerFrame = Mp3Header.samplesPerFrame(firstHeader),
        channels = if (Mp3Header.isMono(firstHeader)) 1 else 2,
    )

    companion object {

        /**
         * Follows the frames of [bytes] from the first to the last.
         *
         * @return null if this is not an MP3, or no run of frames could be found in it.
         */
        @Throws(IOException::class)
        fun read(bytes: Bytes): Mp3Layout? {
            val window = Window(bytes)
            val size = bytes.size

            // The tag at the front, or several, which some programs leave.
            var tagEnd = 0L
            val head = ByteArray(TagHeader)
            while (tagEnd + TagHeader <= size) {
                bytes.read(tagEnd, head, 0, TagHeader)
                if (head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) break
                var length = 0
                var sound = true
                for (at in 6..9) {
                    val part = head[at].toInt()
                    if (part and 0x80 != 0) sound = false
                    length = (length shl 7) or (part and 0x7F)
                }
                // Not a length a tag can have: these three letters were something else.
                if (!sound) break
                val footer = if (head[5].toInt() and 0x10 != 0) TagHeader else 0
                tagEnd += TagHeader + length + footer
            }
            if (tagEnd >= size) return null

            // The old tag at the end: the last 128 bytes, opening with the letters TAG.
            var end = size
            var tail = -1L
            if (size - tagEnd > OldTag) {
                val last = ByteArray(3)
                bytes.read(size - OldTag, last, 0, 3)
                if (last[0] == 'T'.code.toByte() && last[1] == 'A'.code.toByte() && last[2] == 'G'.code.toByte()) {
                    tail = size - OldTag
                    end = tail
                }
            }

            var at = firstFrame(window, tagEnd, minOf(end, tagEnd + SearchFor), end, like = null, inARow = 2)
            if (at < 0) return null
            val first = window.int(at)

            var offsets = LongArray(4096)
            var sizes = IntArray(4096)
            var count = 0
            while (at + 4 <= end) {
                val header = window.int(at)
                if (Mp3Header.isFrame(header) && Mp3Header.sameStream(first, header)) {
                    val length = Mp3Header.size(header)
                    // The last frame, cut short. What there is of it would only play as noise.
                    if (at + length > end) break
                    if (count == offsets.size) {
                        offsets = offsets.copyOf(count * 2)
                        sizes = sizes.copyOf(count * 2)
                    }
                    offsets[count] = at
                    sizes[count] = length
                    count++
                    at += length
                } else {
                    // Something that is not sound lies in the way. A player steps over it
                    // and picks the frames up again where they resume, and so does this,
                    // however much of it there is: to stop here would be to take the song
                    // for shorter than it is, and a song written back from that would
                    // have lost its end. Nothing more to find means this was the end, and
                    // what lay in the way was a tag that sits after the sound.
                    at = firstFrame(window, at + 1, end, end, like = first, inARow = 3)
                    if (at < 0) break
                }
            }
            if (count == 0) return null

            // The frame that describes the file, if it opens with one.
            var from = 0
            if (describesFile(bytes, offsets[0], sizes[0], first)) from = 1
            if (count - from <= 0) return null
            return Mp3Layout(
                tagEnd = tagEnd,
                tail = tail,
                offsets = offsets.copyOfRange(from, count),
                sizes = sizes.copyOfRange(from, count),
                firstHeader = window.int(offsets[from]),
            )
        }

        /**
         * The first place from [from] and before [until] where a run of [inARow] frames of
         * one stream begins. One header alone proves little: any four bytes may happen to
         * look like one, and the more there is to look through, the surer it is that some
         * do. A file that ends exactly where a frame ends is taken to end the run well.
         *
         * @param like a frame the run has to be of the same stream as, or null for any.
         */
        private fun firstFrame(window: Window, from: Long, until: Long, end: Long, like: Int?, inARow: Int): Long {
            var at = from
            while (at + 4 <= until) {
                val header = window.int(at)
                if (Mp3Header.isFrame(header) && (like == null || Mp3Header.sameStream(like, header)) &&
                    followed(window, at, header, end, inARow - 1)
                ) {
                    return at
                }
                at++
            }
            return -1
        }

        /** Whether the frame at [at] is followed by [more] frames of its own stream, or by the end of the file. */
        private fun followed(window: Window, at: Long, header: Int, end: Long, more: Int): Boolean {
            var next = at + Mp3Header.size(header)
            repeat(more) {
                if (next == end) return true
                if (next + 4 > end) return false
                val following = window.int(next)
                if (!Mp3Header.isFrame(following) || !Mp3Header.sameStream(header, following)) return false
                next += Mp3Header.size(following)
            }
            return next <= end
        }

        /** Whether this frame is the one encoders put first to describe the file, which holds no sound. */
        private fun describesFile(bytes: Bytes, offset: Long, size: Int, header: Int): Boolean {
            val frame = ByteArray(size)
            bytes.read(offset, frame, 0, size)
            val plain = 4 + Mp3Header.sideInfoSize(header)
            return marks(frame, plain, "Xing") || marks(frame, plain, "Info") ||
                marks(frame, plain + 2, "Xing") || marks(frame, plain + 2, "Info") || marks(frame, 4 + 32, "VBRI")
        }

        private fun marks(frame: ByteArray, at: Int, word: String): Boolean {
            if (at + word.length > frame.size) return false
            for (index in word.indices) if (frame[at + index] != word[index].code.toByte()) return false
            return true
        }

        private const val TagHeader = 10
        private const val OldTag = 128

        /** How far into a file the first frame is looked for. Past this it is not an MP3 worth the name. */
        private const val SearchFor = 512L * 1024
    }
}

/** Reads headers out of [bytes] a stretch at a time, so that following thousands of frames is not thousands of reads. */
private class Window(private val bytes: Bytes) {
    private val held = ByteArray(Size)
    private var start = -1L
    private var length = 0

    /** The four bytes at [position] as one number. They must lie within the file. */
    fun int(position: Long): Int {
        if (start < 0 || position < start || position + 4 > start + length) {
            start = position
            length = minOf(Size.toLong(), bytes.size - position).toInt()
            bytes.read(position, held, 0, length)
        }
        val at = (position - start).toInt()
        return ((held[at].toInt() and 0xFF) shl 24) or ((held[at + 1].toInt() and 0xFF) shl 16) or
            ((held[at + 2].toInt() and 0xFF) shl 8) or (held[at + 3].toInt() and 0xFF)
    }

    private companion object {
        const val Size = 64 * 1024
    }
}
