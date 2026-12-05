package com.mellow.core.playback

import kotlinx.coroutines.flow.StateFlow

/**
 * The shapes Mellow can give the sound. They are Mellow's own, and mean the same on every
 * phone however many bands that phone's equalizer has.
 */
enum class EqualizerPreset {
    /** Nothing raised, nothing lowered. */
    Flat,
    Bass,
    Vocal,
    Treble,
    Rock,
    Pop,
    Jazz,
    Classical,

    /** Whatever the user last set by hand. */
    Custom,
}

/**
 * The equalizer as it stands.
 *
 * @property available false on a phone with no equalizer to offer. Nothing else here
 *   means anything then.
 * @property enabled whether it is changing the sound at all.
 * @property frequencies the middle of each band the phone has, in hertz, lowest first.
 *   Before the phone has been asked, these are the five bands nearly every phone has.
 * @property levels how far each band is raised or lowered, in decibels, in the same order.
 * @property range how far a band can go either way, in decibels.
 */
data class EqualizerState(
    val available: Boolean = true,
    val enabled: Boolean = false,
    val preset: EqualizerPreset = EqualizerPreset.Flat,
    val frequencies: List<Int> = listOf(60, 230, 910, 3_600, 14_000),
    val levels: List<Float> = List(frequencies.size) { 0f },
    val range: Float = 15f,
)

/**
 * Shapes the sound of everything Mellow plays: more bass, clearer voices, or a shape the
 * user draws for themselves. What is set is heard at once and kept for next time.
 */
interface EqualizerController {

    val state: StateFlow<EqualizerState>

    fun setEnabled(enabled: Boolean)

    /**
     * Sets every band to one of the shapes. [EqualizerPreset.Custom] brings back the shape
     * the user last made by hand.
     */
    fun choose(preset: EqualizerPreset)

    /**
     * Sets one band by hand, in decibels, which makes the shape [EqualizerPreset.Custom].
     * It is heard at once. It can be called for every movement of a finger: [state] is
     * not given the new level until [settle], so following a drag costs nothing but the
     * sound itself.
     */
    fun moveBand(band: Int, level: Float)

    /** The finger has lifted. The bands as they now are go into [state] and are kept. */
    fun settle()
}
