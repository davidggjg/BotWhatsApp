package com.botwhatsapp.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.moduleDataStore by preferencesDataStore("bot_modules")

/**
 * Key/value storage, separated per module.
 *
 * Each module gets its own namespace, so a module can keep whatever state it
 * needs without a change to the core or a collision with another module. The
 * idea is taken from the WhatsApp Hub project, which gives every module its
 * own scoped store.
 */
class ModuleStore(private val context: Context) {

    fun scope(id: String): Scoped = Scoped(context, id)

    /** Every module's stored state, for a backup. */
    suspend fun exportAll(): Map<String, Any> =
        context.moduleDataStore.data.first().asMap().entries
            .associate { (key, value) -> key.name to value }

    suspend fun importAll(values: Map<String, Any>) {
        context.moduleDataStore.edit { prefs ->
            values.forEach { (name, value) ->
                @Suppress("UNCHECKED_CAST")
                val key = BackupFile.keyFor(name, value) as? Preferences.Key<Any>
                if (key != null) prefs[key] = value
            }
        }
    }

    class Scoped internal constructor(private val context: Context, private val id: String) {

        private fun name(key: String) = "mod.$id.$key"

        fun flag(key: String, default: Boolean): Flow<Boolean> =
            context.moduleDataStore.data.map { it[booleanPreferencesKey(name(key))] ?: default }

        fun text(key: String, default: String): Flow<String> =
            context.moduleDataStore.data.map { it[stringPreferencesKey(name(key))] ?: default }

        fun number(key: String, default: Int): Flow<Int> =
            context.moduleDataStore.data.map { it[intPreferencesKey(name(key))] ?: default }

        suspend fun setFlag(key: String, value: Boolean) = put(booleanPreferencesKey(name(key)), value)

        suspend fun setText(key: String, value: String) = put(stringPreferencesKey(name(key)), value)

        suspend fun setNumber(key: String, value: Int) = put(intPreferencesKey(name(key)), value)

        /** One-shot read of a timestamp, for state a module keeps per contact. */
        suspend fun readLong(key: String): Long =
            context.moduleDataStore.data.map { it[longPreferencesKey(name(key))] ?: 0L }.first()

        suspend fun writeLong(key: String, value: Long) = put(longPreferencesKey(name(key)), value)

        private suspend fun <T> put(key: Preferences.Key<T>, value: T) {
            context.moduleDataStore.edit { it[key] = value }
        }
    }
}
