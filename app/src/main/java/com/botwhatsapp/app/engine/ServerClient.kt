package com.botwhatsapp.app.engine

import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ConnectionPool
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Talks to the home server, when there is one and it answers.
 *
 * Everything here is written so that the server being away is ordinary rather
 * than an error: [reachable] is the question every caller asks first, it
 * answers quickly or not at all, and the answer is remembered for a short
 * while so a dozen commands in a row do not each wait on the network.
 */
object ServerClient {

    /**
     * A finished piece of work: the file, and what the server called it.
     */
    data class Result(val file: File, val name: String)

    class ServerUnavailable(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true }

    private val http = OkHttpClient.Builder()
        // Short: the point of asking is to find out quickly whether to bother.
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        // On: a connection kept in the pool can be closed by the server
        // between one request and the next, and the next request then fails
        // with "unexpected end of stream" on a server that is perfectly
        // healthy. Retrying the connection is the only cure - the two ends
        // cannot agree on when an idle socket died. It does not make a server
        // that is really down any slower to give up on: this retries a failed
        // connection, not a refusal.
        .retryOnConnectionFailure(true)
        // Keep no connection between requests at all.
        //
        // Reusing one is the usual thing to do and it kept failing here: a
        // connection that looks good in the pool has often been closed at the
        // far end - by the server, by Tailscale, by the phone falling asleep -
        // and the next request dies on it with "server disconnected". Three
        // attempts to tune the two ends into agreement did not fix it, because
        // there is nothing to agree about: neither end can know the other
        // hung up.
        //
        // A fresh connection costs a handshake, a few tens of milliseconds on
        // a home network, against requests that come seconds apart. Paying it
        // every time is cheaper than one lost picture.
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .build()

    /** The file transfer needs longer than a question does. */
    private val transfer = http.newBuilder()
        .readTimeout(10, TimeUnit.MINUTES)
        .build()

    private var lastCheck = 0L
    private var lastAnswer: JsonObject? = null

    private const val CACHE_MS = 30_000L

    private suspend fun base(): String = BotApp.settings.serverUrl.first().trim().trimEnd('/')

    private suspend fun token(): String = BotApp.settings.serverToken.first().trim()

    suspend fun configured(): Boolean = base().isNotBlank() && token().isNotBlank()

    /**
     * Whether the server is there, asked at most once every thirty seconds.
     *
     * Never throws: a caller that cannot reach the server should carry on
     * doing the work itself, not fail.
     */
    suspend fun reachable(): Boolean = health() != null

    /**
     * Tries the server once and says what went wrong, in the user's words.
     *
     * Separate from [health] because that one is deliberately quiet - it is
     * called before every command and must not shout - while this is what the
     * settings screen shows when somebody presses the button and wants to know
     * why.
     */
    suspend fun whyUnreachable(): String = runCatching { get("/health") }
        .fold(onSuccess = { "" }, onFailure = { failure ->
            val reason = failure.message.orEmpty()
            when {
                "CLEARTEXT" in reason.uppercase() ->
                    "אנדרואיד חסם את החיבור כי הוא לא מוצפן — צריך גרסה חדשה של האפליקציה"
                "Failed to connect" in reason || "timeout" in reason.lowercase() ->
                    "אין מענה בכתובת הזו. בדוק שה-VPN דלוק בטלפון ושהשירות רץ במחשב."
                "Unable to resolve host" in reason ->
                    "השם בכתובת לא נמצא. נסה את מספר ה-IP במקום, או בדוק ש-MagicDNS דלוק."
                reason.isBlank() -> "החיבור נכשל בלי הסבר"
                else -> reason
            }
        })

    /** The server's own account of what it can do, or null if it is not there. */
    suspend fun health(force: Boolean = false): JsonObject? {
        if (!configured()) return null
        val now = System.currentTimeMillis()
        if (!force && now - lastCheck < CACHE_MS) return lastAnswer
        val answer = runCatching { get("/health") }
            .onFailure { LogStore.info("server: not reachable (${it.message})") }
            .getOrNull()
            ?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        lastCheck = now
        lastAnswer = answer
        return answer
    }

    /** Whether the server says it can do this, without a second round trip. */
    suspend fun can(what: String): Boolean =
        health()?.get("can")?.jsonObject?.get(what)?.jsonPrimitive?.booleanOrNull == true

    /**
     * Downloads a link on the server and brings the file back.
     *
     * Throws [ServerUnavailable] when the server is not there or cannot help,
     * which the caller treats as "do it on the phone" rather than as failure.
     */
    suspend fun download(
        url: String,
        audioOnly: Boolean,
        maxMb: Int,
        into: File,
        onProgress: suspend (String) -> Unit = {},
    ): Result {
        if (!can("download")) throw ServerUnavailable("השרת לא זמין")

        val body = buildJsonObject {
            put("url", JsonPrimitive(url))
            put("mode", JsonPrimitive(if (audioOnly) "audio" else "video"))
            put("max_mb", JsonPrimitive(maxMb.coerceAtLeast(0)))
        }.toString()
        return runJob({ post("/download", body) }, into, "ההורדה נכשלה בשרת", onProgress)
    }

    /**
     * Has the image studio on that machine draw something.
     *
     * The prompt goes through as written: the studio translates Hebrew to
     * English itself, with a model on the same machine, so the words are not
     * sent anywhere to be translated.
     */
    suspend fun generateImage(
        prompt: String,
        aspect: String = "1:1",
        quality: String = "fast",
        into: File,
        onProgress: suspend (String) -> Unit = {},
    ): Result {
        if (!can("image")) {
            throw ServerUnavailable(
                "סטודיו התמונות לא פועל. תפעיל אותו במחשב ונסה שוב.",
            )
        }
        val body = buildJsonObject {
            put("prompt", JsonPrimitive(prompt))
            put("aspect", JsonPrimitive(aspect))
            put("quality", JsonPrimitive(quality))
            put("count", JsonPrimitive(1))
        }.toString()
        return runJob({ post("/image", body) }, into, "יצירת התמונה נכשלה", onProgress)
    }

    /**
     * Has the studio change a picture, described in words.
     *
     * The picture goes up with the request: the studio is on another machine
     * and cannot read this phone's storage.
     */
    suspend fun editImage(
        prompt: String,
        source: File,
        quality: String = "balanced",
        into: File,
        onProgress: suspend (String) -> Unit = {},
    ): Result {
        if (!can("image")) {
            throw ServerUnavailable(
                "סטודיו התמונות לא פועל. תפעיל אותו במחשב ונסה שוב.",
            )
        }
        if (!source.isFile || source.length() == 0L) {
            throw IllegalStateException("לא הצלחתי לקרוא את התמונה")
        }
        return runJob(
            { upload("/edit", prompt, quality, source) },
            into,
            "עריכת התמונה נכשלה",
            onProgress,
        )
    }

    /** Sends a picture and the words describing what to do with it. */
    private suspend fun upload(
        path: String,
        prompt: String,
        quality: String,
        source: File,
    ): String = withContext(Dispatchers.IO) {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("quality", quality)
            .addFormDataPart(
                "image",
                source.name,
                source.asRequestBody("application/octet-stream".toMediaType()),
            )
            .build()
        val request = Request.Builder()
            .url("${base()}$path")
            .header("Authorization", "Bearer ${token()}")
            .post(body)
            .build()
        naming(path) {
            // The transfer client: sending a picture takes longer than asking
            // a question does.
            transfer.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) error(describe(response.code, text))
                text
            }
        }
    }

    /**
     * Starts a job on the server, follows it, and brings its file back.
     *
     * The server works for minutes, so this asks every couple of seconds
     * rather than holding a connection open on a mobile network.
     */
    private suspend fun runJob(
        open: suspend () -> String,
        into: File,
        whenItFails: String,
        onProgress: suspend (String) -> Unit,
    ): Result {
        val started = json.parseToJsonElement(open()).jsonObject
        val id = started["id"]?.jsonPrimitive?.content
            ?: throw ServerUnavailable("השרת לא החזיר מזהה עבודה")

        var seen = ""
        var missed = 0
        repeat(MAX_POLLS) {
            delay(POLL_MS)
            // A lost request is not a lost job. The work carries on at the
            // other end whatever happens to one question about it, so a
            // failure here is worth waiting out rather than reporting: the
            // phone sleeps, a connection is dropped, a route changes.
            //
            // This cost a finished picture once: nine questions were answered,
            // the tenth was not, and the whole thing was called a failure
            // while the server was still drawing.
            val state = try {
                json.parseToJsonElement(get("/job/$id")).jsonObject.also { missed = 0 }
            } catch (unreachable: IOException) {
                missed += 1
                if (missed > MISSED_LIMIT) {
                    throw ServerUnavailable(
                        "הקשר עם השרת אבד באמצע. ${whyUnreachable()}",
                    )
                }
                return@repeat
            }
            val progress = state["progress"]?.jsonPrimitive?.content.orEmpty()
            if (progress.isNotBlank() && progress != seen) {
                seen = progress
                onProgress(progress)
            }
            when (state["state"]?.jsonPrimitive?.content) {
                "done" -> {
                    val name = state["file"]?.jsonObject?.get("name")?.jsonPrimitive?.content
                        ?: "result"
                    // Worth one more go for the same reason: the work is
                    // finished and waiting, and giving up here would throw
                    // away a result that exists.
                    val file = try {
                        fetch(id, File(into, name))
                    } catch (unreachable: IOException) {
                        delay(POLL_MS)
                        fetch(id, File(into, name))
                    }
                    return Result(file, name)
                }
                // A failure on the server is a real failure with a real reason,
                // not a reason to try again on the phone - the phone can do
                // strictly less.
                "failed" -> throw IllegalStateException(
                    state["error"]?.jsonPrimitive?.content.orEmpty().ifBlank { whenItFails },
                )
            }
        }
        throw IllegalStateException("השרת לא סיים בזמן")
    }

    private suspend fun fetch(jobId: String, target: File): File = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        val request = Request.Builder()
            .url("${base()}/job/$jobId/file")
            .header("Authorization", "Bearer ${token()}")
            .build()
        transfer.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("השרת סירב למסור את הקובץ (${response.code})")
            val stream = response.body?.byteStream() ?: error("השרת החזיר תשובה ריקה")
            target.outputStream().use { out -> stream.copyTo(out, DEFAULT_BUFFER_SIZE) }
        }
        if (!target.isFile || target.length() == 0L) error("הקובץ שהגיע מהשרת ריק")
        target
    }

    /**
     * Says which request failed, in the message.
     *
     * "Server disconnected without sending a response" says nothing about
     * which of four requests it was, and a whole evening went into guessing.
     */
    private fun <T> naming(path: String, call: () -> T): T = try {
        call()
    } catch (broken: IOException) {
        throw IOException("$path: ${broken.message}", broken)
    }

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${base()}$path")
            .header("Authorization", "Bearer ${token()}")
            .build()
        naming(path) {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) error(describe(response.code, text))
                text
            }
        }
    }

    private suspend fun post(path: String, body: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${base()}$path")
            .header("Authorization", "Bearer ${token()}")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        naming(path) {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) error(describe(response.code, text))
                text
            }
        }
    }

    /** Turns the server's refusal into something worth reading. */
    private fun describe(code: Int, body: String): String = when (code) {
        401 -> "הטוקן של השרת שגוי — תעתיק אותו מחדש מההתקנה"
        503 -> "השרת חי אבל חסר לו כלי: $body"
        else -> runCatching {
            json.parseToJsonElement(body).jsonObject["detail"]?.jsonPrimitive?.content
        }.getOrNull() ?: "השרת החזיר שגיאה $code"
    }

    private const val POLL_MS = 2_000L

    /** How many questions in a row may go unanswered before we give up. */
    private const val MISSED_LIMIT = 10

    /** Twenty minutes. A merge of a long video can genuinely take that. */
    private const val MAX_POLLS = 600
}
