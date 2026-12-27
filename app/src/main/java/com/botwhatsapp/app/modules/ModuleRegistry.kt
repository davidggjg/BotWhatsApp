package com.botwhatsapp.app.modules

import android.content.Context
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.IncomingCall
import com.botwhatsapp.app.core.IncomingMessage
import com.botwhatsapp.app.core.LogStore
import kotlinx.coroutines.flow.first

/**
 * Holds the modules and hands each incoming message to them in turn.
 *
 * A module that fails is reported and skipped, never allowed to stop the ones
 * after it: one broken feature must not take the bot down with it.
 */
class ModuleRegistry(private val android: Context) {

    val modules: List<BotModule> = listOf(
        HistoryModule(),
        CommandsModule(android),
        CallBlockerModule(),
        StatusSaverModule(),
        AiChatModule(),
        DeletedMessagesModule(),
        AutoReplyModule(),
    )

    private val contexts = modules.associate { it.id to ModuleContext(android, it.id) }

    fun contextFor(module: BotModule): ModuleContext =
        contexts.getValue(module.id)

    suspend fun isEnabled(module: BotModule): Boolean =
        BotApp.modules.scope(module.id).flag(ENABLED, module.enabledByDefault).first()

    suspend fun setEnabled(module: BotModule, value: Boolean) =
        BotApp.modules.scope(module.id).setFlag(ENABLED, value)

    suspend fun start() {
        for (module in modules) {
            if (!isEnabled(module)) continue
            runCatching { module.onStart(contextFor(module)) }
                .onFailure { LogStore.error("module '${module.id}' failed to start: ${it.message}") }
        }
    }

    suspend fun dispatch(message: IncomingMessage) {
        for (module in modules) {
            if (!isEnabled(module)) continue
            val handled = runCatching { module.onMessage(message, contextFor(module)) }
                .onFailure { LogStore.error("module '${module.id}' failed: ${it.message}") }
                .getOrDefault(false)
            if (handled) return
        }
    }

    suspend fun dispatchCall(call: IncomingCall) {
        for (module in modules) {
            if (!isEnabled(module)) continue
            val handled = runCatching { module.onCall(call, contextFor(module)) }
                .onFailure { LogStore.error("module '${module.id}' failed on a call: ${it.message}") }
                .getOrDefault(false)
            if (handled) return
        }
    }

    companion object {
        /** The one setting every module has. */
        const val ENABLED = "enabled"
    }
}
