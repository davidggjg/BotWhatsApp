package com.botwhatsapp.app.data

/**
 * Commands created on first launch, so a fresh install is useful immediately
 * instead of silently matching nothing. Seeded once; deleting them keeps them
 * deleted.
 */
object StarterCommands {

    fun all(): List<Command> = listOf(
        Command(
            name = "בדיקה",
            trigger = "בדיקה",
            matchType = MatchType.EXACT,
            scope = Scope.SELF_CHAT,
            action = ActionType.SEND_TEXT,
            payload = "הבוט עובד ✅",
        ),
        Command(
            name = "תמלול",
            trigger = "תמלול",
            matchType = MatchType.EXACT,
            scope = Scope.ALL_CHATS,
            requireReply = true,
            action = ActionType.TRANSCRIBE,
        ),
        Command(
            name = "הקראה",
            trigger = "הקרא",
            matchType = MatchType.EXACT,
            scope = Scope.ALL_CHATS,
            requireReply = true,
            action = ActionType.SPEAK,
        ),
        Command(
            name = "תמלול והקראה",
            trigger = "תמלול והקרא",
            matchType = MatchType.EXACT,
            scope = Scope.ALL_CHATS,
            requireReply = true,
            action = ActionType.TRANSCRIBE_AND_SPEAK,
        ),
    )
}
