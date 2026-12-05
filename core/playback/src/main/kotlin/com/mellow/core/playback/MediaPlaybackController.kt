package com.mellow.core.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.mellow.core.model.Artwork
import com.mellow.core.model.RepeatMode
import com.mellow.core.model.Track
import com.mellow.core.playback.service.AudioLevelMeter
import com.mellow.core.playback.service.AudioSpectrum
import com.mellow.core.playback.service.PlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * [PlaybackController] backed by a Media3 `MediaController` bound to [PlaybackService].
 *
 * Connecting is asynchronous. Commands issued before the connection is up are queued and
 * run the moment it is, so callers never have to care whether the service has started.
 *
 * The player is the only record of what is queued. A track is packed into its media item
 * whole and unpacked again when it comes round to play, so nothing here keeps a second
 * copy of the queue that could fall out of step with the service.
 *
 * The player's list is kept in the order it will play. That one rule is what makes the
 * user's own queue simple: "play next" is an insertion after the current track, the queue
 * on screen is the list read from there on, and reordering it is moving an item. It is
 * also why shuffle is done here and not by the player. The player shuffles by walking its
 * list in a secret order, and drops anything added later at a random place in it, so a
 * song asked for next would play whenever it happened to come up. Here shuffle means
 * putting what is still to come in a random order, once, and leaving the user's queue at
 * the front of it; turning it off puts the list back in its own order around the track
 * that is on. Each item carries what is needed for that: where it stands in the list it
 * came from, or that the user queued it.
 *
 * The player forgets everything when the app is closed, so what is on is also written
 * down as it changes ([SessionStore]). The next time, it is read back before anything
 * else: [state] shows the same track, paused, without the player having been started, and
 * when the player does start it is handed the same list at the same spot. It is handed it
 * unopened. No file is touched and nothing appears among the phone's notifications until
 * the user asks for the music.
 *
 * A long list is never held whole. The player is handed the part of it that has been
 * read, and the rest is read as it gets there, by the list's name ([QueueTails]). The name
 * is written down with everything else, and what is written down of the list itself is
 * only the stretch around where it had got to. So after the app has been closed the
 * reading is taken up again from the name: in the list's own order, from where that
 * stretch leaves off; shuffled, from the top, passing over what the player already holds
 * and what had been played.
 *
 * @param tails how to read a list from its name. See [QueueTails].
 */
class MediaPlaybackController(context: Context, private val tails: QueueTails) : PlaybackController {

    private val context = context.applicationContext
    private var connecting: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val pending = ArrayDeque<(MediaController) -> Unit>()

    /**
     * Shuffle and repeat are the user's settings, not the queue's: they are written down
     * each time they change and given back to the player when it starts, so a choice made
     * yesterday still holds today.
     */
    private val settings = this.context.getSharedPreferences("playback", Context.MODE_PRIVATE)

    /** Lives as long as the process, like the controller itself. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Reads the rest of the list that is on. Null when there is no more of it, or it has no name to be read by. */
    private var feed: Feed? = null

    /** Which list the current queue was started from. The player itself has no notion of this. */
    private var source: String? = null
    private var sourceLabel: String? = null

    /** The user's setting. The player's own shuffle is never switched on: see the class comment. */
    private var shuffle = settings.getBoolean(KeyShuffle, false)

    /**
     * How far the list that was put on has got: the place in it of the last of its tracks
     * to play. While one of the user's own songs is on, this is what remembers where the
     * list is to carry on from.
     */
    private var lastPlace = -1

    /**
     * The player may hold only part of what has been read of the list that is on: it was
     * put back from what was written down, which is the stretch around where it had got
     * to and no more. The list's own order cannot then be had by sorting what the player
     * holds, nor a shuffle of the whole list by shuffling it. Both go back to the list
     * itself: see [setShuffle]. And the list is from then on being read a second time,
     * which what is taken from each page has to allow for: see [heldBy].
     *
     * It stops being so when the end of the list is reached and what the player lacks is
     * put in: see [fillIn].
     */
    private var partial = false

    /**
     * For a shuffled list: the tracks that have been played and that the player no longer
     * holds, by id. What it does hold says the rest. Only a list that was put back from
     * what was written down has any: see [SavedSession.heard].
     */
    private val heard = HashSet<String>()

    /**
     * Counts the lists that have been put on. Something that waits (a press held back
     * until a reading is done) looks at it again afterwards, to tell whether the list it
     * was waiting on is still the one that is on.
     */
    private var listsPutOn = 0

    /** Gives each track the user queues a number of its own. Starts from the clock so that numbers from an earlier run are not handed out again. */
    private var lastQueued = System.currentTimeMillis()

    private val _upNext = MutableStateFlow(UpNext())
    override val upNext: StateFlow<UpNext> = _upNext.asStateFlow()

    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val store = SessionStore(this.context)

    /** One at a time, in the order asked: a session written late must never land on top of a newer one. */
    private val storage = Dispatchers.IO.limitedParallelism(1)

    /**
     * What is on, as last written down: read from storage when the app starts, and kept
     * in step with the player from then on. It is what [state] shows while the player is
     * not running, and what the player is handed when it starts.
     */
    private var resting: SavedSession? = null

    /** Reading [resting] back from storage. Everything that depends on it waits for this. */
    private val recall: Job = scope.launch {
        val saved = withContext(storage) { store.read() }
        resting = saved
        if (controller == null) _state.value = restingState()
    }

    /** A session waiting to be written down, held back a moment in case another change follows it. */
    private var writing: Job? = null

    /**
     * The session that was put back on had played to its end. A player that has only been
     * handed a list does not know that, so it is remembered here, until the user moves
     * anywhere in it: see [atTheEnd].
     */
    private var putBackFinished = false

    override suspend fun recalled() = recall.join()

    override val position: Flow<Long> = flow {
        while (true) {
            val player = controller
            emit(player?.currentPosition?.coerceAtLeast(0L) ?: resting?.positionMs ?: 0L)
            delay(if (player?.isPlaying == true) PlayingPollMs else IdlePollMs)
        }
    }

    override fun positionNow(): Long = controller?.currentPosition?.coerceAtLeast(0L) ?: resting?.positionMs ?: 0L

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            // Something outside the app (a watch, a car) asked the player itself to
            // shuffle. It is given what it meant: shuffle, done the way it is done here.
            if (player.shuffleModeEnabled) {
                player.shuffleModeEnabled = false
                if (!shuffle) setShuffle(player, on = true)
            }
            // Moved, by whatever means: wherever it is now, it is no longer at the end of what was put back.
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY)) putBackFinished = false
            // Sound is coming out, so whatever could not be read before is behind it.
            if (player.isPlaying) failedInARow = 0
            publish(player)
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) publishUpNext(player)
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                )
            ) {
                // A pause is written at once: it is very often the last thing done before the app is put away.
                writeDown(player, atOnce = events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !player.isPlaying)
            }
            topUp(player, events)
        }

        /**
         * A file that cannot be played (cut short, of a kind the phone cannot read, gone
         * since the list was made) stops the player where it stands. One bad file should
         * not end the music, so the next one is tried. Not for ever: after a few in a row
         * something else is wrong, and the player is left stopped on the last of them.
         */
        override fun onPlayerError(error: PlaybackException) {
            val player = controller ?: return
            if (lettingGo || ++failedInARow > SkippedInARow) return
            val next = player.nextMediaItemIndex
            if (next == C.INDEX_UNSET) return
            player.seekToDefaultPosition(next)
            player.prepare()
        }
    }

    /** How many tracks running the player has failed to open. See the listener's onPlayerError. */
    private var failedInARow = 0

    override fun audioLevel(): Float = AudioLevelMeter.current()

    override fun audioSpectrum(into: FloatArray): Boolean = AudioSpectrum.read(into)

    override fun connect() {
        if (controller != null || connecting != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) = onServiceGone()
            })
            .buildAsync()
        connecting = future
        future.addListener(
            {
                val connected = runCatching { future.get() }.getOrNull()
                if (connected == null) {
                    connecting = null
                    return@addListener
                }
                scope.launch {
                    // What was on goes back on first, so that everything after this finds
                    // the player as the user left it: a waiting "play" most of all.
                    putBackOn(connected)
                    connecting = null
                    // The service went away while that was being done.
                    if (!connected.isConnected) return@launch
                    controller = connected
                    connected.shuffleModeEnabled = false
                    connected.repeatMode = settings.getInt(KeyRepeat, Player.REPEAT_MODE_OFF)
                    connected.addListener(listener)
                    publish(connected)
                    publishUpNext(connected)
                    // The list was put back before anyone was listening for it, so nothing
                    // has asked whether it is nearly out. That is asked here, the once, and
                    // before whatever was waiting: a press that came with the connection
                    // then finds the reading under way, and can wait for it. See [startOver].
                    // Not for a shuffled list: finding what is left of one can mean going
                    // through all of it, which is not done for an app that was only opened.
                    // It is read when it starts to play. See [topUp].
                    if (!shuffle) topUpIfLow(connected)
                    while (pending.isNotEmpty()) pending.removeFirst().invoke(connected)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    /**
     * Hands a player that has just started the session that was on when the last one
     * stopped. Only an empty player: one that already holds something knows better.
     *
     * The tracks are set and nothing more. The player does not open them until it is told
     * to play, so being put back on costs no more than a list.
     */
    private suspend fun putBackOn(player: MediaController) {
        recall.join()
        val saved = resting ?: return
        if (player.mediaItemCount > 0) return
        val here = withContext(storage) { store.stillOnPhone(saved) }
        if (!player.isConnected || player.mediaItemCount > 0) return
        if (here !== saved) {
            resting = here
            withContext(NonCancellable + storage) { store.write(here) }
        }
        if (here == null || !player.isConnected) return
        source = here.source
        sourceLabel = here.sourceLabel
        lastPlace = here.lastPlace
        // Numbers given out from now on must be new ones, even if the clock has been put back.
        lastQueued = maxOf(lastQueued, here.items.maxOf(SavedItem::queued))
        putBackFinished = here.finished
        // The list goes back as it stood. Should the setting say otherwise (it was changed
        // in the last moment before the app went, after this was written), the setting
        // gives way: everything here counts on the two agreeing.
        val stood = here.shuffled
        if (stood != null && stood != shuffle) {
            shuffle = stood
            settings.edit().putBoolean(KeyShuffle, stood).apply()
        }
        partial = true
        listsPutOn++
        heard.clear()
        if (shuffle) heard += here.heard
        // The rest of the list is found again by its name. Shuffled, it is read from the
        // top: what the player is handed here and what had been played are passed over,
        // and what remains is every track still owed. In its own order it is read on
        // from the last of its tracks that is handed back.
        val list = here.source?.let { tails.of(it) }
        feed = if (list == null) {
            null
        } else if (shuffle) {
            Feed(list, loaded = 0)
        } else {
            val last = here.items.filter { it.queued == 0L && it.place != Int.MAX_VALUE }.maxByOrNull(SavedItem::place)
            val place = last?.place ?: here.lastPlace.takeIf { it != Int.MAX_VALUE } ?: -1
            readingOnAfter(list, last?.track?.id, next = place + 1)
        }
        player.setMediaItems(here.items.map { it.track.toMediaItem(place = it.place, queued = it.queued) }, here.index, here.positionMs)
    }

    /**
     * A reading of [list] in its own order, to carry on after the last of its tracks the
     * player holds.
     *
     * It begins a little before where that track stood, which is where it nearly always
     * still is: one page then finds it. What happens when it is not there is in [readOn].
     *
     * @param last that track, by id. Null when the player holds none of the list's tracks
     *   to go by, and there is only the place.
     * @param next the place the list is to carry on from, as the player's tracks are numbered.
     * @param drift how far that numbering is known to stand from the list as it is now.
     */
    private fun readingOnAfter(list: QueueTail, last: String?, next: Int, drift: Int = 0): Feed {
        val at = (next - drift).coerceAtLeast(0)
        val feed = if (last == null) {
            Feed(list, loaded = at)
        } else {
            Feed(list, loaded = (at - ResumeOverlap).coerceAtLeast(0), after = last, byPlace = at)
        }
        feed.drift = drift
        return feed
    }

    /**
     * Writes down what is on, a moment from now. Changes come in bursts (a new queue is a
     * new list, a new track and a new position at once), and only the last of a burst is
     * worth keeping.
     */
    private fun writeDown(player: Player, atOnce: Boolean = false) {
        writing?.cancel()
        writing = scope.launch {
            if (!atOnce) delay(WriteDownAfterMs)
            while (true) {
                if (controller !== player) return@launch
                val session = sessionOf(player)
                resting = session
                // Once it is being written it is written, whatever happens to this job.
                withContext(NonCancellable + storage) { store.write(session) }
                // While it plays, how far it has got is written again every so often, so
                // that being stopped without warning costs seconds of a song and not all of it.
                if (!player.isPlaying) return@launch
                delay(CheckpointMs)
            }
        }
    }

    /** What is on in [player] now, as it would be written down. Null when nothing is. */
    private fun sessionOf(player: Player): SavedSession? {
        val count = player.mediaItemCount
        val current = player.currentMediaItemIndex
        if (count == 0 || current !in 0 until count) return null
        // A list can be thousands long. What is kept is the part around where it has got to.
        val from = (current - KeptBehind).coerceAtLeast(0)
        val until = (current + 1 + KeptAhead).coerceAtMost(count)
        val items = ArrayList<SavedItem>(until - from)
        var index = -1
        for (at in from until until) {
            val item = player.getMediaItemAt(at)
            val track = item.toTrack() ?: continue
            if (index < 0 && at >= current) index = items.size
            items += SavedItem(track, item.place(), item.queued())
        }
        if (items.isEmpty()) return null
        // In a shuffled list, what stands before the part that is kept has been played.
        // Its tracks are remembered by id alone, with those remembered already: enough to
        // keep them from being dealt again when the rest of the list is read.
        val played: List<String> = if (shuffle) {
            val ids = HashSet<String>(heard)
            for (at in 0 until from) ids += player.getMediaItemAt(at).mediaId
            ArrayList<String>(ids)
        } else {
            emptyList()
        }
        return SavedSession(
            items = items,
            index = if (index < 0) items.lastIndex else index,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            source = source,
            sourceLabel = sourceLabel,
            lastPlace = lastPlace,
            finished = atTheEnd(player),
            shuffled = shuffle,
            heard = played,
        )
    }

    /** Whether [player] has played everything it was given and stopped, in this run of the app or the one before. */
    private fun atTheEnd(player: Player): Boolean = player.playbackState == Player.STATE_ENDED || putBackFinished

    /** [state] for when the player is not running: what was on, paused. */
    private fun restingState(): PlaybackState {
        val repeat = settings.getInt(KeyRepeat, Player.REPEAT_MODE_OFF).toRepeatMode()
        val saved = resting ?: return PlaybackState(shuffle = shuffle, repeat = repeat)
        return PlaybackState(
            track = saved.track,
            isPlaying = false,
            durationMs = saved.track.durationMs,
            shuffle = shuffle,
            repeat = repeat,
            source = saved.source,
            // As the player counts them: repeating the whole list joins its ends, repeating one track does not.
            hasNext = saved.index < saved.items.lastIndex || repeat == RepeatMode.All,
            hasPrevious = saved.index > 0 || repeat == RepeatMode.All,
        )
    }

    private fun Int.toRepeatMode(): RepeatMode = when (this) {
        Player.REPEAT_MODE_ALL -> RepeatMode.All
        Player.REPEAT_MODE_ONE -> RepeatMode.One
        else -> RepeatMode.Off
    }

    /**
     * Plays. A player that was handed its list unopened (see [putBackOn]), or that stopped
     * on a file it could not read, opens the track first: otherwise it would agree to play
     * and stay silent. Not while a file is being rewritten, though; [pickUp] opens it
     * again when that is done.
     */
    private fun start(player: Player) {
        if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0 && !lettingGo) player.prepare()
        player.play()
    }

    override fun play(queue: List<Track>, startIndex: Int?, source: String?, sourceLabel: String?) {
        if (queue.isEmpty()) return
        send { player ->
            // Said here and not before: a player still starting up is first handed the
            // session that was on last time, and that would put its source over this one.
            this@MediaPlaybackController.source = source
            this@MediaPlaybackController.sourceLabel = sourceLabel
            // A new queue: whatever was feeding the old one is done, even mid-request. If
            // this one's name says where it comes from, it is read on from the end of what
            // was handed over. A list handed over whole finds nothing there, the once.
            feed = source?.let { tails.of(it) }?.let { Feed(it, loaded = queue.size) }
            partial = false
            listsPutOn++
            heard.clear()
            lastPlace = -1
            val items = queue.mapIndexed { place, track -> track.toMediaItem(place = place) }
            val start = startIndex?.coerceIn(0, queue.lastIndex) ?: if (shuffle) Random.nextInt(queue.size) else 0
            // What the user queued themselves stays queued, whatever else is put on. But
            // not the very song this starts on: it is playing now, not waiting to.
            val kept = queuedAhead(player).filter { it.mediaId != items[start].mediaId }
            if (shuffle) {
                // The one it starts on, the user's queue, then everything else in a random order.
                val rest = items.filterIndexed { index, _ -> index != start }.shuffled()
                player.setMediaItems(listOf(items[start]) + kept + rest, 0, 0L)
            } else {
                player.setMediaItems(items.subList(0, start + 1) + kept + items.subList(start + 1, items.size), start, 0L)
            }
            player.prepare()
            player.play()
        }
    }

    override fun playNext(tracks: List<Track>) = enqueue(tracks, atFront = true)

    override fun addToQueue(tracks: List<Track>) = enqueue(tracks, atFront = false)

    private fun enqueue(tracks: List<Track>, atFront: Boolean) {
        val wanted = tracks.distinctBy(Track::id)
        if (wanted.isEmpty()) return
        send { player ->
            if (player.mediaItemCount == 0 || player.currentMediaItem == null) {
                // Nothing is on, so the queue is the music: the first starts and the rest wait behind it.
                source = QueueSource.Queue
                sourceLabel = null
                feed = null
                partial = false
                listsPutOn++
                heard.clear()
                player.setMediaItems(wanted.map { it.toMediaItem(queued = ++lastQueued) }, 0, 0L)
                player.prepare()
                player.play()
                return@send
            }
            // The track that is on cannot follow itself.
            val current = player.currentMediaItem?.mediaId
            val joining = wanted.filter { it.id != current }
            if (joining.isEmpty()) return@send
            // One that is already coming up is moved, not played twice. Backwards, so
            // that taking one out does not shift the ones still to be looked at.
            val ids = joining.mapTo(HashSet(), Track::id)
            for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
                if (player.getMediaItemAt(index).mediaId in ids) player.removeMediaItem(index)
            }
            val first = player.currentMediaItemIndex + 1
            val at = if (atFront) first else first + queuedAhead(player).size
            player.addMediaItems(at, joining.map { it.toMediaItem(queued = ++lastQueued) })
            // It had played to the end of everything and stopped: what was just queued is what it plays now.
            if (atTheEnd(player)) {
                player.seekToDefaultPosition(first)
                start(player)
            }
        }
    }

    override fun moveQueued(from: Int, to: Int) = send { player ->
        val first = player.currentMediaItemIndex + 1
        val count = queuedAhead(player).size
        if (first > 0 && from != to && from in 0 until count && to in 0 until count) player.moveMediaItem(first + from, first + to)
    }

    override fun removeQueued(key: String) = send { player ->
        val index = indexOf(player, key)
        if (index > player.currentMediaItemIndex) player.removeMediaItem(index)
    }

    override fun clearQueued() = send { player ->
        val first = player.currentMediaItemIndex + 1
        val count = queuedAhead(player).size
        if (first > 0 && count > 0) player.removeMediaItems(first, first + count)
    }

    override fun skipTo(key: String) = send { player ->
        val target = indexOf(player, key)
        val current = player.currentMediaItemIndex
        if (target <= current) return@send
        val first = current + 1
        val count = queuedAhead(player).size
        if (target < first + count) {
            // One of the user's queue: it comes to the front, and the others keep waiting behind it.
            if (target != first) player.moveMediaItem(target, first)
            player.seekToDefaultPosition(first)
        } else {
            // One from further on. The user's queue is carried along, to play after it.
            if (count > 0) player.moveMediaItems(first, first + count, target - count + 1)
            player.seekToDefaultPosition(target - count)
        }
        start(player)
    }

    /** The user's own queue: every item straight after the current one that they queued, as far as those run. */
    private fun queuedAhead(player: Player): List<MediaItem> {
        val current = player.currentMediaItemIndex
        if (current < 0) return emptyList()
        val queued = ArrayList<MediaItem>()
        for (index in current + 1 until player.mediaItemCount) {
            val item = player.getMediaItemAt(index)
            if (item.queued() == 0L) break
            queued += item
        }
        return queued
    }

    /** Where in the player's list the item [key] names is now, or -1. */
    private fun indexOf(player: Player, key: String): Int {
        for (index in player.currentMediaItemIndex + 1 until player.mediaItemCount) {
            if (player.getMediaItemAt(index).key() == key) return index
        }
        return -1
    }

    /**
     * Turns shuffle on or off by putting what is still to come in order: a random one, or
     * the list's own. The track that is on is never touched, so the music does not stop,
     * and the user's queue stays where it is, straight after it.
     *
     * When the player holds all that has been read of the list, that is a matter of
     * putting what it holds in order. When it holds only part ([partial]), what it holds
     * is put in order all the same, and the list is read again for the rest: from the
     * top for a shuffle, which is of every track in the list, and from the track that is
     * on for the list's own order.
     */
    private fun setShuffle(player: Player, on: Boolean) {
        shuffle = on
        settings.edit().putBoolean(KeyShuffle, on).apply()
        // Either way it is a new deal: shuffled, everything is to come again, and in
        // order nothing is passed over for having been played.
        heard.clear()
        val current = player.currentMediaItemIndex
        val count = player.mediaItemCount
        if (current < 0 || count == 0) return
        val all = List(count) { player.getMediaItemAt(it) }
        val queuedCount = queuedAhead(player).size
        val playing = all[current]
        // Every track of the list that was put on, bar the one playing: the ones already
        // heard as much as the ones to come. Tracks the user queued and has heard are let go.
        val others = all.filterIndexed { index, item -> index != current && item.queued() == 0L }
        // The list itself, to be read again: only when the player holds part of it.
        val list = if (partial) source?.let { tails.of(it) } else null

        if (on) {
            // All of them are to come, in a random order.
            player.replaceMediaItems(current + 1 + queuedCount, count, others.shuffled())
            if (current > 0) player.removeMediaItems(0, current)
            // And all the tracks the player does not hold: the list is read from the top,
            // and whatever of it is not here is mixed in as it comes.
            if (list != null) feed = Feed(list, loaded = 0)
        } else {
            // Back around the track that is on: what stands before it in the list goes
            // before it, what stands after goes after. If one of the user's own songs
            // is on, the list carries on from the last of its tracks that played.
            val place = if (playing.queued() == 0L) playing.place() else lastPlace + 1
            val sorted = others.sortedBy { it.place() }
            var after = sorted.filter { it.place() >= place }
            if (list != null && place >= 0 && place < Int.MAX_VALUE) {
                // What the player holds of the rest has tracks missing from it, here and
                // there. Only the run that follows on unbroken from the track that is on
                // is the list's own order; it is kept, and from its end the list is read.
                var next = if (playing.queued() == 0L) place + 1 else place
                val run = ArrayList<MediaItem>()
                for (item in after) {
                    if (item.place() > next) break
                    run += item
                    next = maxOf(next, item.place() + 1)
                }
                after = run
                // The last of the list's tracks that is kept, to read on after: the end of
                // that run, or the track that is on. With one of the user's own songs on
                // and nothing kept after it, the track the list had got to, if it is held.
                val last = run.lastOrNull()
                    ?: playing.takeIf { it.queued() == 0L }
                    ?: sorted.lastOrNull { it.place() == place - 1 }
                feed = readingOnAfter(list, last?.mediaId, next, drift = feed?.drift ?: 0)
            }
            player.replaceMediaItems(current + 1 + queuedCount, count, after)
            player.replaceMediaItems(0, current, sorted.filter { it.place() < place })
        }
        // Written down now. Nothing else may: with one track on, a switch of shuffle
        // changes nothing in the player's list, and it is the list changing that gets
        // things written. What is written says how the list stands, and when a session
        // is put back that is taken over the setting.
        writeDown(player, atOnce = true)
    }

    override fun removeFromQueue(trackIds: Set<String>) {
        if (trackIds.isEmpty()) return
        send { player ->
            // Backwards, so removing one does not shift the ones still to be checked.
            for (index in player.mediaItemCount - 1 downTo 0) {
                if (player.getMediaItemAt(index).mediaId in trackIds) player.removeMediaItem(index)
            }
        }
    }

    override fun refresh(tracks: Collection<Track>) {
        if (tracks.isEmpty()) return
        val changed = tracks.associateBy(Track::id)
        send { player ->
            for (index in 0 until player.mediaItemCount) {
                val item = player.getMediaItemAt(index)
                val track = changed[item.mediaId] ?: continue
                // Same file, new description: the player swaps the item without stopping it.
                player.replaceMediaItem(index, track.toMediaItem(place = item.place(), queued = item.queued()))
            }
            // What is published was unpacked from the old item; unpack it again.
            _state.value = _state.value.copy(track = _state.value.track?.let { changed[it.id] ?: it })
            publishUpNext(player)
        }
    }

    /** True between [letGo] and [pickUp], if the player really did have to let go. */
    private var lettingGo = false

    override fun letGo(trackIds: Set<String>) {
        val player = controller ?: return
        if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_IDLE) return
        val current = player.currentMediaItem?.mediaId
        val next = if (player.hasNextMediaItem()) player.getMediaItemAt(player.nextMediaItemIndex).mediaId else null
        if (current !in trackIds && next !in trackIds) return
        lettingGo = true
        // Releases what is loaded and keeps the queue, the position and whether it was playing.
        player.stop()
    }

    override fun pickUp() {
        if (!lettingGo) return
        lettingGo = false
        controller?.prepare()
    }

    override fun togglePlayPause() = send { player ->
        when {
            // Also while a track is still being opened: it is on its way to playing, and the press means stop.
            player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) -> player.pause()
            // Finished the queue: the same button starts it over.
            atTheEnd(player) -> startOver(player)
            else -> start(player)
        }
    }

    /**
     * Starts what is on over from its top, the player having played to the end of it.
     *
     * With a session that was put back, neither "the end" nor "the top" can be taken on
     * trust. The player was handed the stretch of the list that was written down: the
     * list may go on past it, and almost certainly begins before it. Both are settled by
     * reading the list ([readOn], and [fillIn] at its end), which takes a moment. So the
     * press asks for that, waits for it, and then does what it finds: goes on into what
     * the list still had, or starts the whole list over from its first track.
     */
    private fun startOver(player: Player) {
        val reading = feed
        if (!partial || reading == null) {
            player.seekToDefaultPosition(0)
            start(player)
            return
        }
        reading.wholeWanted = true
        if (!reading.busy) readOn(reading)
        val list = listsPutOn
        val on = player.currentMediaItem?.mediaId
        val held = player.mediaItemCount - player.currentMediaItemIndex
        val job = reading.reading
        scope.launch {
            job?.join()
            reading.wholeWanted = false
            // Another list was put on while this waited: the press was for the one before.
            if (controller !== player || listsPutOn != list || player.mediaItemCount == 0) return@launch
            // Or the player has moved on by itself: something was queued and is playing.
            if (player.currentMediaItem?.mediaId != on) return@launch
            val current = player.currentMediaItemIndex
            if (player.mediaItemCount - current > held) {
                // More of the list has come in after the track it stopped on.
                player.seekToDefaultPosition(current + 1)
            } else {
                player.seekToDefaultPosition(0)
            }
            start(player)
        }
    }

    /*
     * Moving about is always asked for by place ("go to item 4", "go to 0:31 of item 3"),
     * never by the player's shorthands for the same thing ("the next one", "0:31 of this
     * one"). The shorthands are only accepted while the player reckons they make sense,
     * and its reckoning runs behind: for a moment after it has been handed a list it still
     * believes it has none, and until a track has been opened it will not seek within it.
     * Both are exactly where a player that has just had its last session put back stands,
     * and a press that arrived with it would be dropped without a word. Going by place is
     * accepted at any time, and means the same.
     */

    override fun next() = send { player ->
        val to = player.nextMediaItemIndex
        if (to != C.INDEX_UNSET) player.seekToDefaultPosition(to)
    }

    /** Restarts the track if it is under way, otherwise steps back one, as music players do. */
    override fun previous() = send { player ->
        if (player.mediaItemCount == 0) return@send
        val before = player.previousMediaItemIndex
        if (before == C.INDEX_UNSET || player.currentPosition > player.maxSeekToPreviousPosition) {
            player.seekTo(player.currentMediaItemIndex, 0L)
        } else {
            player.seekToDefaultPosition(before)
        }
    }

    override fun previousTrack() = send { player ->
        val before = player.previousMediaItemIndex
        if (before != C.INDEX_UNSET) player.seekToDefaultPosition(before)
    }

    override fun seekTo(positionMs: Long) = send { player ->
        if (player.mediaItemCount > 0) player.seekTo(player.currentMediaItemIndex, positionMs)
    }

    override fun toggleShuffle() = send { player ->
        setShuffle(player, on = !shuffle)
        publish(player)
    }

    override fun cycleRepeat() = send { player ->
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun send(command: (MediaController) -> Unit) {
        val player = controller
        if (player != null) {
            command(player)
        } else {
            pending.addLast(command)
            connect()
        }
    }

    /**
     * Reads the list on when the player is about to run out of it.
     *
     * In order, that is when the last few tracks are reached. In shuffle the tracks not
     * read yet ought to have their chance of coming up soon, so there is no waiting for
     * the end: each track that starts pulls one more page in, mixed into what is to come.
     * A shuffled list of which the player holds only part is read on when it runs low as
     * well. It may have been put back with nothing left to come, and then no track would
     * ever start to pull the next page in.
     */
    private fun topUp(player: Player, events: Player.Events) {
        val feed = feed ?: return
        if (feed.busy) return

        val moved = events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
        // A list that was put back is asked about when it starts to play as well. It may
        // have been handed back with next to nothing left, and what a list still has to
        // give is not gone into while it lies still: see [connect] and [readOn].
        val started = partial && player.isPlaying && events.contains(Player.EVENT_IS_PLAYING_CHANGED)
        val low = nearlyOut(player) && (moved || started || events.contains(Player.EVENT_TIMELINE_CHANGED))
        // A shuffled list that was put back is left alone until the music is asked for:
        // being handed its list back is itself something the player reports.
        val awake = !partial || player.playWhenReady
        val wanted = if (shuffle) awake && (moved || (partial && low)) else low
        if (wanted) readOn(feed)
    }

    /**
     * The same, asked outright and not on the player's word that something changed. For a
     * list that was changed with nobody listening, which is how a session is put back on:
     * see [connect].
     */
    private fun topUpIfLow(player: Player) {
        val feed = feed ?: return
        if (!feed.busy && nearlyOut(player)) readOn(feed)
    }

    private fun nearlyOut(player: Player): Boolean = player.mediaItemCount - 1 - player.currentMediaItemIndex <= TopUpWithin

    /**
     * Reads the list on and gives the player what is new in it: at the end of its own
     * list in order, mixed in among what is to come in shuffle.
     *
     * A page can hold nothing new: a shuffled list read again from the top is mostly
     * tracks already dealt. Such a page is passed over and the next is read, until one
     * has something in it or the list ends. Nothing else would ask again, if the player
     * were left with nothing to play.
     *
     * A reading taken up again in the list's own order has first to find its place: the
     * track it is to carry on after ([Feed.after]). The place that track had is no guide
     * once the list has changed, and it changes while the app is closed: songs are added
     * to it, and songs leave the phone. So the track is looked for by what it is. Near
     * where it stood first, which is one page; if it is not there, through the list from
     * its top. If it is nowhere in the list any more, the reading carries on after the
     * last of the player's tracks that is, and failing even that, from the place it had.
     * Until it is found nothing is taken, for what stands before it has been played.
     *
     * When the end is reached of a list the player holds only part of, the part is made
     * whole ([fillIn]): at once if the music is playing or a press is waiting on it, and
     * otherwise when either comes about. That is a reading of the whole list, and it is
     * not done for a player that lies still.
     */
    private fun readOn(feed: Feed) {
        feed.busy = true
        feed.reading = scope.launch {
            var fresh = emptyList<MediaItem>()
            var ended = feed.atEnd
            var pages = 0
            var held: Held? = null
            while (fresh.isEmpty() && !ended) {
                val page = pageOf(feed.tail, feed.loaded)
                // The queue was replaced while this page was being read: it belongs to nobody.
                if (this@MediaPlaybackController.feed !== feed) return@launch
                val live = controller
                if (page == null || live == null) {
                    // It could not be read just now. That is not the end of the list: it is
                    // asked for again when the next track starts.
                    feed.busy = false
                    return@launch
                }
                // What the player holds, looked at the once for every page of this reading.
                val has = held ?: heldBy(live, withHeard = true).also { held = it }
                val sought = feed.after
                val found = if (sought == null) -1 else page.indexOfFirst { it.id == sought }
                when {
                    // This many pages running without one new track: no list goes on like
                    // that, and one that seems to is not being read as it should.
                    ++pages > PagesAtOnce -> ended = true
                    // An empty page is the end of the list.
                    sought == null && page.isEmpty() -> ended = true
                    // The ordinary page, or the one with the track that was looked for:
                    // what follows that track is what the list carries on with.
                    sought == null || found >= 0 -> {
                        feed.after = null
                        fresh = freshOf(page, feed, has, offset = feed.loaded, from = found + 1)
                        feed.loaded += page.size
                    }
                    // Not near where it stood. The list is gone through from its top.
                    !feed.fromTheTop -> {
                        feed.fromTheTop = true
                        feed.loaded = 0
                    }
                    // Not in this page. Where the last of the player's own tracks stands is
                    // noted as the pages go by, in case the one looked for is in none of them.
                    page.isNotEmpty() -> {
                        for (index in page.indices) {
                            val place = has.places[page[index].id] ?: continue
                            feed.byPlace = feed.loaded + index + 1
                            if (place != Int.MAX_VALUE) feed.drift = place - (feed.loaded + index)
                        }
                        feed.loaded += page.size
                    }
                    // The whole list has been gone through and it is not there.
                    else -> {
                        feed.after = null
                        feed.loaded = feed.byPlace
                    }
                }
            }
            val live = controller
            if (live != null && fresh.isNotEmpty()) {
                // A session put back as having played to its end had only played to the end of
                // what was written down. There is more of the list now, and playing goes on into it.
                putBackFinished = false
                if (shuffle) mixIn(live, fresh) else live.addMediaItems(fresh)
            }
            if (ended) {
                feed.atEnd = true
                var done = !partial
                if (!done && (feed.wholeWanted || live?.playWhenReady == true)) {
                    // Until that is done the reading is not over, and nothing else starts one.
                    done = fillIn(feed)
                    if (this@MediaPlaybackController.feed !== feed) return@launch
                    // It could not be read. It is tried again, though not for ever: after a
                    // few times the player goes on holding its part, as it would have before.
                    if (!done && ++feed.fillsFailed >= FillTries) done = true
                }
                // Not whole yet: left lying still, or it could not be read. The reading is
                // kept, and the next thing to ask of it finds only this left to do.
                if (done) this@MediaPlaybackController.feed = null
            }
            feed.busy = false
        }
    }

    /** One page of [list] from [offset], or null if it could not be read just now. */
    private suspend fun pageOf(list: QueueTail, offset: Int): List<Track>? = try {
        list(offset)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * Makes whole a list of which the player holds only part, once its end has been
     * reached: the list is read through once more from its top, and every track of it the
     * player does not hold is put in behind the track that is on. Those are the tracks
     * that came before the stretch that was written down, and in a shuffle the ones that
     * had been played.
     *
     * From then on the player holds the list as it would had the app never been closed.
     * Starting it over starts it from its first track, repeating it goes round all of
     * it, and shuffle and the list's own order are once more a matter of putting in order
     * what is held.
     *
     * Nothing is given to the player until the whole list has been read: a reading that
     * fails part of the way leaves everything as it was, to be tried again.
     *
     * @return whether it was done. Not if the list could not be read, nor if another list
     *   was put on meanwhile.
     */
    private suspend fun fillIn(feed: Feed): Boolean {
        val missing = ArrayList<MediaItem>()
        var held: Held? = null
        var offset = 0
        var pages = 0
        while (pages++ < PagesAtOnce) {
            val page = pageOf(feed.tail, offset)
            if (this.feed !== feed) return false
            val live = controller
            if (page == null || live == null) return false
            if (page.isEmpty()) break
            // What had been played is not passed over here: those are the very tracks wanted.
            val has = held ?: heldBy(live, withHeard = false).also { held = it }
            missing += freshOf(page, feed, has, offset = offset, from = 0)
            offset += page.size
        }
        val live = controller ?: return false
        if (missing.isNotEmpty()) {
            val current = live.currentMediaItemIndex
            if (shuffle) {
                // Played already in this deal, in no order worth keeping: the next time
                // round they come as a shuffle should.
                live.addMediaItems(0, missing.shuffled())
            } else if (current <= 0) {
                live.addMediaItems(0, missing)
            } else {
                // In the list's own order, what stands behind the track that is on is in
                // that order too. The tracks put in go where their places say; songs of
                // the user's own that have played, which have no place, end up last.
                val behind = List(current) { live.getMediaItemAt(it) }
                live.replaceMediaItems(0, current, (behind + missing).sortedBy { it.place() })
            }
        }
        heard.clear()
        partial = false
        return true
    }

    /**
     * What the player holds, as a reading needs to know it. Looked at once for a whole
     * reading and not for every page of it: the player's list can be thousands long.
     *
     * @property places the list's own tracks, by id, each with the place it carries.
     * @property passedOver what else is not to be taken from a page. Each track that is
     *   taken joins it, so that one met twice is taken once.
     */
    private class Held(val places: HashMap<String, Int>, val passedOver: HashSet<String>)

    /**
     * @param withHeard whether tracks that have been played and are no longer held
     *   ([heard]) are passed over. They are, except when the list is being made whole.
     */
    private fun heldBy(player: Player, withHeard: Boolean): Held {
        val places = HashMap<String, Int>()
        val passedOver = HashSet<String>()
        if (withHeard) passedOver += heard
        for (index in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(index)
            // A track the user queued counts only while the list is being read again
            // ([partial]): it may be one of the list's own that they moved up, and reading
            // the list again would bring it round to play twice.
            if (item.queued() == 0L) places[item.mediaId] = item.place() else if (partial) passedOver += item.mediaId
        }
        return Held(places, passedOver)
    }

    /**
     * What of a page just read is new to the player, as items, each knowing the place it
     * has in the list.
     *
     * Left out is any track that is already in the player's list as one of the list's
     * own: a song that is in line is not put in line a second time. While the player
     * holds everything read so far that never comes up, a page being new from end to end.
     * Left out too is whatever else [held] says to pass over.
     *
     * A track the player holds also says how far the list has moved since it was read:
     * it carries the place it had then, and here it is at another. The new tracks are
     * numbered by the same difference ([Feed.drift]), so that their places follow on from
     * the places the player's tracks carry, and sorting by place puts all of them in the
     * list's order.
     *
     * @param offset where in the list the page begins.
     * @param from how much of the front of the page to take nothing from.
     */
    private fun freshOf(page: List<Track>, feed: Feed, held: Held, offset: Int, from: Int): List<MediaItem> {
        val fresh = ArrayList<MediaItem>()
        for (index in page.indices) {
            val track = page[index]
            val at = offset + index
            val place = held.places[track.id]
            if (place != null) {
                if (place != Int.MAX_VALUE) feed.drift = place - at
                continue
            }
            if (index < from || !held.passedOver.add(track.id)) continue
            fresh += track.toMediaItem(place = (at + feed.drift).coerceAtLeast(0))
        }
        return fresh
    }

    /**
     * Shuffles newly read tracks in among those still to come. The next few are left as
     * they are: they are what the user can see is coming, and the very next one may
     * already be loaded.
     */
    private fun mixIn(player: Player, items: List<MediaItem>) {
        val count = player.mediaItemCount
        val from = (player.currentMediaItemIndex + 1 + queuedAhead(player).size + SettledAhead).coerceAtMost(count)
        val pool = List(count - from) { player.getMediaItemAt(from + it) } + items
        player.replaceMediaItems(from, count, pool.shuffled())
    }

    private fun publish(player: Player) {
        if (player.repeatMode != settings.getInt(KeyRepeat, Player.REPEAT_MODE_OFF)) {
            settings.edit().putInt(KeyRepeat, player.repeatMode).apply()
        }

        val item = player.currentMediaItem
        if (item != null && item.queued() == 0L) lastPlace = item.place()
        val previous = _state.value.track
        // Unpacked once per track, not on every tick of the player.
        val track = if (item == null) null else previous?.takeIf { it.id == item.mediaId } ?: item.toTrack()
        _state.value = PlaybackState(
            track = track,
            isPlaying = player.isPlaying,
            // A track that has not been opened yet has no length the player knows of; the library's will do.
            durationMs = player.duration.takeIf { it > 0 } ?: track?.durationMs ?: 0L,
            shuffle = shuffle,
            repeat = player.repeatMode.toRepeatMode(),
            source = if (item == null) null else source,
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem(),
        )
    }

    /** Reads what is coming out of the player's list: the user's queue, then the first of the rest. */
    private fun publishUpNext(player: Player) {
        val current = player.currentMediaItemIndex
        val count = player.mediaItemCount
        if (current < 0 || count == 0) {
            _upNext.value = UpNext()
            return
        }
        val queued = ArrayList<QueuedTrack>()
        var index = current + 1
        while (index < count) {
            val item = player.getMediaItemAt(index)
            if (item.queued() == 0L) break
            item.toTrack()?.let { queued += QueuedTrack(item.key(), it) }
            index++
        }
        val then = ArrayList<QueuedTrack>()
        val shownUntil = minOf(count, index + ThenShown)
        for (later in index until shownUntil) {
            val item = player.getMediaItemAt(later)
            item.toTrack()?.let { then += QueuedTrack(item.key(), it) }
        }
        _upNext.value = UpNext(queued = queued, then = then, more = count - shownUntil, from = sourceLabel)
    }

    /**
     * The service was stopped (for instance, the app was swiped away while paused). What
     * was on is still written down, and goes back on with the next thing that is asked of
     * the player.
     */
    private fun onServiceGone() {
        controller?.removeListener(listener)
        controller = null
        feed = null
        partial = false
        listsPutOn++
        heard.clear()
        source = null
        sourceLabel = null
        lastPlace = -1
        putBackFinished = false
        _state.value = restingState()
        _upNext.value = UpNext()
    }

    /** The number the user's queue gave this item, or 0 if it is part of the list that was put on. */
    private fun MediaItem.queued(): Long = mediaMetadata.extras?.getLong(ExtraQueued, 0L) ?: 0L

    /** Where this item stands in the list it came from. Items of no known place sort last. */
    private fun MediaItem.place(): Int = mediaMetadata.extras?.getInt(ExtraPlace, Int.MAX_VALUE) ?: Int.MAX_VALUE

    /** A name for this item's place in line: see [QueuedTrack.key]. */
    private fun MediaItem.key(): String = queued().let { if (it != 0L) "q$it" else "p${place()}:$mediaId" }

    /**
     * @param place where the track stands in the list being put on.
     * @param queued the number the user's queue gives it, when it is the user who queued it.
     */
    private fun Track.toMediaItem(place: Int = Int.MAX_VALUE, queued: Long = 0L): MediaItem {
        val audio = Uri.parse(audioUri)
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(audio)
            // The URI above does not survive the trip to the service; this copy does.
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(audio).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setArtworkUri(Uri.parse(artwork.uri))
                    .setExtras(
                        Bundle().apply {
                            putString(ExtraAlbumId, albumId)
                            putLong(ExtraDurationMs, durationMs)
                            putInt(ExtraPlace, place)
                            putLong(ExtraQueued, queued)
                        },
                    )
                    .build(),
            )
            .build()
    }

    /** The reverse of [toMediaItem]. Null for an item this app did not queue. */
    private fun MediaItem.toTrack(): Track? {
        val audio = requestMetadata.mediaUri ?: return null
        val extras = mediaMetadata.extras
        return Track(
            id = mediaId,
            title = mediaMetadata.title?.toString().orEmpty(),
            artist = mediaMetadata.artist?.toString().orEmpty(),
            album = mediaMetadata.albumTitle?.toString().orEmpty(),
            albumId = extras?.getString(ExtraAlbumId).orEmpty(),
            durationMs = extras?.getLong(ExtraDurationMs) ?: 0L,
            audioUri = audio.toString(),
            artwork = Artwork(uri = mediaMetadata.artworkUri?.toString().orEmpty()),
        )
    }

    /**
     * A list that is still being read.
     *
     * @property loaded how far into the list the reading has got: where the next page begins.
     * @property after the track the reading has first to find, by id: the last of the
     *   list's tracks the player holds, which the list is to carry on after. Null once it
     *   is found, and for a reading that has nothing to find. See [readOn].
     * @property byPlace where the reading carries on from if that track is no longer in
     *   the list at all: the place it had, until the looking has come on something better.
     */
    private class Feed(val tail: QueueTail, var loaded: Int, var after: String? = null, var byPlace: Int = loaded) {
        /** A page is being read at this moment. One at a time. */
        var busy = false

        /** The reading that is under way, or the last there was. */
        var reading: Job? = null

        /** The looking for [after] has gone back to the top of the list. A reading that begins there has nowhere further back to go. */
        var fromTheTop = loaded == 0

        /**
         * How far the places the player's tracks carry stand from where those tracks are
         * in the list now: a track at 40 in the list that carries 43 makes it 3. Nothing,
         * until the list has changed under a list that was written down.
         */
        var drift = 0

        /** The list has been read to its end. All that may be left is to make whole what the player holds of it: see [fillIn]. */
        var atEnd = false

        /** Something is waiting for the player to hold the whole list: a press that is to start it over. */
        var wholeWanted = false

        /** How many times making the list whole has been tried and could not be read. */
        var fillsFailed = 0
    }

    private companion object {
        const val PlayingPollMs = 60L
        const val IdlePollMs = 250L

        /** Ask for more when this many tracks or fewer are left after the current one. */
        const val TopUpWithin = 3

        const val KeyShuffle = "shuffle"
        const val KeyRepeat = "repeat"

        const val ExtraAlbumId = "mellow.albumId"
        const val ExtraDurationMs = "mellow.durationMs"
        const val ExtraPlace = "mellow.place"
        const val ExtraQueued = "mellow.queued"

        /** How many of the tracks after the user's queue are listed as coming up. */
        const val ThenShown = 30

        /** In shuffle, how many of the tracks to come are left alone when more are mixed in. */
        const val SettledAhead = 6

        /** How long a change waits to be written down, in case another is right behind it. */
        const val WriteDownAfterMs = 500L

        /** How often, while something plays, how far it has got is written down again. */
        const val CheckpointMs = 20_000L

        /** How many tracks running may fail to open before the player stops trying the next. */
        const val SkippedInARow = 3

        /** How many tracks before and after the one that is on are written down with it. */
        const val KeptBehind = 100
        const val KeptAhead = 400

        /**
         * How far before where it stood the track a list is to carry on after is first
         * looked for. A list that has lost up to this many tracks before it, or gained
         * nearly as many, is found again with the one page. See [readOn].
         */
        const val ResumeOverlap = 30

        /** How many pages running may bring nothing new before the list is taken to have ended. */
        const val PagesAtOnce = 500

        /** How many times making a list whole is tried when it cannot be read. See [fillIn]. */
        const val FillTries = 3
    }
}
