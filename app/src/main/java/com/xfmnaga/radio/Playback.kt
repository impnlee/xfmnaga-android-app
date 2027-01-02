package com.xfmnaga.radio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single source of truth for the live stream. Every play starts a fresh HLS session at the live
 * edge, and falls back once to the Icecast stream if HLS cannot connect.
 */
object Playback {

    const val HLS_URL = "https://stream.impnlee.com/xfmnaga/index.m3u8"
    const val FALLBACK_URL = "https://stream.impnlee.com/xfmnaga"

    /** Sent on stream, fallback and title requests so the server can identify this app. */
    val USER_AGENT = "xfmnaga-android/${BuildConfig.VERSION_NAME}"

    private const val IDLE_MESSAGE = "Tap play to listen live."
    private const val PAUSED_MESSAGE = "Paused — tap play to rejoin the live broadcast."
    private const val CONNECTING_MESSAGE = "Connecting to the live stream…"
    private const val BUFFERING_MESSAGE = "Buffering — holding the live feed…"
    private const val PLAYING_MESSAGE = "You're listening live from Naga City."
    private const val ERROR_MESSAGE = "Stream unavailable right now. Check your connection and try again."
    private const val CONNECT_TIMEOUT_MS = 15_000L

    data class State(
        val connecting: Boolean = false,
        val playing: Boolean = false,
        val buffering: Boolean = false,
        val status: String = IDLE_MESSAGE,
        val failed: Boolean = false,
        val startedAtMillis: Long? = null,
    ) {
        val active: Boolean get() = connecting || buffering || playing
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _muted = MutableStateFlow(false)
    /** True while the player volume is set to zero by the in-app mute button. */
    val muted: StateFlow<Boolean> = _muted.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var appContext: Context? = null
    private var hasPlayed = false

    /**
     * Set when play is requested before the [MediaController] has finished connecting. The
     * request is replayed as soon as the controller arrives instead of being dropped.
     */
    private var pendingPlay = false

    /** True once the controller failed to connect, so later taps report the error instead of spinning. */
    private var controllerFailed = false

    /** True once this play attempt has moved from HLS to the Icecast fallback. */
    private var usingFallback = false

    /** True while the failed HLS attempt's events may still arrive after the switch. */
    private var fallbackInFlight = false

    private val connectWatchdog = Runnable {
        val current = _state.value
        if (current.connecting || current.buffering) {
            if (switchToFallback()) return@Runnable
            controller?.run {
                stop()
                clearMediaItems()
            }
            _state.value = State(status = ERROR_MESSAGE, failed = true)
        }
    }

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app

        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener(
            {
                val connected = runCatching { future.get() }.getOrNull()
                if (connected == null) {
                    controllerFailed = true
                    pendingPlay = false
                    _state.value = State(status = ERROR_MESSAGE, failed = true)
                } else {
                    controller = connected
                    connected.volume = if (_muted.value) 0f else 1f
                    connected.addListener(playerListener)
                    // A tap made while the controller was still connecting is replayed here.
                    if (pendingPlay) playLive() else refresh()
                }
            },
            ContextCompat.getMainExecutor(app),
        )
    }

    fun toggle() {
        val current = _state.value
        if (current.playing || current.buffering || current.connecting) stop() else playLive()
    }

    fun toggleMute() {
        val next = !_muted.value
        controller?.volume = if (next) 0f else 1f
        _muted.value = next
    }

    fun playLive() {
        val player = controller
        if (player == null) {
            if (controllerFailed) {
                _state.value = State(status = ERROR_MESSAGE, failed = true)
                return
            }
            // The controller is still connecting: remember the tap and start as soon as it lands.
            pendingPlay = true
            hasPlayed = true
            _state.value = State(connecting = true, status = CONNECTING_MESSAGE)
            return
        }

        pendingPlay = false
        hasPlayed = true
        usingFallback = false
        fallbackInFlight = false
        _state.value = State(connecting = true, status = CONNECTING_MESSAGE)

        // Reset first so this always opens a new connection at the live edge.
        player.stop()
        player.clearMediaItems()
        player.setMediaItem(mediaItem(HLS_URL, MimeTypes.APPLICATION_M3U8))
        player.prepare()
        player.play()

        mainHandler.removeCallbacks(connectWatchdog)
        mainHandler.postDelayed(connectWatchdog, CONNECT_TIMEOUT_MS)
    }

    /**
     * Moves from HLS to the Icecast fallback once per play. Returns false when already on the
     * fallback, so the caller can show the error state.
     */
    private fun switchToFallback(): Boolean {
        val player = controller ?: return false
        if (usingFallback) return false
        usingFallback = true
        fallbackInFlight = true

        val previous = _state.value
        _state.value = State(
            connecting = previous.startedAtMillis == null,
            buffering = previous.startedAtMillis != null,
            status = if (previous.startedAtMillis == null) CONNECTING_MESSAGE else BUFFERING_MESSAGE,
            startedAtMillis = previous.startedAtMillis,
        )

        player.stop()
        player.clearMediaItems()
        player.setMediaItem(mediaItem(FALLBACK_URL, MimeTypes.AUDIO_AAC))
        player.prepare()
        player.play()

        mainHandler.removeCallbacks(connectWatchdog)
        mainHandler.postDelayed(connectWatchdog, CONNECT_TIMEOUT_MS)
        return true
    }

    fun stop() {
        pendingPlay = false
        fallbackInFlight = false
        val player = controller
        if (player == null) {
            _state.value = State(status = PAUSED_MESSAGE)
            return
        }

        mainHandler.removeCallbacks(connectWatchdog)
        player.stop()
        player.clearMediaItems()
        _state.value = State(status = PAUSED_MESSAGE)
    }

    private fun mediaItem(url: String, mimeType: String): MediaItem =
        MediaItem.Builder()
            .setUri(url)
            .setMimeType(mimeType)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("X FM Naga — Live")
                    .setArtist("Naga City's One and Only Hit Music Station")
                    .setAlbumTitle("X FM Naga City, Philippines")
                    .setArtworkUri(
                        Uri.parse("android.resource://${appContext?.packageName}/drawable/xfm_logo"),
                    )
                    .build(),
            )
            .build()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refresh()
        }

        override fun onPlayerError(error: PlaybackException) {
            fallbackInFlight = false
            handleStreamError()
        }
    }

    /** Switches to the fallback once, or shows the error when already on the fallback. */
    private fun handleStreamError() {
        if (switchToFallback()) return
        mainHandler.removeCallbacks(connectWatchdog)
        _state.value = State(status = ERROR_MESSAGE, failed = true)
    }

    private fun refresh() {
        val player = controller ?: return
        val previous = _state.value

        if (player.playerError != null) {
            // The switch already replaced the item; ignore the old error until the new item loads.
            if (fallbackInFlight) return
            handleStreamError()
            return
        }
        fallbackInFlight = false

        val state = when {
            player.playWhenReady && player.playbackState == Player.STATE_READY -> {
                mainHandler.removeCallbacks(connectWatchdog)
                State(
                    playing = true,
                    status = PLAYING_MESSAGE,
                    startedAtMillis = previous.startedAtMillis ?: System.currentTimeMillis(),
                )
            }

            player.playWhenReady && player.playbackState == Player.STATE_BUFFERING -> State(
                connecting = previous.startedAtMillis == null,
                buffering = previous.startedAtMillis != null,
                status = if (previous.startedAtMillis == null) CONNECTING_MESSAGE else BUFFERING_MESSAGE,
                startedAtMillis = previous.startedAtMillis,
            )

            else -> {
                // The watchdog stopped a failed attempt; keep that error instead of showing paused.
                if (previous.failed && player.mediaItemCount == 0) return
                mainHandler.removeCallbacks(connectWatchdog)
                // Keep the session start time: a transient IDLE while the stream recovers must not
                // reset the elapsed timer to 00:00. Only an explicit stop() or a fresh playLive()
                // clears it.
                State(
                    status = if (hasPlayed) PAUSED_MESSAGE else IDLE_MESSAGE,
                    startedAtMillis = previous.startedAtMillis,
                )
            }
        }
        _state.value = state
    }
}
