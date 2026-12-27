package com.botwhatsapp.app.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Connection state reported by the native bridge. */
enum class ConnState { STOPPED, CONNECTING, PAIRING, CONNECTED, DISCONNECTED, LOGGED_OUT, ERROR }

/** A message as delivered by the Go bridge (see bridge/bridge.go buildMessageJSON). */
@Serializable
data class IncomingMessage(
    val id: String = "",
    val chat: String = "",
    val chatUser: String = "",
    val sender: String = "",
    val senderUser: String = "",
    val fromMe: Boolean = false,
    val isGroup: Boolean = false,
    @SerialName("isSelfChat") val isSelfChat: Boolean = false,
    @SerialName("isStatus") val isStatus: Boolean = false,
    val pushName: String = "",
    val timestamp: Long = 0,
    val type: String = "",
    val text: String = "",
    val caption: String = "",
    val mediaType: String = "",
    val mimeType: String = "",
    val fileName: String = "",
    val fileLength: Long = 0,
    val seconds: Int = 0,
    val isVoiceNote: Boolean = false,
    val quotedId: String = "",
    val quotedText: String = "",
    val quotedSender: String = "",
    val quotedMediaType: String = "",
    /** True when this message is a deletion of another one. */
    val isRevoke: Boolean = false,
    /** The message this one deletes, when [isRevoke]. */
    val revokedId: String = "",
    val urls: List<String> = emptyList(),
) {
    /** The message body a command should match against. */
    val body: String get() = if (text.isNotBlank()) text else caption

    val hasMedia: Boolean get() = mediaType.isNotEmpty()

    /** Links in this message, falling back to links in the message it replies to. */
    val effectiveUrls: List<String> get() = urls
}

@Serializable
data class MediaInfo(
    val mediaType: String = "",
    val mimeType: String = "",
    val fileName: String = "",
    val fileLength: Long = 0,
    val seconds: Int = 0,
    val isVoiceNote: Boolean = false,
)

val botJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** An incoming WhatsApp call, as the bridge reports it. */
@Serializable
data class IncomingCall(
    @SerialName("id") val id: String = "",
    @SerialName("from") val from: String = "",
    @SerialName("fromUser") val fromUser: String = "",
    @SerialName("media") val media: String = "audio",
    @SerialName("isGroup") val isGroup: Boolean = false,
    @SerialName("timestamp") val timestamp: Long = 0,
) {
    val isVideo: Boolean get() = media.equals("video", ignoreCase = true)
}
