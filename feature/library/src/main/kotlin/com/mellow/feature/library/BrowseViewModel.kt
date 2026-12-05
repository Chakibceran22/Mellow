package com.mellow.feature.library

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mellow.core.data.LibraryRepository
import com.mellow.core.data.paging.Pager
import com.mellow.core.model.Album
import com.mellow.core.model.Artist
import com.mellow.core.model.Track
import com.mellow.core.playback.PlaybackController
import com.mellow.core.playback.QueueSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The lists the Library's front page can show. One at a time. */
enum class LibrarySegment { Playlists, Albums, Artists }

/**
 * A page opened from the phone's music: an album, or an artist. They open one from
 * another (an album's artist, an artist's album), which is why they are kept as a trail.
 */
sealed interface BrowsePlace {
    data class OfAlbum(val albumId: String) : BrowsePlace

    data class OfArtist(val artistId: String) : BrowsePlace
}

/**
 * An album, opened.
 *
 * @property tracks its songs in playing order. Null until they have been read.
 * @property artistId who it is by, for going to them. Null until known, or if the phone does not say.
 */
@Immutable
data class OpenAlbum(val album: Album, val tracks: List<Track>?, val artistId: String?) {
    /** How long the whole album plays for. */
    val durationMs: Long = tracks.orEmpty().sumOf { it.durationMs }
}

/**
 * An artist, opened.
 *
 * @property albums their albums by title, and [tracks] everything of theirs, album by
 *   album. Each is null until it has been read.
 */
@Immutable
data class OpenArtist(val artist: Artist, val albums: List<Album>?, val tracks: List<Track>?)

/**
 * @property albums every album as far as the list has been scrolled. Null until the first
 *   of them arrive, which is not before the Albums list is first shown. [artists] likewise.
 * @property trail the pages opened one from another, the one that is showing last. Empty
 *   on the front page.
 * @property openAlbums what has been read of the albums opened lately, by id. A page that
 *   is sliding away is still drawn from here. [openArtists] likewise.
 * @property playingFrom where the player's queue was started from, as a `QueueSource`.
 *   Null when nothing is loaded.
 * @property access false while Mellow may not read the phone's music. The lists are then
 *   empty for that reason, and not because the phone holds nothing.
 */
@Immutable
data class BrowseUiState(
    val albums: List<Album>? = null,
    val moreAlbums: Boolean = false,
    val artists: List<Artist>? = null,
    val moreArtists: Boolean = false,
    val trail: List<BrowsePlace> = emptyList(),
    val openAlbums: Map<String, OpenAlbum> = emptyMap(),
    val openArtists: Map<String, OpenArtist> = emptyMap(),
    val shuffle: Boolean = false,
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
    val playingFrom: String? = null,
    val access: Boolean = true,
) {
    /** The page that is showing, if one is open. */
    val place: BrowsePlace? get() = trail.lastOrNull()
}

/**
 * The phone's music by album and by artist: the two lists on the Library's front page,
 * and the pages that open from them.
 *
 * It is apart from [LibraryViewModel], which looks after what the user has made (their
 * playlists, and what they do to songs). This one only reads and plays.
 *
 * Nothing here is read before it is wanted. The lists are read a page at a time, starting
 * when their list is first shown; an album's or an artist's songs when its page is opened.
 */
class BrowseViewModel(
    private val library: LibraryRepository,
    private val playback: PlaybackController,
) : ViewModel() {

    /**
     * Which list the front page shows. Compose state rather than a flow: the control that
     * sets it has to read it back in the same frame.
     */
    var segment: LibrarySegment by mutableStateOf(LibrarySegment.Playlists)
        private set

    private val _messages = Channel<String>(Channel.BUFFERED)

    /** Things to tell the user, each delivered once. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    /** Fires whenever the phone's music could look different: a file changed, or access was granted. */
    private val changes: Flow<Unit> = combine(library.revision, library.access) { _, _ -> }

    private val albumPages = Pager(viewModelScope, ListPage, Album::id) { offset, limit -> library.albums(offset, limit) }
    private val artistPages = Pager(viewModelScope, ListPage, Artist::id) { offset, limit -> library.artists(offset, limit) }
    private var albumsJob: Job? = null
    private var artistsJob: Job? = null

    private val trail = MutableStateFlow<List<BrowsePlace>>(emptyList())
    private val opened = MutableStateFlow(Opened())

    /** The reading of each page that is under way, or was last done. */
    private val reading = HashMap<BrowsePlace, Job>()

    val uiState: StateFlow<BrowseUiState> =
        combine(albumPages.state, artistPages.state, trail, opened, playback.state) { albums, artists, trail, opened, playback ->
            BrowseUiState(
                albums = albums.items.takeIf { albums.loaded },
                moreAlbums = albums.loaded && !albums.complete,
                artists = artists.items.takeIf { artists.loaded },
                moreArtists = artists.loaded && !artists.complete,
                trail = trail,
                openAlbums = opened.albums,
                openArtists = opened.artists,
                shuffle = playback.shuffle,
                currentTrackId = playback.trackId,
                isPlaying = playback.isPlaying,
                playingFrom = playback.source.takeIf { playback.track != null },
                // Read as it stands: a change to it has the lists read again, which is what brings this here afresh.
                access = library.access.value,
            )
        }.stateIn(viewModelScope, SharingStarted.Lazily, BrowseUiState())

    init {
        // A song renamed, a cover changed, a file gone: whatever is open is read again.
        viewModelScope.launch { changes.collect { trail.value.forEach(::load) } }
    }

    // ── The lists ───────────────────────────────────────────────────────────

    /** Shows one of the lists on the front page, and begins reading it if this is the first time. */
    fun show(segment: LibrarySegment) {
        this.segment = segment
        when (segment) {
            LibrarySegment.Playlists -> Unit
            // Reads the first page now, and re-reads what is showing whenever the music changes.
            LibrarySegment.Albums -> if (albumsJob == null) {
                albumsJob = viewModelScope.launch { changes.collectLatest { albumPages.refresh() } }
            }
            LibrarySegment.Artists -> if (artistsJob == null) {
                artistsJob = viewModelScope.launch { changes.collectLatest { artistPages.refresh() } }
            }
        }
    }

    /** The list of albums is scrolled near the end of what has been read. */
    fun onAlbumsNearEnd() = albumPages.loadMore()

    fun onArtistsNearEnd() = artistPages.loadMore()

    // ── Moving around ───────────────────────────────────────────────────────

    /**
     * Opens an album's page.
     *
     * @param known the album as the caller already has it, if it does. The page then has
     *   its cover and its name from the first frame, and only its songs to wait for.
     */
    fun openAlbum(albumId: String, known: Album? = null) {
        if (known != null) {
            opened.update { if (albumId in it.albums) it else it.copy(albums = it.albums + (albumId to OpenAlbum(known, tracks = null, artistId = null))) }
        }
        open(BrowsePlace.OfAlbum(albumId))
    }

    /** Opens an artist's page. [known] as for [openAlbum]. */
    fun openArtist(artistId: String, known: Artist? = null) {
        if (known != null) {
            opened.update { if (artistId in it.artists) it else it.copy(artists = it.artists + (artistId to OpenArtist(known, albums = null, tracks = null))) }
        }
        open(BrowsePlace.OfArtist(artistId))
    }

    /**
     * Opens the album this song is from.
     *
     * @param onOpened called once the page is open, and not at all if the song turns out
     *   to have left the phone. For whoever has to bring the Library into view.
     */
    fun openAlbumOf(trackId: String, onOpened: () -> Unit) {
        viewModelScope.launch {
            val track = library.tracksById(listOf(trackId)).firstOrNull()
            if (track == null) {
                say("That song is no longer on this phone")
            } else {
                openAlbum(track.albumId)
                onOpened()
            }
        }
    }

    /** Opens the artist this song is by. [onOpened] as for [openAlbumOf]. */
    fun openArtistOf(trackId: String, onOpened: () -> Unit) {
        viewModelScope.launch {
            val artistId = library.artistIdOfTrack(trackId)
            if (artistId == null) {
                say("Mellow could not tell who that song is by")
            } else {
                openArtist(artistId)
                onOpened()
            }
        }
    }

    /** Goes back one page. False if there was none to go back from. */
    fun back(): Boolean {
        val now = trail.value
        if (now.isEmpty()) return false
        trail.value = now.dropLast(1)
        return true
    }

    private fun open(place: BrowsePlace) {
        val now = trail.value
        // Somewhere already on the trail is gone back to, not opened a second time on top
        // of itself: album, its artist, the same album again is two pages deep, not three.
        val at = now.indexOf(place)
        trail.value = if (at >= 0) now.subList(0, at + 1) else now + place
        forgetOld()
        load(place)
    }

    /**
     * Reads, or reads again, everything a page shows. One reading of a page at a time: a
     * newer one takes the place of one still under way, so an older answer cannot arrive
     * last and be the one that stays.
     */
    private fun load(place: BrowsePlace) {
        reading[place]?.cancel()
        reading[place] = viewModelScope.launch {
            when (place) {
                is BrowsePlace.OfAlbum -> {
                    val album = library.album(place.albumId)
                    if (album == null) {
                        // Renamed, most likely: Android files an album under a new number
                        // when its name changes. Its songs know where they went.
                        val songs = opened.value.albums[place.albumId]?.tracks.orEmpty().map(Track::id)
                        val now = if (songs.isEmpty()) null else library.tracksById(songs).firstOrNull()?.albumId
                        if (now != null && now != place.albumId) follow(place, BrowsePlace.OfAlbum(now)) else gone(place, "That album is no longer on this phone")
                        return@launch
                    }
                    val tracks = library.albumTracks(album.id)
                    val artistId = library.artistIdOfAlbum(album.id)
                    opened.update { it.copy(albums = it.albums + (album.id to OpenAlbum(album, tracks, artistId))) }
                }

                is BrowsePlace.OfArtist -> {
                    val artist = library.artist(place.artistId)
                    if (artist == null) {
                        // The same for an artist whose name was changed.
                        val song = opened.value.artists[place.artistId]?.tracks.orEmpty().firstOrNull()?.id
                        val now = song?.let { library.artistIdOfTrack(it) }
                        if (now != null && now != place.artistId) follow(place, BrowsePlace.OfArtist(now)) else gone(place, "That artist has no music on this phone any more")
                        return@launch
                    }
                    val albums = library.artistAlbums(artist.id)
                    val tracks = library.artistTracks(artist.id)
                    opened.update { it.copy(artists = it.artists + (artist.id to OpenArtist(artist, albums, tracks))) }
                }
            }
        }
    }

    /** What a page was about goes by another number now: the page stays, and shows it under the new one. */
    private fun follow(old: BrowsePlace, new: BrowsePlace) {
        if (old !in trail.value) return
        trail.update { places -> places.map { if (it == old) new else it }.distinct() }
        load(new)
    }

    /** What a page was about has left the phone, or cannot be read: the page is closed and the user told why. */
    private fun gone(place: BrowsePlace, message: String) {
        // Without access nothing can be read, which is not the same as it having gone. The page waits.
        if (!library.access.value) return
        if (place in trail.value) {
            trail.update { it - place }
            say(message)
        }
    }

    /**
     * What has been read is kept after its page is left, so that the page can still be
     * drawn while it slides away. Not for ever: once a good few have piled up, those that
     * are no longer on the trail are let go.
     */
    private fun forgetOld() {
        val kept = opened.value
        if (kept.albums.size + kept.artists.size <= KeptPages) return
        val albums = trail.value.filterIsInstance<BrowsePlace.OfAlbum>().mapTo(HashSet()) { it.albumId }
        val artists = trail.value.filterIsInstance<BrowsePlace.OfArtist>().mapTo(HashSet()) { it.artistId }
        opened.value = Opened(kept.albums.filterKeys { it in albums }, kept.artists.filterKeys { it in artists })
        reading.keys.retainAll(trail.value.toSet())
    }

    // ── Playing ─────────────────────────────────────────────────────────────

    /** The big button on an album: pause or resume if the album is what is on, otherwise play it. */
    fun onAlbumPlay(albumId: String) {
        val open = opened.value.albums[albumId] ?: return
        start(open.tracks.orEmpty(), QueueSource.album(albumId), open.album.title)
    }

    fun onAlbumTrackClick(albumId: String, trackId: String) {
        val open = opened.value.albums[albumId] ?: return
        startAt(trackId, open.tracks.orEmpty(), QueueSource.album(albumId), open.album.title)
    }

    /** The big button on an artist: everything of theirs, album by album. */
    fun onArtistPlay(artistId: String) {
        val open = opened.value.artists[artistId] ?: return
        start(open.tracks.orEmpty(), QueueSource.artist(artistId), open.artist.name)
    }

    fun onArtistTrackClick(artistId: String, trackId: String) {
        val open = opened.value.artists[artistId] ?: return
        startAt(trackId, open.tracks.orEmpty(), QueueSource.artist(artistId), open.artist.name)
    }

    fun onShuffleToggle() = playback.toggleShuffle()

    private fun start(tracks: List<Track>, source: String, label: String) {
        if (tracks.isEmpty()) return
        val current = playback.state.value
        if (current.track != null && current.source == source) {
            // This is what is on: the button is play and pause.
            playback.togglePlayPause()
        } else {
            // From the top in order. Shuffled, the player is left to pick where to begin.
            playback.play(tracks, startIndex = if (current.shuffle) null else 0, source = source, sourceLabel = label)
        }
    }

    /** Tapping the track that is already on pauses or resumes it; any other starts the list there. */
    private fun startAt(trackId: String, tracks: List<Track>, source: String, label: String) {
        if (playback.state.value.trackId == trackId) {
            playback.togglePlayPause()
            return
        }
        val index = tracks.indexOfFirst { it.id == trackId }
        if (index >= 0) playback.play(tracks, startIndex = index, source = source, sourceLabel = label)
    }

    private fun say(message: String) {
        _messages.trySend(message)
    }

    /** What has been read of the pages opened lately. */
    private data class Opened(
        val albums: Map<String, OpenAlbum> = emptyMap(),
        val artists: Map<String, OpenArtist> = emptyMap(),
    )

    companion object {
        /** A few screens of a list at a time. */
        private const val ListPage = 60

        /** How many opened pages are kept before the ones left behind are let go. */
        private const val KeptPages = 24

        fun factory(library: LibraryRepository, playback: PlaybackController): ViewModelProvider.Factory =
            viewModelFactory { initializer { BrowseViewModel(library, playback) } }
    }
}
