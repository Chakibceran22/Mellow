package com.mellow.core.data.lyrics

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * What Mellow keeps of the words it has fetched online, so that a song is asked about
 * once and its words are there afterwards with no connection.
 *
 * Only what came from online is kept. Words inside a song's file, or in a file beside it,
 * are read where they are each time: the file is the truth, and a copy here would only be
 * a second thing to go stale.
 *
 * It is kept small. One text for each song, the most closely timed one there is, since
 * the plain words can be had from it by leaving the times off; and that text packed, which
 * takes words to about a third of their size. Words timed one by one are kept in the same
 * text, a time written before each word, which makes it two to three times as long and
 * needs no second place to keep them. A look that found nothing is kept as well, as a
 * date and nothing more, so the same song is not asked about every time it plays.
 *
 * Beside the text a row says which record of the lyrics service it came from, whether it
 * times each word, and when the service was last asked for word times for the song: what
 * is needed to ask once more, now and then, about a song kept with line times only.
 *
 * A song is known here by what it is (see [LyricsKey]), not by the number the phone gives
 * it, which changes when the phone looks through its music again.
 *
 * Every function touches storage: call them off the main thread.
 */
internal class LyricsStore(context: Context) {

    /**
     * One song's row.
     *
     * @property words the lyrics text as it was fetched. Null unless [kind] is [Words].
     * @property savedAt when it was saved, in milliseconds since 1970.
     * @property record the lyrics service's number for the record [words] came from. Null
     *   for a row kept before that number was, and for a row that is not words.
     * @property wordTimed true when [words] times each word and not only each line.
     * @property askedAt when the service was last asked whether it has word times for the
     *   song, in milliseconds since 1970. 0 when it never was.
     */
    class Saved(
        val kind: Int,
        val words: String?,
        val savedAt: Long,
        val record: Long?,
        val wordTimed: Boolean,
        val askedAt: Long,
    )

    private val database = LyricsDatabase(context.applicationContext)

    /** True once misses too old to matter have been cleared out, which is done the first time anything is read. */
    private var pruned = false

    fun get(song: String): Saved? {
        val db = database.readableDatabase
        if (!pruned) {
            pruned = true
            database.writableDatabase.delete(Table, "kind = $Miss AND saved_at < ?", arrayOf((now() - MissKeptMs).toString()))
        }
        val asked = "SELECT kind, words, saved_at, record, word_times, asked_at FROM $Table WHERE song = ?"
        return db.rawQuery(asked, arrayOf(song)).use { row ->
            if (!row.moveToFirst()) return null
            val packed = if (row.isNull(1)) null else row.getBlob(1)
            Saved(
                kind = row.getInt(0),
                words = packed?.let(::unpack),
                savedAt = row.getLong(2),
                record = if (row.isNull(3)) null else row.getLong(3),
                wordTimed = row.getInt(4) != 0,
                askedAt = row.getLong(5),
            )
        }
    }

    /**
     * Keeps the words fetched for a song, in place of whatever was kept for it before.
     *
     * @param record the service's number for the record they came from, if it gave one.
     * @param wordTimed whether [words] times each word.
     * @param asked whether the service has just been asked for word times for this song,
     *   so that it is not asked again for a while.
     */
    fun putWords(song: String, words: String, record: Long?, wordTimed: Boolean, asked: Boolean) =
        put(song, Words, pack(words), record, wordTimed, if (asked) now() else 0L)

    /** Keeps the fact that a song has no words. */
    fun putInstrumental(song: String) = put(song, Instrumental, null, null, false, 0L)

    /** Keeps the fact that nothing was found for a song today. */
    fun putMiss(song: String) = put(song, Miss, null, null, false, 0L)

    /** Notes that the service was asked today for word times for a song, and had none. What is kept for the song stays. */
    fun markAsked(song: String) {
        val today = ContentValues().apply { put("asked_at", now()) }
        database.writableDatabase.update(Table, today, "song = ?", arrayOf(song))
    }

    fun forget(song: String) {
        database.writableDatabase.delete(Table, "song = ?", arrayOf(song))
    }

    /**
     * Deletes everything.
     *
     * @return how many songs had words, or the fact that they have none, kept here.
     */
    fun clear(): Int {
        val db = database.writableDatabase
        val songs = db.rawQuery("SELECT COUNT(*) FROM $Table WHERE kind != $Miss", null).use { row ->
            if (row.moveToFirst()) row.getInt(0) else 0
        }
        db.delete(Table, null, null)
        return songs
    }

    private fun put(song: String, kind: Int, words: ByteArray?, record: Long?, wordTimed: Boolean, askedAt: Long) {
        database.writableDatabase.insertWithOnConflict(
            Table,
            null,
            ContentValues().apply {
                put("song", song)
                put("kind", kind)
                put("words", words)
                put("saved_at", now())
                if (record != null) put("record", record) else putNull("record")
                put("word_times", if (wordTimed) 1 else 0)
                put("asked_at", askedAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun now(): Long = System.currentTimeMillis()

    private fun pack(words: String): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(words.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    private fun unpack(packed: ByteArray): String? = try {
        InflaterInputStream(ByteArrayInputStream(packed)).use { it.readBytes() }.toString(Charsets.UTF_8)
    } catch (_: Exception) {
        // A row that cannot be read back is as good as no row. The song will be asked about again.
        null
    }

    /**
     * Version 1 kept the song, the kind, the text and the date. Version 2 adds, beside
     * them, the record's number, whether the text times each word, and when word times
     * were last asked for. Nothing that version 1 kept is touched: its rows gain the new
     * columns empty, which reads as "line times, never asked", and that is what they are.
     */
    private class LyricsDatabase(context: Context) : SQLiteOpenHelper(context, "lyrics.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE $Table (" +
                    "song TEXT PRIMARY KEY NOT NULL, " +
                    "kind INTEGER NOT NULL, " +
                    "words BLOB, " +
                    "saved_at INTEGER NOT NULL, " +
                    "record INTEGER, " +
                    "word_times INTEGER NOT NULL DEFAULT 0, " +
                    "asked_at INTEGER NOT NULL DEFAULT 0)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE $Table ADD COLUMN record INTEGER")
                db.execSQL("ALTER TABLE $Table ADD COLUMN word_times INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE $Table ADD COLUMN asked_at INTEGER NOT NULL DEFAULT 0")
            }
        }
    }

    companion object {
        /** Nothing was found for the song when it was last asked about. */
        const val Miss = 0

        /** The song's words are kept. */
        const val Words = 1

        /** The song is known to have no words. */
        const val Instrumental = 2

        private const val Table = "lyrics"

        /** A miss older than this says nothing any more: words may have been added since. */
        private const val MissKeptMs = 30L * 24 * 60 * 60 * 1000
    }
}
