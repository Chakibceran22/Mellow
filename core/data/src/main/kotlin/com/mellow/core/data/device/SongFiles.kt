package com.mellow.core.data.device

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import com.mellow.core.data.device.tags.Mp3Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/**
 * Changes what a song's own file says about it (its title, artist, album and picture), so
 * that the change is the song's to Android and to every app, not something only Mellow
 * knows.
 *
 * These are the user's music files and there is one of each, so the order of work is
 * built around never being able to lose one:
 *
 *  1. The song is copied into Mellow's own storage. The song itself is not touched.
 *  2. A second copy is made there with the change in it ([Mp3Tag]).
 *  3. That copy is checked three ways: its tag reads back with everything else as it was,
 *     its sound is the same sound to the last byte, and Android's own reader opens it and
 *     finds the new names, the new picture and the same playing time.
 *  4. Only then is it written over the song, with a note left on disk first saying a write
 *     is under way. Android refuses this step unless the user has just allowed it.
 *  5. The song is read back and compared with the copy. If it differs in any way, the
 *     first copy is written back, so the song is as it was.
 *  6. The note and the copies are removed.
 *
 * If the app is killed in the middle of step 4, the note and both copies are still there
 * the next time it runs: [unfinished] lists such songs and [finish] completes them.
 *
 * A change is for good. Once a write has gone through, nothing of what the song said
 * before is kept anywhere: the copies of step 1 and 2 exist only while the write is under
 * way. Whoever asks for a change is told so before it is made.
 *
 * One song at a time. Every function suspends and does its work off the main thread.
 */
internal class SongFiles(context: Context) {

    enum class Outcome {
        /** The song now holds what was asked. */
        Written,

        /** Android would not let the file be written: the user has not allowed it. Nothing was changed. */
        NotAllowed,

        /** The song could not be opened: it is no longer on the phone, most likely. */
        CannotRead,

        /** Not a kind of file, or not a tag, that is handled here. Nothing was changed. */
        NotSupported,

        /** Something went wrong. The song was left, or put back, as it was. */
        Failed,
    }

    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    private val work = File(this.context.filesDir, "song-writes")
    private val oneAtATime = Mutex()

    init {
        // Earlier versions put aside what a song said before it was first changed, so
        // that it could be returned. Nothing is kept now, and what was kept is removed.
        val kept = File(this.context.filesDir, "song-originals")
        thread(name = "mellow-song-originals", isDaemon = true) { kept.deleteRecursively() }
    }

    /** Makes [changes] inside this song. They cannot be taken back out. */
    suspend fun write(trackId: Long, changes: Mp3Tag.Changes): Outcome = change(trackId) { current, next ->
        Mp3Tag.writeWithChanges(current, next, changes)
        if (!Mp3Tag.check(current, next, changes)) throw IOException("the copy did not come out as it should")
        if (!readsAsTheSameSong(next, like = current, changes)) throw IOException("Android could not read the copy")
    }

    /**
     * Puts other sound in this song. [build] is handed a copy of the song as it is and
     * writes the song as it should be, throwing if it cannot or if what it wrote does not
     * check out. That then goes over the song by the same steps as any other change, and
     * like any other it cannot be taken back.
     */
    suspend fun rewrite(trackId: Long, build: (current: File, next: File) -> Unit): Outcome = change(trackId, build)

    /**
     * The picture inside this song's file, as it is stored there, or null if it has none
     * or the file cannot be read. Only reads: the file is opened as any player opens it.
     */
    suspend fun picture(trackId: Long): ByteArray? = withContext(Dispatchers.IO) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, address(trackId))
            reader.embeddedPicture
        } catch (_: RuntimeException) {
            null
        } finally {
            try {
                reader.release()
            } catch (_: Exception) {
            }
        }
    }

    /** Songs a write to which was cut short, by the app being killed. They may not be whole until [finish] is run. */
    fun unfinished(): List<Long> =
        work.listFiles { file -> file.name.endsWith(JournalSuffix) }
            ?.mapNotNull { it.name.removeSuffix(JournalSuffix).toLongOrNull() }
            .orEmpty()

    /** Completes a write that was cut short, or failing that puts the song back as it was. */
    suspend fun finish(trackId: Long): Outcome = oneAtATime.withLock {
        withContext(Dispatchers.IO) { finishLocked(trackId) }
    }

    /**
     * Steps 1 to 6 of the class comment. [build] is step 2 and 3: it is given the copy of
     * the song as it is and writes the copy as it should be, throwing if that cannot be
     * done or the result does not check out.
     */
    private suspend fun change(trackId: Long, build: (current: File, next: File) -> Unit): Outcome = oneAtATime.withLock {
        withContext(Dispatchers.IO) {
            work.mkdirs()
            // Copies left by a write that died before it reached its song. Nothing else is
            // being written while this runs, so any copy with no journal standing for it
            // mends nothing, and each one is a whole song's worth of room.
            work.listFiles()?.forEach { left ->
                val journalOfIt = File(work, left.name.substringBefore('.') + JournalSuffix)
                if (!left.name.endsWith(JournalSuffix) && !journalOfIt.exists()) left.delete()
            }
            // A write to this song that was cut short comes first: it may not be whole.
            if (journal(trackId).exists()) {
                val settled = finishLocked(trackId)
                if (settled != Outcome.Written) return@withContext settled
            }
            val song = address(trackId)
            val current = File(work, "$trackId$CurrentSuffix")
            val next = File(work, "$trackId$NextSuffix")
            try {
                if (!copyIn(song, current)) return@withContext Outcome.CannotRead
                try {
                    build(current, next)
                } catch (_: Mp3Tag.Unsupported) {
                    return@withContext Outcome.NotSupported
                }
                replace(trackId, song, with = next, fallback = current)
            } catch (_: IOException) {
                Outcome.Failed
            } finally {
                // While a journal stands, the copies are what the song can be mended from.
                if (!journal(trackId).exists()) {
                    current.delete()
                    next.delete()
                }
            }
        }
    }

    /** Steps 4 and 5: writes [with] over the song and makes sure it arrived, or returns the song to [fallback]. */
    private fun replace(trackId: Long, song: Uri, with: File, fallback: File): Outcome {
        val print = print(with)
        // From here until the journal is deleted the song may be half written. The
        // journal says so, and names what it should end up as and which file it is.
        writeWhole(journal(trackId), "${with.length()}\n$print\n${pathOf(song).orEmpty()}\n".toByteArray())
        try {
            send(with, song)
        } catch (_: SecurityException) {
            // Refused before a byte was written. The song is as it was.
            journal(trackId).delete()
            return Outcome.NotAllowed
        } catch (_: IOException) {
            return giveBack(trackId, song, fallback)
        }
        val arrived = try {
            holds(song, with.length(), print)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!arrived) return giveBack(trackId, song, fallback)
        journal(trackId).delete()
        return Outcome.Written
    }

    /** The write did not take. Returns the song to how it was; if even that fails, the journal stays for [finish]. */
    private fun giveBack(trackId: Long, song: Uri, fallback: File): Outcome {
        try {
            send(fallback, song)
            if (holds(song, fallback.length(), print(fallback))) journal(trackId).delete()
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
        return Outcome.Failed
    }

    private fun finishLocked(trackId: Long): Outcome {
        val journal = journal(trackId)
        val next = File(work, "$trackId$NextSuffix")
        val current = File(work, "$trackId$CurrentSuffix")
        val song = address(trackId)
        fun tidy() {
            journal.delete()
            next.delete()
            current.delete()
        }
        return try {
            val lines = journal.readLines()
            val length = lines.getOrNull(0)?.toLongOrNull()
            val print = lines.getOrNull(1)
            // The number a song goes by is Android's, and can come to name a different
            // file if Android rebuilds its index while a write stands unfinished. The
            // copies belong to the file the journal names and to no other: written over
            // another song, they would replace it for good.
            val meant = lines.getOrNull(2)?.takeIf { it.isNotEmpty() }
            val named = pathOf(song)
            if (meant != null && named != null && meant != named) {
                tidy()
                return Outcome.CannotRead
            }
            // The write itself may have finished, and only the tidying up been lost.
            if (length != null && print != null && holds(song, length, print)) {
                tidy()
                return Outcome.Written
            }
            // Forward if the finished copy is intact, otherwise back to the original.
            val from = when {
                length != null && next.exists() && next.length() == length && print(next) == print -> next
                current.exists() -> current
                else -> null
            }
            if (from == null) {
                tidy()
                return Outcome.Failed
            }
            send(from, song)
            if (!holds(song, from.length(), print(from))) return Outcome.Failed
            tidy()
            Outcome.Written
        } catch (_: SecurityException) {
            Outcome.NotAllowed
        } catch (_: FileNotFoundException) {
            // The song has gone from the phone. There is nothing left to mend.
            tidy()
            Outcome.CannotRead
        } catch (_: IOException) {
            Outcome.Failed
        }
    }

    // ── Reading and writing files ───────────────────────────────────────────

    private fun address(trackId: Long): Uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, trackId)

    private fun journal(trackId: Long) = File(work, "$trackId$JournalSuffix")

    /** Where Android keeps this song's file, which is what tells one file from another. Null if it will not say. */
    private fun pathOf(song: Uri): String? = try {
        resolver.query(song, arrayOf(PathColumn), null, null, null)?.use { row ->
            // Kept on one line of the journal, so a path that would not fit on one is not kept.
            if (row.moveToFirst()) row.getString(0)?.takeIf { '\n' !in it } else null
        }
    } catch (_: RuntimeException) {
        null
    }

    /** Copies the song into [into]. False if it cannot be opened. */
    private fun copyIn(song: Uri, into: File): Boolean = try {
        val stream = resolver.openInputStream(song)
        if (stream == null) {
            false
        } else {
            stream.use { input -> FileOutputStream(into).use { out -> input.copyTo(out, Chunk) } }
            true
        }
    } catch (_: FileNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Writes [file] over the song, whole. Throws [SecurityException] before writing anything if Android does not allow it. */
    private fun send(file: File, song: Uri) {
        val descriptor = resolver.openFileDescriptor(song, "rwt") ?: throw IOException("the song could not be opened")
        descriptor.use { open ->
            FileOutputStream(open.fileDescriptor).use { out ->
                file.inputStream().use { it.copyTo(out, Chunk) }
                out.flush()
                try {
                    out.fd.sync()
                } catch (_: IOException) {
                    // Not every storage honours this. What matters is what reads back, and that is checked.
                }
            }
        }
    }

    /** Whether the song on the phone is, right now, exactly [length] bytes with this fingerprint. */
    private fun holds(song: Uri, length: Long, print: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        var read = 0L
        val stream = resolver.openInputStream(song) ?: throw FileNotFoundException()
        stream.use { input ->
            val buffer = ByteArray(Chunk)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                read += count
            }
        }
        return read == length && digest.digest().hex() == print
    }

    private fun print(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(Chunk)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().hex()
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    /** Writes a small file so that it is either all there or not there: to one side first, then moved into place. */
    private fun writeWhole(file: File, content: ByteArray) {
        val aside = File(file.parentFile, file.name + ".part")
        FileOutputStream(aside).use { out ->
            out.write(content)
            out.flush()
            out.fd.sync()
        }
        if (!aside.renameTo(file)) throw IOException("could not write ${file.name}")
    }

    /**
     * Asks Android's own reader, the one every player on the phone uses, what it makes of
     * [file]: it has to open it, give the same playing time as [like], and find in it
     * whatever [changes] were meant to put there, read the way Android reads them.
     */
    private fun readsAsTheSameSong(file: File, like: File, changes: Mp3Tag.Changes?): Boolean {
        val was = facts(like) ?: return false
        val now = facts(file) ?: return false
        if (changes != null) {
            if (changes.picture != null && (now.picture == null || !now.picture.contentEquals(changes.picture))) return false
            if (changes.title != null && now.title?.trim() != changes.title) return false
            if (changes.artist != null && now.artist?.trim() != changes.artist) return false
            if (changes.album != null && now.album?.trim() != changes.album) return false
        }
        if (was.durationMs == null || now.durationMs == null) return was.durationMs == now.durationMs
        return abs(was.durationMs - now.durationMs) <= max(DurationSlackMs, was.durationMs / 50)
    }

    private class Facts(val durationMs: Long?, val picture: ByteArray?, val title: String?, val artist: String?, val album: String?)

    /** What Android reads out of a file, or null if it cannot read the file at all. */
    private fun facts(file: File): Facts? {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.absolutePath)
            Facts(
                durationMs = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull(),
                picture = reader.embeddedPicture,
                title = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
            )
        } catch (_: RuntimeException) {
            null
        } finally {
            try {
                reader.release()
            } catch (_: Exception) {
            }
        }
    }

    private companion object {
        const val JournalSuffix = ".journal"
        const val PathColumn = "_data"
        const val CurrentSuffix = ".orig"
        const val NextSuffix = ".new"
        const val Chunk = 64 * 1024
        const val DurationSlackMs = 1_500L
    }
}
