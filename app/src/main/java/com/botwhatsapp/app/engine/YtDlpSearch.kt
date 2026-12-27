package com.botwhatsapp.app.engine

import com.botwhatsapp.app.core.LogStore
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Finds a video by name, so a download does not have to start with a link.
 *
 * This talks to yt-dlp as a Python library rather than through the bundled
 * Java wrapper. The wrapper only forwards a short list of command-line flags
 * and drops the rest, and it has no way to ask for information without
 * downloading — which is exactly what a search needs.
 *
 * The search is resolved to one video URL and the download then runs through
 * the normal path. Doing it that way matters: a YouTube download is two
 * requests (picture and sound), and handing a search query to both could
 * return two different videos.
 */
object YtDlpSearch {

    /** Returns a watch URL for the best match, or null if nothing fit. */
    suspend fun resolve(query: String): Match? = withContext(Dispatchers.IO) {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return@withContext null

        runCatching {
            val module = Python.getInstance().getModule("yt_dlp")
            val options = hashMapOf<String, Any>(
                "quiet" to true,
                "no_warnings" to true,
                "skip_download" to true,
                // Flat extraction returns the search results themselves rather
                // than resolving each one, which is the difference between a
                // search taking a second and taking twenty.
                "extract_flat" to true,
                "noplaylist" to true,
            )
            val ydl = module.callAttr("YoutubeDL", options)
            try {
                val info = ydl.callAttr("extract_info", "ytsearch$RESULTS:$cleaned", false)
                    ?: return@runCatching null
                val entries = info.callAttr("get", "entries")?.asList().orEmpty()
                for (entry in entries) {
                    val id = entry.callAttr("get", "id")?.toString().orEmpty()
                    if (id.isEmpty()) continue
                    // Live streams have no end, and anything over an hour is
                    // not what someone asking for a song meant.
                    val seconds = entry.callAttr("get", "duration")
                        ?.toString()
                        ?.toDoubleOrNull()
                        ?.toInt()
                        ?: 0
                    if (seconds <= 0 || seconds > MAX_SECONDS) continue
                    val title = entry.callAttr("get", "title")?.toString().orEmpty()
                    return@runCatching Match(
                        url = "https://www.youtube.com/watch?v=$id",
                        title = title.ifBlank { cleaned },
                        seconds = seconds,
                    )
                }
                null
            } finally {
                runCatching { ydl.callAttr("close") }
            }
        }.getOrElse {
            LogStore.warn("search failed: ${it.message}")
            null
        }
    }

    data class Match(val url: String, val title: String, val seconds: Int)

    private const val RESULTS = 6
    private const val MAX_SECONDS = 60 * 60
}
