package com.botwhatsapp.app.engine

import android.content.Context
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.LogStore
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads media from a link with yt-dlp, which runs as real Python inside the
 * app — no server, no shelling out to a binary.
 *
 * There is no ffmpeg on board, so every format string asks yt-dlp for a single
 * already-muxed file. Anything that would need merging or re-encoding is simply
 * not requested, rather than requested and then failing at the last step.
 */
class Downloader(private val context: Context) {

    enum class Mode { VIDEO, AUDIO }

    suspend fun download(url: String, mode: Mode, maxMb: Int): Result = withContext(Dispatchers.IO) {
        ensureInitialised()

        val target = File(BotBridge.workDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }
        val request = YtDlpRequest(url)
            .setOutputTemplate(File(target, "%(title).70s.%(ext)s").absolutePath)
            .addOption("--no-playlist")
            .addOption("--no-warnings")
            .addOption("--no-mtime")
            .addOption("--restrict-filenames")
            .addOption("--max-filesize", "${maxMb}M")
            .addOption("-f", formatFor(mode, maxMb))

        LogStore.info("yt-dlp: ${mode.name.lowercase()} ← $url")

        val response = try {
            YtDlp.execute(request) { progress, _, _ ->
                // Progress arrives very frequently; only note the milestones.
                val step = progress.toInt()
                if (step > 0 && step % 25 == 0) LogStore.info("yt-dlp: $step%")
            }
        } catch (e: Exception) {
            target.deleteRecursively()
            throw IllegalStateException(friendlyError(e.message.orEmpty()))
        }

        if (!response.isSuccess) {
            val detail = response.errorOutput.orEmpty().ifBlank { response.output.orEmpty() }
            LogStore.error("yt-dlp exit ${response.exitCode}: ${detail.take(400)}")
            target.deleteRecursively()
            throw IllegalStateException(friendlyError(detail))
        }

        val file = target.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.maxByOrNull { it.length() }
            ?: run {
                target.deleteRecursively()
                throw IllegalStateException("ההורדה הסתיימה אך לא נוצר קובץ — ייתכן שהקובץ גדול מהמגבלה")
            }

        val sizeMb = file.length() / 1024 / 1024
        if (sizeMb > maxMb) {
            val name = file.name
            target.deleteRecursively()
            throw IllegalStateException("$name שוקל ${sizeMb}MB, מעל המגבלה של ${maxMb}MB")
        }

        LogStore.info("yt-dlp: ${file.name} (${sizeMb}MB)")
        Result(file = file, directory = target, title = file.nameWithoutExtension)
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
        raw.contains("max-filesize", true) || raw.contains("larger than", true) ->
            "הקובץ גדול מהמגבלה שהגדרת"
        raw.contains("Requested format is not available", true) ->
            "אין פורמט מתאים להורדה ללא עיבוד נוסף"
        raw.isBlank() -> "ההורדה נכשלה"
        else -> "ההורדה נכשלה: ${raw.lines().lastOrNull { it.isNotBlank() }?.take(160) ?: raw.take(160)}"
    }

    data class Result(val file: File, val directory: File, val title: String)

    companion object {
        @Volatile
        private var initialised = false

        /**
         * Unpacks the bundled Python runtime. Slow the first time, so it is done
         * once and the wait is logged rather than appearing as a hang.
         */
        @Synchronized
        private fun initialiseOnce(context: Context) {
            if (initialised) return
            LogStore.info("yt-dlp: preparing the Python runtime, this takes a moment on first use")
            YtDlp.init(context.applicationContext)
            initialised = true
            LogStore.info("yt-dlp: ready")
        }
    }

    private fun ensureInitialised() {
        if (!initialised) initialiseOnce(context)
    }
}
