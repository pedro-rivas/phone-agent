package com.phoneagent.data

import com.phoneagent.agent.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PricingTest {
    @Test
    fun `haiku cost uses input, output and cache prices`() {
        // 20K of each (prompt 60K, under the 100K tier): (0.10 + 0.50 + 0.01 + 0.125) x 0.02
        val c = Pricing.cost("claude-haiku-5-5", Usage(20_000, 20_000, 20_000, 20_000))!!
        assertEquals((0.10 + 0.50 + 0.01 + 0.125) * 0.02, c, 1e-9)
    }

    @Test
    fun `haiku prompts over 100K use the higher rate`() {
        val c = Pricing.cost("claude-haiku-5-5", Usage(input = 200_000, output = 0))!!
        assertEquals(0.10, c, 1e-9) // 200K x $0.50/MTok
    }

    @Test
    fun `sonnet and opus prices`() {
        assertEquals(2.0 + 10.0, Pricing.cost("claude-sonnet-5-5", Usage(1_000_000, 1_000_000))!!, 1e-9)
        assertEquals(4.0 + 20.0, Pricing.cost("claude-opus-5-5", Usage(1_000_000, 1_000_000))!!, 1e-9)
    }

    @Test
    fun `unknown model has no price`() = assertNull(Pricing.cost("some-other-model", Usage(10, 10)))

    @Test
    fun `formatting`() {
        assertEquals("$0.0061", Pricing.format(0.00612))
        assertEquals("$0.123", Pricing.format(0.1234))
        assertEquals("48.2K", Pricing.tokens(48_200))
        assertEquals("120K", Pricing.tokens(120_400))
    }

    @Test
    fun `history survives a save and load`() {
        val r = RunRecord(1, "Turn on dark mode", 1, RunStatus.DONE, "Done", listOf(
            RunEntry(RunEntry.Kind.CLAUDE, "Opening Settings.", 2),
            RunEntry(RunEntry.Kind.ACTION, "Opening Settings", 3),
            RunEntry(RunEntry.Kind.SAID, "Listo", 4),
        ), current = "", model = "claude-haiku-5-5", effort = "high", endedAt = 9, apiCalls = 3,
            inputTokens = 100, outputTokens = 50, cacheReadTokens = 1000, cacheWriteTokens = 200, cost = 0.0012)
        assertEquals(listOf(r), RunHistory.decode(RunHistory.encode(listOf(r))))
        assertEquals(listOf("Opening Settings", "Listo"), r.steps)
    }
}
