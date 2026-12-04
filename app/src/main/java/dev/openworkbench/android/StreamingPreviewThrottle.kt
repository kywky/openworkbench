package dev.openworkbench.android

/**
 * Throttles streaming UI updates without ever persisting partial text.
 * Pure logic so the chat wiring can be covered by JVM tests instead of only by a device.
 */
class StreamingPreviewThrottle(
    private val minCharacterDelta: Int = 24,
    private val minIntervalMillis: Long = 120L,
) {
    private var lastEmitted = ""
    private var lastEmittedAt = Long.MIN_VALUE

    init {
        require(minCharacterDelta >= 1) { "Invalid character threshold" }
        require(minIntervalMillis >= 0) { "Invalid interval threshold" }
    }

    /** Cumulative text that should currently be shown, or empty when nothing changed enough. */
    fun accept(cumulative: String, nowMillis: Long): Boolean {
        require(cumulative.length >= lastEmitted.length) { "Streaming text must be cumulative" }
        return publish(cumulative, nowMillis, rewrite = false)
    }

    /** Redaction can replace an already emitted prefix with a shorter safe placeholder. */
    fun acceptSafePreview(safeText: String, nowMillis: Long): Boolean =
        publish(safeText, nowMillis, rewrite = !safeText.startsWith(lastEmitted))

    private fun publish(text: String, nowMillis: Long, rewrite: Boolean): Boolean {
        if (text == lastEmitted) return false
        val grewEnough = text.length - lastEmitted.length >= minCharacterDelta
        val waitedEnough = lastEmittedAt == Long.MIN_VALUE || nowMillis - lastEmittedAt >= minIntervalMillis
        if (!rewrite && !grewEnough && !waitedEnough) return false
        lastEmitted = text
        lastEmittedAt = nowMillis
        return true
    }

    fun reset() {
        lastEmitted = ""
        lastEmittedAt = Long.MIN_VALUE
    }
}
