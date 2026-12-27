package com.botwhatsapp.app.engine

import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.LogStore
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
    private const val MODELS = "https://api.groq.com/openai/v1/models"

    private val http = OkHttpClient.Builder()
        .callTimeout(2, TimeUnit.MINUTES)
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    /** One turn of a conversation. role is "system", "user" or "assistant". */
    data class Turn(val role: String, val content: String)

    /**
     * Asks the model and returns its answer.
     *
     * Pass an empty [model] to let the app choose. Hosted models are retired
     * without warning - this one was answering fine until Groq removed it - so
     * a dead name is treated as something to fix rather than an error to show
     * the user: the list of live models is fetched, the best one is saved, and
     * the question is asked again.
     */
    suspend fun complete(
        turns: List<Turn>,
        model: String = "",
        maxTokens: Int = 600,
        temperature: Double = 0.6,
    ): String = withContext(Dispatchers.IO) {
        val chosen = model.trim().ifBlank { currentModel() }
        try {
            ask(turns, chosen, maxTokens, temperature)
        } catch (gone: ModelGone) {
            val replacement = discover()
            BotApp.settings.setGroqChatModel(replacement)
            LogStore.warn("Groq retired '$chosen'; switched to '$replacement'")
            ask(turns, replacement, maxTokens, temperature)
        }
    }

    /** The model to use now: the saved one, or the best live one if none is saved. */
    private suspend fun currentModel(): String {
        val saved = BotApp.settings.groqChatModel.first().trim()
        if (saved.isNotEmpty()) return saved
        val found = discover()
        BotApp.settings.setGroqChatModel(found)
        LogStore.info("Groq model set to '$found'")
        return found
    }

    /**
     * Asks Groq which models the account can actually use, and picks one.
     *
     * Preference order is written down rather than inferred, because the list
     * holds speech and moderation models too, and "first in the list" is not a
     * sensible way to choose what answers someone's question.
     */
    suspend fun discover(): String {
        val live = listChatModels()
        if (live.isEmpty()) {
            throw IllegalStateException(
                "Groq לא החזיר שום מודל זמין. תבדוק שהמפתח תקין.",
            )
        }
        PREFERRED.forEach { wanted ->
            live.firstOrNull { it.contains(wanted, ignoreCase = true) }?.let { return it }
        }
        return live.first()
    }

    /** Model ids the account can use for chat, speech and moderation excluded. */
    suspend fun listChatModels(): List<String> = withContext(Dispatchers.IO) {
        val key = BotApp.settings.groqApiKey.first()
        if (key.isBlank()) {
            throw IllegalStateException("לא הוגדר מפתח Groq — תוסיף אותו בהגדרות")
        }
        val request = Request.Builder()
            .url(MODELS)
            .header("Authorization", "Bearer $key")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(explain(response.code, text))
            val list = runCatching { JSONObject(text).getJSONArray("data") }
                .getOrElse { throw IllegalStateException("תשובה לא צפויה מ-Groq") }
            buildList {
                for (i in 0 until list.length()) {
                    val item = list.getJSONObject(i)
                    val id = item.optString("id")
                    if (id.isBlank()) continue
                    if (!item.optBoolean("active", true)) continue
                    if (NOT_FOR_CHAT.any { id.contains(it, ignoreCase = true) }) continue
                    add(id)
                }
            }
        }
    }

    private suspend fun ask(
        turns: List<Turn>,
        model: String,
        maxTokens: Int,
        temperature: Double,
    ): String {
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

        return http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                if (retiredModel(response.code, text)) throw ModelGone(model)
                throw IllegalStateException(explain(response.code, text))
            }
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

    /** Thrown when Groq says the model we asked for no longer exists. */
    private class ModelGone(val model: String) : Exception(model)

    private fun retiredModel(code: Int, body: String): Boolean {
        if (code != 404 && code != 400) return false
        val detail = runCatching {
            JSONObject(body).getJSONObject("error").getString("message")
        }.getOrDefault(body)
        return detail.contains("decommissioned", true) ||
            detail.contains("does not exist", true) ||
            detail.contains("model_not_found", true)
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

    /**
     * Which live model to prefer, matched as a substring so a version bump in
     * the name does not need a new build.
     */
    private val PREFERRED = listOf(
        "gpt-oss-120b",
        "llama-3.3-70b",
        "qwen3",
        "minimax",
        "gpt-oss-20b",
        "llama-3.1-8b",
    )

    /** Speech, moderation and embedding models, which cannot answer a question. */
    private val NOT_FOR_CHAT = listOf(
        "whisper", "tts", "orpheus", "playai", "guard", "embed", "safeguard",
    )
}
