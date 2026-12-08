package com.phoneagent.data

import android.content.Context
import com.phoneagent.agent.Usage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

enum class RunStatus { RUNNING, DONE, FAILED, STOPPED }

/** One line of a run's timeline. */
data class RunEntry(val kind: Kind, val text: String, val at: Long = System.currentTimeMillis()) {
    enum class Kind {
        /** Something the agent did on the phone. */
        ACTION,
        /** What Claude wrote between actions. */
        CLAUDE,
        /** An approval or answer from the user. */
        USER,
        /** Said out loud with text-to-speech. */
        SAID,
    }
}

data class RunRecord(
    val id: Long,
    val task: String,
    val startedAt: Long,
    val status: RunStatus = RunStatus.RUNNING,
    val summary: String = "",
    val entries: List<RunEntry> = emptyList(),
    val current: String = "Starting…",
    val model: String = "",
    val effort: String = "",
    val endedAt: Long = 0,
    val apiCalls: Int = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    /** Estimated USD; null when the model's price isn't known. */
    val cost: Double? = null,
) {
    /** The run's actions and user decisions, without Claude's notes. */
    val steps: List<String> get() = entries.filter { it.kind != RunEntry.Kind.CLAUDE }.map { it.text }
    val totalTokens: Long get() = inputTokens + outputTokens + cacheReadTokens + cacheWriteTokens
}

/** History of recent runs: task, timeline, tokens and cost. Kept on disk across restarts. */
object RunHistory {
    private const val MAX_RUNS = 50
    private const val FILE = "runs.json"
    private val _runs = MutableStateFlow<List<RunRecord>>(emptyList())
    val runs: StateFlow<List<RunRecord>> = _runs
    private val io = Executors.newSingleThreadExecutor()
    private var file: File? = null

    /** Loads saved runs once; safe to call from both the app and the service. */
    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, FILE)
        file = f
        val loaded = runCatching { if (f.exists()) decode(f.readText()) else emptyList() }.getOrDefault(emptyList())
        // A run still marked running was cut off when the app was killed.
        val fixed = loaded.map {
            if (it.status == RunStatus.RUNNING) it.copy(status = RunStatus.STOPPED, current = "",
                summary = it.summary.ifBlank { "Interrupted." }) else it
        }
        _runs.update { current -> (current + fixed).distinctBy { it.id }.take(MAX_RUNS) }
    }

    fun start(task: String, model: String = "", effort: String = ""): Long {
        val id = System.currentTimeMillis()
        _runs.update { (listOf(RunRecord(id, task, id, model = model, effort = effort)) + it).take(MAX_RUNS) }
        save()
        return id
    }

    /** Updates the live status line; with [record] it also adds an action to the timeline. */
    fun step(id: Long, text: String, record: Boolean) = edit(id) {
        it.copy(current = text, entries = if (record) it.entries + RunEntry(RunEntry.Kind.ACTION, text) else it.entries)
    }

    fun add(id: Long, kind: RunEntry.Kind, text: String) = edit(id) { it.copy(entries = it.entries + RunEntry(kind, text)) }

    fun usage(id: Long, u: Usage) = edit(id) {
        val callCost = Pricing.cost(it.model, u)
        it.copy(
            apiCalls = it.apiCalls + 1,
            inputTokens = it.inputTokens + u.input,
            outputTokens = it.outputTokens + u.output,
            cacheReadTokens = it.cacheReadTokens + u.cacheRead,
            cacheWriteTokens = it.cacheWriteTokens + u.cacheWrite,
            cost = if (callCost == null) it.cost else (it.cost ?: 0.0) + callCost,
        )
    }

    fun finish(id: Long, status: RunStatus, summary: String) {
        edit(id) { it.copy(status = status, summary = summary, current = "", endedAt = System.currentTimeMillis()) }
        save()
    }

    fun clear() { _runs.value = _runs.value.filter { it.status == RunStatus.RUNNING }; save() }

    private fun edit(id: Long, f: (RunRecord) -> RunRecord) =
        _runs.update { list -> list.map { if (it.id == id) f(it) else it } }

    private fun save() {
        val f = file ?: return
        val snapshot = _runs.value
        io.execute { runCatching { f.writeText(encode(snapshot)) } }
    }

    // ---- JSON ----------------------------------------------------------------------------------

    internal fun encode(runs: List<RunRecord>): String = JSONArray().apply {
        runs.forEach { r ->
            put(JSONObject().apply {
                put("id", r.id); put("task", r.task); put("startedAt", r.startedAt)
                put("status", r.status.name); put("summary", r.summary)
                put("model", r.model); put("effort", r.effort); put("endedAt", r.endedAt)
                put("apiCalls", r.apiCalls); put("in", r.inputTokens); put("out", r.outputTokens)
                put("cacheRead", r.cacheReadTokens); put("cacheWrite", r.cacheWriteTokens)
                r.cost?.let { put("cost", it) }
                put("entries", JSONArray().apply {
                    r.entries.forEach { e -> put(JSONObject().put("k", e.kind.name).put("t", e.text).put("at", e.at)) }
                })
            })
        }
    }.toString()

    internal fun decode(json: String): List<RunRecord> {
        val arr = JSONArray(json)
        return (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                val es = o.optJSONArray("entries") ?: JSONArray()
                RunRecord(
                    id = o.getLong("id"), task = o.getString("task"), startedAt = o.getLong("startedAt"),
                    status = RunStatus.valueOf(o.getString("status")), summary = o.optString("summary"),
                    entries = (0 until es.length()).map { j ->
                        val e = es.getJSONObject(j)
                        RunEntry(RunEntry.Kind.valueOf(e.getString("k")), e.getString("t"), e.optLong("at"))
                    },
                    current = "", model = o.optString("model"), effort = o.optString("effort"),
                    endedAt = o.optLong("endedAt"), apiCalls = o.optInt("apiCalls"),
                    inputTokens = o.optLong("in"), outputTokens = o.optLong("out"),
                    cacheReadTokens = o.optLong("cacheRead"), cacheWriteTokens = o.optLong("cacheWrite"),
                    cost = if (o.has("cost")) o.getDouble("cost") else null,
                )
            }.getOrNull()
        }
    }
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
