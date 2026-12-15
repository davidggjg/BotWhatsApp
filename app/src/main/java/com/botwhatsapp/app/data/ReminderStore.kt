package com.botwhatsapp.app.data

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A reminder the user asked for by replying to a message with their reminder
 * command. Reminders are delivered to the user's own chat, never to the
 * conversation they were set from.
 */
data class Reminder(
    val id: Long = 0,
    /** What to remind about: the user's note, or the replied-to message. */
    val text: String,
    /** Where it was set, for the "from your chat with…" line. */
    val sourceChat: String = "",
    val sourceName: String = "",
    val link: String = "",
    /** Where it goes: empty means the user's own chat. */
    val deliverTo: String = "",
    val dueAt: Long,
    val createdAt: Long = System.currentTimeMillis(),
    val fired: Boolean = false,
)

/** Reminders live in their own small database, separate from the commands one. */
class ReminderStore(context: Context) {

    private val helper = object : SQLiteOpenHelper(context, "reminders.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE reminders (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    text TEXT NOT NULL,
                    source_chat TEXT NOT NULL DEFAULT '',
                    source_name TEXT NOT NULL DEFAULT '',
                    link TEXT NOT NULL DEFAULT '',
                    deliver_to TEXT NOT NULL DEFAULT '',
                    due_at INTEGER NOT NULL,
                    created_at INTEGER NOT NULL,
                    fired INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE reminders ADD COLUMN deliver_to TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    private val _pending = MutableStateFlow<List<Reminder>>(emptyList())

    /** Reminders that have not fired yet, soonest first. */
    val pending: StateFlow<List<Reminder>> = _pending.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        _pending.value = query("fired = 0", "due_at ASC")
    }

    fun add(reminder: Reminder): Reminder {
        val id = helper.writableDatabase.insert(
            "reminders",
            null,
            ContentValues().apply {
                put("text", reminder.text)
                put("source_chat", reminder.sourceChat)
                put("source_name", reminder.sourceName)
                put("link", reminder.link)
                put("deliver_to", reminder.deliverTo)
                put("due_at", reminder.dueAt)
                put("created_at", reminder.createdAt)
                put("fired", if (reminder.fired) 1 else 0)
            },
        )
        refresh()
        return reminder.copy(id = id)
    }

    fun byId(id: Long): Reminder? = query("id = $id", null).firstOrNull()

    fun markFired(id: Long) {
        helper.writableDatabase.update(
            "reminders",
            ContentValues().apply { put("fired", 1) },
            "id = ?",
            arrayOf(id.toString()),
        )
        refresh()
    }

    fun delete(id: Long) {
        helper.writableDatabase.delete("reminders", "id = ?", arrayOf(id.toString()))
        refresh()
    }

    /** Clears reminders that fired more than a week ago. */
    fun prune() {
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        helper.writableDatabase.delete("reminders", "fired = 1 AND due_at < ?", arrayOf(cutoff.toString()))
        refresh()
    }

    private fun query(where: String?, order: String?): List<Reminder> =
        helper.readableDatabase.query("reminders", null, where, null, null, null, order).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        Reminder(
                            id = c.getLong(c.getColumnIndexOrThrow("id")),
                            text = c.getString(c.getColumnIndexOrThrow("text")) ?: "",
                            sourceChat = c.getString(c.getColumnIndexOrThrow("source_chat")) ?: "",
                            sourceName = c.getString(c.getColumnIndexOrThrow("source_name")) ?: "",
                            link = c.getString(c.getColumnIndexOrThrow("link")) ?: "",
                            deliverTo = c.getString(c.getColumnIndexOrThrow("deliver_to")) ?: "",
                            dueAt = c.getLong(c.getColumnIndexOrThrow("due_at")),
                            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                            fired = c.getInt(c.getColumnIndexOrThrow("fired")) == 1,
                        ),
                    )
                }
            }
        }
}
