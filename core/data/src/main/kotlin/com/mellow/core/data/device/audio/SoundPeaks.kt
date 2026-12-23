package com.mellow.core.data.device.audio

import android.content.ContentUris
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import com.mellow.core.data.SoundShape
import com.mellow.core.data.Waveform
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/**
 * How loud a song is along its length, found by having the phone's own decoder play it
 * through with nobody listening and noting the loudest moment of each short stretch.
 *
 * That takes a few seconds for a song, so what is found is kept in the app's cache and a
 * song is only ever gone through once. The cache is the phone's to clear when it wants
 * the room, and nothing is lost by that but the few seconds.
 */
internal class SoundPeaks(context: Context) {

    private val context = context.applicationContext
    private val kept = File(this.context.cacheDir, "sound-peaks")

    /**
     * Works out the loudness of the song at [song] and hands it to [emit] as it comes:
     * several times while the song is being gone through, each time covering more of it,
     * and a last time with all of it.
     *
     * @param frames how many frames of sound the song has.
     * @param size how many bytes its file is, which tells this song from another that
     *   has since taken its number.
     */
    suspend fun of(song: Uri, frames: Int, shape: SoundShape, size: Long, emit: suspend (Waveform) -> Unit) {
        val count = frames * Waveform.PerFrame
        val file = File(kept, "${ContentUris.parseId(song)}-$size-$frames$Extension")
        val before = try {
            file.takeIf { it.length() == count.toLong() }?.readBytes()
        } catch (_: IOException) {
            null
        }
        if (before != null) {
            emit(Waveform(before, count, complete = true))
            return
        }

        val peaks = ByteArray(count)
        var told = SystemClock.elapsedRealtime()
        val whole = try {
            decode(song, shape, peaks) { known ->
                val now = SystemClock.elapsedRealtime()
                if (now - told >= TellEveryMs) {
                    told = now
                    emit(Waveform(peaks, known, complete = false))
                }
            }
        } catch (_: IOException) {
            false
        } catch (_: IllegalStateException) {
            // The decoder gave up. What it got through is still worth showing.
            false
        } catch (_: IllegalArgumentException) {
            false
        }
        if (whole) {
            try {
                kept.mkdirs()
                file.writeBytes(peaks)
            } catch (_: IOException) {
            }
        }
        emit(Waveform(peaks, count, complete = true))
    }

    /**
     * Plays the song through the decoder, filling [peaks].
     *
     * @return whether it got to the end.
     */
    private suspend fun decode(song: Uri, shape: SoundShape, peaks: ByteArray, progress: suspend (known: Int) -> Unit): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, song, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME) ?: return false)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var floats = false
            // Each value covers this many samples: a frame's worth, divided among its values.
            val stretch = shape.samplesPerFrame / Waveform.PerFrame
            val info = MediaCodec.BufferInfo()
            var fed = false
            while (true) {
                coroutineContext.ensureActive()
                if (!fed) {
                    val slot = decoder.dequeueInputBuffer(WaitUs)
                    if (slot >= 0) {
                        val buffer = decoder.getInputBuffer(slot) ?: return false
                        val read = extractor.readSampleData(buffer, 0)
                        if (read < 0) {
                            decoder.queueInputBuffer(slot, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            decoder.queueInputBuffer(slot, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val slot = decoder.dequeueOutputBuffer(info, WaitUs)
                if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val now = decoder.outputFormat
                    channels = now.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    rate = now.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    floats = now.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        now.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (slot >= 0) {
                    val buffer = decoder.getOutputBuffer(slot)
                    var known = -1
                    if (buffer != null && info.size > 0 && rate > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        // Where in the song this sound belongs is the decoder's to say, not counted here.
                        val first = info.presentationTimeUs * rate / 1_000_000L
                        known = measure(buffer.order(ByteOrder.nativeOrder()), first, channels, floats, stretch, peaks)
                    }
                    decoder.releaseOutputBuffer(slot, false)
                    if (known >= 0) progress(known)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
        } finally {
            try {
                codec?.stop()
            } catch (_: IllegalStateException) {
            }
            codec?.release()
            extractor.release()
        }
    }

    /**
     * Notes the loudest moment of each stretch of the sound in [buffer].
     *
     * @param first which sample of the song the buffer begins with.
     * @return how many of [peaks] are now worked out.
     */
    private fun measure(buffer: ByteBuffer, first: Long, channels: Int, floats: Boolean, stretch: Int, peaks: ByteArray): Int {
        var sample = first
        var at = (sample / stretch).toInt()
        var until = (at + 1L) * stretch
        var loudest = 0
        if (floats) {
            val sound = buffer.asFloatBuffer()
            val frames = sound.remaining() / channels
            for (frame in 0 until frames) {
                var level = 0f
                for (channel in 0 until channels) level = maxOf(level, abs(sound.get()))
                loudest = maxOf(loudest, (level * Full).toInt())
                if (++sample >= until) {
                    note(peaks, at, loudest)
                    loudest = 0
                    at++
                    until += stretch
                }
            }
        } else {
            val sound = buffer.asShortBuffer()
            val frames = sound.remaining() / channels
            for (frame in 0 until frames) {
                var level = 0
                for (channel in 0 until channels) level = maxOf(level, abs(sound.get().toInt()))
                loudest = maxOf(loudest, level)
                if (++sample >= until) {
                    note(peaks, at, loudest)
                    loudest = 0
                    at++
                    until += stretch
                }
            }
        }
        // The stretch the buffer ended in the middle of: what there is of it so far.
        note(peaks, at, loudest)
        return at.coerceIn(0, peaks.size)
    }

    private fun note(peaks: ByteArray, at: Int, loudest: Int) {
        if (at !in peaks.indices) return
        val level = (loudest.coerceAtMost(Full) * 255 / Full)
        if (level > (peaks[at].toInt() and 0xFF)) peaks[at] = level.toByte()
    }

    private companion object {
        const val Extension = ".peaks"

        /** As loud as sixteen bits go. */
        const val Full = 32_767

        const val WaitUs = 10_000L
        const val TellEveryMs = 200L
    }
}
