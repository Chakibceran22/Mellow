package com.mellow.core.data.lyrics

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Reads a lyrics file lying beside a song: the same folder, the same name, ending in
 * `.lrc` where the song ends in `.mp3` or whatever it is.
 *
 * Mellow may read music, and no other kind of file. Whether a lyrics file counts depends
 * on the version of Android:
 *
 *  - Android 11 and later treat `.lrc` as subtitles, and let an app that may read audio
 *    read those too, provided the phone's own index knows the file. So it is asked for
 *    through that index.
 *  - Android 9 and earlier let the app open any file in shared storage, and Android 10
 *    does while the manifest asks for the older rules, which it does for this alone. There
 *    the file is opened where it lies.
 *
 * Both ways are tried, in that order, on every version: whichever the phone allows is the
 * one that answers, and finding nothing is not an error.
 */
internal class LyricsFileBeside(context: Context) {

    private val resolver: ContentResolver = context.applicationContext.contentResolver

    /** The bytes of the lyrics file beside this track's file, or null if there is none to be read. */
    fun read(trackId: Long): ByteArray? {
        val song = pathOf(trackId) ?: return null
        val dot = song.lastIndexOf('.')
        if (dot <= song.lastIndexOf('/')) return null
        val stem = song.substring(0, dot)
        for (ending in Endings) {
            val path = stem + ending
            fromIndex(path)?.let { return it }
            fromDisk(path)?.let { return it }
        }
        return null
    }

    /** Where the phone keeps this song's file. Null if it will not say, or the song has gone. */
    private fun pathOf(trackId: Long): String? = try {
        resolver.query(
            ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, trackId),
            arrayOf(PathColumn),
            null,
            null,
            null,
        )?.use { row -> if (row.moveToFirst()) row.getString(0) else null }
    } catch (_: RuntimeException) {
        null
    }

    private fun fromIndex(path: String): ByteArray? = try {
        val files = MediaStore.Files.getContentUri("external")
        val id = resolver.query(files, arrayOf(MediaStore.Files.FileColumns._ID), "$PathColumn = ?", arrayOf(path), null)
            ?.use { row -> if (row.moveToFirst()) row.getLong(0) else null }
        if (id == null) null else resolver.openInputStream(ContentUris.withAppendedId(files, id))?.use(::upToLimit)
    } catch (_: Exception) {
        null
    }

    private fun fromDisk(path: String): ByteArray? = try {
        val file = File(path)
        if (file.isFile && file.length() in 1..MaxBytes) file.inputStream().use(::upToLimit) else null
    } catch (_: Exception) {
        null
    }

    /** Everything the stream holds, or null if it holds more than any lyrics file would. */
    private fun upToLimit(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            out.write(buffer, 0, count)
            if (out.size() > MaxBytes) return null
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private companion object {
        const val PathColumn = "_data"

        /** Paths are compared letter for letter, so the two usual spellings are both asked for. */
        val Endings = listOf(".lrc", ".LRC")

        /** A song's words run to a few thousand bytes. Anything much past that is some other file. */
        const val MaxBytes = 1024L * 1024L
    }
}
