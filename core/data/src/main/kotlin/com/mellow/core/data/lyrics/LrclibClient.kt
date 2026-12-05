package com.mellow.core.data.lyrics

import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.random.Random

/**
 * Asks LRCLIB, a free and open lyrics database at lrclib.net, for a song's words.
 *
 * This is the one place in the app that goes out on the network, and it keeps to what the
 * service asks of the programs that use it:
 *
 *  - Every request says who is asking: the app's name, its version and a link to its
 *    project page, in the `User-Agent`. Nothing else about the phone or its user is sent.
 *  - One request at a time, with a short pause before the next.
 *  - When the service says to wait (`429` or `503` with `Retry-After`), no request is made
 *    until that long has passed, and a little longer. The wait is written down, so that
 *    closing the app and opening it again is not a way round it.
 *  - The status of an answer is looked at before its body, and the body is only read as
 *    JSON when it says it is JSON.
 *
 * What a request carries is what the service needs to find the song and nothing more: its
 * title, and where known its artist, album and length in seconds; or, for a record it
 * has already given, that record's number and nothing else.
 *
 * @param userAgent how the app names itself to the service.
 * @param memory where a wait the service asked for is kept from one run of the app to the next.
 */
internal class LrclibClient(private val userAgent: String, private val memory: SharedPreferences) {

    /** What the service said. */
    sealed interface Answer {
        /** One record for an exact question; up to twenty, best first, for a search. */
        class Records(val records: List<Record>) : Answer

        /** It has no such song. */
        data object NotFound : Answer

        /** It asked to be left alone for a while, or was asked again before that while was up. */
        data object Busy : Answer

        /** It could not be reached: no connection, or no answer in time. */
        data object Unreachable : Answer

        /** It answered, but not with anything that can be used. */
        data object Failed : Answer
    }

    /**
     * One entry in the database.
     *
     * @property id the number the service knows the record by, which stays the same for
     *   good. Null if the answer did not give one.
     * @property seconds how long the recording is.
     * @property instrumental true for a song known to have no words.
     * @property synced the words with a time for each line, in LRC form. [plain] is the same words without.
     * @property wordTimed the service's own say-so that [lyricsfile] times each word.
     * @property lyricsfile the words with a time for each word, as a Lyricsfile. Only kept
     *   when [wordTimed]: every record has one, and for the rest it says nothing [synced] does not.
     */
    class Record(
        val id: Long?,
        val title: String,
        val artist: String,
        val seconds: Double,
        val instrumental: Boolean,
        val plain: String?,
        val synced: String?,
        val wordTimed: Boolean,
        val lyricsfile: String?,
    )

    private val oneAtATime = Mutex()

    /** No request before this time of day, in milliseconds since 1970. */
    private var notBefore = memory.getLong(KeyNotBefore, 0L)

    /** When the last request went out, on the clock that only goes forwards. */
    private var lastSentAt = 0L

    /**
     * The record for exactly this song. The service only gives one when the names match
     * and, if [seconds] is given, the length is within two seconds.
     */
    suspend fun get(title: String, artist: String, album: String?, seconds: Int?): Answer {
        val query = buildList {
            add("track_name" to title)
            add("artist_name" to artist)
            if (album != null) add("album_name" to album)
            if (seconds != null) add("duration" to seconds.toString())
        }
        return ask("/api/get", query) { body -> listOf(record(JSONObject(body))) }
    }

    /**
     * The record with this number, as it is now. For a record fetched earlier: whether it
     * has been given word times since. No name is sent.
     */
    suspend fun byId(id: Long): Answer = ask("/api/get/$id", emptyList()) { body -> listOf(record(JSONObject(body))) }

    /** The records whose title, and artist if given, are something like these. */
    suspend fun search(title: String, artist: String?): Answer {
        val query = buildList {
            add("track_name" to title)
            if (artist != null) add("artist_name" to artist)
        }
        return ask("/api/search", query) { body ->
            val found = JSONArray(body)
            List(found.length()) { record(found.getJSONObject(it)) }
        }
    }

    private suspend fun ask(path: String, query: List<Pair<String, String>>, read: (String) -> List<Record>): Answer =
        oneAtATime.withLock {
            val today = System.currentTimeMillis()
            // A wait longer than the service can have asked for means the phone's clock was moved. It is dropped.
            if (notBefore - today > LongestWaitMs) notBefore = 0L
            if (today < notBefore) return@withLock Answer.Busy
            // A short breath between one request and the next, which the service asks for.
            val sinceLast = SystemClock.elapsedRealtime() - lastSentAt
            if (lastSentAt != 0L && sinceLast < PauseMs) delay(PauseMs - sinceLast)
            withContext(Dispatchers.IO) { send(path, query, read) }
        }

    private fun send(path: String, query: List<Pair<String, String>>, read: (String) -> List<Record>): Answer {
        val asked = query.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode(value, "UTF-8") }
        val address = if (asked.isEmpty()) Host + path else "$Host$path?$asked"
        var connection: HttpURLConnection? = null
        return try {
            val open = URL(address).openConnection() as HttpURLConnection
            connection = open
            open.requestMethod = "GET"
            open.connectTimeout = ConnectMs
            open.readTimeout = ReadMs
            open.setRequestProperty("User-Agent", userAgent)
            open.setRequestProperty("Accept", "application/json")

            // The status first. Only a plain yes that says it is JSON has a body worth reading.
            val status = open.responseCode
            when {
                status == HttpURLConnection.HTTP_OK -> {
                    val isJson = open.contentType.orEmpty().startsWith("application/json", ignoreCase = true)
                    val body = if (isJson) open.inputStream.use(::upToLimit) else null
                    if (body == null) Answer.Failed else Answer.Records(read(body))
                }
                status == HttpURLConnection.HTTP_NOT_FOUND -> Answer.NotFound
                status == TooManyRequests || status == HttpURLConnection.HTTP_UNAVAILABLE -> {
                    waitAsTold(open.getHeaderField("Retry-After"))
                    Answer.Busy
                }
                else -> Answer.Failed
            }
        } catch (_: IOException) {
            Answer.Unreachable
        } catch (_: JSONException) {
            Answer.Failed
        } catch (_: RuntimeException) {
            Answer.Failed
        } finally {
            connection?.disconnect()
            // From when this one came back: the breath before the next is measured from here.
            lastSentAt = SystemClock.elapsedRealtime()
        }
    }

    /** Holds every request back for as long as the service said, and a little more so as not to arrive on the dot. */
    private fun waitAsTold(retryAfter: String?) {
        val seconds = retryAfter?.trim()?.toLongOrNull()?.coerceIn(1L, MaxWaitSeconds) ?: DefaultWaitSeconds
        notBefore = System.currentTimeMillis() + seconds * 1_000L + Random.nextLong(250L, 2_000L)
        memory.edit().putLong(KeyNotBefore, notBefore).apply()
    }

    private fun record(json: JSONObject): Record {
        // Absent, null or anything but true: the record is taken to time its lines only.
        val wordTimed = json.optBoolean("hasWordSync", false)
        return Record(
            id = json.optLong("id", 0L).takeIf { it > 0L },
            title = json.words("trackName").orEmpty(),
            artist = json.words("artistName").orEmpty(),
            seconds = json.optDouble("duration", 0.0),
            instrumental = json.optBoolean("instrumental", false),
            plain = json.words("plainLyrics"),
            synced = json.words("syncedLyrics"),
            wordTimed = wordTimed,
            // Twenty of these come back from one search. Only the ones that add something are held on to.
            lyricsfile = if (wordTimed) json.words("lyricsfile") else null,
        )
    }

    /** A text field that may be absent, null or empty, any of which means there is none. */
    private fun JSONObject.words(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }

    /** The body as text, or null if it is larger than any answer should be. */
    private fun upToLimit(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            out.write(buffer, 0, count)
            if (out.size() > MaxBody) return null
        }
        return out.toString("UTF-8")
    }

    private companion object {
        const val Host = "https://lrclib.net"

        /** Between requests, as the service asks: 200 to 500 milliseconds. */
        const val PauseMs = 300L
        const val ConnectMs = 8_000
        const val ReadMs = 12_000
        const val TooManyRequests = 429

        /** How long to stay away when told to wait without being told how long. */
        const val DefaultWaitSeconds = 60L

        /** A day. The service is taken at its word up to here; a longer figure is a mistake at one end or the other. */
        const val MaxWaitSeconds = 24L * 60 * 60
        const val LongestWaitMs = MaxWaitSeconds * 1_000L + 2_000L
        const val KeyNotBefore = "wait_until"

        /** A search answers with up to twenty records, each carrying its words more than once. */
        const val MaxBody = 3 * 1024 * 1024
    }
}
