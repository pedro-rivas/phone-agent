package com.phoneagent.data

import com.phoneagent.agent.Usage

/**
 * Estimated API cost in US dollars, from the published per-million-token prices.
 * Cache writes use the 5-minute rate (1.25x input). Returns null for an unknown model.
 */
object Pricing {
    /** Prices in USD per million tokens. */
    data class Rate(val input: Double, val output: Double, val cacheRead: Double, val cacheWrite: Double)

    private fun rate(input: Double, output: Double, cacheRead: Double) =
        Rate(input, output, cacheRead, input * 1.25)

    /** Claude Haiku 5.5 charges more when a request's prompt is over 100K tokens. */
    private const val HAIKU_LONG_PROMPT = 100_000L

    fun rateFor(model: String, promptTokens: Long = 0): Rate? = when {
        model.startsWith("claude-haiku-5-5") ->
            if (promptTokens > HAIKU_LONG_PROMPT) rate(0.50, 2.50, 0.05) else rate(0.10, 0.50, 0.01)
        model.startsWith("claude-sonnet-5-5") -> rate(2.0, 10.0, 0.10)
        model.startsWith("claude-opus-5-5") -> rate(4.0, 20.0, 0.20)
        model.startsWith("claude-fable-5-2") -> Rate(8.0, 40.0, 0.20, 10.0)
        else -> null
    }

    /** Cost of one API call. */
    fun cost(model: String, u: Usage): Double? {
        val prompt = u.input + u.cacheRead + u.cacheWrite
        val r = rateFor(model, prompt) ?: return null
        return (u.input * r.input + u.output * r.output + u.cacheRead * r.cacheRead + u.cacheWrite * r.cacheWrite) / 1_000_000.0
    }

    fun format(usd: Double): String = when {
        usd == 0.0 -> "$0"
        usd < 0.01 -> "$" + String.format(java.util.Locale.US, "%.4f", usd)
        usd < 1 -> "$" + String.format(java.util.Locale.US, "%.3f", usd)
        else -> "$" + String.format(java.util.Locale.US, "%.2f", usd)
    }

    fun tokens(n: Long): String = when {
        n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0)
        n >= 100_000 -> "${n / 1000}K"
        n >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", n / 1000.0)
        else -> n.toString()
    }
}
