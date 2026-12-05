package com.mellow.feature.settings

import androidx.compose.runtime.Immutable
import com.mellow.core.model.Appearance
import com.mellow.core.playback.EqualizerState

@Immutable
data class SettingsUiState(
    /** The look that is chosen: light, dark, or whichever the phone is in. */
    val appearance: Appearance = Appearance.Automatic,
    /** The equalizer as it is set: on or off, its shape, and the bands this phone has. */
    val equalizer: EqualizerState = EqualizerState(),
    /** Whether songs with no words of their own may be looked up online. */
    val lyricsOnline: Boolean = false,
    /** What deleting the downloaded lyrics came to, once it has been asked for. */
    val lyricsNote: String? = null,
    /** How many playlists there are to back up. Null until counted. */
    val playlistCount: Int? = null,
    /** How many songs carry edits (a changed name or cover), which a backup also saves. */
    val editedSongCount: Int = 0,
    /** A backup is being written or read right now. */
    val working: Boolean = false,
    /** What the last save or import came to, if there has been one. */
    val result: BackupResult? = null,
)

/**
 * @property problem true when the thing asked for did not happen, so the words should
 *   stand out and say what to do about it.
 */
@Immutable
data class BackupResult(
    val message: String,
    val problem: Boolean = false,
)
