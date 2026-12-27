package com.botwhatsapp.app.data

import kotlinx.serialization.Serializable

/** How the trigger text is compared against an incoming message. */
enum class MatchType { EXACT, PREFIX, CONTAINS, REGEX, ANY }

/** Which chats a command is allowed to fire in. */
enum class Scope { SELF_CHAT, ALL_CHATS, GROUPS, DIRECT_ONLY, SPECIFIC }

/** What the command does when it fires. */
enum class ActionType {
    /** Reply with [Command.payload] verbatim. */
    SEND_TEXT,

    /** Reply with [Command.payload] as a link (optionally with text above it). */
    SEND_LINK,

    /** Send a file from the phone at [Command.payload]. */
    SEND_FILE,

    /** Download the link in this (or the replied-to) message and send the media back. */
    DOWNLOAD,

    /** Transcribe the audio/video in this (or the replied-to) message. */
    TRANSCRIBE,

    /** Read text out loud and send it back as a voice note. */
    SPEAK,

    /** Transcribe, then read the transcript back as a voice note. */
    TRANSCRIBE_AND_SPEAK,

    /** Forward this message to the chats listed in [Command.payload]. */
    FORWARD,

    /**
     * Store a cookies file sent in the chat, so downloads can sign in to the
     * site it belongs to. The site is named after the trigger word.
     */
    IMPORT_COOKIES,

    /**
     * Summarise the conversation: the replied-to message, or the last N
     * messages of this chat when a number is given.
     */
    SUMMARIZE,

    /** Ask a language model and reply with the answer. */
    ASK_AI,

    /**
     * Save the media of the replied-to message to the phone's gallery. Works
     * on a status, which is how a status outlives its 24 hours.
     */
    SAVE_MEDIA,

    /** Turn the image in this (or the replied-to) message into a sticker. */
    STICKER,

    /** Send a backup of the settings and commands to the user's own chat. */
    BACKUP,

    /** Restore settings and commands from a backup file in the chat. */
    RESTORE,

    /** Set a clock alarm on the phone, parsed from the message. */
    ALARM,

    /**
     * Remember this (or the replied-to) message and send it back to the user's
     * own chat at the time named in the message.
     */
    REMIND,

    /**
     * Send a message into this same chat at the time named, instead of now.
     */
    SCHEDULE,
}

/**
 * A user-defined command. The user picks the trigger word themselves, so
 * nothing here is hard-coded to Hebrew or English.
 */
@Serializable
data class Command(
    val id: Long = 0,
    val name: String,
    val trigger: String,
    val matchType: MatchType = MatchType.EXACT,
    val scope: Scope = Scope.SELF_CHAT,
    /** Comma-separated JIDs, used when [scope] is [Scope.SPECIFIC]. */
    val chatFilter: String = "",
    /** When true the command only fires if the message is a reply to another. */
    val requireReply: Boolean = false,
    val action: ActionType = ActionType.SEND_TEXT,
    /** Action-specific data: reply text, link, file path, target chats, options. */
    val payload: String = "",
    /** Extra options as JSON, e.g. {"format":"audio","quality":"720"}. */
    val options: String = "",
    val enabled: Boolean = true,
    /** Minimum seconds between two firings of this command in the same chat. */
    val cooldownSeconds: Int = 0,
    /** When true only the linked account itself may trigger it. */
    val ownerOnly: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
) {
    /** Returns the argument part of [body] for prefix commands. */
    fun argumentOf(body: String): String = when (matchType) {
        MatchType.PREFIX -> body.trim().removePrefix(trigger).trim()
        MatchType.EXACT -> ""
        else -> body.trim()
    }
}
