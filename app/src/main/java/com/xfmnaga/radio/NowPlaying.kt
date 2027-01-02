package com.xfmnaga.radio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The track currently playing on the live stream.
 *
 * The stream itself is raw AAC with no in-band tags, so the title cannot be read from the audio.
 * The Icecast server that feeds it publishes the same information in status-json.xsl, which is what
 * the web player uses as well.
 */
object NowPlaying {

    private const val STATUS_URL = "https://stream.impnlee.com/status-json.xsl"
    private const val MOUNT = "/xfmnaga"

    private val _title = MutableStateFlow<String?>(null)

    /** Artist and title as published by the station, or null before the first successful fetch. */
    val title: StateFlow<String?> = _title.asStateFlow()

    /**
     * Re-reads the title. A failed or empty response leaves the previous value in place, so a
     * dropped request never blanks the now-playing line.
     */
    suspend fun refresh() {
        val fetched = withContext(Dispatchers.IO) { runCatching { fetchTitle() }.getOrNull() }
        if (fetched != null) _title.value = fetched
    }

    private fun fetchTitle(): String? {
        val connection = (URL(STATUS_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", Playback.USER_AGENT)
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parseTitle(body)
        } finally {
            connection.disconnect()
        }
    }

    /** Reads `icestats.source[].title` for this station's mount. */
    private fun parseTitle(body: String): String? {
        val source = JSONObject(body).getJSONObject("icestats").opt("source") ?: return null
        val mounts = when (source) {
            is JSONArray -> (0 until source.length()).map { source.optJSONObject(it) }
            is JSONObject -> listOf(source)
            else -> emptyList()
        }.filterNotNull()

        val mount = mounts.firstOrNull { it.optString("mount") == MOUNT } ?: mounts.firstOrNull()
        return mount?.optString("title")?.trim()?.takeIf { it.isNotEmpty() }
    }
}
