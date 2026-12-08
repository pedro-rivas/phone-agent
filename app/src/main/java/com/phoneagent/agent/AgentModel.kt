package com.phoneagent.agent

import kotlinx.serialization.json.JsonObject

/** A tool call requested by the model. */
data class ToolCall(val id: String, val name: String, val input: JsonObject)

/** What a tool returns to the model. */
data class ToolResultMsg(
    val toolUseId: String,
    val text: String,
    val imageJpeg: ByteArray? = null,
    val isError: Boolean = false,
)

enum class StopKind { END_TURN, TOOL_USE, MAX_TOKENS, REFUSAL, OTHER }

/** Token counts for one model call (input excludes cache reads/writes). */
data class Usage(val input: Long = 0, val output: Long = 0, val cacheRead: Long = 0, val cacheWrite: Long = 0)

data class ModelTurn(
    val text: String,
    val toolCalls: List<ToolCall>,
    val stop: StopKind,
    val refusalExplanation: String? = null,
    val usage: Usage? = null,
)

sealed interface ModelInput {
    data class Task(val text: String) : ModelInput
    data class ToolResults(val results: List<ToolResultMsg>) : ModelInput
}

/**
 * One conversation with the model. Implementations keep the history themselves and must
 * only ever append to it.
 */
interface AgentModel {
    suspend fun next(input: ModelInput): ModelTurn
}

/** UI hooks the agent needs while running. */
interface AgentUi {
    fun onStep(step: Int, description: String)
    suspend fun confirm(description: String): Boolean
    suspend fun ask(question: String): String?
    /** Says [text] out loud. Returns an error message, or null when it was spoken. */
    suspend fun speak(text: String, language: String?): String? = null
    /** Tokens used by one model call. */
    fun onUsage(usage: Usage) {}
    /** Text Claude wrote alongside its actions. */
    fun onNote(text: String) {}
}
