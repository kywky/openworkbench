package dev.openworkbench.core.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * kotlinx serializers may accept quoted booleans/numbers even with isLenient=false.
 * Enforce the actual JSON wire primitive types BEFORE decoding any runtime model.
 */
internal object RuntimeJsonChecks {
    private val readyKeys = setOf("kind", "worker", "structuredClone", "webAssembly")
    private val resultKeys = setOf("id", "status", "stdout", "stderr", "result", "exitCode", "changedFiles", "message", "untrusted")
    private val wireKeys = setOf("kind", "nativeToken", "workerToken", "result")
    private val changeKeys = setOf("path", "operation", "content")

    fun objectOf(json: Json, payload: String): JsonObject = objectOf(json.parseToJsonElement(payload))
    private fun objectOf(element: JsonElement): JsonObject =
        element as? JsonObject ?: throw IllegalArgumentException("Runtime JSON object required")

    private fun stringField(root: JsonObject, key: String, required: Boolean = false, nullable: Boolean = false) {
        val value = root[key]
        if (value == null) {
            require(!required) { "Required runtime string field missing" }
            return
        }
        if (value == JsonNull && nullable) return
        require(value is JsonPrimitive && value.isString) { "Runtime string field must be an actual JSON string" }
    }

    private fun booleanField(root: JsonObject, key: String, required: Boolean = false) {
        val value = root[key]
        if (value == null) {
            require(!required) { "Required runtime boolean field missing" }
            return
        }
        require(value is JsonPrimitive && !value.isString && value.booleanOrNull != null) {
            "Runtime boolean field must be an actual JSON boolean"
        }
    }

    fun ready(root: JsonObject) {
        require(root.keys == readyKeys) { "Invalid trusted runtime READY field set" }
        stringField(root, "kind", required = true)
        require((root["kind"] as JsonPrimitive).content == "ready") { "Invalid trusted runtime READY kind" }
        booleanField(root, "worker", required = true)
        booleanField(root, "structuredClone", required = true)
        booleanField(root, "webAssembly", required = true)
    }

    fun result(root: JsonObject) {
        require(root.keys.all { it in resultKeys }) { "Unknown runtime result field" }
        stringField(root, "id", required = true)
        stringField(root, "status", required = true)
        stringField(root, "stdout")
        stringField(root, "stderr")
        stringField(root, "result", nullable = true)
        stringField(root, "message", nullable = true)
        // Omission safely uses the model's untrusted=true default; quoted values never do.
        booleanField(root, "untrusted")
        require(root["exitCode"] == null || root["exitCode"] == JsonNull) { "Runtime cannot claim an OS process exit" }
        root["changedFiles"]?.let { value ->
            require(value is JsonArray && value.size <= RuntimeLimits.MAX_FILES) { "Invalid runtime artifact array" }
            value.forEach { entry ->
                val change = objectOf(entry)
                require(change.keys.all { it in changeKeys }) { "Unknown runtime artifact field" }
                stringField(change, "path", required = true)
                stringField(change, "operation", required = true)
                stringField(change, "content", nullable = true)
            }
        }
    }

    fun wire(root: JsonObject) {
        require(root.keys.all { it in wireKeys }) { "Unknown runtime wire field" }
        stringField(root, "kind", required = true)
        stringField(root, "nativeToken", required = true)
        stringField(root, "workerToken", required = true)
        root["result"]?.takeUnless { it == JsonNull }?.let { result(objectOf(it)) }
    }
}
