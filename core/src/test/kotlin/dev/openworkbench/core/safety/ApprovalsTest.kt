package dev.openworkbench.core.safety

import org.junit.Test
import kotlin.test.*

class ApprovalsTest {
    private fun scope(resource: String = "owner/repository", path: String = "src/A.kt") = ApprovalScope(
        ActionClass.REMOTE_WRITE, resource, "publish", BranchName.parse("feature/test"), listOf(RepositoryPath.parse(path)))

    @Test fun exactScopeAndPayloadAndSingleUse() {
        val authority = ApprovalAuthority()
        val scope = scope()
        val request = authority.request(scope, "exact commit bytes")
        val token = authority.grant(request)
        assertEquals(ApprovalResult.Granted, authority.consume(token, request, scope(), "exact commit bytes"))
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.ALREADY_USED),
            authority.consume(token, request, scope, "exact commit bytes"))
        assertFailsWith<IllegalStateException> { authority.grant(request) }
        assertFalse(request.toString().contains("exact commit bytes"))
        assertFalse(scope.toString().contains("owner/repository"))
    }

    @Test fun payloadMismatchInvalidatesTokenRatherThanAllowingSecondAttempt() {
        val authority = ApprovalAuthority()
        val request = authority.request(scope(), "approved")
        val token = authority.grant(request)
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.PAYLOAD_MISMATCH),
            authority.consume(token, request, scope(), "changed"))
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.ALREADY_USED),
            authority.consume(token, request, scope(), "approved"))
    }

    @Test fun scopeAndRequestMismatchAndForeignAuthority() {
        val authority = ApprovalAuthority()
        val request = authority.request(scope(), "payload")
        val token = authority.grant(request)
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.SCOPE_MISMATCH),
            authority.consume(token, request, scope(resource = "other/repository"), "payload"))
        val second = authority.request(scope(), "payload")
        val secondToken = authority.grant(second)
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.REQUEST_MISMATCH),
            authority.consume(secondToken, request, scope(), "payload"))
        val third = authority.request(scope(), "payload")
        val thirdToken = authority.grant(third)
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.UNKNOWN_TOKEN),
            ApprovalAuthority().consume(thirdToken, third, scope(), "payload"))
    }

    @Test fun pathBranchActionAndOperationArePartOfScope() {
        val original = scope()
        val variants = listOf(scope(path = "src/B.kt"), ApprovalScope(ActionClass.LOCAL_WRITE, original.resource,
            original.operation, original.branch, original.paths), ApprovalScope(original.action, original.resource,
            "different-operation", original.branch, original.paths), ApprovalScope(original.action, original.resource,
            original.operation, BranchName.parse("other"), original.paths), ApprovalScope(original.action, original.resource,
            original.operation, null, original.paths))
        variants.forEach { assertNotEquals(original, it) }
    }

    @Test fun scopeSnapshotsCallerCollections() {
        val paths = mutableListOf(RepositoryPath.parse("a.txt"))
        val scoped = ApprovalScope(ActionClass.LOCAL_WRITE, "workspace", "edit", paths = paths)
        paths.clear()
        assertEquals(listOf(RepositoryPath.parse("a.txt")), scoped.paths)
        assertFailsWith<UnsupportedOperationException> { (scoped.paths as MutableList<*>).clear() }
    }

    @Test fun expiryRevocationAndLedgerBounds() {
        var now = 100L
        val authority = ApprovalAuthority(clockMillis = { now }, ttlMillis = 10, maxEntries = 1)
        val request = authority.request(scope(), "payload")
        val token = authority.grant(request)
        assertFailsWith<IllegalStateException> { authority.request(scope(), "another") }
        now = 110
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.EXPIRED),
            authority.consume(token, request, scope(), "payload"))
        val fresh = authority.request(scope(), "fresh") // expired entries get pruned
        val freshToken = authority.grant(fresh)
        authority.revoke(fresh)
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.ALREADY_USED),
            authority.consume(freshToken, fresh, scope(), "fresh"))
    }
}
