package dev.openworkbench.android

import dev.openworkbench.core.discovery.SearchFilters
import dev.openworkbench.core.discovery.SearchSort

/** Pure presentation helpers so the collapsed filter chip stays testable without a device. */
object DiscoveryFilterSummary {
    fun activeCount(filters: SearchFilters): Int {
        var count = 0
        if (filters.language.isNotBlank()) count++
        if (filters.minimumStars != null) count++
        if (filters.topic.isNotBlank()) count++
        if (filters.license.isNotBlank()) count++
        if (filters.pushedAfter.isNotBlank()) count++
        if (!filters.excludeForks) count++
        if (!filters.excludeArchived) count++
        if (filters.sort != SearchSort.BEST_MATCH) count++
        return count
    }

    fun label(filters: SearchFilters): String {
        val count = activeCount(filters)
        return if (count == 0) "筛选" else "筛选 · $count"
    }

    fun summary(filters: SearchFilters): String = listOfNotNull(
        filters.language.takeIf { it.isNotBlank() }?.let { "语言 $it" },
        filters.minimumStars?.let { "Star ≥ $it" },
        filters.topic.takeIf { it.isNotBlank() }?.let { "topic:$it" },
        filters.license.takeIf { it.isNotBlank() }?.let { "许可 $it" },
        filters.pushedAfter.takeIf { it.isNotBlank() }?.let { "$it 后推送" },
        if (filters.excludeForks) null else "含 Fork",
        if (filters.excludeArchived) null else "含归档",
        filters.sort.takeIf { it != SearchSort.BEST_MATCH }?.let { "按 ${it.label}" },
    ).joinToString(" · ")
}
