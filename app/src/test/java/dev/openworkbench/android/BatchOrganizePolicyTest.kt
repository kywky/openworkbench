package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class BatchOrganizePolicyTest {
    @Test fun onlySelectedRepositoriesChangeAndOtherPropertiesStay() {
        val original = mapOf("1" to RepoDecoration("old", "keep", false, true), "2" to RepoDecoration("other", "untouched", true))
        val result = BatchOrganizePolicy.apply(original, setOf(1), setOf(1, 2), " new ", null, true)
        assertEquals(RepoDecoration("new", "keep", true, true), result["1"])
        assertEquals(original["2"], result["2"])
        assertEquals("old", original["1"]?.group)
    }
    @Test fun emptyGroupClearsButNullMeansPreserve() {
        val result = BatchOrganizePolicy.apply(mapOf("1" to RepoDecoration("old", "note", true)), setOf(1), setOf(1), "", "replacement", null)
        assertEquals("", result["1"]?.group); assertEquals("replacement", result["1"]?.note); assertTrue(result["1"]!!.pinned)
    }
    @Test fun unknownIdsEmptySelectionAndNoOpAreRejected() {
        assertFails { BatchOrganizePolicy.apply(emptyMap(), setOf(7), setOf(1), "group", null, null) }
        assertFails { BatchOrganizePolicy.apply(emptyMap(), emptySet(), setOf(1), "group", null, null) }
        assertFails { BatchOrganizePolicy.apply(emptyMap(), setOf(1), setOf(1), null, null, null) }
        assertFails { BatchOrganizePolicy.apply(emptyMap(), setOf(1), setOf(1), "hidden\nname", null, null) }
    }
}
