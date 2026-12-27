package com.botwhatsapp.app.engine

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.botwhatsapp.app.core.LogStore
import java.io.File

/**
 * ffmpeg, as a library rather than a binary.
 *
 * Android forbids an app from executing a file it wrote itself, which is why
 * Termux is pinned to an old target SDK. ffmpeg-kit links ffmpeg in as a native
 * library instead, so none of that applies — and there is no subprocess to
 * manage either.
 *
 * Everything here returns a result rather than throwing on a conversion that
 * did not work: a missing conversion should degrade the output, not lose the
 * user's file.
 */
object Ffmpeg {

    /** Runs ffmpeg. Returns true on success; the output is logged on failure. */
    fun run(vararg arguments: String): Boolean {
        val session = FFmpegKit.executeWithArguments(arrayOf(*arguments))
        if (ReturnCode.isSuccess(session.returnCode)) return true
        LogStore.warn("ffmpeg failed (${session.returnCode}): ${session.output?.takeLast(300).orEmpty()}")
        return false
    }

    /** Length in whole seconds, or 0 if it cannot be read. */
    fun durationSeconds(file: File): Int = runCatching {
        val info = FFprobeKit.getMediaInformation(file.absolutePath).mediaInformation ?: return 0
        info.duration?.toDoubleOrNull()?.toInt() ?: 0
    }.getOrDefault(0)

    /**
     * Encodes to Opus in Ogg — what a WhatsApp voice note actually is.
     * Mono at 32 kbit/s is plenty for speech and keeps the file tiny.
     */
    fun toVoiceNote(source: File): File? {
        val out = File(source.parentFile, "${source.nameWithoutExtension}.ogg")
        val ok = run(
            "-y", "-hide_banner", "-loglevel", "error",
            "-i", source.absolutePath,
            "-vn",
            "-c:a", "libopus", "-b:a", "32k", "-ar", "48000", "-ac", "1",
            "-application", "voip",
            out.absolutePath,
        )
        if (!ok || !out.isFile || out.length() == 0L) {
            out.delete()
            return null
        }
        return out
    }

    /**
     * Strips a recording down to a small mono audio file for speech-to-text.
     * A 50 MB video becomes about a megabyte, so the upload is quick and the
     * size limit stops being a problem.
     */
    fun toSpeechAudio(source: File): File? {
        val out = File(source.parentFile, "${source.nameWithoutExtension}_stt.m4a")
        val ok = run(
            "-y", "-hide_banner", "-loglevel", "error",
            "-i", source.absolutePath,
            "-vn",
            "-c:a", "aac", "-b:a", "32k", "-ar", "16000", "-ac", "1",
            out.absolutePath,
        )
        if (!ok || !out.isFile || out.length() == 0L) {
            out.delete()
            return null
        }
        return out
    }

    /**
     * Re-encodes a video to fit under [maxMb], instead of refusing to send it.
     * The bitrate is worked out from the length, with a floor so the result is
     * still watchable; a very long video may still come out over the limit.
     */
    fun shrinkVideo(source: File, maxMb: Int): File? {
        val seconds = durationSeconds(source).coerceAtLeast(1)
        // Leave a tenth for container overhead and the audio track.
        val budgetBits = maxMb * 8L * 1024 * 1024 * 9 / 10
        val audioBitrate = 64_000L
        val videoBitrate = (budgetBits / seconds - audioBitrate).coerceAtLeast(200_000L)
        val out = File(source.parentFile, "${source.nameWithoutExtension}_small.mp4")
        LogStore.info("ffmpeg: shrinking ${source.name} (${seconds}s) to fit ${maxMb}MB")
        val ok = run(
            "-y", "-hide_banner", "-loglevel", "error",
            "-i", source.absolutePath,
            "-c:v", "libx264", "-preset", "veryfast",
            "-b:v", "$videoBitrate", "-maxrate", "$videoBitrate", "-bufsize", "${videoBitrate * 2}",
            "-vf", "scale='min(1280,iw)':-2",
            "-c:a", "aac", "-b:a", "${audioBitrate / 1000}k",
            "-movflags", "+faststart",
            out.absolutePath,
        )
        if (!ok || !out.isFile || out.length() == 0L) {
            out.delete()
            return null
        }
        return out
    }

    /**
     * Joins a video-only file and an audio-only file into one playable mp4.
     *
     * This is what makes YouTube work at all. YouTube stopped serving a single
     * file holding both picture and sound for anything above 360p, so yt-dlp
     * has to fetch the two streams separately — and it refuses to even start
     * such a download unless it can merge them afterwards, which needs ffmpeg.
     * We do the merge here instead.
     *
     * The streams are copied, not re-encoded, when the container will take
     * them: a two-minute clip then merges in well under a second. Opus or
     * Vorbis audio cannot live in an mp4, so that case re-encodes the sound
     * only and leaves the picture untouched.
     */
    fun mux(video: File, audio: File): File? {
        val out = File(video.parentFile, "${video.nameWithoutExtension}_muxed.mp4")
        val base = arrayOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-i", video.absolutePath,
            "-i", audio.absolutePath,
            "-map", "0:v:0", "-map", "1:a:0",
        )
        val tail = arrayOf("-shortest", "-movflags", "+faststart", out.absolutePath)

        if (run(*base, "-c", "copy", *tail) && out.isFile && out.length() > 0) return out
        out.delete()

        LogStore.info("ffmpeg: streams cannot be copied as-is, re-encoding the audio")
        if (run(*base, "-c:v", "copy", "-c:a", "aac", "-b:a", "128k", *tail) &&
            out.isFile && out.length() > 0
        ) {
            return out
        }
        out.delete()
        return null
    }
}
