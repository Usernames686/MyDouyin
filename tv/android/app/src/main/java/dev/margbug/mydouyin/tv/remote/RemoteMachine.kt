package dev.margbug.mydouyin.tv.remote

import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.core.Mode

/** The keys a 5-key remote has, plus the media/channel keys richer remotes add. */
enum class RemoteKey { UP, DOWN, LEFT, RIGHT, OK, BACK, MENU, PLAY_PAUSE, PLAY, PAUSE, CHANNEL_UP, CHANNEL_DOWN, FAST_FORWARD, REWIND, NEXT, PREVIOUS }

enum class KeyPhase { DOWN, UP }

/** One key event. [repeat] counts auto-repeats of a held key (0 for the first DOWN). */
data class KeyInput(val key: RemoteKey, val phase: KeyPhase = KeyPhase.DOWN, val repeat: Int = 0)

enum class ModalKind { PHONE_REMOTE, LOGIN }

/** Where remote input goes. Focus *inside* a layer (rows, drawers, lists) stays with Compose. */
sealed interface RemoteState {
    sealed interface Browse : RemoteState
    data object BrowseRail : Browse
    data object BrowseContent : Browse
    data class ModePicker(val returnTo: Browse) : RemoteState
    data object DetailSheet : RemoteState
    data class Modal(val kind: ModalKind, val returnTo: RemoteState) : RemoteState
    data class LongPlayer(val live: Boolean, val returnTo: RemoteState, val phase: LongPhase = LongPhase.Playing) : RemoteState
    data class ShortFeed(val returnTo: RemoteState, val phase: ShortPhase = ShortPhase.FEED_PLAYING) : RemoteState
}

sealed interface LongPhase {
    data object Playing : LongPhase
    /** ←/→ held: [offsetSec] is the pending seek, committed when [held] is released or OK is pressed. */
    data class SeekPreview(val offsetSec: Int, val held: RemoteKey) : LongPhase
    data object BottomDrawer : LongPhase
    data object ChannelList : LongPhase
}

enum class ShortPhase { FEED_PLAYING, SPEED_2X, SIDE_DRAWER, ACTION_DOCK }

/** Things the UI tells the machine that are not keys. */
sealed interface UiIntent {
    data object FocusedRail : UiIntent
    data object FocusedContent : UiIntent
    data object OpenModePicker : UiIntent
    data object ModeChosen : UiIntent
    data object OpenDetail : UiIntent
    data class PlayLong(val live: Boolean) : UiIntent
    data object PlayShort : UiIntent
    /** An item in the bottom drawer or channel list was chosen. */
    data object PickedFromList : UiIntent
    data class OpenModal(val kind: ModalKind) : UiIntent
    data object CloseModal : UiIntent
    data object ClosePlayer : UiIntent
}

/** Work the UI performs after a transition. */
sealed interface Effect {
    data object FocusRail : Effect
    data object FocusContent : Effect
    data object RequestExit : Effect
    data object ClosePlayer : Effect
    data object TogglePlayPause : Effect
    data class SetPlaying(val playing: Boolean) : Effect
    data class SeekBy(val seconds: Int) : Effect
    data class SetSpeed(val speed: Float) : Effect
    data class FeedStep(val delta: Int) : Effect
    data class EpisodeStep(val delta: Int) : Effect
    data class ChannelStep(val delta: Int) : Effect
}

/** [consumed] false means the key belongs to Compose focus navigation. */
data class Transition(val state: RemoteState, val effects: List<Effect> = emptyList(), val consumed: Boolean = true)

object RemoteMachine {
    const val SEEK_STEP_SEC = 10
    const val SKIP_STEP_SEC = 30

    fun onKey(state: RemoteState, input: KeyInput): Transition = when (state) {
        is RemoteState.Browse -> browse(state, input)
        is RemoteState.ModePicker -> onDown(state, input) {
            when (it) {
                RemoteKey.BACK, RemoteKey.MENU -> Transition(state.returnTo, listOf(focusOf(state.returnTo)))
                else -> pass(state)
            }
        }
        RemoteState.DetailSheet -> onDown(state, input) {
            if (it == RemoteKey.BACK) Transition(RemoteState.BrowseContent, listOf(Effect.FocusContent)) else pass(state)
        }
        is RemoteState.Modal -> onDown(state, input) {
            if (it == RemoteKey.BACK) closeModal(state) else pass(state)
        }
        is RemoteState.LongPlayer -> longPlayer(state, input)
        is RemoteState.ShortFeed -> shortFeed(state, input)
    }

    fun onIntent(state: RemoteState, intent: UiIntent): Transition = when (intent) {
        UiIntent.FocusedRail -> if (state is RemoteState.BrowseContent) Transition(RemoteState.BrowseRail) else Transition(state)
        UiIntent.FocusedContent -> if (state is RemoteState.BrowseRail) Transition(RemoteState.BrowseContent) else Transition(state)
        UiIntent.OpenModePicker -> (state as? RemoteState.Browse)?.let { Transition(RemoteState.ModePicker(it)) } ?: Transition(state)
        UiIntent.ModeChosen -> Transition(RemoteState.BrowseContent, listOf(Effect.FocusContent))
        UiIntent.OpenDetail -> Transition(RemoteState.DetailSheet)
        is UiIntent.PlayLong -> Transition(RemoteState.LongPlayer(intent.live, returnTarget(state)))
        UiIntent.PlayShort -> Transition(RemoteState.ShortFeed(returnTarget(state)))
        UiIntent.PickedFromList -> when (state) {
            is RemoteState.LongPlayer -> Transition(state.copy(phase = LongPhase.Playing))
            is RemoteState.ShortFeed -> Transition(state.copy(phase = ShortPhase.FEED_PLAYING))
            else -> Transition(state)
        }
        is UiIntent.OpenModal -> Transition(RemoteState.Modal(intent.kind, state))
        UiIntent.CloseModal -> (state as? RemoteState.Modal)?.let(::closeModal) ?: Transition(state)
        UiIntent.ClosePlayer -> when (state) {
            is RemoteState.LongPlayer -> Transition(state.returnTo, listOf(Effect.ClosePlayer))
            is RemoteState.ShortFeed -> Transition(state.returnTo, listOf(Effect.ClosePlayer))
            else -> Transition(state)
        }
    }

    /** Where a player returns on Back: the detail page it came from, else the content area. */
    private fun returnTarget(state: RemoteState): RemoteState = when (state) {
        RemoteState.DetailSheet -> RemoteState.DetailSheet
        is RemoteState.LongPlayer -> state.returnTo
        is RemoteState.ShortFeed -> state.returnTo
        else -> RemoteState.BrowseContent
    }

    private fun browse(state: RemoteState.Browse, input: KeyInput) = onDown(state, input) {
        when (it) {
            RemoteKey.BACK -> if (state == RemoteState.BrowseContent) {
                Transition(RemoteState.BrowseRail, listOf(Effect.FocusRail))
            } else {
                Transition(state, listOf(Effect.RequestExit))
            }
            RemoteKey.MENU -> Transition(RemoteState.ModePicker(state))
            else -> pass(state)
        }
    }

    private fun longPlayer(state: RemoteState.LongPlayer, input: KeyInput): Transition {
        val key = input.key
        return when (val phase = state.phase) {
            LongPhase.Playing -> onDown(state, input) {
                when (key) {
                    RemoteKey.LEFT, RemoteKey.RIGHT ->
                        if (state.live) Transition(state.copy(phase = LongPhase.ChannelList))
                        else Transition(state.copy(phase = LongPhase.SeekPreview(direction(key) * SEEK_STEP_SEC, key)))
                    RemoteKey.UP -> Transition(state.copy(phase = if (state.live) LongPhase.ChannelList else LongPhase.BottomDrawer))
                    RemoteKey.DOWN, RemoteKey.MENU -> Transition(state.copy(phase = LongPhase.BottomDrawer))
                    RemoteKey.OK ->
                        if (state.live) Transition(state.copy(phase = LongPhase.ChannelList))
                        else Transition(state, listOf(Effect.TogglePlayPause))
                    RemoteKey.PLAY_PAUSE -> Transition(state, listOf(Effect.TogglePlayPause))
                    RemoteKey.PLAY -> Transition(state, listOf(Effect.SetPlaying(true)))
                    RemoteKey.PAUSE -> Transition(state, listOf(Effect.SetPlaying(false)))
                    RemoteKey.FAST_FORWARD -> Transition(state, if (state.live) emptyList() else listOf(Effect.SeekBy(SKIP_STEP_SEC)))
                    RemoteKey.REWIND -> Transition(state, if (state.live) emptyList() else listOf(Effect.SeekBy(-SKIP_STEP_SEC)))
                    RemoteKey.CHANNEL_UP, RemoteKey.PREVIOUS -> Transition(state, listOf(step(state.live, -1)))
                    RemoteKey.CHANNEL_DOWN, RemoteKey.NEXT -> Transition(state, listOf(step(state.live, +1)))
                    RemoteKey.BACK -> Transition(state.returnTo, listOf(Effect.ClosePlayer))
                }
            }
            is LongPhase.SeekPreview -> when {
                (key == RemoteKey.LEFT || key == RemoteKey.RIGHT) && input.phase == KeyPhase.DOWN ->
                    Transition(state.copy(phase = LongPhase.SeekPreview(phase.offsetSec + direction(key) * seekStep(input.repeat), key)))
                key == phase.held && input.phase == KeyPhase.UP -> commitSeek(state, phase)
                key == RemoteKey.OK && input.phase == KeyPhase.DOWN -> commitSeek(state, phase)
                key == RemoteKey.BACK && input.phase == KeyPhase.DOWN -> Transition(state.copy(phase = LongPhase.Playing))
                else -> Transition(state)
            }
            LongPhase.BottomDrawer -> onDown(state, input) {
                if (key == RemoteKey.BACK || key == RemoteKey.MENU) Transition(state.copy(phase = LongPhase.Playing)) else pass(state)
            }
            LongPhase.ChannelList -> onDown(state, input) {
                when (key) {
                    RemoteKey.BACK -> Transition(state.copy(phase = LongPhase.Playing))
                    RemoteKey.CHANNEL_UP -> Transition(state, listOf(Effect.ChannelStep(-1)))
                    RemoteKey.CHANNEL_DOWN -> Transition(state, listOf(Effect.ChannelStep(+1)))
                    else -> pass(state)
                }
            }
        }
    }

    private fun shortFeed(state: RemoteState.ShortFeed, input: KeyInput): Transition {
        val key = input.key
        if (key == RemoteKey.MENU && input.repeat > 0) return Transition(state)
        return when (state.phase) {
            ShortPhase.FEED_PLAYING -> when {
                key == RemoteKey.RIGHT && input.phase == KeyPhase.DOWN ->
                    // A held → plays at 2x; a tap (released before the first repeat) opens the side drawer.
                    if (input.repeat > 0) Transition(state.copy(phase = ShortPhase.SPEED_2X), listOf(Effect.SetSpeed(2f)))
                    else Transition(state)
                key == RemoteKey.RIGHT && input.phase == KeyPhase.UP -> Transition(state.copy(phase = ShortPhase.SIDE_DRAWER))
                else -> onDown(state, input) {
                    when (key) {
                        RemoteKey.UP, RemoteKey.CHANNEL_UP, RemoteKey.PREVIOUS ->
                            Transition(state, if (input.repeat == 0) listOf(Effect.FeedStep(-1)) else emptyList())
                        RemoteKey.DOWN, RemoteKey.CHANNEL_DOWN, RemoteKey.NEXT ->
                            Transition(state, if (input.repeat == 0) listOf(Effect.FeedStep(+1)) else emptyList())
                        RemoteKey.LEFT, RemoteKey.MENU -> Transition(state.copy(phase = ShortPhase.ACTION_DOCK))
                        RemoteKey.OK, RemoteKey.PLAY_PAUSE -> Transition(state, listOf(Effect.TogglePlayPause))
                        RemoteKey.PLAY -> Transition(state, listOf(Effect.SetPlaying(true)))
                        RemoteKey.PAUSE -> Transition(state, listOf(Effect.SetPlaying(false)))
                        RemoteKey.FAST_FORWARD -> Transition(state, listOf(Effect.SeekBy(SEEK_STEP_SEC)))
                        RemoteKey.REWIND -> Transition(state, listOf(Effect.SeekBy(-SEEK_STEP_SEC)))
                        RemoteKey.BACK -> Transition(state.returnTo, listOf(Effect.ClosePlayer))
                        RemoteKey.RIGHT -> Transition(state)
                    }
                }
            }
            ShortPhase.SPEED_2X ->
                if (key == RemoteKey.RIGHT && input.phase == KeyPhase.UP) {
                    Transition(state.copy(phase = ShortPhase.FEED_PLAYING), listOf(Effect.SetSpeed(1f)))
                } else {
                    Transition(state)
                }
            ShortPhase.SIDE_DRAWER -> onDown(state, input) {
                if (key == RemoteKey.LEFT || key == RemoteKey.BACK) Transition(state.copy(phase = ShortPhase.FEED_PLAYING)) else pass(state)
            }
            ShortPhase.ACTION_DOCK -> onDown(state, input) {
                if (key == RemoteKey.RIGHT || key == RemoteKey.BACK || key == RemoteKey.MENU) {
                    Transition(state.copy(phase = ShortPhase.FEED_PLAYING))
                } else {
                    pass(state)
                }
            }
        }
    }

    /** Closing a modal over the browse layer hands focus back to the zone it came from. */
    private fun closeModal(state: RemoteState.Modal) =
        Transition(state.returnTo, listOfNotNull((state.returnTo as? RemoteState.Browse)?.let(::focusOf)))

    private fun commitSeek(state: RemoteState.LongPlayer, phase: LongPhase.SeekPreview) =
        Transition(state.copy(phase = LongPhase.Playing), if (phase.offsetSec != 0) listOf(Effect.SeekBy(phase.offsetSec)) else emptyList())

    /** Seek grows from 10 s taps to 30 s and then 60 s steps the longer ←/→ is held. */
    fun seekStep(repeat: Int): Int = when {
        repeat < 10 -> SEEK_STEP_SEC
        repeat < 30 -> 30
        else -> 60
    }

    private fun direction(key: RemoteKey) = if (key == RemoteKey.LEFT) -1 else 1

    private fun step(live: Boolean, delta: Int): Effect = if (live) Effect.ChannelStep(delta) else Effect.EpisodeStep(delta)

    private fun focusOf(state: RemoteState.Browse): Effect =
        if (state == RemoteState.BrowseRail) Effect.FocusRail else Effect.FocusContent

    private fun pass(state: RemoteState) = Transition(state, consumed = false)

    /** Most layers act on DOWN only; their UP events go to whoever got the DOWN. */
    private inline fun onDown(state: RemoteState, input: KeyInput, block: (RemoteKey) -> Transition): Transition =
        if (input.phase == KeyPhase.DOWN) block(input.key) else pass(state)
}

/** What OK on a card does (contract §6.3 state diagram). */
enum class OpenAction { DETAIL, LONG_PLAYER, LIVE_PLAYER, SHORT_FEED }

fun openActionFor(card: MediaCard): OpenAction = when {
    card.isLive -> OpenAction.LIVE_PLAYER
    card.source.vertical || card.isVertical -> OpenAction.SHORT_FEED
    card.source == Mode.BILI || card.source == Mode.YOUTUBE ->
        if (card.totalEpisodes > 1) OpenAction.DETAIL else OpenAction.LONG_PLAYER
    else -> OpenAction.DETAIL
}
