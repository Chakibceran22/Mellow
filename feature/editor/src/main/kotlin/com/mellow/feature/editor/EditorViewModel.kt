package com.mellow.feature.editor

import android.content.IntentSender
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mellow.core.data.EditableSong
import com.mellow.core.data.LibraryRepository
import com.mellow.core.data.OpenedSong
import com.mellow.core.data.RenderedSound
import com.mellow.core.data.SongAudioEditor
import com.mellow.core.data.SoundEdit
import com.mellow.core.data.SoundSaved
import com.mellow.core.data.SoundShape
import com.mellow.core.data.Waveform
import com.mellow.core.data.frameAt
import com.mellow.core.data.millisOf
import com.mellow.core.model.Track
import com.mellow.core.playback.PlaybackController
import com.mellow.core.playback.SoundPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How far the editor has got with the song it was asked to open. */
enum class EditorStage {
    /** The song's sound is being read. */
    Opening,

    /** It can be edited. */
    Ready,

    /** Not an MP3, or not one that can be followed from start to end. */
    NotSupported,

    /** The file is gone, or cannot be opened. */
    CannotRead,
}

/** Where a song that is being joined on goes. */
enum class JoinAt { Start, Playhead, End }

/** What has risen over the editor to ask something. */
sealed interface EditorSheet {
    /** How to save: as a new song, or over this one. */
    data object Save : EditorSheet

    /** Whether to make two songs of this one, at the playhead. */
    data object Split : EditorSheet

    /** Leaving with changes that were not saved. */
    data object Discard : EditorSheet

    /** The things that are done now and then: joining another song on, making two songs of one. */
    data object More : EditorSheet

    /**
     * Choosing a song to join on.
     *
     * @property picked the song chosen, once one is and it is known to fit. Then the
     *   question is where it goes.
     */
    data class AddSong(val picked: Track? = null) : EditorSheet
}

/**
 * How loud the edit is along its length, for drawing.
 *
 * @property levels 0 to 255, [Waveform.PerFrame] to each frame of the edit. Parts of a
 *   song that have not been gone through yet are 0.
 * @property loudest the highest level anywhere in the songs the edit is made of, so that
 *   a quiet recording is drawn as tall as a loud one.
 */
class EditPeaks(val levels: ByteArray, val loudest: Int) {
    companion object {
        val None = EditPeaks(ByteArray(0), 1)
    }
}

/**
 * The editor for a song's sound: one song at a time, opened with [open] and left with
 * [close] or by saving.
 *
 * What is being made is a [SoundEdit], and nothing on the phone changes until it is
 * saved. Each thing done to it replaces it with a new one and keeps the old, which is all
 * that undo is.
 *
 * To be heard, the edit is written out to a file in the app's own storage each time it
 * changes, which takes no time since nothing is encoded, and that file is what plays.
 * What is heard is therefore exactly what saving will write.
 *
 * Places are counted in frames of sound from the start of the edit, about thirty-eight to
 * the second.
 */
class EditorViewModel(
    private val library: LibraryRepository,
    private val audio: SongAudioEditor,
    private val playback: PlaybackController,
    private val makePreview: () -> SoundPreview,
) : ViewModel() {

    /** Whether the editor is up. */
    var isOpen: Boolean by mutableStateOf(false)
        private set

    var stage: EditorStage by mutableStateOf(EditorStage.Opening)
        private set

    /** The song that was opened. */
    var track: Track? by mutableStateOf(null)
        private set

    /** What is being made of it. Null until the song has been read. */
    var edit: SoundEdit? by mutableStateOf(null)
        private set

    var shape: SoundShape? by mutableStateOf(null)
        private set

    /** The marked part: from [selectionStart] up to, not including, [selectionEnd]. */
    var selectionStart: Int by mutableIntStateOf(0)
        private set
    var selectionEnd: Int by mutableIntStateOf(0)
        private set

    /** Where playing starts from, and where it was stopped. While it plays, see [positionFrame]. */
    var playhead: Int by mutableIntStateOf(0)
        private set

    var playing: Boolean by mutableStateOf(false)
        private set

    var peaks: EditPeaks by mutableStateOf(EditPeaks.None)
        private set

    /** Some of the sound has not been gone through yet, and is drawn flat for now. */
    var measuring: Boolean by mutableStateOf(false)
        private set

    var canUndo: Boolean by mutableStateOf(false)
        private set
    var canRedo: Boolean by mutableStateOf(false)
        private set

    var sheet: EditorSheet? by mutableStateOf(null)
        private set

    /** A save is under way. Nothing else is taken up until it is done. */
    var saving: Boolean by mutableStateOf(false)
        private set

    /** A line to tell the user something. It outlives the editor: "saved" is said after it has closed. */
    var notice: String? by mutableStateOf(null)
        private set

    /** Android's question about writing over the song, to be put to the user by the screen. */
    var writeQuestion: IntentSender? by mutableStateOf(null)
        private set

    /** The songs offered for joining on. */
    var songs: List<Track> by mutableStateOf(emptyList())
        private set
    var songQuery: String by mutableStateOf("")
        private set

    /** Whether writing over a song is something this phone allows an app to ask for. */
    val canReplace: Boolean get() = library.canWriteToSongs

    /** Whether anything has been done to the song since it was opened. */
    val changed: Boolean get() = edit != null && edit != original

    private var original: SoundEdit? = null

    /** What the edit, the marks and the playhead were, before something was done. */
    private class Step(val edit: SoundEdit, val start: Int, val end: Int, val playhead: Int)

    private val done = ArrayList<Step>()
    private val undone = ArrayList<Step>()

    private val opened = HashMap<String, EditableSong>()
    private val waveforms = HashMap<String, Waveform>()
    private val measuringJobs = HashMap<String, Job>()

    private var preview: SoundPreview? = null
    private var rendered: RenderedSound? = null
    private var playWhenRendered = false
    private var openJob: Job? = null
    private var renderJob: Job? = null
    private var playingJob: Job? = null
    private var songsJob: Job? = null
    private var pickJob: Job? = null
    private var noticeJob: Job? = null
    private var tidyJob: Job? = null

    // ── Opening and leaving ─────────────────────────────────────────────────

    fun open(trackId: String) {
        if (isOpen && track?.id == trackId) return
        tidyJob?.cancel()
        reset()
        isOpen = true
        stage = EditorStage.Opening
        openJob = viewModelScope.launch {
            val found = library.tracksById(listOf(trackId)).firstOrNull()
            if (found == null) {
                stage = EditorStage.CannotRead
                return@launch
            }
            track = found
            when (val result = audio.openForEditing(trackId)) {
                is OpenedSong.Ready -> {
                    val whole = SoundEdit.of(result.song)
                    opened[trackId] = result.song
                    shape = result.song.shape
                    original = whole
                    edit = whole
                    selectionStart = 0
                    selectionEnd = whole.frames
                    playhead = 0
                    val player = makePreview()
                    preview = player
                    playingJob = launch { player.playing.collect(::onPlayingChanged) }
                    stage = EditorStage.Ready
                    measure(trackId)
                    renderAgain()
                }
                OpenedSong.NotSupported -> stage = EditorStage.NotSupported
                OpenedSong.CannotRead -> stage = EditorStage.CannotRead
            }
        }
    }

    /** The user wants to leave. Asked about first if there is something to lose. */
    fun askToClose() {
        if (saving) return
        if (changed) sheet = EditorSheet.Discard else close()
    }

    /** The system's back button: it closes whatever is frontmost, a sheet before the editor itself. */
    fun onBack() {
        if (sheet != null) dismissSheet() else askToClose()
    }

    /** Leaves, dropping whatever was not saved. */
    fun close() {
        if (!isOpen) return
        // Silent at once. What is on the page stays until the page has slid away, so that
        // it does not go blank on the way out.
        preview?.pause()
        sheet = null
        isOpen = false
        tidyJob?.cancel()
        tidyJob = viewModelScope.launch {
            delay(LeavingMs)
            if (!isOpen) {
                reset()
                // What was written out to be listened to is not kept: it is as large as the songs.
                audio.forgetRendered()
            }
        }
    }

    private fun reset() {
        openJob?.cancel()
        renderJob?.cancel()
        playingJob?.cancel()
        songsJob?.cancel()
        pickJob?.cancel()
        measuringJobs.values.forEach(Job::cancel)
        measuringJobs.clear()
        preview?.release()
        preview = null
        rendered = null
        playWhenRendered = false
        track = null
        edit = null
        original = null
        shape = null
        selectionStart = 0
        selectionEnd = 0
        playhead = 0
        playing = false
        peaks = EditPeaks.None
        measuring = false
        done.clear()
        undone.clear()
        canUndo = false
        canRedo = false
        opened.clear()
        waveforms.clear()
        sheet = null
        saving = false
        writeQuestion = null
        songs = emptyList()
        songQuery = ""
    }

    override fun onCleared() {
        preview?.release()
        preview = null
    }

    fun dismissSheet() {
        if (saving) return
        // A song that was still being looked at for joining on is not wanted any more.
        pickJob?.cancel()
        sheet = null
    }

    /** Opens the sheet of things that are done now and then. */
    fun showMore() {
        if (stage != EditorStage.Ready || saving) return
        preview?.pause()
        sheet = EditorSheet.More
    }

    private fun say(message: String) {
        notice = message
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch {
            delay(NoticeMs)
            notice = null
        }
    }

    // ── Marking and moving about ────────────────────────────────────────────

    /** Moves the marks. They stay inside the edit, in order, and a little apart. */
    fun select(start: Int, end: Int) {
        if (saving) return
        val frames = edit?.frames ?: return
        val least = minOf(MinMarked, frames)
        val from = start.coerceIn(0, frames - least)
        selectionStart = from
        selectionEnd = end.coerceIn(from + least, frames)
    }

    /** Moves the playhead, and the sound with it if it is playing. */
    fun seek(frame: Int) {
        if (saving) return
        val frames = edit?.frames ?: return
        val to = frame.coerceIn(0, frames)
        playhead = to
        val out = rendered ?: return
        preview?.seekTo(millisIn(out, to))
    }

    fun togglePlay() {
        if (saving) return
        val player = preview ?: return
        val frames = edit?.frames ?: return
        if (playing) {
            player.pause()
            return
        }
        // At the end: from the top again.
        if (playhead >= frames) playhead = 0
        val out = rendered
        if (out == null) {
            // Still being written out. It starts when it is there.
            playWhenRendered = true
            return
        }
        player.seekTo(millisIn(out, playhead))
        player.play()
    }

    /**
     * Where the sound is at this moment, as a place in the edit. For drawing the playhead
     * while it plays, asked every frame; while it does not, this is [playhead].
     */
    fun positionFrame(): Int {
        val out = rendered
        val player = preview
        val form = shape
        if (!playing || out == null || player == null || form == null) return playhead
        return placeOf(out, form.frameAt(player.positionMs())).coerceIn(0, edit?.frames ?: 0)
    }

    private fun onPlayingChanged(now: Boolean) {
        if (playing && !now) {
            // Stopped: the playhead stays where the sound got to.
            val out = rendered
            val player = preview
            val form = shape
            val frames = edit?.frames ?: 0
            if (out != null && player != null && form != null) {
                playhead = if (player.ended) frames else placeOf(out, form.frameAt(player.positionMs())).coerceIn(0, frames)
            }
        }
        playing = now
    }

    // ── Changing the sound ──────────────────────────────────────────────────

    /** Keeps the marked part and drops the rest. */
    fun keepMarked() {
        val now = edit ?: return
        if (!canKeep) return
        change(now.slice(selectionStart, selectionEnd), start = 0, end = selectionEnd - selectionStart, playhead = 0)
    }

    /** Cuts the marked part out. What was on either side of it now meets. */
    fun cutOutMarked() {
        val now = edit ?: return
        if (!canCutOut) return
        val next = now.without(selectionStart, selectionEnd)
        // Played from a little before where the two sides now meet, so the join can be heard.
        change(next, start = 0, end = next.frames, playhead = runUpTo(selectionStart))
    }

    /** Whether the marks leave something out, so that keeping what is marked changes anything. */
    val canKeep: Boolean get() = edit?.let { selectionStart > 0 || selectionEnd < it.frames } == true

    /** Whether the marks leave something outside them, so that cutting out what is marked leaves a song. */
    val canCutOut: Boolean get() = canKeep

    /** Whether the playhead stands inside the edit, with sound on both sides of it. */
    val canSplit: Boolean get() = edit?.let { playhead in MinMarked..(it.frames - MinMarked) } == true

    fun undo() {
        if (saving) return
        val now = edit ?: return
        val last = done.removeLastOrNull() ?: return
        undone += Step(now, selectionStart, selectionEnd, playhead)
        restore(last)
    }

    fun redo() {
        if (saving) return
        val now = edit ?: return
        val next = undone.removeLastOrNull() ?: return
        done += Step(now, selectionStart, selectionEnd, playhead)
        restore(next)
    }

    private fun change(next: SoundEdit, start: Int, end: Int, playhead: Int) {
        val now = edit ?: return
        // What is being saved is what was there when saving began. Nothing is changed under it.
        if (saving || next.frames == 0 || next == now) return
        done += Step(now, selectionStart, selectionEnd, this.playhead)
        if (done.size > MostSteps) done.removeAt(0)
        undone.clear()
        restore(Step(next, start, end, playhead))
    }

    private fun restore(step: Step) {
        preview?.pause()
        edit = step.edit
        selectionStart = step.start
        selectionEnd = step.end
        playhead = step.playhead
        canUndo = done.isNotEmpty()
        canRedo = undone.isNotEmpty()
        drawPeaks()
        renderAgain()
    }

    /** A place a second and a half before [frame], for playing up to it. */
    private fun runUpTo(frame: Int): Int {
        val form = shape ?: return frame
        return (frame - form.frameAt(RunUpMs)).coerceAtLeast(0)
    }

    // ── Joining another song on ─────────────────────────────────────────────

    fun askToAdd() {
        if (stage != EditorStage.Ready || saving) return
        preview?.pause()
        sheet = EditorSheet.AddSong()
        if (songs.isEmpty()) searchSongs("")
    }

    fun searchSongs(query: String) {
        songQuery = query
        songsJob?.cancel()
        songsJob = viewModelScope.launch {
            // Not on every letter of a word being typed.
            if (query.isNotEmpty()) delay(TypingMs)
            songs = if (query.isBlank()) library.tracks(offset = 0, limit = SongsShown) else library.search(query, SongsShown).tracks
        }
    }

    /** The user chose a song to join on. It is looked at first: not every song can be. */
    fun pick(song: Track) {
        val form = shape ?: return
        if (saving) return
        // Only the last one tapped counts, and only while the list it was tapped in is still up.
        pickJob?.cancel()
        pickJob = viewModelScope.launch {
            val result = audio.openForEditing(song.id)
            val list = sheet as? EditorSheet.AddSong
            if (shape != form || list == null || list.picked != null) return@launch
            when (result) {
                is OpenedSong.Ready -> {
                    val other = result.song.shape
                    if (other == form) {
                        opened[song.id] = result.song
                        sheet = EditorSheet.AddSong(picked = song)
                    } else {
                        say(whyNot(form, other))
                    }
                }
                OpenedSong.NotSupported -> say("Only MP3 songs can be joined on.")
                OpenedSong.CannotRead -> say("That song could not be opened.")
            }
        }
    }

    /** Back from "where does it go" to the list of songs. */
    fun pickAnother() {
        if (!saving) sheet = EditorSheet.AddSong()
    }

    fun addPicked(where: JoinAt) {
        val now = edit ?: return
        val picked = (sheet as? EditorSheet.AddSong)?.picked ?: return
        val song = opened[picked.id] ?: return
        val at = when (where) {
            JoinAt.Start -> 0
            JoinAt.Playhead -> playhead.coerceIn(0, now.frames)
            JoinAt.End -> now.frames
        }
        sheet = null
        measure(picked.id)
        // What was added is left marked, so it can be seen, and played from just before it.
        change(now.with(SoundEdit.of(song), at), start = at, end = at + song.frames, playhead = runUpTo(at))
    }

    /** Why two songs of these shapes cannot follow one another in one file. */
    private fun whyNot(one: SoundShape, other: SoundShape): String = when {
        one.sampleRate != other.sampleRate || one.samplesPerFrame != other.samplesPerFrame ->
            "These two cannot be joined: one is recorded at ${kilohertz(other.sampleRate)} and the other at ${kilohertz(one.sampleRate)}."
        else -> "These two cannot be joined: one is mono and the other stereo."
    }

    private fun kilohertz(rate: Int): String = if (rate % 1000 == 0) "${rate / 1000} kHz" else "${rate / 1000}.${rate % 1000 / 100} kHz"

    // ── The sound to draw ───────────────────────────────────────────────────

    /** Has the loudness of a song worked out, if it has not been, and drawn as it comes. */
    private fun measure(trackId: String) {
        if (waveforms[trackId]?.complete == true || measuringJobs[trackId]?.isActive == true) return
        measuring = true
        measuringJobs[trackId] = viewModelScope.launch {
            audio.waveform(trackId).collect { wave ->
                waveforms[trackId] = wave
                drawPeaks()
            }
            measuring = measuringJobs.any { (id, job) -> id != trackId && job.isActive }
        }
    }

    /** Lays the songs' loudness out along the edit as it stands. */
    private fun drawPeaks() {
        val now = edit ?: return
        val levels = ByteArray(now.frames * Waveform.PerFrame)
        var at = 0
        for (part in now.parts) {
            val wave = waveforms[part.trackId]
            val from = part.from * Waveform.PerFrame
            val count = part.frames * Waveform.PerFrame
            if (wave != null) {
                val have = minOf(count, wave.known - from, wave.peaks.size - from)
                if (have > 0) System.arraycopy(wave.peaks, from, levels, at, have)
            }
            at += count
        }
        var loudest = 1
        for (wave in waveforms.values) {
            for (index in 0 until minOf(wave.known, wave.peaks.size)) {
                val level = wave.peaks[index].toInt() and 0xFF
                if (level > loudest) loudest = level
            }
        }
        peaks = EditPeaks(levels, loudest)
    }

    // ── The sound to hear ───────────────────────────────────────────────────

    /** Writes the edit out afresh and puts it on, standing at the playhead. */
    private fun renderAgain() {
        val now = edit ?: return
        val from = track?.id ?: return
        rendered = null
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            val out = audio.render(now, from)
            // Changed again meanwhile: this one is already out of date.
            if (edit !== now) return@launch
            if (out == null) {
                playWhenRendered = false
                say("The sound could not be read just now.")
                return@launch
            }
            rendered = out
            preview?.load(out.file, millisIn(out, playhead), play = playWhenRendered)
            playWhenRendered = false
        }
    }

    /**
     * Where the place [frame] of the edit is in the file it was written out as, in
     * milliseconds. The file is longer than the edit by the frames of silence put in at
     * its joins: see [RenderedSound.silences].
     */
    private fun millisIn(out: RenderedSound, frame: Int): Long {
        val form = shape ?: return 0L
        return form.millisOf(frame + out.silences.count { it <= frame })
    }

    /** The reverse: the place in the edit of the frame [written] of the file. */
    private fun placeOf(out: RenderedSound, written: Int): Int {
        var before = 0
        for ((index, silence) in out.silences.withIndex()) if (silence + index < written) before++
        return written - before
    }

    // ── Saving ──────────────────────────────────────────────────────────────

    fun askToSave() {
        if (stage != EditorStage.Ready || saving) return
        preview?.pause()
        sheet = EditorSheet.Save
    }

    fun askToSplit() {
        if (saving || stage != EditorStage.Ready) return
        if (!canSplit) {
            // The playhead is at one end, and there would be nothing on one side of it.
            sheet = null
            say("Tap the song where it should be split, then split it.")
            return
        }
        preview?.pause()
        sheet = EditorSheet.Split
    }

    /** What a song saved beside this one will be called. */
    val newTitle: String get() = "${track?.title.orEmpty()} (edited)"

    fun saveAsNew() {
        val now = edit ?: return
        val from = track ?: return
        if (saving) return
        saving = true
        viewModelScope.launch {
            when (audio.saveAsNewSong(now, basedOn = from.id, title = newTitle)) {
                is SoundSaved.Done -> finish("Saved as a new song, \"$newTitle\".")
                else -> failed("The song could not be saved. Nothing was changed.")
            }
        }
    }

    /** Makes two new songs of the edit: what comes before the playhead, and what comes after. */
    fun split() {
        val now = edit ?: return
        val from = track ?: return
        if (saving || !canSplit) return
        val at = playhead
        saving = true
        viewModelScope.launch {
            val first = audio.saveAsNewSong(now.slice(0, at), basedOn = from.id, title = "${from.title} (1)")
            if (first !is SoundSaved.Done) {
                failed("The song could not be split. Nothing was changed.")
                return@launch
            }
            when (audio.saveAsNewSong(now.slice(at, now.frames), basedOn = from.id, title = "${from.title} (2)")) {
                is SoundSaved.Done -> finish("Saved as two new songs. \"${from.title}\" is still there.")
                else -> failed("Only the first half could be saved, as \"${from.title} (1)\".")
            }
        }
    }

    /** The user chose to write over the song. Android has its own question about that, which comes first. */
    fun askToReplace() {
        val from = track ?: return
        if (saving) return
        val question = library.writeRequest(listOf(from.id))
        if (question == null) {
            say("This phone does not let Mellow write over a song.")
            return
        }
        sheet = null
        writeQuestion = question
    }

    /** The screen has put [writeQuestion] to the user. It is not to be put again. */
    fun onWriteQuestionShown() {
        writeQuestion = null
    }

    /** What the user told Android about changing the file. */
    fun onWriteAnswered(allowed: Boolean) {
        val now = edit ?: return
        val from = track ?: return
        if (!allowed) {
            say("The song was left as it was.")
            return
        }
        if (saving) return
        saving = true
        // Shown for as long as the writing takes, as it is when saving a new song. Nothing else is taken up meanwhile.
        preview?.pause()
        sheet = EditorSheet.Save
        viewModelScope.launch {
            // If the song is playing it is closed while it is written over, and opened again after.
            playback.letGo(setOf(from.id))
            val result = try {
                audio.replaceSound(from.id, now)
            } finally {
                playback.pickUp()
            }
            when (result) {
                is SoundSaved.Done -> {
                    // The player holds the song as it was described before: another length.
                    playback.refresh(library.tracksById(listOf(from.id)))
                    finish("\"${from.title}\" now holds the edit.")
                }
                SoundSaved.NotAllowed -> failed("Android did not allow the song to be changed. It was left as it was.")
                SoundSaved.Failed -> failed("The song could not be changed. It was left as it was.")
            }
        }
    }

    private fun finish(message: String) {
        close()
        say(message)
    }

    private fun failed(message: String) {
        saving = false
        sheet = null
        say(message)
    }

    companion object {
        /** The marks are never closer together than this many frames, about a tenth of a second. */
        const val MinMarked = 4

        private const val MostSteps = 100
        private const val RunUpMs = 1_500L
        private const val NoticeMs = 3_200L

        /** How long the page takes to slide away, with room to spare. */
        private const val LeavingMs = 600L
        private const val TypingMs = 250L
        private const val SongsShown = 200

        fun factory(
            library: LibraryRepository,
            audio: SongAudioEditor,
            playback: PlaybackController,
            makePreview: () -> SoundPreview,
        ): ViewModelProvider.Factory = viewModelFactory { initializer { EditorViewModel(library, audio, playback, makePreview) } }
    }
}
