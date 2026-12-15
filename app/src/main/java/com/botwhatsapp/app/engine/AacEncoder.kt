package com.botwhatsapp.app.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal 16-bit PCM WAV -> AAC/M4A encoder built on MediaCodec.
 *
 * Android's TextToSpeech only writes WAV, which WhatsApp will not play inline.
 * Re-encoding to AAC in an MP4 container makes it a normal playable audio
 * message. (True Opus voice notes need ffmpeg; that lands with the downloader.)
 */
object AacEncoder {

    private const val TIMEOUT_US = 10_000L
    private const val BITRATE = 64_000

    fun encodeWavToM4a(wav: File): File {
        val out = File(wav.parentFile, wav.nameWithoutExtension + ".m4a")
        val header = readWavHeader(wav)

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            header.sampleRate,
            header.channels,
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        RandomAccessFile(wav, "r").use { input ->
            input.seek(header.dataOffset.toLong())
            var remaining = header.dataSize
            var presentationUs = 0L
            var inputDone = false
            val bytesPerSecond = header.sampleRate * header.channels * 2

            while (true) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        buffer.clear()
                        val chunk = ByteArray(minOf(buffer.capacity(), remaining))
                        val read = if (chunk.isEmpty()) -1 else input.read(chunk)
                        if (read <= 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0, presentationUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            buffer.put(chunk, 0, read)
                            codec.queueInputBuffer(inIndex, 0, read, presentationUs, 0)
                            remaining -= read
                            presentationUs += read * 1_000_000L / bytesPerSecond
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }

                    outIndex >= 0 -> {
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

                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone -> {
                        // Keep draining; the encoder will emit EOS shortly.
                    }
                }
            }
        }

        codec.stop()
        codec.release()
        if (muxerStarted) {
            muxer.stop()
        }
        muxer.release()
        return out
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

                "data" -> return WavHeader(sampleRate, channels.coerceAtLeast(1), offset + 8, size)
            }
            offset += 8 + size + (size % 2)
        }
        error("WAV data chunk not found")
    }
}
