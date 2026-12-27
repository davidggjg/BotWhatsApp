package com.botwhatsapp.app.engine

import com.botwhatsapp.app.BotApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Text generation through Groq, using the same key as transcription.
 *
 * Groq is worth the dependency here because it is fast enough to answer inside
 * a chat: a reply that takes twenty seconds reads as broken, and most hosted
 * models do take that long.
 *
 * The model is a setting rather than a constant. Hosted model names are retired
 * on a few months' notice, and when that happens the fix should be typing a new
 * name into the app, not waiting for a new build.
 */
object GroqChat {

    private const val ENDPOINT = "https://api.groq.com/openai/v1/chat/completions"

    private val http = OkHttpClient.Builder()
        .callTimeout(2, TimeUnit.MINUTES)
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    /** One turn of a conversation. role is "system", "user" or "assistant". */
    data class Turn(val role: String, val content: String)

    suspend fun complete(
        turns: List<Turn>,
        model: String,
        maxTokens: Int = 600,
        temperature: Double = 0.6,
    ): String = withContext(Dispatchers.IO) {
        val key = BotApp.settings.groqApiKey.first()
        if (key.isBlank()) {
            throw IllegalStateException("לא הוגדר מפתח Groq — תוסיף אותו בהגדרות")
        }

        val messages = JSONArray()
        turns.forEach { turn ->
            messages.put(JSONObject().put("role", turn.role).put("content", turn.content))
        }
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("max_tokens", maxTokens)
            .put("temperature", temperature)
            .toString()
            .toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url(ENDPOINT)
            .header("Authorization", "Bearer $key")
            .post(body)
            .build()

        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(explain(response.code, text))
            val answer = runCatching {
                JSONObject(text)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
            }.getOrElse { throw IllegalStateException("תשובה לא צפויה מ-Groq") }
            answer.trim().ifBlank { throw IllegalStateException("Groq החזיר תשובה ריקה") }
        }
    }

    private fun explain(code: Int, body: String): String {
        val detail = runCatching {
            JSONObject(body).getJSONObject("error").getString("message")
        }.getOrDefault("")
        return when {
            code == 401 -> "מפתח ה-Groq לא תקין"
            code == 429 -> "Groq הגביל זמנית את הבקשות. נסה שוב בעוד רגע"
            detail.contains("decommissioned", true) || detail.contains("does not exist", true) ->
                "המודל שהוגדר כבר לא קיים ב-Groq. תעדכן את שם המודל בהגדרות"
            detail.isNotBlank() -> "Groq: ${detail.take(200)}"
            else -> "Groq החזיר שגיאה $code"
        }
    }

    /** Models worth offering, newest useful first. Free text is allowed too. */
    val SUGGESTED = listOf(
        "llama-3.3-70b-versatile",
        "openai/gpt-oss-120b",
        "openai/gpt-oss-20b",
        "llama-3.1-8b-instant",
    )

    const val DEFAULT_MODEL = "llama-3.3-70b-versatile"
}
