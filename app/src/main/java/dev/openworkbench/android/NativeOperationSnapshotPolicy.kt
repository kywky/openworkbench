package dev.openworkbench.android

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Pure helpers for the immutable verification scope stored in the operation ledger. */
internal object NativeOperationSnapshotPolicy {
    fun withRepoId(snapshot: JsonObject, repoId: Long): JsonObject = withValue(snapshot, "repo_id", JsonPrimitive(repoId))

    fun withBaseSha(snapshot: JsonObject, sha: String): JsonObject = withValue(snapshot, "base_sha", JsonPrimitive(sha))

    fun withBeforeAttempt(snapshot: JsonObject, attempt: Long): JsonObject =
        withValue(snapshot, "before_attempt", JsonPrimitive(attempt))

    fun branch(snapshot: JsonObject): String? = snapshot["branch"]?.jsonPrimitive?.content

    fun runId(snapshot: JsonObject): Long? = snapshot["run_id"]?.jsonPrimitive?.longOrNull

    fun isCommitSha(value: String): Boolean = value.matches(Regex("[0-9a-fA-F]{40}"))

    private fun withValue(snapshot: JsonObject, key: String, value: JsonPrimitive): JsonObject = buildJsonObject {
        snapshot.forEach { (existingKey, existingValue) -> put(existingKey, existingValue) }
        put(key, value)
    }
}
