package dev.openworkbench.android

import dev.openworkbench.core.runtime.RuntimeLimits

/** UI choices remain a subset of the independently enforced runtime deadline limits. */
object RuntimeTimeoutChoice {
    const val DEFAULT_MS = 30_000L
    val choices: List<Long> = listOf(10_000L, DEFAULT_MS, 60_000L)
    fun validate(value: Long): Long {
        require(value in choices && value in RuntimeLimits.MIN_TIMEOUT_MS..RuntimeLimits.MAX_TIMEOUT_MS) { "请选择10、30或60秒运行时限。" }
        return value
    }
}
