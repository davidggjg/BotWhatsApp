package com.botwhatsapp.app.engine

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.LogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class BlueTtsVoice(val id: String, val name: String)

/** Small HTTP client for the local BlueTTS WebUI server. */
object BlueTtsClient {
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 120_000

    suspend fun fetchVoices(baseUrl: String): List<BlueTtsVoice> = withContext(Dispatchers.IO) {
        val connection = URL("${baseUrl.trimEnd('/')}/api/status").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = 12_000
            val code = connection.responseCode
            val payload = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            check(code in 200..299) { "BlueTTS לא זמין (HTTP $code)" }
            val json = JSONObject(payload)
            check(json.optBoolean("ok")) { "BlueTTS החזיר תשובה לא תקינה" }
            val array = json.optJSONArray("voices") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    if (id.isNotEmpty()) add(BlueTtsVoice(id, item.optString("name", id)))
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun synthesizeToWav(baseUrl: String, voice: String, text: String, output: File) =
        withContext(Dispatchers.IO) {
            val connection = URL("${baseUrl.trimEnd('/')}/api/synthesize")
                .openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val body = JSONObject().put("voice", voice).put("text", text).toString()
                    .toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }

                val code = connection.responseCode
                val response = (if (code in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                check(code in 200..299) {
                    runCatching { JSONObject(response).optString("error") }
                        .getOrNull()?.takeIf { it.isNotBlank() }
                        ?: "BlueTTS יצירת הדיבור נכשלה (HTTP $code)"
                }
                val json = JSONObject(response)
                check(json.optBoolean("ok")) { json.optString("error", "BlueTTS החזיר שגיאה") }

                // The server returns only a relative /outputs/<file>.wav path.
                val path = json.optString("file")
                val filename = path.substringAfterLast('/')
                require(path.startsWith("/outputs/") &&
                    filename.matches(Regex("[A-Za-z0-9._-]+\\.wav"))) {
                    "BlueTTS החזיר נתיב קובץ לא תקין"
                }

                val download = URL("${baseUrl.trimEnd('/')}/outputs/$filename")
                    .openConnection() as HttpURLConnection
                try {
                    download.connectTimeout = CONNECT_TIMEOUT_MS
                    download.readTimeout = READ_TIMEOUT_MS
                    check(download.responseCode in 200..299) { "לא ניתן להוריד את קובץ ה־WAV מ־BlueTTS" }
                    output.outputStream().use { out -> download.inputStream.use { it.copyTo(out) } }
                    require(output.isFile && output.length() > 44L) { "BlueTTS החזיר קובץ WAV ריק או פגום" }
                } finally {
                    download.disconnect()
                }
            } finally {
                connection.disconnect()
            }
        }
}

/**
 * Prefer the local Hebrew BlueTTS engine (default voice: Noa). If it is
 * disabled, stopped, or fails, fall back to the phone's built-in Android TTS
 * (Samsung/Google, offline). Either way a WAV is written, which WhatsApp will
 * not play, so the result goes through [VoiceEncoder].
 */
class TtsEngine(private val context: Context) {

    suspend fun synthesize(
        text: String,
        locale: Locale = Locale("he", "IL"),
    ): VoiceEncoder.Encoded {
        require(text.isNotBlank()) { "אין טקסט להקראה" }
        val settings = BotApp.settings

        if (settings.blueTtsEnabled.first()) {
            val baseUrl = settings.blueTtsBaseUrl.first().trim().trimEnd('/')
            val voice = settings.blueTtsVoice.first().ifBlank { "noa" }
            val blueWav = File(BotBridge.workDir, "bluetts_${System.currentTimeMillis()}.wav")
            try {
                BlueTtsClient.synthesizeToWav(baseUrl, voice, text, blueWav)
                return VoiceEncoder.encode(blueWav)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                LogStore.warn(
                    "BlueTTS failed for voice '$voice'; using Android TTS fallback: ${error.message}"
                )
            } finally {
                blueWav.delete()
            }
        }

        val wav = File(BotBridge.workDir, "tts_${System.currentTimeMillis()}.wav")
        synthesizeToWav(text, locale, wav)
        return try {
            VoiceEncoder.encode(wav)
        } finally {
            wav.delete()
        }
    }

    private suspend fun synthesizeToWav(text: String, locale: Locale, out: File): File =
        suspendCancellableCoroutine { cont ->
            var tts: TextToSpeech? = null
            tts = TextToSpeech(context) { status ->
                if (status != TextToSpeech.SUCCESS) {
                    tts?.shutdown()
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("TTS engine unavailable"))
                    return@TextToSpeech
                }
                val engine = tts ?: return@TextToSpeech
                val langResult = engine.setLanguage(locale)
                if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    // Fall back to the device default rather than failing outright.
                    engine.setLanguage(Locale.getDefault())
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        engine.shutdown()
                        if (cont.isActive) cont.resume(out)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        engine.shutdown()
                        if (cont.isActive) cont.resumeWithException(IllegalStateException("TTS synthesis failed"))
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        engine.shutdown()
                        if (cont.isActive) {
                            cont.resumeWithException(IllegalStateException("TTS synthesis failed ($errorCode)"))
                        }
                    }
                })
                val result = engine.synthesizeToFile(text, null, out, "bot-tts")
                if (result != TextToSpeech.SUCCESS) {
                    engine.shutdown()
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("TTS could not start"))
                }
            }
            cont.invokeOnCancellation { tts?.shutdown() }
        }
}
