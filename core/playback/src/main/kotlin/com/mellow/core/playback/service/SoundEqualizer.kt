package com.mellow.core.playback.service

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.os.SystemClock
import com.mellow.core.playback.EqualizerPreset
import com.mellow.core.playback.EqualizerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The equalizer: the phone's own, set to work on what Mellow plays.
 *
 * Android's equalizer is not part of the player. It is an effect the system runs on an
 * audio session, which is the name the system knows the player's sound by. So this has
 * two halves that meet here.
 *
 * What is wanted: on or off, which shape, and where each band stands. That is kept in the
 * app's own storage and is there from the moment the app starts, whether or not anything
 * has ever been played. The settings page reads and changes it through [state] and the
 * functions under it.
 *
 * And the effect itself, which only exists while the playback service does. The service
 * hands over the player's audio session with [attach] and takes it back with [detach].
 * Whatever is wanted is put on the effect when it arrives and every time it changes.
 *
 * Which bands there are is the phone's to say, and the page has to be able to draw them
 * before anything has played. The first time the app runs, this asks the phone by making
 * an equalizer on a spare audio session, reading it and letting it go; what it says is
 * written down, so later starts know at once. Until the answer is in, the five bands that
 * nearly every phone has stand in.
 *
 * Everything said to the effect is said on one thread of its own. A band dragged by a
 * finger changes many times a second, and each change is a call into the system's audio
 * service that the screen should never have to wait for.
 */
internal object SoundEqualizer {

    private val _state = MutableStateFlow(EqualizerState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    // ── What is wanted. Changed only while holding this object's lock. ──────

    private var started = false
    private var prefs: SharedPreferences? = null

    /**
     * Where each band should stand, in decibels. This is what the sound follows, and it
     * runs ahead of [state] while a band is being dragged.
     */
    @Volatile
    private var levels = FloatArray(_state.value.frequencies.size)

    // ── The effect. Touched only by the worker. ─────────────────────────────

    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "mellow-equalizer").apply { isDaemon = true } }

    /** True while a visit to the effect is already waiting its turn, so a drag queues one visit and not a hundred. */
    private val visitWaiting = AtomicBoolean(false)

    private var effect: Equalizer? = null
    private var session = 0

    /**
     * The audio session the player last said its sound is on, or zero when there is no
     * player. Kept when the effect is lost, so that a new one can be made for it.
     */
    private var playerSession = 0

    /** What the phone answered when asked whether it has an equalizer at all. Null if it would not say. */
    private var phoneHasOne: Boolean? = null

    /** How many times in a row an equalizer could not be made for the player, and when the last was. */
    private var failedMakes = 0
    private var lastFailedAt = 0L

    /** True while a lost effect is being made again, so that a second failure does not start a third try. */
    private var mending = false

    /** How low and how high the effect lets a band go, in hundredths of a decibel, which is what it counts in. */
    private var floor = -1_500
    private var ceiling = 1_500

    /** What the effect was last told, so it is only told what has changed. */
    private var told = ShortArray(0)
    private var toldEnabled: Boolean? = null

    /**
     * Reads what was set last time and, the first time ever, asks the phone what bands it
     * has. Safe to call more than once and from anywhere: only the first call does anything.
     */
    fun start(context: Context) {
        val app = context.applicationContext
        val layoutKnown = synchronized(this) {
            if (started) return
            started = true
            val stored = app.getSharedPreferences(Store, Context.MODE_PRIVATE)
            prefs = stored
            val standard = EqualizerState()
            val frequencies = stored.getString(KeyBands, null)
                ?.split(',')
                ?.mapNotNull(String::toIntOrNull)
                ?.takeIf { it.isNotEmpty() }
            val range = stored.getFloat(KeyRange, 0f).takeIf { it > 0f }
            val preset = stored.getString(KeyPreset, null)
                ?.let { name -> EqualizerPreset.entries.firstOrNull { it.name == name } }
                ?: EqualizerPreset.Flat
            val bands = frequencies ?: standard.frequencies
            val reach = range ?: standard.range
            val set = levelsFor(preset, bands, reach)
            levels = set
            _state.value = EqualizerState(
                available = true,
                enabled = stored.getBoolean(KeyEnabled, false),
                preset = preset,
                frequencies = bands,
                levels = set.toList(),
                range = reach,
            )
            frequencies != null && range != null
        }
        worker.execute { lookAtPhone(app, layoutKnown) }
    }

    fun setEnabled(enabled: Boolean) {
        synchronized(this) {
            val now = _state.value
            if (now.enabled == enabled) return
            _state.value = now.copy(enabled = enabled)
            prefs?.edit()?.putBoolean(KeyEnabled, enabled)?.apply()
        }
        visit()
    }

    fun choose(preset: EqualizerPreset) {
        synchronized(this) {
            val now = _state.value
            val set = levelsFor(preset, now.frequencies, now.range)
            levels = set
            _state.value = now.copy(preset = preset, levels = set.toList())
            prefs?.edit()?.putString(KeyPreset, preset.name)?.apply()
        }
        visit()
    }

    fun moveBand(band: Int, level: Float) {
        synchronized(this) {
            val now = _state.value
            val set = levels
            if (band !in set.indices) return
            // The first touch is what makes the shape the user's own. Where the bands
            // stand is not published until the finger lifts: see settle.
            if (now.preset != EqualizerPreset.Custom) _state.value = now.copy(preset = EqualizerPreset.Custom)
            set[band] = level.coerceIn(-now.range, now.range)
        }
        visit()
    }

    fun settle() {
        synchronized(this) {
            val now = _state.value
            // Only a shape made by hand is ever out of step with what is published.
            if (now.preset != EqualizerPreset.Custom) return
            val set = levels.toList()
            _state.value = now.copy(levels = set)
            prefs?.edit()
                ?.putString(KeyPreset, EqualizerPreset.Custom.name)
                ?.putString(KeyCustom, set.joinToString(","))
                ?.apply()
        }
    }

    /**
     * The player's sound goes out on [audioSession]: put the equalizer on it. Called by the
     * service when its player is built and again whenever the player says the session has
     * changed. Zero is the player saying it has not been given one yet.
     */
    fun attach(audioSession: Int) = worker.execute { attachNow(audioSession) }

    /** The player is going away, and the effect with it. What is wanted is kept for the next one. */
    fun detach() = worker.execute {
        playerSession = 0
        letGo()
    }

    // ── On the worker ───────────────────────────────────────────────────────

    /** Queues one visit to the effect, unless one is already waiting. */
    private fun visit() {
        if (visitWaiting.compareAndSet(false, true)) {
            worker.execute {
                visitWaiting.set(false)
                tell()
            }
        }
    }

    /** Whether the phone has an equalizer at all and, if nobody has written them down yet, which bands it has. */
    private fun lookAtPhone(context: Context, layoutKnown: Boolean) {
        val offered = try {
            AudioEffect.queryEffects()?.any { it.type == AudioEffect.EFFECT_TYPE_EQUALIZER }
        } catch (_: RuntimeException) {
            null
        }
        phoneHasOne = offered
        // Only a clear no counts. If the phone would not say, the player's own session will settle it.
        if (offered == false) {
            synchronized(this) { _state.value = _state.value.copy(available = false) }
            return
        }
        if (layoutKnown || effect != null) return

        // An equalizer on a session nothing is playing on shapes no sound. It is made
        // only to be read, and let go straight away.
        val spare = context.getSystemService(AudioManager::class.java)?.generateAudioSessionId() ?: return
        if (spare <= 0) return
        val probe = try {
            Equalizer(0, spare)
        } catch (_: RuntimeException) {
            return
        }
        try {
            adopt(read(probe))
        } catch (_: RuntimeException) {
            // It would not say. The standing five bands stay until the player's own answers.
        } finally {
            release(probe)
        }
    }

    private fun attachNow(audioSession: Int) {
        if (audioSession <= 0) return
        playerSession = audioSession
        val standing = effect
        if (standing != null && audioSession == session) {
            // Already on it, as long as it is still ours to set: the system can take an
            // effect back, and another app can take charge of it. Either way it says so
            // when asked who is in charge, and a dead one will not answer at all.
            val alive = try {
                standing.hasControl() && standing.getBandLevel(0.toShort()).let { true }
            } catch (_: RuntimeException) {
                false
            }
            if (alive) return
        }
        letGo()
        val made = try {
            Equalizer(0, audioSession)
        } catch (_: RuntimeException) {
            couldNotMake()
            return
        }
        try {
            val layout = read(made)
            adopt(layout)
            floor = layout.floor
            ceiling = layout.ceiling
            told = ShortArray(layout.frequencies.size) { Short.MIN_VALUE }
            toldEnabled = null
        } catch (_: RuntimeException) {
            release(made)
            couldNotMake()
            return
        }
        effect = made
        session = audioSession
        failedMakes = 0
        tell()
    }

    /**
     * An equalizer could not be made for the player. On a phone that says it has one, that
     * can be a passing thing (none to spare just now), so it is tried again when something
     * is set or played. A phone that never said so, or one that has failed several times
     * running, is taken at its word: the page then says there is none, rather than
     * showing controls that change nothing. A later success puts it back.
     */
    private fun couldNotMake() {
        failedMakes++
        lastFailedAt = SystemClock.elapsedRealtime()
        if (phoneHasOne != true || failedMakes >= GiveUpAfter) {
            synchronized(this) { _state.value = _state.value.copy(available = false) }
        }
    }

    /** Puts what is wanted on the effect, saying only what it has not already been told. */
    private fun tell() {
        val made = effect ?: run {
            // The effect was lost, or never made. While the player is still there, a new
            // one is made for it, and making it puts everything wanted on it. Not over
            // and over, though: a band being dragged comes here many times a second.
            val waited = SystemClock.elapsedRealtime() - lastFailedAt >= RetryAfterMs
            if (playerSession > 0 && (failedMakes == 0 || waited)) attachNow(playerSession)
            return
        }
        val enabled = _state.value.enabled
        val wanted = levels
        try {
            for (band in 0 until min(wanted.size, told.size)) {
                val level = (wanted[band] * 100f).roundToInt().coerceIn(floor, ceiling).toShort()
                if (told[band] != level) {
                    made.setBandLevel(band.toShort(), level)
                    told[band] = level
                }
            }
            if (toldEnabled != enabled) {
                made.setEnabled(enabled)
                toldEnabled = enabled
            }
        } catch (_: RuntimeException) {
            // The system took the effect back. A new one is made at once, which puts
            // what was just asked for on it; if that one fails too, it is left for later.
            letGo()
            if (!mending && playerSession > 0) {
                mending = true
                try {
                    attachNow(playerSession)
                } finally {
                    mending = false
                }
            }
        }
    }

    private fun letGo() {
        val made = effect ?: return
        effect = null
        session = 0
        release(made)
    }

    private fun release(made: Equalizer) {
        try {
            made.release()
        } catch (_: RuntimeException) {
        }
    }

    /** The bands an effect has, as it describes them. Throws if it will not say, or says nonsense. */
    private fun read(made: Equalizer): Layout {
        val count = made.numberOfBands.toInt()
        val limits = made.bandLevelRange
        check(count > 0 && limits.size >= 2 && limits[0] < 0 && limits[1] > 0)
        // The phone gives the middle of a band in thousandths of a hertz.
        return Layout(
            frequencies = List(count) { band -> made.getCenterFreq(band.toShort()) / 1_000 },
            floor = limits[0].toInt(),
            ceiling = limits[1].toInt(),
        )
    }

    /**
     * Takes the phone's word for which bands there are. If that is news, the shape that
     * was chosen is laid out again over the new bands, and the bands are written down.
     */
    private fun adopt(layout: Layout) {
        synchronized(this) {
            val range = min(-layout.floor, layout.ceiling) / 100f
            val now = _state.value
            val news = now.frequencies != layout.frequencies || now.range != range
            if (news) {
                val set = levelsFor(now.preset, layout.frequencies, range)
                levels = set
                _state.value = now.copy(available = true, frequencies = layout.frequencies, levels = set.toList(), range = range)
            } else if (!now.available) {
                _state.value = now.copy(available = true)
            }
            // Written down even when it is just what was assumed. Otherwise a phone with
            // the usual five bands would be asked again every time the app starts.
            val stored = prefs
            if (stored != null && (news || !stored.contains(KeyBands) || !stored.contains(KeyRange))) {
                stored.edit()
                    .putString(KeyBands, layout.frequencies.joinToString(","))
                    .putFloat(KeyRange, range)
                    .apply()
            }
        }
    }

    // ── Shapes ──────────────────────────────────────────────────────────────

    /**
     * Where each of these bands stands for [preset]. Call with the lock held: the user's
     * own shape is read from storage.
     */
    private fun levelsFor(preset: EqualizerPreset, frequencies: List<Int>, range: Float): FloatArray {
        if (preset == EqualizerPreset.Custom) {
            // Kept band by band, so it only fits the bands it was made on.
            val kept = prefs?.getString(KeyCustom, null)
                ?.split(',')
                ?.mapNotNull(String::toFloatOrNull)
                ?.takeIf { it.size == frequencies.size }
            return FloatArray(frequencies.size) { band -> (kept?.get(band) ?: 0f).coerceIn(-range, range) }
        }
        val shape = shapeOf(preset)
        return FloatArray(frequencies.size) { band -> at(shape, frequencies[band]).coerceIn(-range, range) }
    }

    /** A shape, as how many decibels it adds at each of the [Pins]. */
    private fun shapeOf(preset: EqualizerPreset): FloatArray = when (preset) {
        EqualizerPreset.Flat, EqualizerPreset.Custom -> floatArrayOf(0f, 0f, 0f, 0f, 0f)
        EqualizerPreset.Bass -> floatArrayOf(6f, 4f, 0f, 0f, 0f)
        EqualizerPreset.Vocal -> floatArrayOf(-2f, 0f, 4f, 3f, -1f)
        EqualizerPreset.Treble -> floatArrayOf(0f, 0f, 0f, 4f, 6f)
        EqualizerPreset.Rock -> floatArrayOf(5f, 3f, -1f, 3f, 5f)
        EqualizerPreset.Pop -> floatArrayOf(-1f, 2f, 4f, 2f, -1f)
        EqualizerPreset.Jazz -> floatArrayOf(4f, 2f, -2f, 2f, 5f)
        EqualizerPreset.Classical -> floatArrayOf(5f, 3f, -2f, 4f, 4f)
    }

    /**
     * How much a shape adds at one pitch: a straight line between the pins either side of
     * it, measured the way hearing measures pitch, where every octave is as wide as the
     * last. So a shape lands the same on a phone with five bands and on one with ten.
     */
    private fun at(shape: FloatArray, hertz: Int): Float {
        val pitch = ln(hertz.coerceAtLeast(1).toFloat())
        if (pitch <= ln(Pins[0])) return shape[0]
        for (pin in 1 until Pins.size) {
            val above = ln(Pins[pin])
            if (pitch <= above) {
                val below = ln(Pins[pin - 1])
                return shape[pin - 1] + (shape[pin] - shape[pin - 1]) * (pitch - below) / (above - below)
            }
        }
        return shape[Pins.size - 1]
    }

    /** @property floor how low a band can go, and [ceiling] how high, in hundredths of a decibel. */
    private class Layout(val frequencies: List<Int>, val floor: Int, val ceiling: Int)

    /** The pitches a shape is pinned down at, in hertz. They are the middles of the five bands most phones have. */
    private val Pins = floatArrayOf(60f, 230f, 910f, 3_600f, 14_000f)

    /** After this many failures running, the phone is taken to have no equalizer for the player. */
    private const val GiveUpAfter = 3

    /** How long to leave it after a failure before trying to make one again. */
    private const val RetryAfterMs = 2_000L

    private const val Store = "equalizer"
    private const val KeyEnabled = "enabled"
    private const val KeyPreset = "preset"
    private const val KeyCustom = "custom"
    private const val KeyBands = "bands"
    private const val KeyRange = "range"
}
