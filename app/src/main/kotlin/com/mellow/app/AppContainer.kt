package com.mellow.app

import android.content.Context
import com.mellow.core.data.AppearanceRepository
import com.mellow.core.data.LibraryRepository
import com.mellow.core.data.LyricsRepository
import com.mellow.core.data.PlaylistRepository
import com.mellow.core.data.SongAudioEditor
import com.mellow.core.data.device.DeviceLibraryRepository
import com.mellow.core.data.local.LocalAppearanceRepository
import com.mellow.core.data.lyrics.LocalLyricsRepository
import com.mellow.core.data.playlist.LocalPlaylistRepository
import com.mellow.core.playback.DeviceEqualizer
import com.mellow.core.playback.EqualizerController
import com.mellow.core.playback.MediaPlaybackController
import com.mellow.core.playback.PlaybackController
import com.mellow.core.playback.QueueSource
import com.mellow.core.playback.QueueTail
import com.mellow.core.playback.QueueTails
import com.mellow.core.playback.SoundPreview

/**
 * Where interfaces meet their implementations. This is the only place that names a
 * concrete repository or controller; everything else receives the interface.
 *
 * Plain constructor wiring rather than a DI framework: the graph is two objects, and it
 * keeps annotation processing out of the build. Every class already takes its
 * dependencies through its constructor, so adopting one later changes this file only.
 */
class AppContainer(context: Context) {

    private val deviceLibrary = DeviceLibraryRepository(context)

    /** The music already stored on the phone, as the user has edited it. */
    val library: LibraryRepository = deviceLibrary

    /** The sound of those songs, for cutting them up and joining them. */
    val audioEditor: SongAudioEditor = deviceLibrary

    /** Makes the player an edit is listened to on before it is saved. One for each time the editor is opened. */
    val makeSoundPreview: () -> SoundPreview = { SoundPreview(context.applicationContext) }

    /**
     * The playlists the user makes out of it, kept in the app's own storage. It is given
     * the library as the class it is because it also writes the backup, and the backup
     * carries the library's song edits.
     */
    val playlists: PlaylistRepository = LocalPlaylistRepository(context, deviceLibrary)

    /**
     * The player. It is told how to read a list from its name, which is how a long list
     * plays through to its end without being read in one go, and carries on where it was
     * after the app has been closed.
     */
    val playback: PlaybackController = MediaPlaybackController(context, QueueTails { source -> restOf(source)?.let { whileAllowed(it) } })

    /** The shape given to the sound of whatever plays. */
    val equalizer: EqualizerController = DeviceEqualizer(context)

    /** Whether the app is light, dark, or follows the phone. */
    val appearance: AppearanceRepository = LocalAppearanceRepository(context)

    /** The words of the songs: from their files, and from online when the user allows it. */
    val lyrics: LyricsRepository = LocalLyricsRepository(context, versionOf(context))

    /**
     * How the list a [QueueSource] name stands for is read, from any point in it. This is
     * the one place that says which name is which list, and each is read here exactly as
     * the screen that starts it reads it: the same list, in the same order.
     */
    private fun restOf(source: String): QueueTail? {
        if (source == QueueSource.Library) return ofLibrary()
        val playlist = QueueSource.playlistOf(source)
        if (playlist != null) return ofPlaylist(playlist)
        val album = QueueSource.albumOf(source)
        if (album != null) return ofAlbum(album)
        val artist = QueueSource.artistOf(source)
        if (artist != null) return ofArtist(artist)
        // The user's own queue, or a name not known here: there is no list behind it.
        return null
    }

    /**
     * [list], read only while the phone lets music be read. Without that leave every list
     * answers as if it were empty, and an empty answer is how a list says it has ended:
     * the player would take a list it could not read for one it had finished. Failing
     * says the truth, that it could not be read just now, and the player asks again.
     */
    private fun whileAllowed(list: QueueTail): QueueTail = { offset ->
        check(library.access.value) { "Music cannot be read" }
        list(offset)
    }

    private fun ofLibrary(): QueueTail = { offset -> library.tracks(offset, QueuePage) }

    private fun ofPlaylist(id: String): QueueTail = { offset -> playlists.tracks(id, offset, QueuePage) }

    // An album and an artist are read whole, as their pages read them, and the stretch
    // asked for is cut out: neither is long enough for that to cost anything.
    private fun ofAlbum(id: String): QueueTail = { offset -> library.albumTracks(id).drop(offset).take(QueuePage) }

    private fun ofArtist(id: String): QueueTail = { offset -> library.artistTracks(id).drop(offset).take(QueuePage) }

    /** The app's version as its release names it, or "0" if the phone will not say. */
    private fun versionOf(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (_: Exception) {
        "0"
    }

    private companion object {
        /** How many tracks of a list the player is given at a time. */
        const val QueuePage = 60
    }
}
