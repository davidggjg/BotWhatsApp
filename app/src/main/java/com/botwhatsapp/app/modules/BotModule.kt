package com.botwhatsapp.app.modules

import android.content.Context
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.IncomingCall
import com.botwhatsapp.app.core.IncomingMessage
import com.botwhatsapp.app.core.LogStore
import com.botwhatsapp.app.data.ModuleStore
import com.botwhatsapp.app.data.Settings

/**
 * One self-contained feature of the bot.
 *
 * A module declares what it is, what it can be configured with, and what it
 * does with an incoming message. The settings screen renders whatever a module
 * declares, so adding a feature means adding one file and one line in
 * [ModuleRegistry] — nothing in the core changes.
 */
interface BotModule {

    /** Stable identifier; also the namespace of the module's stored settings. */
    val id: String

    val title: String

    val description: String

    /** Rendered, in order, under the module in the Modules tab. */
    val settings: List<ModuleSetting> get() = emptyList()

    val enabledByDefault: Boolean get() = true

    /**
     * Handles an incoming message. Returning true stops later modules from
     * seeing it, which is how a module claims a message as its own.
     */
    suspend fun onMessage(message: IncomingMessage, context: ModuleContext): Boolean

    /**
     * Handles an incoming call. Returning true stops later modules from seeing
     * it. Most modules have no interest in calls and leave this alone.
     */
    suspend fun onCall(call: IncomingCall, context: ModuleContext): Boolean = false

    /** Called when the bot service starts. */
    suspend fun onStart(context: ModuleContext) = Unit
}

/** A setting a module exposes, rendered generically by the Modules screen. */
sealed interface ModuleSetting {
    val key: String
    val label: String
    val help: String

    data class Toggle(
        override val key: String,
        override val label: String,
        override val help: String = "",
        val default: Boolean,
    ) : ModuleSetting

    data class Text(
        override val key: String,
        override val label: String,
        override val help: String = "",
        val default: String = "",
        val multiline: Boolean = false,
    ) : ModuleSetting

    data class Number(
        override val key: String,
        override val label: String,
        override val help: String = "",
        val default: Int,
    ) : ModuleSetting

    /** A button rather than a value: returns the line to show afterwards. */
    data class Action(
        override val key: String,
        override val label: String,
        override val help: String = "",
        val button: String,
        val run: suspend () -> String,
    ) : ModuleSetting
}

/** What a module is handed: its own storage, the shared settings, and sending. */
class ModuleContext(
    val android: Context,
    val moduleId: String,
) {
    val store: ModuleStore.Scoped by lazy { BotApp.modules.scope(moduleId) }

    val settings: Settings get() = BotApp.settings

    fun info(message: String) = LogStore.info("[$moduleId] $message")

    fun warn(message: String) = LogStore.warn("[$moduleId] $message")

    suspend fun reply(message: IncomingMessage, text: String) {
        if (text.isBlank()) return
        BotBridge.sendText(message.chat, text, message.id, message.sender)
            .onFailure { warn("reply failed: ${it.message}") }
    }

    suspend fun send(chat: String, text: String) {
        if (text.isBlank()) return
        BotBridge.sendText(chat, text).onFailure { warn("send failed: ${it.message}") }
    }
}
