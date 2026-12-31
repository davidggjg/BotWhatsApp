package com.botwhatsapp.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore("bot_settings")

/** User-facing settings, persisted with DataStore. */
class Settings(private val context: Context) {

    private object Keys {
        val BOT_ENABLED = booleanPreferencesKey("bot_enabled")
        val AUTO_START = booleanPreferencesKey("auto_start_on_boot")
        val OWNER_ONLY = booleanPreferencesKey("owner_only_global")
        val RESPOND_IN_GROUPS = booleanPreferencesKey("respond_in_groups")
        val TIKTOK_FALLBACK = booleanPreferencesKey("tiktok_fallback")
        val ALLOWLIST = stringPreferencesKey("allowlist")
        val GROQ_KEY = stringPreferencesKey("groq_api_key")
        val GROQ_CHAT_MODEL = stringPreferencesKey("groq_chat_model")
        val GROQ_STT_MODEL = stringPreferencesKey("groq_stt_model")
        val MAX_UPLOAD_MB = intPreferencesKey("max_upload_mb")
        val REPLY_DELAY_MS = intPreferencesKey("reply_delay_ms")
        val MARK_READ = booleanPreferencesKey("mark_read")
        val SHOW_TYPING = booleanPreferencesKey("show_typing")
        val APPEAR_ONLINE = booleanPreferencesKey("appear_online")
        val QUIET_ELSEWHERE = booleanPreferencesKey("quiet_elsewhere")
        val DAILY_ACTION_LIMIT = intPreferencesKey("daily_action_limit")
        val SEED_VERSION = intPreferencesKey("starter_commands_version")
        val YTDLP_UPDATED_AT = longPreferencesKey("ytdlp_updated_at")
        val BLUE_TTS_ENABLED = booleanPreferencesKey("blue_tts_enabled")
        val BLUE_TTS_VOICE = stringPreferencesKey("blue_tts_voice")
        val BLUE_TTS_BASE_URL = stringPreferencesKey("blue_tts_base_url")
        val SERVER_URL = stringPreferencesKey("server_url")
        val SERVER_TOKEN = stringPreferencesKey("server_token")
        val SERVER_FOR_DOWNLOADS = booleanPreferencesKey("server_for_downloads")
        val CF_ACCOUNT = stringPreferencesKey("cloudflare_account_id")
        val CF_TOKEN = stringPreferencesKey("cloudflare_api_token")
        val CLOUD_IMAGES = booleanPreferencesKey("cloud_images")
    }

    val botEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.BOT_ENABLED] ?: true }
    val autoStartOnBoot: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_START] ?: true }

    /** When true, only the linked account itself can trigger any command. */
    val ownerOnly: Flow<Boolean> = context.dataStore.data.map { it[Keys.OWNER_ONLY] ?: true }

    /**
     * Master switch for group chats. Off by default: the bot stays completely
     * silent in groups until this is turned on, whatever a command's scope says.
     */
    val respondInGroups: Flow<Boolean> = context.dataStore.data.map { it[Keys.RESPOND_IN_GROUPS] ?: false }

    /** Use a public TikTok resolver when yt-dlp cannot extract the video. */
    val tiktokFallback: Flow<Boolean> = context.dataStore.data.map { it[Keys.TIKTOK_FALLBACK] ?: true }

    /** Comma-separated phone numbers additionally allowed to trigger commands. */
    val allowlist: Flow<String> = context.dataStore.data.map { it[Keys.ALLOWLIST] ?: "" }

    val groqApiKey: Flow<String> = context.dataStore.data.map { it[Keys.GROQ_KEY] ?: "" }

    /**
     * The home server's address, e.g. http://100.64.251.25:8777 — the address
     * it printed when it was installed.
     *
     * Empty means there is no server, which is the normal state: everything
     * works without one, just with the phone's own limits.
     */
    val serverUrl: Flow<String> = context.dataStore.data.map { it[Keys.SERVER_URL] ?: "" }

    /**
     * The server's access token.
     *
     * Stored on the phone and sent only to the address above. It is the key to
     * that machine's disk, so it is never logged and never leaves the device
     * for anywhere else.
     */
    val serverToken: Flow<String> = context.dataStore.data.map { it[Keys.SERVER_TOKEN] ?: "" }

    val cloudflareAccount: Flow<String> =
        context.dataStore.data.map { it[Keys.CF_ACCOUNT] ?: "" }
    val cloudflareToken: Flow<String> =
        context.dataStore.data.map { it[Keys.CF_TOKEN] ?: "" }

    /** Whether to draw in the cloud before falling back to the home machine. */
    val cloudImages: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.CLOUD_IMAGES] ?: true }

    /**
     * Whether downloads should be handed to the server when it answers.
     *
     * On by default once a server is configured, because the server can do
     * strictly more: a real yt-dlp and a real ffmpeg, so YouTube above 720p
     * and links the phone cannot manage at all. When it does not answer the
     * phone does the job itself.
     */
    val serverForDownloads: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.SERVER_FOR_DOWNLOADS] ?: true }
    /**
     * The chat model in use. Empty means "work it out": Groq retires models
     * without notice, so the name is discovered and saved rather than shipped.
     */
    val groqChatModel: Flow<String> =
        context.dataStore.data.map { it[Keys.GROQ_CHAT_MODEL] ?: "" }

    val groqSttModel: Flow<String> =
        context.dataStore.data.map { it[Keys.GROQ_STT_MODEL] ?: "whisper-large-v3-turbo" }

    /** WhatsApp rejects very large uploads; keep a safety margin. */
    val maxUploadMb: Flow<Int> = context.dataStore.data.map { it[Keys.MAX_UPLOAD_MB] ?: 90 }

    /** Human-like delay before replying, to look less like a script. */
    val replyDelayMs: Flow<Int> = context.dataStore.data.map { it[Keys.REPLY_DELAY_MS] ?: 800 }

    val markRead: Flow<Boolean> = context.dataStore.data.map { it[Keys.MARK_READ] ?: true }
    val showTyping: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHOW_TYPING] ?: true }

    /**
     * Whether the bot shows the user as online whenever it is running.
     *
     * Off by default. A bot that is always online tells everyone in the contact
     * list that the phone is awake at four in the morning, which is not
     * something the user asked to broadcast. WhatsApp only sends other people's
     * presence while we are available, so turning it on is a trade.
     */
    /**
     * Forces every command to leave no trace in chats that are not the user's
     * own: no reply, no emoji reaction, no "typing", no read receipt, and the
     * result delivered to the saved messages instead.
     *
     * Off by default, because where a result belongs depends on the command.
     * A sticker or a download is usually meant for the conversation; a
     * transcript of what the other person just said, or a summary of the
     * chat, is not. Each command carries its own answer, and this switch
     * overrides them all at once.
     */
    val quietElsewhere: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.QUIET_ELSEWHERE] ?: false }

    val appearOnline: Flow<Boolean> = context.dataStore.data.map { it[Keys.APPEAR_ONLINE] ?: false }
    val dailyActionLimit: Flow<Int> = context.dataStore.data.map { it[Keys.DAILY_ACTION_LIMIT] ?: 300 }

    /** When yt-dlp was last refreshed from PyPI; 0 means never. */
    val ytdlpUpdatedAt: Flow<Long> = context.dataStore.data.map { it[Keys.YTDLP_UPDATED_AT] ?: 0L }

    /** Which generation of starter commands has already been created. */
    val starterCommandsVersion: Flow<Int> = context.dataStore.data.map { it[Keys.SEED_VERSION] ?: 0 }

    /** BlueTTS runs locally in Termux; unavailable service falls back to Android TTS. */
    val blueTtsEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.BLUE_TTS_ENABLED] ?: true }

    /** Noa is the default voice unless the user changes it in app settings. */
    val blueTtsVoice: Flow<String> = context.dataStore.data.map { it[Keys.BLUE_TTS_VOICE] ?: "noa" }
    val blueTtsBaseUrl: Flow<String> = context.dataStore.data.map {
        it[Keys.BLUE_TTS_BASE_URL] ?: "http://127.0.0.1:8765"
    }

    suspend fun setBotEnabled(value: Boolean) = put(Keys.BOT_ENABLED, value)
    suspend fun setAutoStartOnBoot(value: Boolean) = put(Keys.AUTO_START, value)
    suspend fun setOwnerOnly(value: Boolean) = put(Keys.OWNER_ONLY, value)
    suspend fun setRespondInGroups(value: Boolean) = put(Keys.RESPOND_IN_GROUPS, value)

    suspend fun setTiktokFallback(value: Boolean) = put(Keys.TIKTOK_FALLBACK, value)
    suspend fun setAllowlist(value: String) = put(Keys.ALLOWLIST, value)
    suspend fun setGroqApiKey(value: String) = put(Keys.GROQ_KEY, value)
    suspend fun setGroqSttModel(value: String) = put(Keys.GROQ_STT_MODEL, value)
    suspend fun setMaxUploadMb(value: Int) = put(Keys.MAX_UPLOAD_MB, value)
    suspend fun setReplyDelayMs(value: Int) = put(Keys.REPLY_DELAY_MS, value)
    suspend fun setGroqChatModel(value: String) = put(Keys.GROQ_CHAT_MODEL, value.trim())
    suspend fun setServerUrl(value: String) = put(Keys.SERVER_URL, value.trim().trimEnd('/'))
    suspend fun setServerToken(value: String) = put(Keys.SERVER_TOKEN, value.trim())
    suspend fun setCloudflareAccount(value: String) = put(Keys.CF_ACCOUNT, value.trim())
    suspend fun setCloudflareToken(value: String) = put(Keys.CF_TOKEN, value.trim())
    suspend fun setCloudImages(value: Boolean) = put(Keys.CLOUD_IMAGES, value)
    suspend fun setServerForDownloads(value: Boolean) = put(Keys.SERVER_FOR_DOWNLOADS, value)
    suspend fun setMarkRead(value: Boolean) = put(Keys.MARK_READ, value)
    suspend fun setShowTyping(value: Boolean) = put(Keys.SHOW_TYPING, value)
    suspend fun setAppearOnline(value: Boolean) = put(Keys.APPEAR_ONLINE, value)
    suspend fun setQuietElsewhere(value: Boolean) = put(Keys.QUIET_ELSEWHERE, value)
    suspend fun setDailyActionLimit(value: Int) = put(Keys.DAILY_ACTION_LIMIT, value)
    suspend fun setStarterCommandsVersion(value: Int) = put(Keys.SEED_VERSION, value)
    suspend fun setYtdlpUpdatedAt(value: Long) = put(Keys.YTDLP_UPDATED_AT, value)

    suspend fun setBlueTtsEnabled(value: Boolean) = put(Keys.BLUE_TTS_ENABLED, value)
    suspend fun setBlueTtsVoice(value: String) = put(Keys.BLUE_TTS_VOICE, value)
    suspend fun setBlueTtsBaseUrl(value: String) = put(Keys.BLUE_TTS_BASE_URL, value.trim().trimEnd('/'))

    /** Every stored preference, for a backup. Keys are DataStore's own names. */
    suspend fun exportAll(): Map<String, Any> =
        context.dataStore.data.first().asMap().entries
            .associate { (key, value) -> key.name to value }

    /** Writes preferences back from a backup, leaving anything absent alone. */
    suspend fun importAll(values: Map<String, Any>) {
        context.dataStore.edit { prefs ->
            values.forEach { (name, value) ->
                @Suppress("UNCHECKED_CAST")
                val key = BackupFile.keyFor(name, value) as? Preferences.Key<Any>
                if (key != null) prefs[key] = value
            }
        }
    }

    private suspend fun <T> put(key: androidx.datastore.preferences.core.Preferences.Key<T>, value: T) {
        context.dataStore.edit { it[key] = value }
    }
}
