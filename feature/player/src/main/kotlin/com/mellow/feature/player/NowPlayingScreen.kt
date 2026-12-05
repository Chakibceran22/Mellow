package com.mellow.feature.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mellow.core.designsystem.component.CoverArt
import com.mellow.core.designsystem.component.GlassIconButton
import com.mellow.core.designsystem.component.Scrubber
import com.mellow.core.designsystem.component.Text
import com.mellow.core.designsystem.glass.GlassScene
import com.mellow.core.designsystem.glass.GlassShape
import com.mellow.core.designsystem.glass.GlassSurface
import com.mellow.core.designsystem.icon.MellowIcons
import com.mellow.core.designsystem.light.LightField
import com.mellow.core.designsystem.theme.ContinuousCornerShape
import com.mellow.core.designsystem.theme.MellowMotion
import com.mellow.core.designsystem.theme.MellowTheme
import com.mellow.core.designsystem.theme.tabular
import com.mellow.core.model.Track
import com.mellow.feature.player.component.LyricsAndQueue
import com.mellow.feature.player.component.LyricsPane
import com.mellow.feature.player.component.Spectrum
import com.mellow.feature.player.component.TrackSwipe
import com.mellow.feature.player.component.TrackSwipeState
import com.mellow.feature.player.component.UpNextSheet
import com.mellow.feature.player.component.Transport
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * The full player. The room behind it is the same lit surface as the rest of the app,
 * turned up and tinted by the track's cover; the controls sit on one panel of glass.
 *
 * The song itself, cover and name, can be pushed aside to skip: left for the next track,
 * right for the one before. Between it and the controls the sound is drawn as it plays.
 *
 * Under the transport, on the same panel, are the two controls that show something else:
 * one turns the cover into the song's words and back, the other opens the sheet of what
 * is coming up, where the user's own queue is arranged. They stand under shuffle and
 * repeat and look as those do, so the panel has one way of saying "on". Nothing but the
 * cover changes when the words come up: the controls stay under the thumb.
 *
 * It is meant to stay composed while a track is loaded, parked off screen, so that opening
 * it is a slide and not a build.
 *
 * @param visible whether any of it is on screen. While false it does no work: the light
 *   holds its last frame, the glass stops redrawing and the playback position is not polled.
 */
@Composable
fun NowPlayingScreen(
    viewModel: PlayerViewModel,
    visible: Boolean,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val upNext by viewModel.upNext.collectAsStateWithLifecycle()
    // The sheet belongs to the open player. Put away, the player takes the sheet with it.
    LaunchedEffect(visible) {
        if (!visible) viewModel.hideUpNext()
    }
    // Words are only looked for while someone can be reading them: the player open, and
    // the app in front. With the phone in a pocket the songs go by unasked about.
    LifecycleStartEffect(visible) {
        viewModel.onPlayerShown(visible)
        onStopOrDispose { viewModel.onPlayerShown(false) }
    }

    // The whole player is the backdrop of one more scene, so that the sheet of what is
    // coming up can be real glass over all of it: cover, words and controls show through
    // it frosted. Nothing is frosted while the sheet is away.
    GlassScene(
        modifier = modifier.fillMaxSize(),
        active = visible,
        backdrop = { Player(viewModel, visible, queued = upNext.queued.size, from = upNext.from, onCollapse = onCollapse) },
    ) {
        UpNextSheet(
            visible = viewModel.upNextOpen,
            upNext = upNext,
            onDismiss = viewModel::hideUpNext,
            onMove = viewModel::moveQueued,
            onRemove = viewModel::removeQueued,
            onClear = viewModel::clearQueued,
            onPlay = viewModel::playQueued,
        )
    }
}

/** The player itself: everything but the sheet that rises over it. */
@Composable
private fun Player(viewModel: PlayerViewModel, visible: Boolean, queued: Int, from: String?, onCollapse: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Read where it is used, by the bar and the clock and nowhere above them: the player
    // as a whole is not redone each time the song moves on a little.
    val position = produceState(initialValue = 0L, visible, viewModel) {
        if (visible) viewModel.position.collect { value = it }
    }

    // How far the cover has given way to the words: 0 the cover, 1 the words. Read where
    // the two are drawn, so the change between them builds nothing.
    val lyricsOpen = viewModel.lyricsOpen
    val towardLyrics = animateFloatAsState(if (lyricsOpen) 1f else 0f, MellowMotion.glide(), label = "lyrics")
    // The words are only there at all while they can be seen.
    val lyricsOnScreen by remember(towardLyrics) { derivedStateOf { towardLyrics.value > 0.01f } }

    GlassScene(
        modifier = Modifier.fillMaxSize(),
        // Nothing but the lit room is behind the glass here, so there is nothing to bend.
        refract = false,
        active = visible,
        backdrop = { LightField(Modifier.fillMaxSize(), vividness = 1.3f, active = visible) },
    ) {
        val track = state.track ?: return@GlassScene
        val swipe = remember { TrackSwipeState() }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 24.dp),
        ) {
            // The list that was put on, when it has a name; otherwise the album the song is from.
            TopBar(from ?: track.album, onCollapse)
            TrackSwipe(
                track = track,
                state = swipe,
                canGoNext = state.canSkipNext,
                canGoPrevious = state.canSkipPrevious,
                onNext = viewModel::next,
                // The one before, not this one from the top: see TrackSwipe.
                onPrevious = viewModel::previousTrack,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { shown ->
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Artwork(shown, state.isPlaying, towardLyrics, Modifier.fillMaxSize())
                    if (lyricsOpen || lyricsOnScreen) {
                        val lyrics = viewModel.lyricsViewOf(track.id)
                        LyricsPane(
                            song = track.id,
                            view = lyrics,
                            position = position,
                            now = viewModel::positionNow,
                            playing = visible && state.isPlaying,
                            awake = visible && lyricsOpen && state.isPlaying && lyrics is LyricsView.Showing,
                            offsetMs = viewModel.lyricsOffsetMs,
                            onSeek = viewModel::seekToLine,
                            onNudge = viewModel::nudgeLyrics,
                            onOnTime = viewModel::putLyricsOnTime,
                            onPullDown = onCollapse,
                            onAllowOnline = viewModel::allowLyricsOnline,
                            onLookAgain = viewModel::lookAgainForLyrics,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = towardLyrics.value.coerceIn(0f, 1f) },
                        )
                    }
                }
                Titles(shown)
            }
            Spacer(Modifier.height(SpectrumGap))
            Spectrum(
                read = viewModel::audioSpectrum,
                playing = state.isPlaying && visible,
                modifier = Modifier.fillMaxWidth().height(SpectrumHeight),
            )
            Spacer(Modifier.height(SpectrumGap))
            Controls(
                state = state,
                position = position,
                lyricsOpen = lyricsOpen,
                queued = queued,
                onSeek = viewModel::seekTo,
                onTogglePlayPause = viewModel::togglePlayPause,
                // The buttons skip too, and the cover leaves the way a swipe would send it.
                onPrevious = {
                    swipe.expectPrevious()
                    viewModel.previous()
                },
                onNext = {
                    swipe.expectNext()
                    viewModel.next()
                },
                onToggleShuffle = viewModel::toggleShuffle,
                onCycleRepeat = viewModel::cycleRepeat,
                onToggleLyrics = viewModel::toggleLyrics,
                onShowUpNext = viewModel::showUpNext,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** The way out, and what the music is playing from. */
@Composable
private fun TopBar(from: String, onCollapse: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp)) {
        GlassIconButton(
            icon = MellowIcons.Collapse,
            contentDescription = "Close player",
            onClick = onCollapse,
            modifier = Modifier.align(Alignment.CenterStart),
        )
        // Kept clear of the button on the left, and of the same space on the right so it stays centred.
        Column(
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 58.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Playing from", style = MellowTheme.type.caption, color = MellowTheme.colors.inkMuted)
            Text(from, style = MellowTheme.type.headline, maxLines = 1)
        }
    }
}

/**
 * The cover fills what space there is and settles back a little while paused.
 *
 * @param towardLyrics how far it has given way to the song's words, 0 to 1. It fades and
 *   draws back as they come up.
 */
@Composable
private fun Artwork(track: Track, isPlaying: Boolean, towardLyrics: State<Float>, modifier: Modifier = Modifier) {
    val radii = MellowTheme.radii
    val scale by animateFloatAsState(if (isPlaying) 1f else 0.84f, MellowMotion.ease(), label = "artwork")
    val shape = remember(radii) { ContinuousCornerShape(radii.panel) }

    Box(modifier.padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
        CoverArt(
            uri = track.artwork.uri,
            modifier = Modifier
                .aspectRatio(1f)
                .graphicsLayer {
                    val away = towardLyrics.value.coerceIn(0f, 1f)
                    alpha = 1f - away
                    scaleX = scale * (1f - 0.08f * away)
                    scaleY = scale * (1f - 0.08f * away)
                },
            shape = shape,
            elevation = 30.dp,
            contentDescription = "Cover of ${track.title}",
        )
    }
}

/** The song's name and whose it is, the full width of the player. */
@Composable
private fun Titles(track: Track) {
    Column(Modifier.fillMaxWidth()) {
        Text(track.title, style = MellowTheme.type.title, maxLines = 1, modifier = Modifier.semantics { heading() })
        Text(track.artist, style = MellowTheme.type.body, color = MellowTheme.colors.inkMuted, maxLines = 1)
    }
}

/**
 * The one panel of glass: where the song is, the transport, and under it the two controls
 * that show its words and what comes after it.
 *
 * @param position how far into the song the player is. Read here, so that only the bar
 *   and the clock are redone as it moves.
 */
@Composable
private fun Controls(
    state: PlayerUiState,
    position: State<Long>,
    lyricsOpen: Boolean,
    queued: Int,
    onSeek: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLyrics: () -> Unit,
    onShowUpNext: () -> Unit,
) {
    val positionMs by position
    val duration = state.durationMs.coerceAtLeast(1L)

    // While the finger is down the bar follows it, not the player. After it lifts, the
    // chosen spot is held briefly so the bar does not snap back before the seek lands.
    var scrub by remember { mutableStateOf<Float?>(null) }
    var settling by remember { mutableStateOf(false) }
    LaunchedEffect(settling) {
        if (settling) {
            delay(350)
            scrub = null
            settling = false
        }
    }
    val fraction = scrub ?: (positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val shownMs = (fraction * duration).toLong()

    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = GlassShape.Continuous(MellowTheme.radii.panel),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 12.dp)) {
            Scrubber(
                fraction = fraction,
                onScrub = {
                    settling = false
                    scrub = it
                },
                onScrubFinished = {
                    scrub = it
                    onSeek((it * duration).toLong())
                    settling = true
                },
            )
            Row(Modifier.fillMaxWidth()) {
                val time = MellowTheme.type.caption.tabular
                Text(formatTime(shownMs), style = time, color = MellowTheme.colors.inkMuted)
                Spacer(Modifier.weight(1f))
                Text(formatTime(duration - shownMs), style = time, color = MellowTheme.colors.inkMuted)
            }
            Spacer(Modifier.height(10.dp))
            Transport(
                isPlaying = state.isPlaying,
                shuffle = state.shuffle,
                repeat = state.repeat,
                onTogglePlayPause = onTogglePlayPause,
                onPrevious = onPrevious,
                onNext = onNext,
                onToggleShuffle = onToggleShuffle,
                onCycleRepeat = onCycleRepeat,
            )
            Spacer(Modifier.height(4.dp))
            LyricsAndQueue(
                lyricsOpen = lyricsOpen,
                queued = queued,
                onToggleLyrics = onToggleLyrics,
                onShowUpNext = onShowUpNext,
            )
        }
    }
}

private val SpectrumHeight = 40.dp
private val SpectrumGap = 14.dp

private fun formatTime(millis: Long): String {
    val seconds = (millis / 1000).coerceAtLeast(0)
    // Plain digits whatever language the phone is in, like every other figure in the app.
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
