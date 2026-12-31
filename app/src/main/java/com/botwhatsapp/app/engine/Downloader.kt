package com.botwhatsapp.app.engine

import android.content.Context
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.LogStore
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads media from a link with yt-dlp, which runs as real Python inside the
 * app — no server, no shelling out to a binary.
 *
 * Two constraints shape everything here:
 *
 * 1. yt-dlp cannot merge anything itself: merging is a post-processing step
 *    that shells out to an ffmpeg binary, and an app may not execute a binary
 *    it wrote. So a download that needs two streams is done as two downloads,
 *    and [Ffmpeg] — the library, not the binary — joins them afterwards.
 *    See [downloadSeparate].
 * 2. The library's Java wrapper does not run yt-dlp's real command line. It
 *    maps a short list of flags onto YoutubeDL options and silently drops the
 *    rest, so only flags from that list appear below: -f, -o, --cookies,
 *    --no-playlist, --restrict-filenames. Size is capped through the format
 *    selector and checked again on the finished file, because --max-filesize
 *    is one of the flags that would be dropped.
 */
class Downloader(private val context: Context) {

    enum class Mode { VIDEO, AUDIO }

    private val upgrade = YtDlpUpgrade(context)

    suspend fun download(url: String, mode: Mode, maxMb: Int): Result = withContext(Dispatchers.IO) {
        val target = File(BotBridge.workDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }

        // The home server, when it is there, can do strictly more than this
        // phone can: a real yt-dlp with every flag working and a real ffmpeg
        // to merge with. When it is not there, carry on here - that fallback
        // is the reason the bot does not live on the server.
        serverAttempt(url, mode, maxMb, target)?.let { return@withContext it }

        val cookies = BotApp.cookies.forUrl(url)
        if (cookies != null) LogStore.info("download: using the saved cookies for this site")

        val produced = try {
            fetch(url, mode, maxMb, target, cookies)
        } catch (failure: Exception) {
            val fallback = TikTokFallback()
            val allowed = mode == Mode.VIDEO &&
                fallback.handles(url) &&
                BotApp.settings.tiktokFallback.first()
            if (!allowed) {
                target.deleteRecursively()
                throw failure
            }
            LogStore.warn("yt-dlp failed (${failure.message}); trying the TikTok resolver")
            target.deleteRecursively()
            target.mkdirs()
            try {
                fallback.download(url, target, maxMb)
                largestFile(target)
            } catch (second: Exception) {
                target.deleteRecursively()
                // The first failure is the one that explains the problem.
                throw IllegalStateException(failure.message ?: second.message)
            }
        }

        val file = produced ?: run {
            target.deleteRecursively()
            throw IllegalStateException("ההורדה הסתיימה אך לא נוצר קובץ")
        }

        val title = file.nameWithoutExtension.removeSuffix("_muxed")
        var ready = file
        var sizeMb = file.length() / 1024 / 1024
        if (sizeMb > maxMb && mode == Mode.VIDEO) {
            // Re-encode to fit rather than refuse to send it.
            LogStore.info("download: ${sizeMb}MB is over the limit, re-encoding smaller")
            Ffmpeg.shrinkVideo(file, maxMb)?.let {
                file.delete()
                ready = it
                sizeMb = it.length() / 1024 / 1024
            }
        }
        if (sizeMb > maxMb) {
            val name = ready.name
            target.deleteRecursively()
            throw IllegalStateException("$name שוקל ${sizeMb}MB, מעל המגבלה של ${maxMb}MB")
        }

        LogStore.info("download ready: ${ready.name} (${sizeMb}MB)")
        Result(
            file = ready,
            directory = target,
            title = title,
            seconds = Ffmpeg.durationSeconds(ready),
        )
    }

    /**
     * Gets the media, as one file or as two joined together.
     *
     * Audio-only is always a single stream. For video we ask for a ready-made
     * file first, because most sites still have one and one request is quicker
     * and less conspicuous than two. YouTube is the exception and is not asked
     * at all: it has not served a combined file above 360p for a long time, so
     * that request is a guaranteed "Requested format is not available".
     */
    /**
     * Hands the link to the home server, or returns null to do it here.
     *
     * Null means "the server is not available for this" - no server set up,
     * switched off, or not answering. A server that *is* there and fails is a
     * real failure and is thrown: it already tried harder than the phone can.
     */
    private suspend fun serverAttempt(url: String, mode: Mode, maxMb: Int, target: File): Result? {
        if (!BotApp.settings.serverForDownloads.first()) return null
        if (!ServerClient.configured()) return null
        if (!ServerClient.can("download")) {
            LogStore.info("download: the server is not answering, doing it on the phone")
            return null
        }

        LogStore.info("download: handing this to the home server")
        val result = try {
            ServerClient.download(
                url = url,
                audioOnly = mode == Mode.AUDIO,
                maxMb = maxMb,
                into = target,
                onProgress = { LogStore.info("server: $it") },
            )
        } catch (away: ServerClient.ServerUnavailable) {
            LogStore.info("download: ${away.message}, doing it on the phone")
            return null
        } catch (failed: Exception) {
            target.deleteRecursively()
            throw failed
        }
        val sizeMb = result.file.length() / (1024 * 1024)
        if (maxMb > 0 && sizeMb > maxMb) {
            target.deleteRecursively()
            throw IllegalStateException(
                "${result.name} שוקל ${sizeMb}MB, מעל המגבלה של ${maxMb}MB",
            )
        }
        LogStore.info("download: the server finished it (${sizeMb}MB)")
        return Result(
            file = result.file,
            directory = target,
            title = result.name.substringBeforeLast('.'),
            // Read here rather than trusting the server: the duration goes
            // into the WhatsApp message and a wrong one shows as 0:00.
            seconds = Ffmpeg.durationSeconds(result.file),
        )
    }

    private suspend fun fetch(
        url: String,
        mode: Mode,
        maxMb: Int,
        target: File,
        cookies: File?,
    ): File? {
        if (mode == Mode.AUDIO) {
            runYtDlp(url, AUDIO_FORMAT, target, cookies, "audio")
            return largestFile(target)
        }

        if (!splitStreamsOnly(url)) {
            try {
                runYtDlp(url, muxedFormat(maxMb), target, cookies, "video")
                return largestFile(target)
            } catch (noFormat: NoSuitableFormat) {
                LogStore.info("download: no single-file format here, fetching video and audio apart")
                target.listFiles()?.forEach { it.deleteRecursively() }
            }
        }
        return downloadSeparate(url, maxMb, target, cookies)
    }

    /**
     * Fetches the picture and the sound as two downloads and joins them.
     *
     * If the sound cannot be had, the silent video is still returned: a clip
     * without audio is worth more to the person waiting than an error.
     */
    private suspend fun downloadSeparate(
        url: String,
        maxMb: Int,
        target: File,
        cookies: File?,
    ): File? {
        val videoDir = File(target, "v").apply { mkdirs() }
        runYtDlp(url, videoFormat(maxMb), videoDir, cookies, "video track")
        val video = largestFile(videoDir)
            ?: throw IllegalStateException("ההורדה הסתיימה אך לא נוצר קובץ וידאו")

        val audioDir = File(target, "a").apply { mkdirs() }
        val audio = try {
            runYtDlp(url, AUDIO_FORMAT, audioDir, cookies, "audio track")
            largestFile(audioDir)
        } catch (e: Exception) {
            LogStore.warn("download: no audio track (${e.message}); sending the video silent")
            null
        }

        if (audio == null) return video.copyTo(File(target, video.name), overwrite = true)

        val merged = Ffmpeg.mux(video, audio)
        if (merged == null) {
            LogStore.warn("download: merging failed; sending the video silent")
            return video.copyTo(File(target, video.name), overwrite = true)
        }
        val moved = merged.copyTo(File(target, merged.name), overwrite = true)
        videoDir.deleteRecursively()
        audioDir.deleteRecursively()
        return moved
    }

    private fun largestFile(dir: File): File? = dir.listFiles()
        ?.filter { it.isFile && it.length() > 0 }
        ?.maxByOrNull { it.length() }

    /**
     * Runs yt-dlp, waiting out a rate limit rather than giving up on it.
     *
     * A site answering 429 is not refusing; it is asking us to come back. The
     * person who typed the command is still waiting, so this waits once, not
     * five times, and only for a site that said to.
     */
    private suspend fun runYtDlp(
        url: String,
        format: String,
        target: File,
        cookies: File?,
        what: String,
    ) {
        try {
            attempt(url, format, target, cookies, what)
        } catch (limited: RateLimited) {
            LogStore.warn("rate limited; waiting ${RETRY_DELAY_MS / 1000}s and trying once more")
            target.listFiles()?.forEach { it.deleteRecursively() }
            delay(RETRY_DELAY_MS)
            attempt(url, format, target, cookies, what)
        }
    }

    private suspend fun attempt(
        url: String,
        format: String,
        target: File,
        cookies: File?,
        what: String,
    ) {
        prepareEngine()

        val request = YtDlpRequest(url)
            .setOutputTemplate(File(target, "%(title).70s.%(ext)s").absolutePath)
            .addOption("--no-playlist")
            .addOption("--restrict-filenames")
            .addOption("-f", format)
        if (cookies != null) request.addOption("--cookies", cookies.absolutePath)

        LogStore.info("yt-dlp: $what ← $url")

        val response = try {
            YtDlp.execute(request) { progress, _, _ ->
                // Progress arrives very frequently; only note the milestones.
                val step = progress.toInt()
                if (step > 0 && step % 25 == 0) LogStore.info("yt-dlp: $what $step%")
            }
        } catch (e: Exception) {
            throw toFailure(e.message.orEmpty(), url)
        }

        if (!response.isSuccess) {
            val detail = response.errorOutput.orEmpty().ifBlank { response.output.orEmpty() }
            LogStore.error("yt-dlp exit ${response.exitCode}: ${detail.take(400)}")
            throw toFailure(detail, url)
        }
    }

    /** A single file holding both picture and sound, preferring one a phone plays natively. */
    private fun muxedFormat(maxMb: Int) =
        "b[ext=mp4][vcodec^=avc1][filesize<${maxMb}M]/b[ext=mp4][filesize<${maxMb}M]/b[ext=mp4]/b"

    /**
     * Picture only, capped at 720p.
     *
     * H.264 is asked for first on purpose: YouTube's best formats are now AV1
     * or VP9, which many phones cannot decode in hardware and WhatsApp will not
     * always play. Height is capped rather than filesize, because a video-only
     * stream's size is not always known before the download starts.
     */
    private fun videoFormat(maxMb: Int) = buildString {
        append("bv*[ext=mp4][vcodec^=avc1][height<=720]")
        append("/bv*[ext=mp4][vcodec^=avc1]")
        append("/bv*[ext=mp4][height<=720]")
        append("/bv*[height<=720]")
        append("/bv*")
        append("/b[filesize<${maxMb}M]/b")
    }

    /** Sites that never have a single combined file, so asking for one only wastes a request. */
    private fun splitStreamsOnly(url: String): Boolean {
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
            ?.lowercase()
            ?.removePrefix("www.")
            ?: return false
        return SPLIT_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    /** Thrown when the site has nothing matching the format we asked for. */
    private class NoSuitableFormat(message: String) : IllegalStateException(message)

    /** Thrown when the site asked us to slow down. */
    private class RateLimited(message: String) : IllegalStateException(message)

    /**
     * Turns yt-dlp's output into one line a person can act on, and says which
     * site it was talking about.
     */
    private fun toFailure(raw: String, url: String): IllegalStateException {
        val s = raw.lowercase()
        fun has(vararg words: String) = words.any { s.contains(it) }
        val site = com.botwhatsapp.app.data.CookieJar.Site.forUrl(url)
        val name = site?.label ?: "האתר"

        if (has("requested format is not available", "requested format")) {
            return NoSuitableFormat("אין פורמט מתאים להורדה")
        }
        if (has("unsupported url")) {
            return IllegalStateException("הקישור הזה לא נתמך להורדה")
        }
        if (has("private video", "this video is private", "is private")) {
            return IllegalStateException("הסרטון פרטי ואין לבוט גישה אליו")
        }
        if (has(
                "login required", "log in", "sign in", "confirm you're not a bot",
                "confirm you’re not a bot", "requires authentication", "empty media response",
                "rate-limit reached or login", "use --cookies",
            )
        ) {
            val how = if (site == null) {
                "האתר דורש התחברות"
            } else {
                "$name דורש התחברות. שלח לי קובץ cookies עם הכיתוב \"עוגיות ${site.id}\", " +
                    "או הוסף אותו בהגדרות"
            }
            return IllegalStateException(how)
        }
        if (has("not available in your country", "geo restrict", "blocked it in your country")) {
            return IllegalStateException("הסרטון חסום באזור שלך")
        }
        if (has("http error 429", "too many requests", "rate limit", "ip address is blocked")) {
            val advice = if (site != null && BotApp.cookies.forUrl(url) == null) {
                " קובץ cookies של החשבון שלך מקטין את זה מאוד."
            } else {
                ""
            }
            return RateLimited("$name הגביל זמנית את הבקשות. נסה שוב בעוד כמה דקות.$advice")
        }
        if (has(
                "video unavailable", "has been removed", "does not exist", "no longer available",
                "been deleted", "there is no video in this post", "no video formats",
            )
        ) {
            return IllegalStateException("הסרטון לא נמצא, נמחק, או שאין בקישור סרטון להורדה")
        }
        if (has("larger than", "max-filesize")) {
            return IllegalStateException("הקובץ גדול מהמגבלה שהגדרת")
        }
        if (has(
                "unable to download", "timed out", "timeout", "connection reset",
                "temporary failure", "network is unreachable", "urlopen error",
                "remote end closed", "name or service not known",
            )
        ) {
            return IllegalStateException("בעיית רשת בזמן ההורדה. בדוק את החיבור לאינטרנט")
        }
        if (raw.isBlank()) return IllegalStateException("ההורדה נכשלה")
        return IllegalStateException("ההורדה נכשלה: ${cleanUp(raw)}")
    }

    /**
     * Turns a yt-dlp error into one readable line. yt-dlp appends "please
     * report this issue on <url>; confirm you are on the latest version…" to
     * extractor failures, which is advice for us and not for the person
     * waiting on a video — and cutting it mid-way leaves a broken link.
     */
    private fun cleanUp(raw: String): String {
        val line = raw.lines().lastOrNull { it.isNotBlank() } ?: raw
        val trimmed = line
            .substringBefore("; please report this issue")
            .substringBefore("; Confirm you are on the latest version")
            .trim()
            .trimEnd(';', '.')
        return if (trimmed.length > 200) trimmed.take(197) + "…" else trimmed
    }

    data class Result(
        val file: File,
        val directory: File,
        val title: String,
        /** Playing time, so WhatsApp does not show 0:00. */
        val seconds: Int = 0,
    )

    companion object {
        private const val UPDATE_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

        /** Long enough for a rate limit to lift, short enough to keep waiting for. */
        private const val RETRY_DELAY_MS = 25_000L

        private const val AUDIO_FORMAT = "ba[ext=m4a]/ba[acodec^=mp4a]/ba[ext=mp3]/ba/b"

        /** YouTube serves picture and sound apart for everything worth sending. */
        private val SPLIT_HOSTS = listOf("youtube.com", "youtu.be", "youtube-nocookie.com")

        @Volatile
        private var initialised = false

        /**
         * Unpacks the bundled Python runtime and starts the interpreter. Slow
         * the first time, so it is done once and the wait is logged rather than
         * appearing as a hang.
         */
        @Synchronized
        private fun initialiseOnce(context: Context) {
            if (initialised) return
            LogStore.info("yt-dlp: preparing the Python runtime, this takes a moment on first use")
            YtDlp.init(context.applicationContext)
            initialised = true
        }
    }

    /**
     * Starts the engine without downloading anything. A search runs yt-dlp as a
     * Python library, which needs the interpreter already up.
     */
    suspend fun prepare() = withContext(Dispatchers.IO) { prepareEngine() }

    /**
     * Gets a working yt-dlp in place: fetch a newer one if the copy on disk is
     * stale, start Python, then put the downloaded copy ahead of the bundled
     * one on the import path — which only takes effect before anything imports
     * yt_dlp, so it has to happen here and not later.
     */
    private suspend fun prepareEngine() {
        val last = BotApp.settings.ytdlpUpdatedAt.first()
        if (last == 0L || System.currentTimeMillis() - last >= UPDATE_INTERVAL_MS) {
            upgrade.fetchLatest()
            BotApp.settings.setYtdlpUpdatedAt(System.currentTimeMillis())
        }
        val fresh = !initialised
        initialiseOnce(context)
        upgrade.activate()
        if (fresh) LogStore.info("yt-dlp: ready (version ${upgrade.activeVersion()})")
    }

    /** Fetches the newest yt-dlp now. Returns a message describing what happened. */
    suspend fun updateEngine(): String = withContext(Dispatchers.IO) {
        val message = upgrade.fetchLatest()
        BotApp.settings.setYtdlpUpdatedAt(System.currentTimeMillis())
        if (initialised) {
            // Python has already imported yt_dlp in this process; the new copy
            // is picked up the next time the app starts.
            "$message — ייכנס לתוקף בהפעלה הבאה של האפליקציה"
        } else {
            message
        }
    }
}
