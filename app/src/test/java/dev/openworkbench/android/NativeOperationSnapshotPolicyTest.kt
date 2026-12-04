package dev.openworkbench.android

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeOperationSnapshotPolicyTest {
    @Test fun immutableScopeFieldsAreAddedWithoutDroppingArguments() {
        val initial = buildJsonObject {
            put("repository", "alice/demo")
            put("branch", "main")
            put("run_id", 42L)
        }
        val scoped = NativeOperationSnapshotPolicy.withBeforeAttempt(
            NativeOperationSnapshotPolicy.withBaseSha(
                NativeOperationSnapshotPolicy.withRepoId(initial, 7L),
                "a".repeat(40),
            ),
            3L,
        )
        assertEquals("alice/demo", scoped["repository"]?.toString()?.trim('"'))
        assertEquals(7L, scoped["repo_id"]?.toString()?.toLong())
        assertEquals(42L, NativeOperationSnapshotPolicy.runId(scoped))
        assertEquals("main", NativeOperationSnapshotPolicy.branch(scoped))
        assertEquals(3L, scoped["before_attempt"]?.toString()?.toLong())
    }

    @Test fun commitShaValidationRejectsFabricatedOrMalformedValues() {
        assertTrue(NativeOperationSnapshotPolicy.isCommitSha("a".repeat(40)))
        assertTrue(NativeOperationSnapshotPolicy.isCommitSha("F".repeat(40)))
        assertFalse(NativeOperationSnapshotPolicy.isCommitSha("0"))
        assertFalse(NativeOperationSnapshotPolicy.isCommitSha("0".repeat(41)))
    }
}
