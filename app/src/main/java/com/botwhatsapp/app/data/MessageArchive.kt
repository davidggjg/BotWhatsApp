package com.botwhatsapp.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.botwhatsapp.app.core.IncomingMessage
import java.util.concurrent.atomic.AtomicInteger

/**
 * A short-lived record of a conversation: enough to show a message that was
 * later deleted, and enough to summarise what was said.
 *
 * This is the part of the bot that keeps other people's words on disk, so it
 * holds as little as it can. Only the modules that need it write here, rows
 * older than the configured age are removed on a schedule, media is left where
 * it already is rather than copied, and the Modules tab has a button that
 * erases the lot.
 */
class MessageArchive(context: Context) {

    data class Entry(
        val id: String,
        val chat: String,
        val chatUser: String,
        val senderUser: String,
        val pushName: String,
        val isGroup: Boolean,
        val body: String,
        val mediaType: String,
        val timestamp: Long,
        val fromMe: Boolean = false,
    )

    private val helper = object : SQLiteOpenHelper(context, "archive.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE messages (
                    msg_id TEXT PRIMARY KEY,
                    chat TEXT NOT NULL,
                    chat_user TEXT NOT NULL DEFAULT '',
                    sender_user TEXT NOT NULL DEFAULT '',
                    push_name TEXT NOT NULL DEFAULT '',
                    is_group INTEGER NOT NULL DEFAULT 0,
                    body TEXT NOT NULL DEFAULT '',
                    media_type TEXT NOT NULL DEFAULT '',
                    from_me INTEGER NOT NULL DEFAULT 0,
                    ts INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_messages_ts ON messages(ts)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Summaries need to know who said what, which the first version
            // did not record.
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE messages ADD COLUMN from_me INTEGER NOT NULL DEFAULT 0")
            }
        }
    }

    private val writes = AtomicInteger(0)

    fun remember(message: IncomingMessage, keepDays: Int) {
        helper.writableDatabase.insertWithOnConflict(
            "messages",
            null,
            ContentValues().apply {
                put("msg_id", message.id)
                put("chat", message.chat)
                put("chat_user", message.chatUser)
                put("sender_user", message.senderUser)
                put("push_name", message.pushName)
                put("is_group", if (message.isGroup) 1 else 0)
                put("body", message.body)
                put("media_type", message.mediaType)
                put("from_me", if (message.fromMe) 1 else 0)
                put("ts", message.timestamp * 1000)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        // Pruning on every message would be a second write each time.
        if (writes.incrementAndGet() % 100 == 0) prune(keepDays)
    }

    fun find(id: String): Entry? =
        helper.readableDatabase.query(
            "messages", null, "msg_id = ?", arrayOf(id), null, null, null, "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            c.toEntry()
        }

    private fun android.database.Cursor.toEntry() = Entry(
        id = getString(getColumnIndexOrThrow("msg_id")),
        chat = getString(getColumnIndexOrThrow("chat")),
        chatUser = getString(getColumnIndexOrThrow("chat_user")) ?: "",
        senderUser = getString(getColumnIndexOrThrow("sender_user")) ?: "",
        pushName = getString(getColumnIndexOrThrow("push_name")) ?: "",
        isGroup = getInt(getColumnIndexOrThrow("is_group")) == 1,
        body = getString(getColumnIndexOrThrow("body")) ?: "",
        mediaType = getString(getColumnIndexOrThrow("media_type")) ?: "",
        timestamp = getLong(getColumnIndexOrThrow("ts")),
        fromMe = getInt(getColumnIndexOrThrow("from_me")) == 1,
    )

    /**
     * The most recent messages of one chat, oldest first — the order a
     * conversation is read in, and the order a model needs them.
     */
    fun recent(chat: String, limit: Int): List<Entry> {
        val rows = helper.readableDatabase.query(
            "messages",
            null,
            "chat = ?",
            arrayOf(chat),
            null,
            null,
            "ts DESC",
            limit.coerceIn(1, 500).toString(),
        )
        val out = mutableListOf<Entry>()
        rows.use {
            while (it.moveToNext()) out += it.toEntry()
        }
        return out.asReversed()
    }

    fun prune(keepDays: Int) {
        val cutoff = System.currentTimeMillis() - keepDays.coerceAtLeast(1) * 86_400_000L
        helper.writableDatabase.delete("messages", "ts < ?", arrayOf(cutoff.toString()))
    }

    /** Removes everything, for the "forget what you stored" button. */
    fun clear() {
        helper.writableDatabase.delete("messages", null, null)
    }

    fun count(): Int =
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM messages", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
}
