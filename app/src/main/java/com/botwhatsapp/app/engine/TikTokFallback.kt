package com.botwhatsapp.app.engine

import com.botwhatsapp.app.core.LogStore
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * A second route for TikTok, used only when yt-dlp has already failed.
 *
 * TikTok breaks extractors often, and the copy of yt-dlp on the phone can be
 * behind. This asks a public TikTok resolver for the direct video URL and
 * fetches that, which needs no extractor at all.
 *
 * Note that the link is sent to that service. It is a public video link the
 * user explicitly asked to download, nothing else is sent, and the whole route
 * can be switched off in Settings.
 */
class TikTokFallback {

    private val http = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    fun handles(url: String): Boolean = runCatching {
        val host = java.net.URI(url).host.orEmpty().lowercase()
        host == "tiktok.com" || host.endsWith(".tiktok.com")
    }.getOrDefault(false)

    /** Downloads into [directory] and returns the file. */
    fun download(url: String, directory: File, maxMb: Int): File {
        val data = resolve(url)
        if ((data.optJSONArray("images")?.length() ?: 0) > 0) {
            throw IllegalStateException("זה פוסט תמונות ולא סרטון — אפשר להוריד רק סרטונים")
        }
        val sources = listOfNotNull(
            data.optString("hdplay").ifBlank { null },
            data.optString("play").ifBlank { null },
        ).map { absolute(it) }.distinct()
        if (sources.isEmpty()) throw IllegalStateException("לא נמצא סרטון בקישור הזה")

        val title = data.optString("title").take(70).ifBlank { "tiktok" }
        var last: Exception? = null
        for (source in sources) {
            val out = File(directory, "${title.replace(Regex("[^\\p{L}\\p{N} _-]"), "")}.mp4")
            try {
                fetchTo(source, out, maxMb)
                return out
            } catch (e: Exception) {
                out.delete()
                last = e
                // The HD copy may be over the size limit; the normal one may not.
            }
        }
        throw last ?: IllegalStateException("ההורדה נכשלה")
    }

    private fun resolve(url: String): JSONObject {
        val endpoint = "$API?url=${URLEncoder.encode(url, "UTF-8")}&hd=1"
        val request = Request.Builder()
            .url(endpoint)
            .header("user-agent", USER_AGENT)
            .header("accept", "application/json")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("resolver returned HTTP ${response.code}")
            val json = JSONObject(response.body?.string().orEmpty())
            if (json.optInt("code", -1) != 0) {
                error(json.optString("msg").ifBlank { "resolver returned no data" })
            }
            return json.optJSONObject("data") ?: error("resolver returned no data")
        }
    }

    private fun fetchTo(source: String, out: File, maxMb: Int) {
        val limit = maxMb * 1024L * 1024L
        val request = Request.Builder()
            .url(source)
            .header("user-agent", USER_AGENT)
            .header("referer", "https://www.tiktok.com/")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body ?: error("empty response")
            val declared = response.header("content-length")?.toLongOrNull() ?: 0
            if (declared > limit) throw IllegalStateException("הסרטון גדול מהמגבלה של ${maxMb}MB")
            out.parentFile?.mkdirs()
            var written = 0L
            body.byteStream().use { input ->
                out.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        written += read
                        if (written > limit) {
                            throw IllegalStateException("הסרטון גדול מהמגבלה של ${maxMb}MB")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (written == 0L) error("the file was empty")
            LogStore.info("tiktok: fetched ${written / 1024 / 1024}MB without yt-dlp")
        }
    }

    private fun absolute(value: String): String =
        if (value.startsWith("http")) value.replace("http://", "https://") else "https://www.tikwm.com$value"

    private companion object {
        const val API = "https://www.tikwm.com/api/"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}
