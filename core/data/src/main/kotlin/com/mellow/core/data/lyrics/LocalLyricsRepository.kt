package com.mellow.core.data.lyrics

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.mellow.core.data.LyricsRepository
import com.mellow.core.data.LyricsResult
import com.mellow.core.data.LyricsTiming
import com.mellow.core.data.NoLyrics
import com.mellow.core.model.Lyrics
import com.mellow.core.model.LyricsSource
import com.mellow.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

/**
 * Finds a song's words, in the order [LyricsRepository] describes, and keeps what it had
 * to go online for.
 *
 * It does as little as it can. Nothing happens until a song's words are asked for. The
 * answer for the song that was asked about last is held in memory, that one song and no
 * other, so asking again while it plays costs nothing. Whatever needs storage or the
 * network is done off the main thread, and one song is looked for at a time.
 *
 * Going online is the last resort and is the user's to allow. When it is allowed, at most
 * three questions are put to the service for one song: for exactly this song, for the
 * same song by its plain title and first artist, and a search whose answers are judged
 * by length. A song it has nothing for is remembered, and not asked about again for a
 * while unless the user asks.
 *
 * Words timed one by one are preferred to words timed line by line, when a record that
 * has them is this song to within two seconds and its word times hold up. The search is
 * what finds such a record when the exact answer has line times only, so it is made then
 * too, within the same three questions. A song kept with line times only is asked about
 * once more now and then (see [wordTimes]), with at most two questions.
 *
 * @param appVersion the app's version, which the lyrics service asks every request to carry.
 */
class LocalLyricsRepository(context: Context, appVersion: String) : LyricsRepository {

    private val context = context.applicationContext
    private val settings = this.context.getSharedPreferences("lyrics", Context.MODE_PRIVATE)
    private val store = LyricsStore(this.context)

    /** How far each song's words have been moved, by the song's key. Only the songs that were moved are in it. */
    private val timing = this.context.getSharedPreferences("lyrics-timing", Context.MODE_PRIVATE)
    private val beside = LyricsFileBeside(this.context)
    private val service = LrclibClient("Mellow/$appVersion ($ProjectPage)", settings)

    private val _online = MutableStateFlow(settings.getBoolean(KeyOnline, false))
    override val online: StateFlow<Boolean> = _online.asStateFlow()

    /** The song last asked about and what was found for it. One song, so that memory holds one set of words. */
    private var last: Pair<String, LyricsResult>? = null

    override fun setOnline(allowed: Boolean) {
        if (_online.value == allowed) return
        settings.edit().putBoolean(KeyOnline, allowed).apply()
        // What was answered under the old setting may not be the answer under the new one.
        // Forgotten before the new setting is made known: whoever is watching for it asks
        // again in that very moment, and must not be handed the old answer.
        last = null
        _online.value = allowed
    }

    /** When the service could not be reached for word times, it is not tried again for them before this, on the clock that only goes forwards. */
    private var quietUntil = 0L

    override suspend fun find(track: Track, durationMs: Long, again: Boolean): LyricsResult {
        val song = LyricsKey.of(track)
        val asked = question(track, song)
        if (!again) last?.let { if (it.first == asked) return it.second }

        // What is on the phone is read at once. Only asking the service waits its turn, so
        // a question still out for the last song does not hold up words that are right here.
        val result = withContext(Dispatchers.IO) { onPhone(track, song) } ?: online(track, song, durationMs, again)
        // A failure is worth trying again the next time it is asked. Everything else is an answer.
        val settled = result !is LyricsResult.Missing || result.why == NoLyrics.OnlineOff || result.why == NoLyrics.NotFound
        last = if (settled) asked to result else null
        return result
    }

    override suspend fun wordTimes(track: Track, durationMs: Long): Lyrics? {
        if (!_online.value) return null
        val song = LyricsKey.of(track)
        val asked = question(track, song)
        // Only for the words in hand, and only if they are the ones kept from an earlier
        // look online with a time for each line and no more.
        val shown = (last?.takeIf { it.first == asked }?.second as? LyricsResult.Found)?.lyrics ?: return null
        if (shown.source != LyricsSource.Online || !shown.synced || shown.hasWordTimes) return null
        if (SystemClock.elapsedRealtime() < quietUntil) return null
        val saved = withContext(Dispatchers.IO) { kept(song) } ?: return null
        if (saved.kind != LyricsStore.Words || saved.wordTimed) return null
        // Asked not long ago, and it had none. A date ahead of today is a clock that was moved, and counts for nothing.
        if (System.currentTimeMillis() - saved.askedAt in 0L until AskForWordsAfterMs) return null

        val title = track.title.takeUnless { it == NoTitle } ?: return null
        val artist = track.artist.takeUnless { it == NoArtist }
        val album = track.album.takeUnless { it == NoAlbum }
        val length = lengthOf(track, durationMs)
        val seconds = secondsOf(length)

        // First the record the words came from, by its number and nothing else: has it
        // been given word times since? Words kept before the number was are asked for by
        // the song's names, as they were the first time.
        val number = saved.record
        var answer: LrclibClient.Answer = when {
            // Never asked: these words came a moment ago, or before word times were kept
            // at all. Their own record is among what the search below brings back.
            saved.askedAt == 0L -> LrclibClient.Answer.NotFound
            number != null -> service.byId(number)
            artist != null -> service.get(title, artist, album, seconds.takeIf { it in 1..3_600 })
            else -> LrclibClient.Answer.NotFound
        }
        val first = (answer as? LrclibClient.Answer.Records)?.records?.firstOrNull()
        var words = first?.let { withContext(Dispatchers.Default) { wordTimed(it, length) } }
        // Then any other record of the same song that has them. Not for a song of no
        // known length: nothing a search brought back could be told to be the same recording.
        if (words == null && answer.isAnswer && seconds > 0) {
            answer = service.search(SongNames.plainTitle(title), artist?.let(SongNames::mainArtist))
            val others = (answer as? LrclibClient.Answer.Records)?.records
            words = others?.let {
                withContext(Dispatchers.Default) { wordTimedAmong(it, title, artist, seconds, length, sameWordsAs = lettersOf(shown)) }
            }
        }

        val found = words
        if (found == null) {
            if (answer.isAnswer) {
                // Asked, and it has none. That is noted, and stands for a month.
                withContext(Dispatchers.IO) { keep { store.markAsked(song) } }
            } else {
                // Not reached, so nothing is known. Not noted against the song; but the
                // service is not tried again for this at every song that comes along.
                quietUntil = SystemClock.elapsedRealtime() + QuietMs
            }
            return null
        }
        withContext(Dispatchers.IO) { keep { store.putWords(song, found.text, found.record.id, wordTimed = true, asked = true) } }
        // The answer in hand is replaced if it is still this song's: another may have been asked about meanwhile.
        if (last?.first == asked) last = asked to LyricsResult.Found(found.lyrics)
        return found.lyrics
    }

    /** What is being asked, as one name. The setting is part of it: "nothing, and not allowed to ask" is no answer once asking is allowed. */
    private fun question(track: Track, song: String): String = track.id + ":" + song + ":" + _online.value

    override suspend fun timingOf(track: Track, lyrics: Lyrics): LyricsTiming = withContext(Dispatchers.IO) {
        val song = LyricsKey.of(track)
        // Which words these are. From the service, that is the record they came from: the
        // same record given word times later is still the same timing, another record is not.
        val basis = when (lyrics.source) {
            LyricsSource.Online -> "online:" + (kept(song)?.record ?: 0L)
            LyricsSource.FileBeside -> "beside"
            LyricsSource.File -> "file"
        }
        // Kept as "how far@which words". A nudge made against other words than these is not theirs.
        val saved = timing.getString(song, null).orEmpty()
        val offset = if (saved.substringAfter('@', "") == basis) saved.substringBefore('@').toLongOrNull() ?: 0L else 0L
        LyricsTiming(offset, basis)
    }

    override fun setTiming(track: Track, basis: String, offsetMs: Long) {
        val song = LyricsKey.of(track)
        // A song put back on time is taken out again, so that the list holds only what was moved.
        val change = timing.edit()
        if (offsetMs == 0L) change.remove(song) else change.putString(song, "$offsetMs@$basis")
        change.apply()
    }

    override suspend fun deleteDownloaded(): Int {
        last = null
        return withContext(Dispatchers.IO) {
            try {
                store.clear()
            } catch (_: Exception) {
                0
            }
        }
    }

    /** The song's words from what is already on the phone, or null if they are not there. */
    private fun onPhone(track: Track, song: String): LyricsResult? {
        // The song's own file first, then a file of words beside it. What the user has put
        // there is the truth, and comes before anything that was fetched for the song.
        val inFile = try {
            context.contentResolver.openInputStream(Uri.parse(track.audioUri))?.use(EmbeddedLyrics::read)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            // A tag too big to hold. Nothing is read from it, and the app carries on.
            null
        }
        if (inFile != null) return LyricsResult.Found(inFile)

        val fromBeside = track.id.toLongOrNull()
            ?.let { beside.read(it) }
            ?.let { LrcParser.parse(LyricsDecoder.decode(it), LyricsSource.FileBeside) }
        if (fromBeside != null) return LyricsResult.Found(fromBeside)

        val saved = kept(song)
        return when (saved?.kind) {
            LyricsStore.Instrumental -> LyricsResult.Instrumental
            LyricsStore.Words -> {
                val lyrics = saved?.words?.let { LrcParser.parse(it, LyricsSource.Online) }
                // Kept, but not readable any more. It is let go, and the song looked for afresh.
                if (lyrics == null) keep { store.forget(song) }
                lyrics?.let { LyricsResult.Found(it) }
            }
            else -> null
        }
    }

    /**
     * What is kept for this song, or nothing if the store cannot be read. A store that is
     * full or damaged is no reason for a song's words not to be looked for.
     */
    private fun kept(song: String): LyricsStore.Saved? = try {
        store.get(song)
    } catch (_: Exception) {
        null
    }

    /** Writes to the store and lets a write that fails go: the words are still shown, only not remembered. */
    private inline fun keep(write: () -> Unit) {
        try {
            write()
        } catch (_: Exception) {
        }
    }

    /** The song's words from the lyrics service, if the user allows asking and it has them. */
    private suspend fun online(track: Track, song: String, durationMs: Long, again: Boolean): LyricsResult {
        if (!_online.value) return LyricsResult.Missing(NoLyrics.OnlineOff)

        // Asked not long ago, and it had nothing. It is not asked again so soon unless the user says to.
        if (!again) {
            val saved = withContext(Dispatchers.IO) { kept(song) }
            if (saved != null && saved.kind == LyricsStore.Miss && System.currentTimeMillis() - saved.savedAt < AskAgainAfterMs) {
                return LyricsResult.Missing(NoLyrics.NotFound)
            }
        }

        // A name the file did not give is a stand-in the library made up. It is never sent.
        val title = track.title.takeUnless { it == NoTitle } ?: return LyricsResult.Missing(NoLyrics.NotFound)
        val artist = track.artist.takeUnless { it == NoArtist }
        val album = track.album.takeUnless { it == NoAlbum }
        val length = lengthOf(track, durationMs)
        val seconds = secondsOf(length)
        // The service takes a length of between one second and an hour, and nothing outside that.
        val sent = seconds.takeIf { it in 1..3_600 }

        var answer: LrclibClient.Answer = LrclibClient.Answer.NotFound
        var record: LrclibClient.Record? = null
        // A song is searched for once. What that gave is kept by, in case it is wanted twice.
        var searchMade = false
        var searched: List<LrclibClient.Record>? = null

        // First for exactly this song, by the names the user sees.
        if (artist != null) {
            answer = service.get(title, artist, album, sent)
            record = (answer as? LrclibClient.Answer.Records)?.records?.firstOrNull { it.isUsable }

            // Then by its plain title and first artist, if those are any different.
            val plainTitle = SongNames.plainTitle(title)
            val mainArtist = SongNames.mainArtist(artist)
            if (record == null && answer.isAnswer && (plainTitle != title || mainArtist != artist)) {
                answer = service.get(plainTitle, mainArtist, null, sent)
                record = (answer as? LrclibClient.Answer.Records)?.records?.firstOrNull { it.isUsable }
            }
        }

        // Last a search, whose answers are only something like the song and have to be judged.
        if (record == null && answer.isAnswer) {
            answer = service.search(SongNames.plainTitle(title), artist?.let(SongNames::mainArtist))
            searchMade = true
            searched = (answer as? LrclibClient.Answer.Records)?.records
            record = searched?.let { best(it, title, artist, seconds) }
        }

        val found = record ?: return when (answer) {
            LrclibClient.Answer.Busy -> LyricsResult.Missing(NoLyrics.Busy)
            LrclibClient.Answer.Unreachable -> LyricsResult.Missing(NoLyrics.Unreachable)
            LrclibClient.Answer.Failed -> LyricsResult.Missing(NoLyrics.Failed)
            // It answered, and has nothing for this song. That is remembered.
            else -> {
                withContext(Dispatchers.IO) { keep { store.putMiss(song) } }
                LyricsResult.Missing(NoLyrics.NotFound)
            }
        }

        if (found.instrumental) {
            withContext(Dispatchers.IO) { keep { store.putInstrumental(song) } }
            return LyricsResult.Instrumental
        }

        // Words timed one by one, if this record has them and they hold up. If not, some
        // other record of the same song may. A search that was made to find the song has
        // the others in hand already. No further question is put now, with words waiting
        // to be shown: that one is asked once they are up, by wordTimes.
        var words = withContext(Dispatchers.Default) { wordTimed(found, length) }
        val others = searched
        if (words == null && others != null) {
            words = withContext(Dispatchers.Default) {
                val theirs = (found.synced ?: found.plain)?.let { LrcParser.parse(it, LyricsSource.Online) }?.let(::lettersOf)
                wordTimedAmong(others, title, artist, seconds, length, sameWordsAs = theirs)
            }
        }
        // Whether every record of the song has now been looked at for word times.
        val askedForWords = words != null || searchMade
        val wordByWord = words
        if (wordByWord != null) {
            // Kept as timed text with a time before each word: the line times and the plain words are both in it.
            withContext(Dispatchers.IO) {
                keep { store.putWords(song, wordByWord.text, wordByWord.record.id, wordTimed = true, asked = true) }
            }
            return LyricsResult.Found(wordByWord.lyrics)
        }

        // Timed words whose last line comes after the song has ended were timed for another
        // recording. The words are still right; the times are left off.
        val timed = found.synced?.let { LrcParser.parse(it, LyricsSource.Online) }?.takeIf { it.synced && inTime(it, length) }
        val text = if (timed != null) found.synced else found.plain ?: found.synced?.let(::withoutTimes)
        val lyrics = timed ?: text?.let { LrcParser.parse(it, LyricsSource.Online) }
        if (lyrics == null || text == null) {
            withContext(Dispatchers.IO) { keep { store.putMiss(song) } }
            return LyricsResult.Missing(NoLyrics.NotFound)
        }
        // Kept once: the timed text when there is one, since the plain words are in it.
        // With it, whether the service has now been asked for word times, so that it is not asked again tomorrow.
        withContext(Dispatchers.IO) {
            keep { store.putWords(song, text, found.id, wordTimed = lyrics.hasWordTimes, asked = askedForWords) }
        }
        return LyricsResult.Found(lyrics)
    }

    /**
     * A record's words with a time for each of them.
     *
     * @property text as they are kept: timed text with a time before each word.
     * @property lyrics as they are shown, which is [text] read back.
     */
    private class WordTimed(val record: LrclibClient.Record, val text: String, val lyrics: Lyrics)

    /**
     * The record's words timed one by one, or null if it has none that can be used: it
     * does not claim any, its Lyricsfile cannot be read, the times were made for another
     * recording, or too few lines came through the checks for the song to be followed
     * word by word. Not for the main thread: it reads a text of some tens of kilobytes.
     */
    private fun wordTimed(record: LrclibClient.Record, lengthMs: Long): WordTimed? {
        if (!record.wordTimed || record.instrumental) return null
        // Word times are only right for the recording they were made on. A record a few
        // seconds longer or shorter may have the same words, and not the same timing.
        if (lengthMs > 0L && record.seconds > 0.0 && abs(record.seconds - lengthMs / 1_000.0) > SameRecordingSeconds) return null
        val text = record.lyricsfile?.let(Lyricsfile::toLrc) ?: return null
        val lyrics = LrcParser.parse(text, LyricsSource.Online) ?: return null
        if (!lyrics.synced || !inTime(lyrics, lengthMs)) return null
        val sung = lyrics.lines.count { it.text.isNotEmpty() }
        val wordByWord = lyrics.lines.count { it.words != null }
        return if (wordByWord > 0 && wordByWord * 2 >= sung) WordTimed(record, text, lyrics) else null
    }

    /**
     * Among a search's answers, the nearest in length that is this song, is as long as it
     * to within two seconds, and has word times that hold up. Only the nearest few are
     * read: each is a text to work through.
     */
    private fun wordTimedAmong(
        records: List<LrclibClient.Record>,
        title: String,
        artist: String?,
        seconds: Int,
        lengthMs: Long,
        sameWordsAs: String?,
    ): WordTimed? {
        if (seconds <= 0) return null
        return fitting(records, title, artist, seconds)
            .filter { it.wordTimed && it.seconds > 0.0 && abs(it.seconds - seconds) <= SameRecordingSeconds }
            .sortedBy { abs(it.seconds - seconds) }
            .take(WordTimedTries)
            .firstNotNullOfOrNull { record ->
                // The same song under the same names can still be other words: written in
                // Latin letters, say, where the ones in hand are not. Those are not taken.
                wordTimed(record, lengthMs)?.takeIf { sameWordsAs == null || sameWords(sameWordsAs, lettersOf(it.lyrics)) }
            }
    }

    /** A song's words run together with nothing but their letters and figures: what two writings-down of the same words share. */
    private fun lettersOf(lyrics: Lyrics): String = buildString {
        for (line in lyrics.lines) for (letter in line.text) if (letter.isLetterOrDigit()) append(letter.lowercaseChar())
    }

    /** True if two sets of words open the same way, letter for letter, for a good stretch. */
    private fun sameWords(one: String, other: String): Boolean {
        val stretch = minOf(one.length, other.length, SameWordsStretch)
        return stretch > 0 && one.regionMatches(0, other, 0, stretch)
    }

    /** True unless the last line comes after the song has ended, which is timing made for another recording. */
    private fun inTime(lyrics: Lyrics, lengthMs: Long): Boolean =
        lengthMs == 0L || (lyrics.lines.lastOrNull()?.startMs ?: 0L) <= lengthMs + LateByMs

    /** How long the song is: as the player measured it, or failing that as the library has it. */
    private fun lengthOf(track: Track, durationMs: Long): Long = (if (durationMs > 0L) durationMs else track.durationMs).coerceAtLeast(0L)

    private fun secondsOf(lengthMs: Long): Int = ((lengthMs + 500L) / 1_000L).toInt()

    /**
     * The one of a search's answers that is this song, or null if none can be trusted to
     * be. Words before the say-so that there are none, since a version without singing is
     * as long as the one with; then words with their times; then the nearest in length.
     */
    private fun best(records: List<LrclibClient.Record>, title: String, artist: String?, seconds: Int): LrclibClient.Record? =
        fitting(records, title, artist, seconds).minWithOrNull(
            compareBy<LrclibClient.Record> { it.instrumental }
                .thenBy { it.synced == null }
                .thenBy { abs(it.seconds - seconds) },
        )

    /**
     * Those of a search's answers that are this song. A search matches on words, so its
     * answers include other songs and other recordings, and the wrong words are worse
     * than none. An answer is only taken if its title is this title, its artist is this
     * artist where the artist is known, and its length is this length where both are
     * known. With no artist to go by, answers that agree on all of that and still name
     * different artists cannot be told apart, and none is taken.
     */
    private fun fitting(records: List<LrclibClient.Record>, title: String, artist: String?, seconds: Int): List<LrclibClient.Record> {
        val wantedTitle = SongNames.folded(SongNames.plainTitle(title))
        val wantedArtist = artist?.let { SongNames.folded(SongNames.mainArtist(it)) }
        val slack = max(3.0, seconds * 0.02)
        val fitting = records.filter { record ->
            val theirArtist = SongNames.folded(record.artist)
            record.isUsable &&
                SongNames.folded(SongNames.plainTitle(record.title)) == wantedTitle &&
                (wantedArtist.isNullOrEmpty() || theirArtist.contains(wantedArtist) || (theirArtist.isNotEmpty() && wantedArtist.contains(theirArtist))) &&
                (seconds <= 0 || record.seconds <= 0.0 || abs(record.seconds - seconds) <= slack)
        }
        return if (artist == null && fitting.distinctBy { SongNames.folded(it.artist) }.size > 1) emptyList() else fitting
    }

    /** Timed text with its times left off, for when only the words can be trusted. */
    private fun withoutTimes(timed: String): String =
        LrcParser.parse(timed, LyricsSource.Online)?.lines.orEmpty().joinToString("\n") { it.text }

    /** A record is worth having if it has words, or says outright that the song has none. */
    private val LrclibClient.Record.isUsable: Boolean get() = instrumental || plain != null || synced != null

    /** True if the service was reached and answered the question, whatever the answer. A further question is then worth asking. */
    private val LrclibClient.Answer.isAnswer: Boolean
        get() = this is LrclibClient.Answer.Records || this is LrclibClient.Answer.NotFound

    private companion object {
        /** Where the app's project lives. The lyrics service asks to be told, so that it can reach whoever makes the app. */
        const val ProjectPage = "https://github.com/Chakibceran22/Mellow"

        const val KeyOnline = "online"

        /** How long a "nothing found" stands before the same song is asked about again by itself. */
        const val AskAgainAfterMs = 7L * 24 * 60 * 60 * 1000

        /** How far past the end of the song a timed line may fall and the timing still be believed. */
        const val LateByMs = 10_000L

        /** How long a "no word times" stands before a song kept with line times is asked about once more. */
        const val AskForWordsAfterMs = 30L * 24 * 60 * 60 * 1000

        /** After the service could not be reached for word times, how long before it is tried for them again. */
        const val QuietMs = 10L * 60 * 1000

        /** A record this near the song in length is the same recording, and its word times can be believed for it. */
        const val SameRecordingSeconds = 2.0

        /** How many letters two sets of words have to open with in common to count as the same words. */
        const val SameWordsStretch = 120

        /** How many of a search's word-timed records are read through before giving up on word times. */
        const val WordTimedTries = 3

        /** What the library calls a song, an artist and an album whose file names none. */
        const val NoTitle = "Untitled"
        const val NoArtist = "Unknown artist"
        const val NoAlbum = "Unknown album"
    }
}
