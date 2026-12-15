package com.botwhatsapp.app.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.botwhatsapp.app.core.LogStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns the WAV that Android's text-to-speech writes into something WhatsApp
 * will play.
 *
 * A real voice note has to be Opus in an Ogg container; anything else sent with
 * that mime type arrives as a 0:00 bubble that WhatsApp refuses to open.
 *
 * ffmpeg handles this in one call. The two paths below it are kept for the
 * case where ffmpeg cannot produce Opus on a given device: MediaCodec writing
 * Opus into Ogg (Android 10 and up, which needs the audio resampled to 48 kHz
 * first, as Opus takes no rate that TTS produces), and failing that AAC in MP4
 * sent as an ordinary audio message — playable, just without the waveform.
 */
object VoiceEncoder {

    data class Encoded(
        val file: File,
        val mimeType: String,
        val seconds: Int,
        val isVoiceNote: Boolean,
    )

    private const val TIMEOUT_US = 10_000L
    private const val BITRATE = 48_000
    private const val OPUS_RATE = 48_000

    fun encode(wav: File): Encoded {
        val header = readWavHeader(wav)
        val seconds = (header.dataSize.toLong() / (header.sampleRate.toLong() * header.channels * 2))
            .toInt()
            .coerceAtLeast(1)

        // ffmpeg does this properly, with a real libopus encoder.
        Ffmpeg.toVoiceNote(wav)?.let {
            return Encoded(it, "audio/ogg; codecs=opus", seconds, isVoiceNote = true)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val out = convert(
                    wav = wav,
                    header = header,
                    codecMime = MediaFormat.MIMETYPE_AUDIO_OPUS,
                    muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
                    extension = "ogg",
                    outputRate = OPUS_RATE,
                )
                return Encoded(out, "audio/ogg; codecs=opus", seconds, isVoiceNote = true)
            }.onFailure { LogStore.warn("opus encoding unavailable (${it.message}); sending as m4a") }
        }

        val out = convert(
            wav = wav,
            header = header,
            codecMime = MediaFormat.MIMETYPE_AUDIO_AAC,
            muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            extension = "m4a",
            outputRate = header.sampleRate,
        )
        return Encoded(out, "audio/mp4", seconds, isVoiceNote = false)
    }

    private fun convert(
        wav: File,
        header: WavHeader,
        codecMime: String,
        muxerFormat: Int,
        extension: String,
        outputRate: Int,
    ): File {
        val out = File(wav.parentFile, "${wav.nameWithoutExtension}.$extension")
        val format = MediaFormat.createAudioFormat(codecMime, outputRate, header.channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            if (codecMime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
        }

        val codec = MediaCodec.createEncoderByType(codecMime)
        val muxer = MediaMuxer(out.absolutePath, muxerFormat)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            RandomAccessFile(wav, "r").use { input ->
                input.seek(header.dataOffset.toLong())
                var remaining = header.dataSize
                var presentationUs = 0L
                var inputDone = false
                val bytesPerSecond = outputRate * header.channels * 2

                while (true) {
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIndex >= 0) {
                            val buffer = codec.getInputBuffer(inIndex)!!
                            buffer.clear()
                            // Read less than the buffer holds, since resampling
                            // upwards makes the chunk grow.
                            val want = minOf(buffer.capacity() / 4, remaining)
                            val chunk = ByteArray(want)
                            val read = if (want == 0) -1 else input.read(chunk)
                            if (read <= 0) {
                                codec.queueInputBuffer(
                                    inIndex, 0, 0, presentationUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                remaining -= read
                                val samples = resample(
                                    chunk, read, header.sampleRate, outputRate, header.channels,
                                )
                                buffer.put(samples)
                                codec.queueInputBuffer(inIndex, 0, samples.size, presentationUs, 0)
                                presentationUs += samples.size * 1_000_000L / bytesPerSecond
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    } else if (outIndex >= 0) {
                        val encoded = codec.getOutputBuffer(outIndex)!!
                        val isConfig = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!isConfig && bufferInfo.size > 0 && muxerStarted) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxerStarted) runCatching { muxer.stop() }
            muxer.release()
        }

        if (!out.isFile || out.length() == 0L) error("encoder produced no audio")
        return out
    }

    /**
     * Linear resampling of 16-bit PCM. Speech at these rates does not need
     * anything more elaborate, and this keeps the whole path dependency-free.
     */
    private fun resample(input: ByteArray, length: Int, from: Int, to: Int, channels: Int): ByteArray {
        if (from == to) return input.copyOf(length)
        val src = ByteBuffer.wrap(input, 0, length).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = src.remaining() / channels
        if (frames < 2) return input.copyOf(length)
        val outFrames = (frames.toLong() * to / from).toInt().coerceAtLeast(1)
        val out = ByteBuffer.allocate(outFrames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outFrames) {
            val position = i.toDouble() * (frames - 1) / outFrames
            val index = position.toInt()
            val fraction = position - index
            val next = minOf(index + 1, frames - 1)
            for (c in 0 until channels) {
                val a = src.get(index * channels + c).toDouble()
                val b = src.get(next * channels + c).toDouble()
                out.putShort((a + (b - a) * fraction).toInt().toShort())
            }
        }
        return out.array()
    }

    private data class WavHeader(
        val sampleRate: Int,
        val channels: Int,
        val dataOffset: Int,
        val dataSize: Int,
    )

    private fun readWavHeader(file: File): WavHeader {
        val bytes = file.readBytes()
        require(bytes.size > 44) { "WAV file too short" }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "not a WAV file" }

        var offset = 12
        var sampleRate = 22_050
        var channels = 1
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4)
            val size = bb.getInt(offset + 4)
            when (id) {
                "fmt " -> {
                    channels = bb.getShort(offset + 10).toInt()
                    sampleRate = bb.getInt(offset + 12)
                }

                "data" -> return WavHeader(
                    sampleRate = sampleRate,
                    channels = channels.coerceAtLeast(1),
                    dataOffset = offset + 8,
                    dataSize = minOf(size, bytes.size - offset - 8),
                )
            }
            offset += 8 + size + (size % 2)
        }
        error("WAV data chunk not found")
    }
}
