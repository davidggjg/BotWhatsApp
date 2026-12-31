package com.botwhatsapp.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.botwhatsapp.app.BotApp
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings and commands as one file, so a new phone or a reinstall does not
 * start from nothing.
 *
 * What is deliberately *not* in it: the WhatsApp session. Those are the device's
 * encryption keys; a copy of them is a copy of the account, and restoring one
 * onto a second phone would not work anyway — WhatsApp would see it as a
 * different device. Re-pairing takes ten seconds.
 *
 * Secrets are left out by default too. A backup is a file the user will send to
 * themselves or drop in a folder, and an API key inside it would quietly travel
 * everywhere the file does.
 */
object BackupFile {

    private const val FORMAT = 2

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun export(context: Context, includeSecrets: Boolean): String {
        val settings = BotApp.settings.exportAll()
            .filterKeys { includeSecrets || it !in SECRET_KEYS }
        val commands = BotApp.commands.commands.value
        val modules = BotApp.modules.exportAll()

        return JSONObject().apply {
            put("format", FORMAT)
            put("createdAt", System.currentTimeMillis())
            put("app", context.packageName)
            put("withSecrets", includeSecrets)
            put("settings", JSONObject(settings.mapValues { it.value.toString() }))
            put("settingTypes", JSONObject(settings.mapValues { typeOf(it.value) }))
            put("modules", JSONObject(modules.mapValues { it.value.toString() }))
            put("moduleTypes", JSONObject(modules.mapValues { typeOf(it.value) }))
            put("commands", JSONArray(commands.map { JSONObject(json.encodeToString(it)) }))
        }.toString(2)
    }

    /** Restores a backup. Returns a line describing what came back. */
    suspend fun restore(text: String, replaceCommands: Boolean): String {
        val root = runCatching { JSONObject(text) }
            .getOrElse { throw IllegalArgumentException("זה לא קובץ גיבוי תקין") }
        if (!root.has("settings") || !root.has("commands")) {
            throw IllegalArgumentException("זה לא קובץ גיבוי של הבוט")
        }
        if (root.optInt("format", 1) > FORMAT) {
            throw IllegalArgumentException("הגיבוי נוצר בגרסה חדשה יותר של האפליקציה")
        }

        val settings = root.getJSONObject("settings")
        val settingTypes = root.optJSONObject("settingTypes") ?: JSONObject()
        BotApp.settings.importAll(toTyped(settings, settingTypes))

        val modules = root.optJSONObject("modules") ?: JSONObject()
        val moduleTypes = root.optJSONObject("moduleTypes") ?: JSONObject()
        BotApp.modules.importAll(toTyped(modules, moduleTypes))

        val list = root.getJSONArray("commands")
        val restored = buildList {
            for (i in 0 until list.length()) {
                runCatching { json.decodeFromString<Command>(list.getJSONObject(i).toString()) }
                    .onSuccess { add(it) }
            }
        }
        if (replaceCommands) {
            BotApp.commands.replaceAll(restored)
        } else {
            val existing = BotApp.commands.commands.value.map { it.trigger.trim() }.toSet()
            restored.filter { it.trigger.trim() !in existing }
                .forEach { BotApp.commands.upsert(it.copy(id = 0)) }
        }
        // Starter commands must not be seeded back on top of a restore.
        BotApp.settings.setStarterCommandsVersion(StarterCommands.VERSION)

        val secrets = if (root.optBoolean("withSecrets")) " (כולל מפתחות)" else ""
        return "שוחזרו ${restored.size} פקודות וההגדרות$secrets"
    }

    private fun typeOf(value: Any): String = when (value) {
        is Boolean -> "bool"
        is Int -> "int"
        is Long -> "long"
        else -> "string"
    }

    private fun toTyped(values: JSONObject, types: JSONObject): Map<String, Any> =
        buildMap {
            for (key in values.keys()) {
                val raw = values.optString(key)
                val parsed: Any? = when (types.optString(key, "string")) {
                    "bool" -> raw.toBooleanStrictOrNull()
                    "int" -> raw.toIntOrNull()
                    "long" -> raw.toLongOrNull()
                    else -> raw
                }
                if (parsed != null) put(key, parsed)
            }
        }

    /** Names whose value is a credential rather than a preference. */
    /**
     * Keys left out of a backup unless it was explicitly asked for with
     * secrets: each one is a key to something outside this phone.
     */
    private val SECRET_KEYS = setOf("groq_api_key", "server_token", "cloudflare_api_token")

    // -----------------------------------------------------------------

    /** Turns a stored name and value back into a typed DataStore key. */
    internal fun keyFor(name: String, value: Any): Preferences.Key<*>? = when (value) {
        is Boolean -> booleanPreferencesKey(name)
        is Int -> intPreferencesKey(name)
        is Long -> longPreferencesKey(name)
        is String -> stringPreferencesKey(name)
        else -> null
    }
}
