package com.botwhatsapp.app.modules

import android.content.Context
import com.botwhatsapp.app.core.IncomingMessage
import com.botwhatsapp.app.engine.CommandEngine

/**
 * The commands the user defines themselves — the original engine, unchanged,
 * wrapped as a module so it sits alongside everything added later.
 */
class CommandsModule(android: Context) : BotModule {

    private val engine = CommandEngine(android)

    override val id = "commands"

    override val title = "פקודות"

    override val description =
        "מילות הפעלה שאתה מגדיר בלשונית הפקודות: הורדה, תמלול, הקראה, תזכורת וכל השאר."

    override suspend fun onMessage(message: IncomingMessage, context: ModuleContext): Boolean =
        // Claims the message only when a command actually ran, so an auto-reply
        // does not also answer someone who sent a command word.
        engine.handle(message)
}
