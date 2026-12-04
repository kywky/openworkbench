package dev.openworkbench.core.agent

/**
 * Explicit request options for compatible services that the host has configured as supporting them.
 * These wire formats are NOT universal model capabilities: never infer support from a model name.
 * A null option omits all reasoning parameters. No arbitrary JSON, temperature substitution or
 * provider-returned encrypted reasoning state is accepted or replayed through this contract.
 */
sealed interface ModelReasoning {
    /** OpenAI-compatible Chat Completions reasoning_effort, only for explicitly supported models. */
    data class Effort(val value: String) : ModelReasoning {
        init {
            require(value in setOf("none", "minimal", "low", "medium", "high", "xhigh")) {
                "Unsupported reasoning effort"
            }
        }
    }

    /** Vendor-compatible thinking.type switch, only for explicitly supported services/models. */
    data class Thinking(val enabled: Boolean) : ModelReasoning
}

