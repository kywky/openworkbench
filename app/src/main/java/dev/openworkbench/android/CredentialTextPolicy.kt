package dev.openworkbench.android

import kotlinx.serialization.json.*

/** Exact configured secrets only. This is not a general secret detector or encoding decoder. */
object CredentialTextPolicy {
    private val json = Json
    // Bound parsing before the serializer sees adversarial deeply nested input.
    private fun tooDeep(text: String): Boolean {
        var depth = 0; var quoted = false; var escaped = false
        for (char in text) {
            if (quoted) {
                if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
            } else when (char) {
                '"' -> quoted = true
                '{', '[' -> if (++depth > 24) return true
                '}', ']' -> depth--
            }
        }
        return false
    }
    fun redact(value: String, secrets: List<String>): String {
        val known = secrets.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
        val replacement = known.fold(value) { text, secret -> text.replace(secret, "[凭据已移除]") }
        return if (contains(replacement, known)) "[内容含凭据或无法安全检查，已隐藏]" else replacement
    }

    fun contains(value: String, secrets: List<String>): Boolean {
        val known = secrets.filter { it.isNotEmpty() }.distinct()
        if (known.isEmpty()) return false
        fun raw(text: String) = known.any(text::contains)
        var visited = 0
        fun inspect(text: String, depth: Int): Boolean {
            if (raw(text)) return true
            if (depth > 24 || ++visited > 10000) return true // Fail closed on excessive nesting.
            val trimmed = text.trim()
            if (!(trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\""))) return false
            if (trimmed.length > 1024 * 1024 || tooDeep(trimmed)) return true
            val element = try { json.parseToJsonElement(trimmed) } catch (_: Exception) { return false }
            fun walk(node: JsonElement): Boolean {
                if (++visited > 10000) return true
                return when (node) {
                    is JsonObject -> node.any { raw(it.key) || inspect(it.key, depth + 1) || inspect(it.value.toString(), depth + 1) }
                    is JsonArray -> node.any { inspect(it.toString(), depth + 1) }
                    is JsonPrimitive -> node.isString && node.content != text && inspect(node.content, depth + 1)
                }
            }
            return walk(element)
        }
        return inspect(value, 0)
    }
}
