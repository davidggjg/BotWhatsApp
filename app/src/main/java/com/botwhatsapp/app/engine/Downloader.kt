package com.botwhatsapp.app.engine

import android.content.Context
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.LogStore
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads media from a link with yt-dlp, which runs as real Python inside the
 * app — no server, no shelling out to a binary.
 *
 * Two constraints shape everything here:
 *
 * 1. There is no ffmpeg on board, so every format string asks yt-dlp for a
 *    single already-muxed file. Anything needing a merge is not requested at
 *    all, rather than requested and then failing at the last step.
 * 2. The library's Java wrapper does not run yt-dlp's real command line. It
 *    maps a short list of flags onto YoutubeDL options and silently drops the
 *    rest, so only flags from that list are passed below. Size is therefore
 *    capped through the format selector and checked again on the finished file.
 */
class Downloader(private val context: Context) {

    enum class Mode { VIDEO, AUDIO }

    private val upgrade = YtDlpUpgrade(context)

    suspend fun download(url: String, mode: Mode, maxMb: Int): Result = withContext(Dispatchers.IO) {
        val target = File(BotBridge.workDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            runYtDlp(url, mode, maxMb, target)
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
            } catch (second: Exception) {
                target.deleteRecursively()
                // The first failure is the one that explains the problem.
                throw IllegalStateException(failure.message ?: second.message)
            }
        }

        val file = target.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.maxByOrNull { it.length() }
            ?: run {
                target.deleteRecursively()
                throw IllegalStateException("ההורדה הסתיימה אך לא נוצר קובץ — ייתכן שהקובץ גדול מהמגבלה")
            }

        val title = file.nameWithoutExtension
        var ready = file
        var sizeMb = file.length() / 1024 / 1024
        if (sizeMb > maxMb && mode == Mode.VIDEO) {
            // Re-encode to fit rather than refuse to send it.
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

    private suspend fun runYtDlp(url: String, mode: Mode, maxMb: Int, target: File) {
        prepareEngine()

        val request = YtDlpRequest(url)
            .setOutputTemplate(File(target, "%(title).70s.%(ext)s").absolutePath)
            .addOption("--no-playlist")
            .addOption("--restrict-filenames")
            .addOption("-f", formatFor(mode, maxMb))

        LogStore.info("yt-dlp: ${mode.name.lowercase()} ← $url")

        val response = try {
            YtDlp.execute(request) { progress, _, _ ->
                // Progress arrives very frequently; only note the milestones.
                val step = progress.toInt()
                if (step > 0 && step % 25 == 0) LogStore.info("yt-dlp: $step%")
            }
        } catch (e: Exception) {
            throw IllegalStateException(friendlyError(e.message.orEmpty()))
        }

        if (!response.isSuccess) {
            val detail = response.errorOutput.orEmpty().ifBlank { response.output.orEmpty() }
            LogStore.error("yt-dlp exit ${response.exitCode}: ${detail.take(400)}")
            throw IllegalStateException(friendlyError(detail))
        }
    }

    /**
     * Asks only for formats that are already a single file. Without ffmpeg,
     * yt-dlp cannot merge a separate video and audio stream, so requesting the
     * "best" overall would download two files and then fail.
     */
    private fun formatFor(mode: Mode, maxMb: Int): String = when (mode) {
        Mode.AUDIO -> "ba[ext=m4a]/ba[ext=mp3]/ba"
        Mode.VIDEO -> "b[ext=mp4][filesize<${maxMb}M]/b[ext=mp4]/b"
    }

    private fun friendlyError(raw: String): String = when {
        raw.contains("Unsupported URL", true) -> "האתר הזה לא נתמך"
        raw.contains("Private video", true) || raw.contains("login", true) ->
            "הסרטון פרטי או דורש התחברות"
        raw.contains("Video unavailable", true) -> "הסרטון לא זמין"
        raw.contains("larger than", true) -> "הקובץ גדול מהמגבלה שהגדרת"
        raw.contains("Requested format is not available", true) ->
            "אין פורמט מתאים להורדה ללא עיבוד נוסף"
        raw.isBlank() -> "ההורדה נכשלה"
        else -> "ההורדה נכשלה: ${cleanUp(raw)}"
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
