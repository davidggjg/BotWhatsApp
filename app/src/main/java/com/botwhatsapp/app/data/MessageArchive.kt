package com.botwhatsapp.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.botwhatsapp.app.core.IncomingMessage
import java.util.concurrent.atomic.AtomicInteger

/**
 * A short-lived record of messages received, so that one which is later
 * deleted can still be shown.
 *
 * This is the only part of the bot that keeps other people's words on disk, so
 * it holds as little as it can: no message is stored unless the deleted
 * messages module is switched on, rows older than the configured age are
 * removed, and media is left where it already is rather than copied here.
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
    )

    private val helper = object : SQLiteOpenHelper(context, "archive.db", null, 1) {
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
                    ts INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_messages_ts ON messages(ts)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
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
            Entry(
                id = c.getString(c.getColumnIndexOrThrow("msg_id")),
                chat = c.getString(c.getColumnIndexOrThrow("chat")),
                chatUser = c.getString(c.getColumnIndexOrThrow("chat_user")) ?: "",
                senderUser = c.getString(c.getColumnIndexOrThrow("sender_user")) ?: "",
                pushName = c.getString(c.getColumnIndexOrThrow("push_name")) ?: "",
                isGroup = c.getInt(c.getColumnIndexOrThrow("is_group")) == 1,
                body = c.getString(c.getColumnIndexOrThrow("body")) ?: "",
                mediaType = c.getString(c.getColumnIndexOrThrow("media_type")) ?: "",
                timestamp = c.getLong(c.getColumnIndexOrThrow("ts")),
            )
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
