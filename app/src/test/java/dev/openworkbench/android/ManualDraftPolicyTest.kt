package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class ManualDraftPolicyTest {
    @Test fun exactUtf8BoundAcceptedAndOversizeRejected() {
        ManualDraftPolicy.validate("a", "中".repeat(10240), "Update")
        assertFailsWith<IllegalArgumentException> { ManualDraftPolicy.validate("a", "中".repeat(10241), "Update") }
        assertFailsWith<IllegalArgumentException> { ManualDraftPolicy.validate("a".repeat(30721), "b", "Update") }
    }
    @Test fun invalidTitleNulAndMalformedTextRejected() {
        assertFails { ManualDraftPolicy.validate("a", "b", " ") }
        assertFails { ManualDraftPolicy.validate("a", "b", "x".repeat(257)) }
        assertFails { ManualDraftPolicy.validate("a", "b\u0000", "Title") }
        assertFails { ManualDraftPolicy.validate("a", "\uD800", "Title") }
    }
}
