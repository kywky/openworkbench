package dev.openworkbench.core.discovery

import dev.openworkbench.core.github.GithubRepository
import java.time.Instant
import java.time.LocalDate
import kotlin.math.ln

/** Explicit qualifiers are visible/editable in the UI; no hidden model calls. */
data class SearchFilters(
    val language: String = "",
    val minimumStars: Int? = null,
    val topic: String = "",
    val license: String = "",
    val pushedAfter: String = "",
    val excludeForks: Boolean = true,
    val excludeArchived: Boolean = true,
    val sort: SearchSort = SearchSort.BEST_MATCH,
) {
    fun query(text: String): String = buildList {
        text.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        if (language.isNotBlank()) {
            require(language.matches(Regex("[A-Za-z0-9#+. -]{1,40}"))) { "Invalid language" }
            add("language:\"$language\"")
        }
        minimumStars?.let { require(it >= 0) { "Invalid stars" }; add("stars:>=$it") }
        if (topic.isNotBlank()) {
            require(topic.matches(Regex("[a-z0-9][a-z0-9-]{0,49}"))) { "Invalid topic" }
            add("topic:$topic")
        }
        if (license.isNotBlank()) {
            require(license.matches(Regex("[a-zA-Z0-9.-]{1,50}"))) { "Invalid license" }
            add("license:$license")
        }
        if (pushedAfter.isNotBlank()) {
            require(pushedAfter.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "Invalid date" }
            LocalDate.parse(pushedAfter)
            add("pushed:>=$pushedAfter")
        }
        if (excludeForks) add("fork:false")
        if (excludeArchived) add("archived:false")
    }.joinToString(" ").also { require(it.isNotBlank() && it.length <= 4096) { "Invalid search query" } }
}

enum class SearchSort(val wireValue: String?, val label: String) {
    BEST_MATCH(null, "相关性"), STARS("stars", "Star"), UPDATED("updated", "更新时间"), FORKS("forks", "Fork"),
}
enum class DiscoveryChannel(val label: String) { TOOLS("好用的工具"), DEVELOPMENT("值得开发的项目") }

data class DiscoveryProfile(val interests: Set<String>, val languages: Map<String, Int>, val topics: Map<String, Int>)
data class Recommendation(val repository: GithubRepository, val score: Double, val reason: String, val channel: DiscoveryChannel)

object DiscoveryEngine {
    private val templateSignals = setOf("template", "boilerplate", "starter", "starter-template", "example", "examples", "learning", "tutorial")

    /** Private metadata never silently becomes recommendation profiling input. */
    fun profile(interests: Collection<String>, starred: List<GithubRepository>): DiscoveryProfile {
        val public = starred.filterNot { it.isPrivate }
        return DiscoveryProfile(
            interests.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet(),
            public.mapNotNull { it.languageLabel() }.groupingBy { it.lowercase() }.eachCount(),
            public.flatMap { it.topics }.map { it.lowercase() }.groupingBy { it }.eachCount(),
        )
    }

    fun rank(
        items: List<GithubRepository>, profile: DiscoveryProfile, dismissedIds: Set<Long> = emptySet(),
        now: Instant = Instant.now(),
    ): List<Recommendation> = items.distinctBy { it.id.takeIf { id -> id != 0L } ?: it.fullName.hashCode().toLong() }
        .filterNot { it.isPrivate || it.archived || it.id in dismissedIds }
        .map { repo ->
            val reasons = mutableListOf<String>()
            var score = ln(repo.stargazersCount.coerceAtLeast(0) + 1.0).coerceAtMost(8.0) / 2.0
            val topics = repo.topics.map { it.lowercase() }.toSet()
            val direct = topics.intersect(profile.interests)
            if (direct.isNotEmpty()) { score += 7; reasons += "匹配兴趣：${direct.take(2).joinToString("、")}" }
            val language = repo.languageLabel()?.lowercase()
            if (language != null && (language in profile.interests || (profile.languages[language] ?: 0) > 0)) {
                score += 4; reasons += "与你关注的 ${repo.languageLabel()} 项目相关"
            }
            if (topics.any { (profile.topics[it] ?: 0) > 0 }) { score += 3; if (reasons.isEmpty()) reasons += "与已 Star 的公开项目标签相关" }
            val pushed = repo.pushedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if (pushed != null && pushed <= now && pushed >= now.minusSeconds(90L * 24 * 3600)) {
                score += 3; reasons += "近 90 天有推送"
            }
            if (reasons.isEmpty()) reasons += "来自当前公开检索结果，尚未建立足够的兴趣匹配"
            val development = topics.any { it in templateSignals } || Regex("(^|[-_])(starter|template|boilerplate)([-_]|$)").containsMatchIn(repo.name.lowercase())
            Recommendation(repo, score, reasons.take(2).joinToString(" · "), if (development) DiscoveryChannel.DEVELOPMENT else DiscoveryChannel.TOOLS)
        }.sortedWith(compareByDescending<Recommendation> { it.score }.thenByDescending { it.repository.stargazersCount })

    fun feedQueries(interests: Collection<String>): List<String> {
        val selected = interests.map { it.trim().lowercase() }.filter { it.matches(Regex("[a-z0-9][a-z0-9-]{0,49}")) }.distinct().take(3)
        return if (selected.isEmpty()) listOf("stars:>=20 archived:false fork:false")
        else selected.map { "topic:$it stars:>=10 archived:false fork:false" }
    }
}

/** Language is optional in GitHub responses; use null, never invent it. */
private fun GithubRepository.languageLabel(): String? = language
