package com.phoneagent.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.jsonMapper
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaImageBlockParam
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.BetaToolChoiceAuto
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.Base64

/**
 * Talks to Claude through the Anthropic Java SDK's beta Messages endpoint (needed for
 * server-side refusal fallbacks). History is append-only so prompt caching and preserved
 * thinking stay valid across turns.
 */
class ClaudeAgentModel(
    apiKey: String,
    private val model: String,
    private val effort: String,
    tools: List<ToolDef>,
    private val systemPrompt: String,
    private val maxTokens: Long = 16_000,
) : AgentModel {

    private val client: AnthropicClient = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
    private val sdkTools: List<BetaTool> = tools.map(::toSdkTool)
    private val history = ArrayList<BetaMessageParam>()

    override suspend fun next(input: ModelInput): ModelTurn = withContext(Dispatchers.IO) {
        history += when (input) {
            is ModelInput.Task -> BetaMessageParam.ofUser(input.text)
            is ModelInput.ToolResults -> BetaMessageParam.ofUserOfContentBlockParams(
                input.results.map { BetaContentBlockParam.ofToolResult(toSdkResult(it)) })
        }
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(maxTokens)
            .system(systemPrompt)
            .apply { sdkTools.forEach { addTool(it) } }
            // One action per turn: node ids go stale after any action.
            .toolChoice(BetaToolChoiceAuto.builder().disableParallelToolUse(true).build())
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.of(effort)).build())
            .cacheControl(BetaCacheControlEphemeral.builder().build())
            .apply { if (supportsFallbacks(model)) addBeta(FALLBACK_BETA).fallbacksDefault() }
            .messages(history.toList())
            .build()
        val response = client.beta().messages().create(params)
        history += response.toParam()
        parse(response)
    }

    private fun parse(msg: BetaMessage): ModelTurn {
        val text = msg.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("\n").trim()
        val calls = msg.content().mapNotNull { b ->
            b.toolUse().orElse(null)?.let { ToolCall(it.id(), it.name(), inputToJson(it._input())) }
        }
        val stop = when (msg.stopReason().orElse(null)) {
            BetaStopReason.END_TURN -> StopKind.END_TURN
            BetaStopReason.TOOL_USE -> StopKind.TOOL_USE
            BetaStopReason.MAX_TOKENS -> StopKind.MAX_TOKENS
            BetaStopReason.REFUSAL -> StopKind.REFUSAL
            else -> StopKind.OTHER
        }
        val refusal = msg.stopDetails().flatMap { it.explanation() }.orElse(null)
        val u = msg.usage()
        val usage = Usage(
            input = u.inputTokens(),
            output = u.outputTokens(),
            cacheRead = u.cacheReadInputTokens().orElse(0L),
            cacheWrite = u.cacheCreationInputTokens().orElse(0L),
        )
        return ModelTurn(text, calls, stop, refusal, usage)
    }

    companion object {
        const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        const val DEFAULT_MODEL = "claude-haiku-5-5"
        const val DEFAULT_EFFORT = "high"

        private val json = Json { ignoreUnknownKeys = true }

        /** Server-side refusal fallbacks exist for Opus 5/5.5, Sonnet 5.5 and Fable; not for Haiku. */
        internal fun supportsFallbacks(model: String) =
            model.startsWith("claude-opus-5") || model == "claude-sonnet-5-5" || model.startsWith("claude-fable")

        internal fun inputToJson(input: JsonValue): JsonObject = runCatching {
            json.parseToJsonElement(jsonMapper().writeValueAsString(input)).jsonObject
        }.getOrDefault(JsonObject(emptyMap()))

        internal fun toSdkTool(def: ToolDef): BetaTool {
            val props = BetaTool.InputSchema.Properties.builder()
            def.properties.forEach { (k, v) -> props.putAdditionalProperty(k, JsonValue.from(v)) }
            return BetaTool.builder()
                .name(def.name)
                .description(def.description)
                .inputSchema(
                    BetaTool.InputSchema.builder()
                        .properties(props.build())
                        .required(def.required)
                        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                        .build()
                )
                .build()
        }

        private fun toSdkResult(r: ToolResultMsg): BetaToolResultBlockParam {
            val b = BetaToolResultBlockParam.builder().toolUseId(r.toolUseId).isError(r.isError)
            if (r.imageJpeg == null) return b.content(r.text).build()
            val image = BetaImageBlockParam.builder()
                .source(
                    BetaBase64ImageSource.builder()
                        .mediaType(BetaBase64ImageSource.MediaType.IMAGE_JPEG)
                        .data(Base64.getEncoder().encodeToString(r.imageJpeg))
                        .build()
                )
                .build()
            return b.contentOfBlocks(
                listOf(
                    BetaToolResultBlockParam.Content.Block.ofText(r.text),
                    BetaToolResultBlockParam.Content.Block.ofImage(image),
                )
            ).build()
        }

        /** One small request to check the key, model and SDK work on this device. */
        suspend fun ping(apiKey: String, model: String): String = withContext(Dispatchers.IO) {
            val client = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
            val params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(2000)
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .apply { if (supportsFallbacks(model)) addBeta(FALLBACK_BETA).fallbacksDefault() }
                .addUserMessage("Reply with exactly: Phone Agent connected.")
                .build()
            val msg = client.beta().messages().create(params)
            val text = msg.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" ").trim()
            "${msg.model().asString()}: ${text.ifBlank { "(no text, stop=${msg.stopReason().orElse(null)})" }}"
        }
    }
}
