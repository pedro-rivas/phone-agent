package com.phoneagent.agent

import com.anthropic.core.JsonValue
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeAgentModelTest {

    @Test
    fun `tool input converts from SDK JsonValue`() {
        val input = JsonValue.from(mapOf("node_id" to 12, "text" to "hi \"there\"", "press_enter" to true))
        val obj = ClaudeAgentModel.inputToJson(input)
        assertEquals(12, obj["node_id"]!!.jsonPrimitive.int)
        assertEquals("hi \"there\"", obj["text"]!!.jsonPrimitive.content)
        assertEquals("true", obj["press_enter"]!!.jsonPrimitive.content)
    }

    @Test
    fun `tool definitions convert to SDK tools with closed schemas`() {
        AgentTools.DEFINITIONS.forEach { def ->
            val tool = ClaudeAgentModel.toSdkTool(def)
            assertEquals(def.name, tool.name())
            val schema = tool.inputSchema()
            assertEquals(def.required, schema.required().orElse(emptyList()))
            assertTrue(def.name, schema._additionalProperties()["additionalProperties"].toString() == "false")
        }
    }
}
