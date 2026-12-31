package com.botwhatsapp.app.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.botwhatsapp.app.BotApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Draws and changes pictures on Cloudflare's machines.
 *
 * This runs from the phone rather than through the home server, so pictures
 * work when the home machine is off. The home studio stays as the last
 * resort, and it is the better one for editing - see [MAX_REFERENCE].
 *
 * The account id and token live on this phone only. They are not in the
 * installed app, not in the build, and not in a backup.
 */
object CloudImages {

    /** What Cloudflare will accept as a reference picture, each side. */
    private const val MAX_REFERENCE = 512

    /** Where a model is named once, so a rename is one line. */
    const val KLEIN = "@cf/black-forest-labs/flux-2-klein-4b"
    const val SCHNELL = "@cf/black-forest-labs/flux-1-schnell"

    private val json = Json { ignoreUnknownKeys = true }

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        // Generous: a picture is drawn while the request is open, with no
        // job to ask after. There is nothing to poll, so this wait is the
        // whole of it.
        .readTimeout(4, TimeUnit.MINUTES)
        .writeTimeout(2, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        // The same reasoning as ServerClient: a connection held between
        // requests is one more thing that can be closed without telling us.
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .build()

    private suspend fun account(): String = BotApp.settings.cloudflareAccount.first().trim()

    private suspend fun apiToken(): String = BotApp.settings.cloudflareToken.first().trim()

    suspend fun configured(): Boolean =
        BotApp.settings.cloudImages.first() && account().isNotEmpty() && apiToken().isNotEmpty()

    /** Draws a picture from words. */
    suspend fun generate(model: String, prompt: String, aspect: String, into: File): File {
        val (width, height) = sizeFor(aspect)
        val body = if (model == SCHNELL) {
            // schnell takes JSON and knows nothing of width or height.
            """{"prompt":${quote(prompt)}}"""
                .toRequestBody("application/json".toMediaType())
        } else {
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("width", width.toString())
                .addFormDataPart("height", height.toString())
                .build()
        }
        return call(model, body, into)
    }

    /**
     * Changes a picture.
     *
     * Only the klein models take a reference, and only up to 512 pixels a
     * side, so the picture is shrunk before it goes. That loses detail the
     * home studio would have kept: Qwen-Image-Edit there has no such limit.
     */
    suspend fun edit(prompt: String, source: File, into: File): File {
        val shrunk = withContext(Dispatchers.IO) { fitForReference(source) }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart(
                // The name is fixed by Cloudflare and must be exactly this.
                "input_image_0",
                "input.png",
                shrunk.toRequestBody("image/png".toMediaType()),
            )
            .build()
        return call(KLEIN, body, into)
    }

    private suspend fun call(
        model: String,
        body: okhttp3.RequestBody,
        into: File,
    ): File = withContext(Dispatchers.IO) {
        val id = account()
        val request = Request.Builder()
            .url("https://api.cloudflare.com/client/v4/accounts/$id/ai/run/$model")
            .header("Authorization", "Bearer ${apiToken()}")
            .post(body)
            .build()
        val text = http.newCall(request).execute().use { response ->
            val answer = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException(explain(response.code, answer))
            answer
        }
        val picture = imageIn(text) ?: throw IOException("הענן לא החזיר תמונה")
        into.mkdirs()
        val target = File(into, "cloud_${System.currentTimeMillis()}.png")
        target.writeBytes(Base64.decode(picture, Base64.DEFAULT))
        if (target.length() == 0L) throw IOException("התמונה שהגיעה מהענן ריקה")
        target
    }

    /**
     * Finds the picture wherever Cloudflare put it.
     *
     * The documented schema says only that there is an "image" field holding
     * base64; it does not say whether the usual {"result": ...} envelope is
     * around it. Rather than guess, both are accepted.
     */
    private fun imageIn(text: String): String? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return null
        root["image"]?.jsonPrimitive?.real()?.let { return it }
        root["result"]?.jsonObject?.get("image")?.jsonPrimitive?.real()?.let { return it }
        return null
    }

    /** The text of a field, unless it is blank or a JSON null. */
    private fun JsonPrimitive.real(): String? =
        content.takeIf { it.isNotBlank() && it != "null" }

    /** Turns Cloudflare's refusal into something worth reading. */
    private fun explain(code: Int, body: String): String {
        val said = runCatching {
            json.parseToJsonElement(body).jsonObject["errors"]?.jsonArray
                ?.firstOrNull()?.jsonObject?.get("message")?.jsonPrimitive?.content
        }.getOrNull()
        return when (code) {
            401, 403 -> "הענן דחה את המפתח. תבדוק את המזהה והטוקן בהגדרות."
            404 -> "הענן לא מכיר את המודל הזה. ייתכן ששמו השתנה."
            429 -> "נגמרה המכסה בענן להיום."
            else -> said?.takeIf { it.isNotBlank() } ?: "הענן החזיר שגיאה ($code)"
        }
    }

    /** Cloudflare takes a size, not a ratio, and holds each side to 256-1920. */
    private fun sizeFor(aspect: String): Pair<Int, Int> = when (aspect.trim()) {
        "16:9" -> 1280 to 720
        "9:16" -> 720 to 1280
        "4:3" -> 1024 to 768
        "3:4" -> 768 to 1024
        "3:2" -> 1200 to 800
        "2:3" -> 800 to 1200
        else -> 1024 to 1024
    }

    /**
     * Shrinks a picture to what Cloudflare accepts as a reference.
     *
     * Read in two passes so a photograph from a modern phone is never held
     * in memory at full size: the first pass reads only its dimensions.
     */
    private fun fitForReference(source: File): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("לא הצלחתי לקרוא את התמונה")
        }

        var step = 1
        while (bounds.outWidth / (step * 2) >= MAX_REFERENCE &&
            bounds.outHeight / (step * 2) >= MAX_REFERENCE
        ) {
            step *= 2
        }
        val rough = BitmapFactory.decodeFile(
            source.path,
            BitmapFactory.Options().apply { inSampleSize = step },
        ) ?: throw IOException("לא הצלחתי לקרוא את התמונה")

        val scale = minOf(
            MAX_REFERENCE.toFloat() / rough.width,
            MAX_REFERENCE.toFloat() / rough.height,
            1f,
        )
        val exact = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                rough,
                (rough.width * scale).toInt().coerceAtLeast(1),
                (rough.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            rough
        }

        val out = ByteArrayOutputStream()
        exact.compress(Bitmap.CompressFormat.PNG, 100, out)
        if (exact !== rough) exact.recycle()
        rough.recycle()
        return out.toByteArray()
    }

    /** A prompt as a JSON string, with quotes and newlines escaped properly. */
    private fun quote(text: String): String = JsonPrimitive(text).toString()
}
