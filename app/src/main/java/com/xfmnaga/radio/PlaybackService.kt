package com.xfmnaga.radio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the live stream running with a media notification while the app is in the background,
 * and exposes the same player to Android Auto as a browsable media library
 * (a single "Live Radio" item, matching the one-stream site).
 *
 * The in-app UI talks to this service through a [androidx.media3.session.MediaController].
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var librarySession: MediaLibrarySession? = null

    /** Drives the now-playing poll for as long as audio plays, independent of the in-app UI. */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var trackUpdates: Job? = null

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs = */ 10_000,
                        /* maxBufferMs = */ 60_000,
                        /* bufferForPlaybackMs = */ 1_500,
                        /* bufferForPlaybackAfterRebufferMs = */ 3_000,
                    )
                    .build(),
            )
            // All stream URLs are HTTPS, so the HTTP data source also sends the app User-Agent.
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    DefaultHttpDataSource.Factory().setUserAgent(Playback.USER_AGENT),
                ),
            )
            .build()

        player.setWakeMode(C.WAKE_MODE_NETWORK)

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        librarySession = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(openApp)
            .build()

        // Poll only while audio is actually playing, so an idle app makes no network requests.
        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) startTrackUpdates() else stopTrackUpdates()
                }

                override fun onPlayerError(error: PlaybackException) {
                    fallBackToIcecastPlayer()
                }
            },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = librarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = librarySession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        librarySession?.run {
            player.release()
            release()
        }
        librarySession = null
        super.onDestroy()
    }

    /** Reads the station's now-playing track and keeps it flowing while playback lasts. */
    private fun startTrackUpdates() {
        if (trackUpdates?.isActive == true) return
        trackUpdates = serviceScope.launch {
            while (isActive) {
                NowPlaying.refresh()
                publishTrackMetadata()
                delay(TRACK_REFRESH_MS)
            }
        }
    }

    private fun stopTrackUpdates() {
        trackUpdates?.cancel()
        trackUpdates = null
    }

    /**
     * Puts the current track into the session metadata, which is what the media notification, the
     * lock screen and Android Auto display. Replacing a media item whose URI is unchanged and only
     * the metadata differs does not interrupt playback: ExoPlayer keeps the existing MediaSource
     * and continues at the live edge.
     */
    private fun publishTrackMetadata() {
        val player = librarySession?.player ?: return
        val track = NowPlaying.title.value ?: return
        val index = player.currentMediaItemIndex
        val current = player.currentMediaItem ?: return
        if (index == C.INDEX_UNSET || current.mediaMetadata.title?.toString() == track) return
        player.replaceMediaItem(
            index,
            current.buildUpon()
                .setMediaMetadata(
                    current.mediaMetadata.buildUpon()
                        .setTitle(track)
                        .setArtist(getString(R.string.app_name))
                        .build(),
                )
                .build(),
        )
    }

    /** The small browse tree Android Auto shows in the car. */
    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            // params carries the browser's root hints and is echoed back unchanged. Auto sets
            // LibraryParams.isSuggested / isRecent when it wants those rows; the station has one
            // root, so every hint resolves to the same browsable root and the same single item.
            Futures.immediateFuture(LibraryResult.ofItem(rootItem(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            // isSuggested / isRecent are deliberately not branched on. They are hints on the
            // incoming request, and a single live stream has no distinct content to return for
            // them: every request for the root yields the same one item.
            val children = when {
                parentId != MEDIA_ID_ROOT -> ImmutableList.of()
                page > 0 -> ImmutableList.of()
                else -> ImmutableList.of(liveItem())
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(children, params))
        }

        /**
         * Advertises that this library can answer search. Without an override the base class
         * replies ERROR_NOT_SUPPORTED, and Auto answers a voice request such as
         * "play X FM Naga" with nothing instead of calling [onGetSearchResult].
         */
        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> =
            Futures.immediateFuture(LibraryResult.ofVoid(params))

        /** Resolves an Auto voice query to the live stream when it names this station. */
        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val results = when {
                !matchesStation(query) -> ImmutableList.of()
                page > 0 -> ImmutableList.of()
                else -> ImmutableList.of(liveItem())
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(results, params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (mediaId != MEDIA_ID_LIVE) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            }
            return Futures.immediateFuture(LibraryResult.ofItem(liveItem(), null))
        }

        /** Called when Auto asks to play an item from the tree: attach the live stream URL to it. */
        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(
                mediaItems.map { item ->
                    if (item.localConfiguration?.uri != null) item else liveItem()
                }.toMutableList(),
            )

        /** Lets Android Auto resume the live stream if the app's process was killed. */
        override fun onPlaybackResumption(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    listOf(liveItem()),
                    /* startIndex = */ 0,
                    C.TIME_UNSET,
                ),
            )
    }

    /**
     * Whether a spoken query refers to this station. Auto sends the whole utterance
     * ("play X FM Naga on the radio"), so any station term appearing in it counts.
     */
    private fun matchesStation(query: String): Boolean {
        val normalised = query.trim().lowercase()
        if (normalised.isEmpty()) return false
        return SEARCH_TERMS.any { term -> normalised.contains(term) }
    }

    private fun rootItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(MEDIA_ID_ROOT)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(getString(R.string.app_name))
                    .setSubtitle(SUBTITLE)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()

    /**
     * Playback started from Android Auto (the service's own library item) falls back once to the
     * Icecast stream if HLS fails. In-app playback is handled in Playback.kt instead.
     */
    private fun fallBackToIcecastPlayer() {
        val player = librarySession?.player ?: return
        val current = player.currentMediaItem ?: return
        if (current.mediaId != MEDIA_ID_LIVE) return
        if (current.localConfiguration?.uri?.toString() == Playback.FALLBACK_URL) return
        val index = player.currentMediaItemIndex
        if (index == C.INDEX_UNSET) return
        player.replaceMediaItem(
            index,
            liveItem(Playback.FALLBACK_URL, MimeTypes.AUDIO_AAC)
                .buildUpon()
                .setMediaMetadata(current.mediaMetadata)
                .build(),
        )
        player.prepare()
    }

    private fun liveItem(
        url: String = Playback.HLS_URL,
        mimeType: String = MimeTypes.APPLICATION_M3U8,
    ): MediaItem =
        MediaItem.Builder()
            .setMediaId(MEDIA_ID_LIVE)
            .setUri(url)
            .setMimeType(mimeType)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Live Radio")
                    .setArtist(getString(R.string.app_name))
                    .setAlbumTitle(SUBTITLE)
                    .setArtworkUri(logoUri())
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build(),
            )
            .build()

    private fun logoUri(): Uri = Uri.parse("android.resource://$packageName/${R.drawable.xfm_logo}")

    private companion object {
        const val MEDIA_ID_ROOT = "root"
        const val MEDIA_ID_LIVE = "live"
        const val SUBTITLE = "Naga City's One and Only Hit Music Station"
        const val TRACK_REFRESH_MS = 20_000L

        /** Words a car voice search may use for this station. */
        val SEARCH_TERMS = listOf(
            "xfm",
            "x fm",
            "naga",
            "radio",
            "fm",
            "hit music",
        )
    }
}
