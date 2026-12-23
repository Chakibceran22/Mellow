package com.mellow.core.data.device.audio

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.mellow.core.data.EditableSong
import com.mellow.core.data.OpenedSong
import com.mellow.core.data.RenderedSound
import com.mellow.core.data.SoundEdit
import com.mellow.core.data.SoundSaved
import com.mellow.core.data.Waveform
import com.mellow.core.data.device.SongFiles
import com.mellow.core.data.device.tags.Mp3Tag
import com.mellow.core.data.millisOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The sound of the songs on the phone, opened to be cut and joined: where [Mp3Layout] and
 * [Mp3Cutter], which know only bytes, meet the phone's files.
 *
 * A song is read where it lies and never changed by being looked at. What is made from it
 * goes first to a file in the app's own storage. From there it becomes a new song on the
 * phone, or goes over the song it came from by the same careful steps as any other change
 * to a song's file ([SongFiles]).
 */
internal class SongSound(context: Context, private val files: SongFiles) {

    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    private val work = File(this.context.cacheDir, "sound-edits")
    private val peaks = SoundPeaks(this.context)
    private val made = AtomicInteger()

    /** Whether what an earlier run of the app left in [work] has been cleared away yet. */
    private val cleared = AtomicBoolean()

    /** Adding a file to the phone's music without being given the run of its storage came with Android 10. */
    val canEdit: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    suspend fun open(trackId: String): OpenedSong = withContext(Dispatchers.IO) {
        val id = trackId.toLongOrNull() ?: return@withContext OpenedSong.CannotRead
        try {
            opened(id).use { song ->
                val layout = song.source?.layout ?: return@withContext OpenedSong.NotSupported
                OpenedSong.Ready(EditableSong(trackId, layout.frames, layout.shape))
            }
        } catch (_: IOException) {
            OpenedSong.CannotRead
        } catch (_: SecurityException) {
            OpenedSong.CannotRead
        }
    }

    fun waveform(trackId: String): Flow<Waveform> = flow {
        val id = trackId.toLongOrNull() ?: return@flow
        val song = (open(trackId) as? OpenedSong.Ready)?.song ?: return@flow
        peaks.of(address(id), song.frames, song.shape, sizeOf(id)) { emit(it) }
    }.flowOn(Dispatchers.Default)

    /**
     * Once in each run of the app, before anything is written to [work]: removes whatever
     * is in it. Files are numbered from one again each time the app starts, so what a
     * run that was killed left behind would never be reached by the tidying that goes by
     * number, and each such file is as large as a song.
     */
    private fun clearLeftovers() {
        if (cleared.compareAndSet(false, true)) work.listFiles()?.forEach { it.delete() }
    }

    /**
     * Removes every file [render] has made up to now. For when nobody is listening to
     * them any more: they are as large as the songs they were made from.
     */
    suspend fun forgetRendered() {
        // One that is being made at this moment has a later number, and is left.
        val upTo = made.get()
        withContext(Dispatchers.IO) {
            work.listFiles { file -> file.name.startsWith(Preview) }?.forEach { old ->
                val number = old.name.removePrefix(Preview).removeSuffix(Extension).toIntOrNull()
                if (number == null || number <= upTo) old.delete()
            }
        }
    }

    suspend fun render(edit: SoundEdit): RenderedSound? = withContext(Dispatchers.IO) {
        clearLeftovers()
        work.mkdirs()
        val number = made.incrementAndGet()
        // The one before may still be playing. Those before that are nobody's.
        work.listFiles { file -> file.name.startsWith(Preview) }?.forEach { old ->
            val age = old.name.removePrefix(Preview).removeSuffix(Extension).toIntOrNull()
            if (age == null || age < number - 1) old.delete()
        }
        val file = File(work, "$Preview$number$Extension")
        try {
            val plan = write(edit, tagFrom = null, current = null, into = file) ?: return@withContext null
            RenderedSound(file, plan.frames, plan.silences)
        } catch (_: IOException) {
            file.delete()
            null
        } catch (_: SecurityException) {
            file.delete()
            null
        }
    }

    /**
     * @param artist the artist and [album] the song it was made from goes by, for the one
     *   case where its tag cannot be carried over and a new one is written.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    suspend fun saveAsNew(edit: SoundEdit, basedOn: String, title: String, artist: String?, album: String?): SoundSaved =
        withContext(Dispatchers.IO) {
            val origin = basedOn.toLongOrNull() ?: return@withContext SoundSaved.Failed
            clearLeftovers()
            work.mkdirs()
            val number = made.incrementAndGet()
            val sound = File(work, "new-$number$Extension")
            val named = File(work, "new-$number-named$Extension")
            var listed: Uri? = null
            try {
                write(edit, tagFrom = origin, current = null, into = sound) ?: return@withContext SoundSaved.Failed
                // Called what the user called it, inside the file too: the phone lists a
                // song by what its tag says, not by its file's name.
                val whole = try {
                    Mp3Tag.writeWithChanges(sound, named, Mp3Tag.Changes(title = title))
                    named
                } catch (_: Mp3Tag.Unsupported) {
                    // A tag of a kind that cannot be changed here would go on saying the
                    // old name. The song is written again without it and given a new one.
                    write(edit, tagFrom = null, current = null, into = sound) ?: return@withContext SoundSaved.Failed
                    tagged(sound, named, title, artist, album, origin)
                }

                val place = placeOf(origin)
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(title))
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, place.folder)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val song = resolver.insert(MediaStore.Audio.Media.getContentUri(place.volume), values)
                    ?: return@withContext SoundSaved.Failed
                listed = song
                val out = resolver.openOutputStream(song, "w") ?: throw IOException("the new song could not be opened")
                out.use { stream -> whole.inputStream().use { it.copyTo(stream, Chunk) } }
                // Until this is done the phone shows the file to nobody else.
                resolver.update(song, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                listed = null
                SoundSaved.Done(ContentUris.parseId(song).toString())
            } catch (_: IOException) {
                SoundSaved.Failed
            } catch (_: SecurityException) {
                SoundSaved.NotAllowed
            } catch (_: RuntimeException) {
                // The phone's index refuses in more ways than it documents: a name it will
                // not have in this folder, too many files of one name. None is worth dying of.
                SoundSaved.Failed
            } finally {
                // Half a song is not left on the phone.
                listed?.let { half ->
                    try {
                        resolver.delete(half, null, null)
                    } catch (_: RuntimeException) {
                    }
                }
                sound.delete()
                named.delete()
            }
        }

    /**
     * Gives [sound], which has no tag, a new one: the title, and what can be had of the
     * song it was made from. Its picture too if that is of a kind a tag written here can
     * hold. Returns the file to use, which is [sound] itself if even this cannot be done:
     * the song then goes by its file's name, which is the title as well.
     */
    private suspend fun tagged(sound: File, named: File, title: String, artist: String?, album: String?, origin: Long): File {
        val picture = files.picture(origin)
        for (cover in listOf(picture, null).distinct()) {
            try {
                Mp3Tag.writeWithChanges(sound, named, Mp3Tag.Changes(title, artist, album, cover))
                return named
            } catch (_: Mp3Tag.Unsupported) {
                // Without the picture, then.
            }
        }
        return sound
    }

    suspend fun replace(trackId: String, edit: SoundEdit): SoundSaved {
        val id = trackId.toLongOrNull() ?: return SoundSaved.Failed
        val outcome = files.rewrite(id) { current, next ->
            val plan = try {
                write(edit, tagFrom = id, current = id to current, into = next)
            } catch (_: SecurityException) {
                null
            } ?: throw IOException("a song in the edit could not be read")
            // Read back as any player would read it, before it goes anywhere near the song.
            val layout = FileInputStream(next).use { input -> Mp3Layout.read(FileBytes(input.channel)) }
            if (layout == null || layout.frames != plan.frames) throw IOException("the copy did not come out as it should")
        }
        return when (outcome) {
            SongFiles.Outcome.Written -> SoundSaved.Done(trackId)
            SongFiles.Outcome.NotAllowed -> SoundSaved.NotAllowed
            else -> SoundSaved.Failed
        }
    }

    /**
     * Writes [edit] into [into].
     *
     * @param tagFrom the song whose tags the file is to carry: the one at its front, and
     *   whatever it has after its sound, which is where the other kinds of tag are kept.
     *   All of it goes across, understood here or not: it is the user's, and a song that
     *   was only cut should not come back without the lyrics or the loudness figures
     *   some other program put in it. Null for none.
     * @param current a song of the edit that is to be read from this file and not from
     *   the phone: a copy of it, taken because the song itself is about to be written over.
     * @return what was written, or null if a song in the edit is not an MP3 that can be followed.
     */
    private fun write(edit: SoundEdit, tagFrom: Long?, current: Pair<Long, File>?, into: File): Mp3Cutter.Plan? {
        val open = HashMap<Long, Opened>()
        try {
            fun song(id: Long): Opened = open.getOrPut(id) {
                if (current != null && current.first == id) opened(current.second) else opened(id)
            }
            val stretches = ArrayList<Mp3Stretch>(edit.parts.size)
            for (part in edit.parts) {
                val id = part.trackId.toLongOrNull() ?: return null
                val source = song(id).source ?: return null
                if (part.from < 0 || part.until > source.layout.frames) return null
                stretches += Mp3Stretch(source, part.from, part.until)
            }
            if (stretches.isEmpty()) return null
            // Sound of two shapes in one file plays wrong from the join on, where it plays at all.
            val shape = stretches.first().source.layout.shape
            if (stretches.any { it.source.layout.shape != shape }) return null

            val plan = Mp3Cutter.plan(stretches)
            val tags = if (tagFrom == null) null else song(tagFrom).takeIf { it.source != null }
            val layout = tags?.source?.layout
            FileOutputStream(into).buffered(Chunk).use { out ->
                if (tags != null && layout != null && layout.tagEnd > 0) {
                    if (layout.tagEnd <= InMemory) {
                        val front = ByteArray(layout.tagEnd.toInt()).also { tags.bytes.read(0, it, 0, it.size) }
                        // It is the tag of a song of another length now.
                        out.write(Id3Length.set(front, shape.millisOf(plan.frames)))
                    } else {
                        // Too large to take up and look into. It goes across as it is.
                        copy(tags.bytes, 0, layout.tagEnd, out)
                    }
                }
                Mp3Cutter.write(plan, NoTag, null, out)
                if (tags != null && layout != null) copy(tags.bytes, layout.soundEnd, tags.bytes.size, out)
            }
            return plan
        } finally {
            open.values.forEach(Opened::close)
        }
    }

    private fun copy(from: Bytes, start: Long, end: Long, out: OutputStream) {
        val buffer = ByteArray(Chunk)
        var at = start
        while (at < end) {
            val count = minOf(buffer.size.toLong(), end - at).toInt()
            from.read(at, buffer, 0, count)
            out.write(buffer, 0, count)
            at += count
        }
    }

    // ── The phone's files ───────────────────────────────────────────────────

    /** A song held open for reading. */
    private class Opened(private val held: AutoCloseable, private val input: FileInputStream) : AutoCloseable {
        val bytes: Bytes = FileBytes(input.channel)

        /** Where everything is in it, or null if it is not an MP3 that can be followed. */
        val source: Mp3Source? by lazy { Mp3Layout.read(bytes)?.let { Mp3Source(bytes, it) } }

        override fun close() {
            try {
                input.close()
            } catch (_: IOException) {
            }
            try {
                held.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun opened(id: Long): Opened {
        val descriptor: ParcelFileDescriptor = resolver.openFileDescriptor(address(id), "r") ?: throw FileNotFoundException()
        return Opened(descriptor, FileInputStream(descriptor.fileDescriptor))
    }

    private fun opened(file: File): Opened = FileInputStream(file).let { Opened(it, it) }

    private fun address(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

    private fun sizeOf(id: Long): Long = try {
        resolver.openFileDescriptor(address(id), "r")?.use { it.statSize } ?: 0L
    } catch (_: IOException) {
        0L
    } catch (_: SecurityException) {
        0L
    }

    /** Where on the phone a new song goes. */
    private class Place(val volume: String, val folder: String)

    /**
     * Beside the song it was made from, if that song is in one of the folders Android
     * keeps for sound. It lets an app add sound to no other, so a song made from one in
     * Downloads, say, goes to a folder of Mellow's own in Music.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun placeOf(origin: Long): Place {
        var volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        var folder: String? = null
        try {
            resolver.query(
                address(origin),
                arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                null,
                null,
                null,
            )?.use { row ->
                if (row.moveToFirst()) {
                    row.getString(0)?.takeIf { it.isNotEmpty() }?.let { volume = it }
                    folder = row.getString(1)
                }
            }
        } catch (_: RuntimeException) {
        }
        val beside = folder?.takeIf { it.substringBefore('/') in SoundFolders }
        return Place(volume, beside ?: OwnFolder)
    }

    /** A file name for a song called [title]: the title, without what a file name may not hold. */
    private fun fileName(title: String): String {
        val clean = title.filter { it !in "\\/:*?\"<>|" && it.code >= 0x20 }.trim().trim('.').take(MaxName)
        return (clean.ifEmpty { "Song" }) + Extension
    }

    private companion object {
        const val Preview = "preview-"
        const val Extension = ".mp3"
        const val Chunk = 64 * 1024
        const val MaxName = 120

        /** A front tag up to this size is taken up whole, to have its length put right. A larger one is copied as it is. */
        const val InMemory = 16L * 1024 * 1024
        val NoTag = ByteArray(0)

        /** The folders at the top of the phone's storage that Android lets sound be added to. */
        val SoundFolders = setOf("Music", "Podcasts", "Ringtones", "Alarms", "Notifications", "Audiobooks")
        const val OwnFolder = "Music/Mellow/"
    }
}
