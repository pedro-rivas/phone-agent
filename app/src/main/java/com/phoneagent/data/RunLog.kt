package com.phoneagent.data

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory transcript of recent runs, mirrored to logcat under the tag "PhoneAgent". */
object RunLog {
    private const val TAG = "PhoneAgent"
    private const val MAX_LINES = 400
    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    fun add(line: String) {
        // Logcat truncates long entries, so split them.
        line.chunked(3500).forEach { Log.i(TAG, it) }
        val stamped = "${time.format(Date())} ${line.take(2000)}"
        _lines.update { (it + stamped).takeLast(MAX_LINES) }
    }

    fun clear() { _lines.value = emptyList() }
}
