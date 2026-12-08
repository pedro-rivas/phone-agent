package com.phoneagent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class RunStatus { RUNNING, DONE, FAILED, STOPPED }

data class RunRecord(
    val id: Long,
    val task: String,
    val startedAt: Long,
    val status: RunStatus = RunStatus.RUNNING,
    val summary: String = "",
    val steps: List<String> = emptyList(),
    val current: String = "Starting…",
)

/** Readable history of recent runs for the main screen (the raw log stays in [RunLog]). */
object RunHistory {
    private const val MAX_RUNS = 20
    private val _runs = MutableStateFlow<List<RunRecord>>(emptyList())
    val runs: StateFlow<List<RunRecord>> = _runs

    fun start(task: String): Long {
        val id = System.currentTimeMillis()
        _runs.update { (listOf(RunRecord(id, task, id)) + it).take(MAX_RUNS) }
        return id
    }

    fun step(id: Long, text: String, record: Boolean) = edit(id) {
        it.copy(current = text, steps = if (record) it.steps + text else it.steps)
    }

    fun finish(id: Long, status: RunStatus, summary: String) = edit(id) {
        it.copy(status = status, summary = summary, current = "")
    }

    private fun edit(id: Long, f: (RunRecord) -> RunRecord) =
        _runs.update { list -> list.map { if (it.id == id) f(it) else it } }
}

/** Last few tasks, offered as one-tap suggestions in the app and the overlay. */
object RecentTasks {
    private const val KEY = "recent_tasks"
    private const val SEP = "\u001F"
    private const val MAX = 5

    fun get(context: Context): List<String> =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString(KEY, null)
            ?.split(SEP)?.filter { it.isNotBlank() } ?: emptyList()

    fun add(context: Context, task: String) {
        val list = (listOf(task.trim()) + get(context).filter { !it.equals(task.trim(), ignoreCase = true) }).take(MAX)
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putString(KEY, list.joinToString(SEP)).apply()
    }

    val EXAMPLES = listOf(
        "Turn on dark mode",
        "Set a timer for 10 minutes",
        "Search the weather in Chrome",
        "Turn on Do Not Disturb",
    )
}
