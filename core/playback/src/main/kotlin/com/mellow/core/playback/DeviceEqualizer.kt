package com.mellow.core.playback

import android.content.Context
import com.mellow.core.playback.service.SoundEqualizer
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone's own equalizer, working on what Mellow plays.
 *
 * There is one for the whole app, because there is one player: this is a way in to it for
 * whoever sets it. The playback service finds the same one by itself when it starts.
 */
class DeviceEqualizer(context: Context) : EqualizerController {

    init {
        SoundEqualizer.start(context)
    }

    override val state: StateFlow<EqualizerState> get() = SoundEqualizer.state

    override fun setEnabled(enabled: Boolean) = SoundEqualizer.setEnabled(enabled)

    override fun choose(preset: EqualizerPreset) = SoundEqualizer.choose(preset)

    override fun moveBand(band: Int, level: Float) = SoundEqualizer.moveBand(band, level)

    override fun settle() = SoundEqualizer.settle()
}
