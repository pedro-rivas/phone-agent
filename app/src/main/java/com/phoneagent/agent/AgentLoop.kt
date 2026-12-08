package com.phoneagent.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

const val THINKING = "Thinking…"

data class RunResult(val success: Boolean, val summary: String, val steps: Int)

/**
 * Drives one task: send the task and screen, execute each requested tool, return the
 * results, repeat until the model calls `done`, stops on its own, or the step cap is hit.
 */
class AgentLoop(
    private val model: AgentModel,
    private val tools: AgentTools,
    private val ui: AgentUi,
    private val maxSteps: Int = 40,
    private val log: (String) -> Unit = {},
    /** Eval runs: also log every screen the agent sees, so answers can be checked against them. */
    private val logObservations: Boolean = false,
) {
    suspend fun run(task: String, initialScreen: String): RunResult {
        var input: ModelInput = ModelInput.Task("Task: $task\n\nCurrent screen:\n$initialScreen")
        for (step in 1..maxSteps) {
            currentCoroutineContext().ensureActive()
            ui.onStep(step, THINKING)
            val turn = model.next(input)
            turn.usage?.let {
                log("usage in=${it.input} out=${it.output} cache_read=${it.cacheRead} cache_write=${it.cacheWrite}")
                ui.onUsage(it)
            }
            if (turn.text.isNotBlank()) { log("Claude: ${turn.text}"); ui.onNote(turn.text.trim()) }

            when {
                turn.stop == StopKind.REFUSAL ->
                    return RunResult(false, "Claude declined this task" +
                        (turn.refusalExplanation?.let { ": $it" } ?: "."), step)
                turn.toolCalls.isEmpty() && turn.stop == StopKind.MAX_TOKENS ->
                    return RunResult(false, "The response was cut off (max tokens).", step)
                turn.toolCalls.isEmpty() ->
                    return RunResult(true, turn.text.ifBlank { "Finished." }, step)
            }

            val results = ArrayList<ToolResultMsg>()
            for (call in turn.toolCalls) {
                currentCoroutineContext().ensureActive()
                ui.onStep(step, tools.describe(call))
                log("→ ${call.name} ${call.input}")
                val outcome = tools.execute(call, step)
                log((if (outcome.isError) "✗ " else "✓ ") + outcome.text.lineSequence().first() +
                    if (outcome.imageJpeg != null) " [+screenshot]" else "")
                if (logObservations && outcome.text.contains('\n')) log("SEEN:\n" + outcome.text)
                outcome.finish?.let { return RunResult(it.success, it.summary, step) }
                results += ToolResultMsg(call.id, outcome.text, outcome.imageJpeg, outcome.isError)
            }
            // Without this, an agent that can't find something tends to search until the cap.
            if (step == budgetCheckStep && results.isNotEmpty()) {
                val last = results.removeAt(results.lastIndex)
                results += last.copy(text = last.text + "\n\n" + budgetNote(step))
                log("Budget note sent at step $step")
            }
            input = ModelInput.ToolResults(results)
        }
        return RunResult(false, "Stopped after $maxSteps steps without finishing.", maxSteps)
    }

    private val budgetCheckStep = (maxSteps * 0.6).toInt().coerceAtLeast(1)

    private fun budgetNote(step: Int) =
        "Note: you have used $step of $maxSteps steps. If you are not clearly close to finishing, " +
            "stop now: call done with success=false and tell the user what you tried and what you could not find. " +
            "The setting or app may not exist on this phone."
}
