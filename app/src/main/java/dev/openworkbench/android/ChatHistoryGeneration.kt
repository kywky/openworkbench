package dev.openworkbench.android

/** Main-dispatcher history ownership, independent of the lifetime of a network/tool run. */
class ChatHistoryGeneration {
    var current: Long = 0
        private set
    fun begin(): Long = ++current
    fun invalidate() { current++ }
    fun accepts(generation: Long): Boolean = current == generation
    fun committed(generation: Long) { check(accepts(generation)); current++ }
}
