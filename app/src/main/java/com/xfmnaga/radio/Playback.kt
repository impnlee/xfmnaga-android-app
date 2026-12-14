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
 * Single source of truth for the live stream. Every play starts a brand new connection to the
 * Icecast live edge, exactly like the web player does.
 */
object Playback {

    const val STREAM_URL = "https://stream.impnlee.com/xfmnaga"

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

    private val connectWatchdog = Runnable {
        val current = _state.value
        if (current.connecting || current.buffering) {
            _state.value = State(status = ERROR_MESSAGE, failed = true)
            controller?.run {
                stop()
                clearMediaItems()
            }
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
        _state.value = State(connecting = true, status = CONNECTING_MESSAGE)

        // Reset first so this always opens a new connection at the live edge.
        player.stop()
        player.clearMediaItems()
        player.setMediaItem(mediaItem())
        player.prepare()
        player.play()

        mainHandler.removeCallbacks(connectWatchdog)
        mainHandler.postDelayed(connectWatchdog, CONNECT_TIMEOUT_MS)
    }

    fun stop() {
        pendingPlay = false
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

    private fun mediaItem(): MediaItem =
        MediaItem.Builder()
            .setUri(STREAM_URL)
            .setMimeType(MimeTypes.AUDIO_AAC)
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
            mainHandler.removeCallbacks(connectWatchdog)
            _state.value = State(status = ERROR_MESSAGE, failed = true)
        }
    }

    private fun refresh() {
        val player = controller ?: return
        val previous = _state.value

        if (player.playerError != null) {
            mainHandler.removeCallbacks(connectWatchdog)
            _state.value = State(status = ERROR_MESSAGE, failed = true)
            return
        }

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
