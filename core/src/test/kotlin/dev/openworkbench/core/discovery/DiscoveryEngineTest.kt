package dev.openworkbench.core.discovery

import dev.openworkbench.core.github.GithubRepository
import dev.openworkbench.core.github.GithubUser
import org.junit.Test
import java.time.Instant
import kotlin.test.*

class DiscoveryEngineTest {
    private fun repo(id: Long, private: Boolean = false, archived: Boolean = false, topic: String = "android", name: String = "tool-$id") =
        GithubRepository(id = id, name = name, fullName = "test/$name", owner = GithubUser("test"), isPrivate = private, archived = archived,
            topics = listOf(topic), language = "Kotlin", pushedAt = "2026-11-01T00:00:00Z", stargazersCount = 50)

    @Test fun filtersGenerateVisibleQualifiedQuery() {
        val query = SearchFilters(language = "C++", minimumStars = 100, topic = "android", license = "mit", pushedAfter = "2026-01-01").query("notes")
        assertTrue(query.contains("language:\"C++\"")); assertTrue(query.contains("stars:>=100"))
        assertTrue(query.contains("topic:android")); assertTrue(query.contains("pushed:>=2026-01-01"))
        assertTrue(query.contains("fork:false")); assertTrue(query.contains("archived:false"))
    }
    @Test fun qualifiersRejectInjectedOrInvalidValues() {
        assertFailsWith<IllegalArgumentException> { SearchFilters(topic = "android stars:>0").query("x") }
        assertFails { SearchFilters(pushedAfter = "2026-02-30").query("x") }
        assertFailsWith<IllegalArgumentException> { SearchFilters(minimumStars = -1).query("x") }
    }
    @Test fun profileDoesNotUsePrivateRepositories() {
        val profile = DiscoveryEngine.profile(emptyList(), listOf(repo(1, private = true, topic = "secret")))
        assertTrue(profile.languages.isEmpty()); assertTrue(profile.topics.isEmpty())
    }
    @Test fun rankingExcludesPrivateArchivedAndDismissed() {
        val ranked = DiscoveryEngine.rank(listOf(repo(1), repo(2, private = true), repo(3, archived = true), repo(4)),
            DiscoveryEngine.profile(listOf("android"), emptyList()), setOf(4), Instant.parse("2026-11-28T00:00:00Z"))
        assertEquals(listOf(1L), ranked.map { it.repository.id }); assertTrue(ranked.single().reason.contains("匹配兴趣"))
    }
    @Test fun channelClassificationUsesSignalsNotFakeAiSummary() {
        val ranked = DiscoveryEngine.rank(listOf(repo(1, name = "compose-starter"), repo(2)),
            DiscoveryEngine.profile(emptyList(), emptyList()), now = Instant.parse("2026-11-28T00:00:00Z"))
        assertEquals(DiscoveryChannel.DEVELOPMENT, ranked.first { it.repository.id == 1L }.channel)
        assertEquals(DiscoveryChannel.TOOLS, ranked.first { it.repository.id == 2L }.channel)
    }
}
