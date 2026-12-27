package com.botwhatsapp.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Commands live in a small SQLite table. Deliberately hand-written rather than
 * Room: it keeps annotation processing (and a whole class of build failures)
 * out of the CI pipeline for a table this simple.
 */
class CommandStore(context: Context) {

    private val helper = object : SQLiteOpenHelper(context, "bot.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE commands (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    trigger_text TEXT NOT NULL,
                    match_type TEXT NOT NULL,
                    scope TEXT NOT NULL,
                    chat_filter TEXT NOT NULL DEFAULT '',
                    require_reply INTEGER NOT NULL DEFAULT 0,
                    action TEXT NOT NULL,
                    payload TEXT NOT NULL DEFAULT '',
                    options TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    cooldown INTEGER NOT NULL DEFAULT 0,
                    owner_only INTEGER NOT NULL DEFAULT 1,
                    delivery TEXT NOT NULL DEFAULT 'AUTO',
                    created_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Commands written before results could be routed keep AUTO, which
            // is the behaviour they already had.
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE commands ADD COLUMN delivery TEXT NOT NULL DEFAULT 'AUTO'")
            }
        }
    }

    private val _commands = MutableStateFlow<List<Command>>(emptyList())
    val commands: StateFlow<List<Command>> = _commands.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        _commands.value = queryAll()
    }

    private fun queryAll(): List<Command> =
        helper.readableDatabase.query(
            "commands", null, null, null, null, null, "created_at DESC",
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.toCommand()) }
        }

    fun upsert(command: Command): Long {
        val values = command.toValues()
        val db = helper.writableDatabase
        val id = if (command.id == 0L) {
            db.insert("commands", null, values)
        } else {
            db.update("commands", values, "id = ?", arrayOf(command.id.toString()))
            command.id
        }
        refresh()
        return id
    }

    fun delete(id: Long) {
        helper.writableDatabase.delete("commands", "id = ?", arrayOf(id.toString()))
        refresh()
    }

    fun setEnabled(id: Long, enabled: Boolean) {
        helper.writableDatabase.update(
            "commands",
            ContentValues().apply { put("enabled", if (enabled) 1 else 0) },
            "id = ?",
            arrayOf(id.toString()),
        )
        refresh()
    }

    /** Replaces every command with [list]. Used by settings import. */
    fun replaceAll(list: List<Command>) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("commands", null, null)
            list.forEach { db.insert("commands", null, it.copy(id = 0).toValues()) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refresh()
    }

    private fun Command.toValues() = ContentValues().apply {
        put("name", name)
        put("trigger_text", trigger)
        put("match_type", matchType.name)
        put("scope", scope.name)
        put("chat_filter", chatFilter)
        put("require_reply", if (requireReply) 1 else 0)
        put("action", action.name)
        put("delivery", delivery.name)
        put("payload", payload)
        put("options", options)
        put("enabled", if (enabled) 1 else 0)
        put("cooldown", cooldownSeconds)
        put("owner_only", if (ownerOnly) 1 else 0)
        put("created_at", createdAt)
    }

    private fun Cursor.str(name: String): String = getString(getColumnIndexOrThrow(name)) ?: ""

    private fun Cursor.toCommand() = Command(
        id = getLong(getColumnIndexOrThrow("id")),
        name = str("name"),
        trigger = str("trigger_text"),
        matchType = runCatching { MatchType.valueOf(str("match_type")) }.getOrDefault(MatchType.EXACT),
        scope = runCatching { Scope.valueOf(str("scope")) }.getOrDefault(Scope.SELF_CHAT),
        chatFilter = str("chat_filter"),
        requireReply = getInt(getColumnIndexOrThrow("require_reply")) == 1,
        action = runCatching { ActionType.valueOf(str("action")) }.getOrDefault(ActionType.SEND_TEXT),
        delivery = runCatching { Delivery.valueOf(str("delivery")) }.getOrDefault(Delivery.AUTO),
        payload = str("payload"),
        options = str("options"),
        enabled = getInt(getColumnIndexOrThrow("enabled")) == 1,
        cooldownSeconds = getInt(getColumnIndexOrThrow("cooldown")),
        ownerOnly = getInt(getColumnIndexOrThrow("owner_only")) == 1,
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
    )
}
