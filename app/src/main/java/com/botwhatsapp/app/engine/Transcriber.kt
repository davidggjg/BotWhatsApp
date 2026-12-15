package com.botwhatsapp.app.engine

import android.content.Context
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.IncomingMessage
import com.botwhatsapp.app.core.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Speech-to-text through Groq's Whisper endpoint.
 *
 * WhatsApp voice notes are Ogg/Opus and video notes are MP4 — both formats Groq
 * accepts directly, so no local transcoding is needed for transcription.
 */
class Transcriber(private val context: Context) {

    private val http = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.MINUTES)
        .readTimeout(10, TimeUnit.MINUTES)
        .build()

    /** Transcribes the media of [msg], or of the message it replies to. */
    suspend fun transcribeFor(msg: IncomingMessage): String {
        val targetId = when {
            msg.hasMedia -> msg.id
            msg.quotedId.isEmpty() ->
                throw IllegalStateException("תגיב עם הפקודה על הודעה קולית או סרטון")
            msg.quotedMediaType.isBlank() ->
                throw IllegalStateException("ההודעה שהגבת עליה היא טקסט — אין מה לתמלל")
            else -> msg.quotedId
        }

        val info = BotBridge.mediaInfo(targetId).getOrElse {
            throw IllegalStateException(
                "לא הצלחתי להגיע למדיה של ההודעה הזו — נסה להגיב ישירות על ההודעה הקולית עצמה",
            )
        }
        if (info.mediaType !in setOf("audio", "video", "document")) {
            throw IllegalStateException("אי אפשר לתמלל ${info.mediaType}")
        }

        val maxMb = BotApp.settings.maxUploadMb.first()
        if (info.fileLength > maxMb * 1024L * 1024L) {
            throw IllegalStateException("הקובץ גדול מ-${maxMb}MB")
        }

        val ext = extensionFor(info.mimeType, info.mediaType)
        val file = File(BotBridge.workDir, "stt_$targetId.$ext")
        var upload = file
        try {
            BotBridge.downloadMedia(targetId, file).getOrThrow()
            // Speech recognition only needs mono 16 kHz. Stripping a video down
            // to that turns tens of megabytes into about one, so the upload is
            // quick and the size limit stops mattering.
            if (info.mediaType != "audio" || file.length() > 2 * 1024 * 1024) {
                Ffmpeg.toSpeechAudio(file)?.let { upload = it }
            }
            val mime = if (upload === file) info.mimeType else "audio/mp4"
            return transcribe(upload, mime)
        } finally {
            file.delete()
            if (upload !== file) upload.delete()
        }
    }

    suspend fun transcribe(file: File, mimeType: String): String = withContext(Dispatchers.IO) {
        val key = BotApp.settings.groqApiKey.first()
        if (key.isBlank()) {
            throw IllegalStateException("לא הוגדר מפתח Groq — תוסיף אותו בהגדרות")
        }
        val model = BotApp.settings.groqSttModel.first()

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                file.name,
                file.asRequestBody(mimeType.substringBefore(";").ifBlank { "application/octet-stream" }.toMediaType()),
            )
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .build()

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $key")
            .post(body)
            .build()

        http.newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                LogStore.error("groq ${response.code}: ${payload.take(300)}")
                throw IllegalStateException("transcription failed (HTTP ${response.code})")
            }
            val text = JSONObject(payload).optString("text").trim()
            if (text.isEmpty()) throw IllegalStateException("empty transcript")
            text
        }
    }

    private fun extensionFor(mime: String, mediaType: String): String = when {
        mime.contains("opus") || mime.contains("ogg") -> "ogg"
        mime.contains("mpeg") -> "mp3"
        mime.contains("mp4") && mediaType == "audio" -> "m4a"
        mime.contains("mp4") -> "mp4"
        mime.contains("wav") -> "wav"
        mime.contains("webm") -> "webm"
        mediaType == "video" -> "mp4"
        else -> "bin"
    }
}
