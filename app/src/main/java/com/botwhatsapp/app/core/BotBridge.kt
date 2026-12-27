package com.botwhatsapp.app.core

import android.content.Context
import com.botwhatsapp.bridge.Bridge
import com.botwhatsapp.bridge.EventHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Single point of contact with the native Go/whatsmeow bridge.
 *
 * All bridge calls are blocking, so every public suspend function hops to
 * [Dispatchers.IO]. Callbacks arrive on Go-owned threads and are published as
 * flows.
 */
object BotBridge : EventHandler {

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(ConnState.STOPPED)
    val state: StateFlow<ConnState> = _state.asStateFlow()

    private val _stateDetail = MutableStateFlow("")
    val stateDetail: StateFlow<String> = _stateDetail.asStateFlow()

    private val _qr = MutableStateFlow<String?>(null)
    val qr: StateFlow<String?> = _qr.asStateFlow()

    private val _pairCode = MutableStateFlow<String?>(null)
    val pairCode: StateFlow<String?> = _pairCode.asStateFlow()

    private val _ownJid = MutableStateFlow("")
    val ownJid: StateFlow<String> = _ownJid.asStateFlow()

    private val _messages = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 256)
    val messages: SharedFlow<IncomingMessage> = _messages.asSharedFlow()

    private val _calls = MutableSharedFlow<IncomingCall>(extraBufferCapacity = 32)
    val calls: SharedFlow<IncomingCall> = _calls.asSharedFlow()

    /** Set once from [com.botwhatsapp.app.BotApp]. */
    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    private val dataDir: File
        get() = File(appContext.filesDir, "wa").apply { mkdirs() }

    /** Directory where downloaded/processed media is staged before sending. */
    val workDir: File
        get() = File(appContext.filesDir, "work").apply { mkdirs() }

    // -----------------------------------------------------------------
    // Lifecycle
    // -----------------------------------------------------------------

    suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            _state.value = ConnState.CONNECTING
            Bridge.start(dataDir.absolutePath, this@BotBridge)
        }.onFailure {
            _state.value = ConnState.ERROR
            _stateDetail.value = it.message.orEmpty()
            LogStore.error("start failed: ${it.message}")
        }.map { }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        runCatching { Bridge.stop() }
        _state.value = ConnState.STOPPED
        _qr.value = null
    }

    suspend fun logout(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { Bridge.logout() }
            .onFailure { LogStore.error("logout failed: ${it.message}") }
            .map { }
    }

    suspend fun pairWithPhone(phone: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching { Bridge.pairWithPhoneNumber(phone.filter { it.isDigit() }, "BotWhatsApp") }
            .onFailure { LogStore.error("pair by phone failed: ${it.message}") }
    }

    fun isConnected(): Boolean = runCatching { Bridge.isConnected() }.getOrDefault(false)

    fun isLoggedIn(): Boolean = runCatching { Bridge.isLoggedIn() }.getOrDefault(false)

    /**
     * The user's own "Message yourself" chat — where the bot reports anything
     * that should not land in someone else's conversation.
     */
    fun selfChatJid(): String = runCatching { Bridge.selfChatJID() }.getOrDefault("")

    // -----------------------------------------------------------------
    // Sending
    // -----------------------------------------------------------------

    suspend fun sendText(
        chat: String,
        text: String,
        replyToId: String = "",
        replyToSender: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching { Bridge.sendText(chat, text, replyToId, replyToSender) }
            .onFailure { LogStore.error("sendText failed: ${it.message}") }
    }

    suspend fun sendFile(
        chat: String,
        file: File,
        kind: String = "auto",
        caption: String = "",
        mimeType: String = "",
        /** Playing time of audio or video; WhatsApp shows 0:00 without it. */
        seconds: Int = 0,
        replyToId: String = "",
        replyToSender: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Bridge.sendFile(
                chat,
                file.absolutePath,
                kind,
                caption,
                mimeType,
                seconds.toLong(),
                replyToId,
                replyToSender,
            )
        }.onFailure { LogStore.error("sendFile failed: ${it.message}") }
    }

    suspend fun react(chat: String, messageId: String, sender: String, emoji: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching { Bridge.react(chat, messageId, sender, emoji) }.map { }
        }

    suspend fun markRead(chat: String, messageId: String, sender: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching { Bridge.markRead(chat, messageId, sender) }.map { }
        }

    /** Declines an incoming call. */
    suspend fun rejectCall(from: String, callId: String): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { Bridge.rejectCall(from, callId) } }

    /** Shows or hides this device as online. */
    suspend fun setAvailability(online: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { Bridge.setAvailability(online) } }

    suspend fun setPresence(chat: String, state: String): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { Bridge.setPresence(chat, state) }.map { } }

    /** Downloads the media of a received message into [dest]. */
    suspend fun downloadMedia(messageId: String, dest: File): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                Bridge.downloadMedia(messageId, dest.absolutePath)
                dest
            }.onFailure { LogStore.error("downloadMedia failed: ${it.message}") }
        }

    suspend fun mediaInfo(messageId: String): Result<MediaInfo> = withContext(Dispatchers.IO) {
        runCatching { botJson.decodeFromString<MediaInfo>(Bridge.mediaInfo(messageId)) }
    }

    // -----------------------------------------------------------------
    // EventHandler (called from Go threads)
    // -----------------------------------------------------------------

    override fun onQR(code: String, timeoutSeconds: Long) {
        _qr.value = code.ifEmpty { null }
        if (code.isNotEmpty()) {
            _state.value = ConnState.PAIRING
            LogStore.info("new QR code (valid ${timeoutSeconds}s)")
        }
    }

    override fun onPairCode(code: String) {
        _pairCode.value = code
        _state.value = ConnState.PAIRING
        LogStore.info("pairing code: $code")
    }

    override fun onStatus(state: String, detail: String) {
        _stateDetail.value = detail
        // "degraded" means the socket is struggling but not down; keep the
        // current state and just warn, so the UI does not flap.
        if (state == "degraded") {
            LogStore.warn(detail)
            return
        }
        _state.value = when (state) {
            "connecting" -> ConnState.CONNECTING
            "connected" -> ConnState.CONNECTED
            "disconnected" -> ConnState.DISCONNECTED
            "logged_out" -> ConnState.LOGGED_OUT
            "pair_success" -> ConnState.CONNECTING
            else -> ConnState.ERROR
        }
        if (state == "connected" || state == "pair_success") {
            _qr.value = null
            _pairCode.value = null
            _ownJid.value = runCatching { Bridge.ownJID() }.getOrDefault("")
        }
        LogStore.add(if (state == "error" || state == "logged_out") "error" else "info", "status: $state $detail")
    }

    override fun onMessage(messageJSON: String) {
        val msg = runCatching { botJson.decodeFromString<IncomingMessage>(messageJSON) }
            .onFailure { LogStore.error("bad message json: ${it.message}") }
            .getOrNull() ?: return
        scope.launch { _messages.emit(msg) }
    }

    override fun onCall(callJSON: String) {
        val call = runCatching { botJson.decodeFromString<IncomingCall>(callJSON) }
            .onFailure { LogStore.error("bad call json: ${it.message}") }
            .getOrNull() ?: return
        scope.launch { _calls.emit(call) }
    }

    override fun onReceipt(receiptJSON: String) {
        // Receipts are not acted on yet; kept for future delivery tracking.
    }

    override fun onLog(level: String, message: String) {
        LogStore.add(level, message)
    }
}
