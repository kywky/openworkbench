package dev.openworkbench.android

import dev.openworkbench.core.discovery.SearchFilters
import dev.openworkbench.core.discovery.SearchSort
import org.junit.Test
import kotlin.test.*

class DiscoveryFilterSummaryTest {
    @Test fun defaultsShowNoActiveConditions() {
        val filters = SearchFilters()
        assertEquals(0, DiscoveryFilterSummary.activeCount(filters))
        assertEquals("筛选", DiscoveryFilterSummary.label(filters))
        assertEquals("", DiscoveryFilterSummary.summary(filters))
    }

    @Test fun everyConditionIsCountedOnce() {
        val filters = SearchFilters(
            language = "Kotlin", minimumStars = 100, topic = "android", license = "mit",
            pushedAfter = "2025-01-01", excludeForks = false, excludeArchived = false, sort = SearchSort.STARS,
        )
        assertEquals(8, DiscoveryFilterSummary.activeCount(filters))
        assertEquals("筛选 · 8", DiscoveryFilterSummary.label(filters))
    }

    @Test fun summaryNamesTheActualConditions() {
        val summary = DiscoveryFilterSummary.summary(SearchFilters(language = "Kotlin", minimumStars = 50, excludeForks = false))
        assertTrue(summary.contains("语言 Kotlin"))
        assertTrue(summary.contains("Star ≥ 50"))
        assertTrue(summary.contains("含 Fork"))
        assertFalse(summary.contains("含归档"))
    }

    @Test fun sortAndArchiveOnlyCountWhenChanged() {
        val reordered = SearchFilters(sort = SearchSort.UPDATED)
        assertEquals(1, DiscoveryFilterSummary.activeCount(reordered))
        assertTrue(DiscoveryFilterSummary.summary(reordered).contains("按 ${SearchSort.UPDATED.label}"))
        assertEquals(1, DiscoveryFilterSummary.activeCount(SearchFilters(excludeArchived = false)))
    }
}
