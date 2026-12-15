package com.botwhatsapp.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogLine(val level: String, val message: String, val at: Long = System.currentTimeMillis()) {
    fun format(): String = "${timeFmt.format(Date(at))}  ${level.uppercase()}  $message"

    private companion object {
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    }
}

/** In-memory ring buffer of recent log lines, shown on the Logs screen. */
object LogStore {
    private const val CAPACITY = 500

    private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
    val lines: StateFlow<List<LogLine>> = _lines.asStateFlow()

    fun add(level: String, message: String) {
        // Debug lines from whatsmeow are extremely chatty; keep them out.
        if (level == "debug") return
        _lines.value = (_lines.value + LogLine(level, message)).takeLast(CAPACITY)
    }

    fun info(message: String) = add("info", message)
    fun warn(message: String) = add("warn", message)
    fun error(message: String) = add("error", message)

    fun clear() {
        _lines.value = emptyList()
    }
}
