package com.mellow.core.data.lyrics

import android.content.Context
import android.net.Uri
import com.mellow.core.data.LyricsRepository
import com.mellow.core.data.LyricsResult
import com.mellow.core.data.NoLyrics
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
 * same song by its plain title and first artist, and then a search whose answers are
 * judged by length. A song it has nothing for is remembered, and not asked about again
 * for a while unless the user asks.
 *
 * @param appVersion the app's version, which the lyrics service asks every request to carry.
 */
class LocalLyricsRepository(context: Context, appVersion: String) : LyricsRepository {

    private val context = context.applicationContext
    private val settings = this.context.getSharedPreferences("lyrics", Context.MODE_PRIVATE)
    private val store = LyricsStore(this.context)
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

    override suspend fun find(track: Track, durationMs: Long, again: Boolean): LyricsResult {
        val song = LyricsKey.of(track)
        // The setting is part of the question: "nothing, and not allowed to ask" is no answer once asking is allowed.
        val asked = track.id + ":" + song + ":" + _online.value
        if (!again) last?.let { if (it.first == asked) return it.second }

        // What is on the phone is read at once. Only asking the service waits its turn, so
        // a question still out for the last song does not hold up words that are right here.
        val result = withContext(Dispatchers.IO) { onPhone(track, song) } ?: online(track, song, durationMs, again)
        // A failure is worth trying again the next time it is asked. Everything else is an answer.
        val settled = result !is LyricsResult.Missing || result.why == NoLyrics.OnlineOff || result.why == NoLyrics.NotFound
        last = if (settled) asked to result else null
        return result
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
        val length = (if (durationMs > 0L) durationMs else track.durationMs).coerceAtLeast(0L)
        val seconds = ((length + 500L) / 1_000L).toInt()
        // The service takes a length of between one second and an hour, and nothing outside that.
        val sent = seconds.takeIf { it in 1..3_600 }

        var answer: LrclibClient.Answer = LrclibClient.Answer.NotFound
        var record: LrclibClient.Record? = null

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
            record = (answer as? LrclibClient.Answer.Records)?.records?.let { best(it, title, artist, seconds) }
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

        // Timed words whose last line comes after the song has ended were timed for another
        // recording. The words are still right; the times are left off.
        val timed = found.synced?.let { LrcParser.parse(it, LyricsSource.Online) }
            ?.takeIf { it.synced && (length == 0L || (it.lines.lastOrNull()?.startMs ?: 0L) <= length + LateByMs) }
        val words = if (timed != null) found.synced else found.plain ?: found.synced?.let(::withoutTimes)
        val lyrics = timed ?: words?.let { LrcParser.parse(it, LyricsSource.Online) }
        if (lyrics == null || words == null) {
            withContext(Dispatchers.IO) { keep { store.putMiss(song) } }
            return LyricsResult.Missing(NoLyrics.NotFound)
        }
        // Kept once: the timed text when there is one, since the plain words are in it.
        withContext(Dispatchers.IO) { keep { store.putWords(song, words) } }
        return LyricsResult.Found(lyrics)
    }

    /**
     * The one of a search's answers that is this song, or null if none can be trusted to
     * be. A search matches on words, so its answers include other songs and other
     * recordings, and the wrong words are worse than none. An answer is only taken if its
     * title is this title, its artist is this artist where the artist is known, and its
     * length is this length where both are known. With no artist to go by, answers that
     * agree on all of that and still name different artists cannot be told apart, and
     * none is taken.
     */
    private fun best(records: List<LrclibClient.Record>, title: String, artist: String?, seconds: Int): LrclibClient.Record? {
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
        if (artist == null && fitting.distinctBy { SongNames.folded(it.artist) }.size > 1) return null
        // Words before the say-so that there are none, since a version without singing is
        // as long as the one with; then words with their times; then the nearest in length.
        return fitting.minWithOrNull(
            compareBy<LrclibClient.Record> { it.instrumental }
                .thenBy { it.synced == null }
                .thenBy { abs(it.seconds - seconds) },
        )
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

        /** What the library calls a song, an artist and an album whose file names none. */
        const val NoTitle = "Untitled"
        const val NoArtist = "Unknown artist"
        const val NoAlbum = "Unknown album"
    }
}
