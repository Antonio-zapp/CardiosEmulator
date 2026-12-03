package com.bodytone.emulator.data

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter

object EmuLog {
    private const val TAG = "Emulator"
    private const val MAX_LINES = 300
    private val format = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    fun i(message: String) = add("I", message)

    fun w(message: String) = add("W", message)

    fun e(message: String, error: Throwable? = null) = add("E", message + (error?.let { ": ${it.message}" } ?: ""))

    fun clear() = _lines.update { emptyList() }

    private fun add(level: String, message: String) {
        when (level) {
            "E" -> Log.e(TAG, message)
            "W" -> Log.w(TAG, message)
            else -> Log.i(TAG, message)
        }
        val line = "${LocalTime.now().format(format)} $level $message"
        _lines.update { (it + line).takeLast(MAX_LINES) }
    }
}
