package com.phoneagent.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {

    @Test
    fun `runs tools until done and feeds results back`() = runTest {
        val model = ScriptedModel(listOf(
            toolTurn(call("open_app", "name" to "Messages")),
            toolTurn(call("tap", "node_id" to 3)),
            toolTurn(call("done", "summary" to "Opened the chat", "success" to true)),
        ))
        val device = FakeDevice()
        val result = AgentLoop(model, AgentTools(device, FakeUi()), FakeUi()).run("open chat", "screen")
        assertEquals(RunResult(true, "Opened the chat", 3), result)
        assertEquals(listOf("open Messages", "tap 3"), device.actions)
        // First input carries the task and screen; later inputs carry tool results with matching ids.
        val first = model.inputs[0] as ModelInput.Task
        assertTrue(first.text.contains("Task: open chat"))
        val second = model.inputs[1] as ModelInput.ToolResults
        assertEquals("t_open_app", second.results.single().toolUseId)
    }

    @Test
    fun `ending the turn without tools finishes with the text`() = runTest {
        val model = ScriptedModel(listOf(ModelTurn("Nothing to do.", emptyList(), StopKind.END_TURN)))
        val r = AgentLoop(model, AgentTools(FakeDevice(), FakeUi()), FakeUi()).run("x", "s")
        assertEquals(RunResult(true, "Nothing to do.", 1), r)
    }

    @Test
    fun `refusal stops the run`() = runTest {
        val model = ScriptedModel(listOf(ModelTurn("", emptyList(), StopKind.REFUSAL, "policy")))
        val r = AgentLoop(model, AgentTools(FakeDevice(), FakeUi()), FakeUi()).run("x", "s")
        assertFalse(r.success)
        assertTrue(r.summary.contains("policy"))
    }

    @Test
    fun `step cap stops a run that never finishes`() = runTest {
        val model = ScriptedModel(emptyList()) // waits forever
        val r = AgentLoop(model, AgentTools(FakeDevice(), FakeUi()), FakeUi(), maxSteps = 5).run("x", "s")
        assertFalse(r.success)
        assertEquals(5, r.steps)
        assertEquals(5, model.inputs.size)
    }

    @Test
    fun `a budget note is sent once at 60 percent of the step cap`() = runTest {
        val model = ScriptedModel(emptyList())
        AgentLoop(model, AgentTools(FakeDevice(), FakeUi()), FakeUi(), maxSteps = 10).run("x", "s")
        val notes = model.inputs.filterIsInstance<ModelInput.ToolResults>()
            .map { it.results.last().text.contains("you have used 6 of 10 steps") }
        assertEquals(1, notes.count { it })
        // Sent as the result of step 6, i.e. the 7th input.
        assertTrue((model.inputs[6] as ModelInput.ToolResults).results.last().text.contains("6 of 10"))
    }

    @Test
    fun `tool errors are returned to the model as errors`() = runTest {
        val model = ScriptedModel(listOf(
            toolTurn(call("open_app", "name" to "Nope")),
            toolTurn(call("done", "summary" to "App missing", "success" to false)),
        ))
        val r = AgentLoop(model, AgentTools(FakeDevice(), FakeUi()), FakeUi()).run("x", "s")
        assertFalse(r.success)
        assertTrue((model.inputs[1] as ModelInput.ToolResults).results.single().isError)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cancelling stops the run before the next action`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val device = FakeDevice()
        val model = object : AgentModel {
            var calls = 0
            override suspend fun next(input: ModelInput): ModelTurn {
                calls++
                if (calls == 2) gate.await() // hang until cancelled
                return toolTurn(call("tap", "node_id" to 3))
            }
        }
        val job = launch { AgentLoop(model, AgentTools(device, FakeUi()), FakeUi()).run("x", "s") }
        advanceUntilIdle()
        job.cancel()
        advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertEquals(listOf("tap 3"), device.actions)
        assertEquals(2, model.calls)
    }
}
