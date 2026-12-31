package com.botwhatsapp.app.data

/**
 * Commands created on first launch, so a fresh install is useful immediately
 * instead of silently matching nothing. Seeded once; deleting them keeps them
 * deleted.
 */
object StarterCommands {

    /**
     * Bumped when commands are added. Existing installs then receive only the
     * ones they do not already have, matched by trigger.
     */
    const val VERSION = 12

    /**
     * Starter commands whose behaviour changed, matched on what they used to
     * be. A command the user has since edited no longer matches, so their own
     * work is never overwritten — the price is that such a command keeps the
     * old behaviour until they change it themselves.
     */
    fun replacements(existing: Command): Command? {
        if (existing.trigger.trim() == "סכם" &&
            existing.action == ActionType.ASK_AI &&
            existing.requireReply &&
            existing.payload.startsWith("סכם בעברית את ההודעה הבאה")
        ) {
            return existing.copy(
                matchType = MatchType.PREFIX,
                requireReply = false,
                action = ActionType.SUMMARIZE,
                payload = "",
            )
        }
        return null
    }

    fun all(): List<Command> = listOf(
        Command(
            name = "צור תמונה",
            trigger = "צור תמונה",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            action = ActionType.GENERATE_IMAGE,
        ),
        Command(
            name = "ערוך",
            trigger = "ערוך",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            requireReply = true,
            action = ActionType.EDIT_IMAGE,
        ),
        Command(
            name = "שמור",
            trigger = "שמור",
            matchType = MatchType.EXACT,
            scope = Scope.ALL_CHATS,
            requireReply = true,
            action = ActionType.SAVE_MEDIA,
        ),
        Command(
            name = "סטיקר",
            trigger = "סטיקר",
            matchType = MatchType.EXACT,
            scope = Scope.ALL_CHATS,
            action = ActionType.STICKER,
        ),
        Command(
            name = "גיבוי",
            trigger = "גיבוי",
            matchType = MatchType.PREFIX,
            scope = Scope.SELF_CHAT,
            action = ActionType.BACKUP,
        ),
        Command(
            name = "שחזור",
            trigger = "שחזור",
            matchType = MatchType.EXACT,
            scope = Scope.SELF_CHAT,
            action = ActionType.RESTORE,
        ),
        Command(
            name = "שאל",
            trigger = "שאל",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            action = ActionType.ASK_AI,
        ),
        Command(
            name = "סכם",
            trigger = "סכם",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            action = ActionType.SUMMARIZE,
        ),
        Command(
            name = "עוגיות",
            trigger = "עוגיות",
            matchType = MatchType.PREFIX,
            scope = Scope.SELF_CHAT,
            action = ActionType.IMPORT_COOKIES,
        ),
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
            name = "הורדה",
            trigger = "הורדה",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            action = ActionType.DOWNLOAD,
        ),
        Command(
            name = "הורדה כאודיו",
            trigger = "הורדה אודיו",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            action = ActionType.DOWNLOAD,
            options = "audio",
        ),
        Command(
            name = "תזכורת",
            trigger = "תזכיר לי",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            action = ActionType.REMIND,
        ),
        Command(
            name = "שליחה מתוזמנת",
            trigger = "תזמן",
            matchType = MatchType.PREFIX,
            scope = Scope.ALL_CHATS,
            action = ActionType.SCHEDULE,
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
