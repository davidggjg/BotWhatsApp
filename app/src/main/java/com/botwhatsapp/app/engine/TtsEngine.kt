package com.botwhatsapp.app.engine

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.botwhatsapp.app.core.BotBridge
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Text-to-speech using the device's own engine (Samsung/Google), which works
 * offline and costs nothing. It writes a WAV, which WhatsApp will not play, so
 * the result goes through [VoiceEncoder].
 */
class TtsEngine(private val context: Context) {

    suspend fun synthesize(
        text: String,
        locale: Locale = Locale("he", "IL"),
    ): VoiceEncoder.Encoded {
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
