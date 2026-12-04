package dev.openworkbench.core.safety

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RepositoryValidationTest {
    @Test fun acceptsLiteralRelativePaths() {
        assertEquals(listOf("src", "main", "Hello.kt"), RepositoryPath.parse("src/main/Hello.kt").segments)
        assertEquals("docs/read me.md", RepositoryPath.parse("docs/read me.md").value)
        assertEquals("文档/说明.md", RepositoryPath.parse("文档/说明.md").value)
    }

    @Test fun rejectsPathAttacksWithoutEchoingInput() {
        val attacks = listOf("", "/etc/passwd", "../secret", "a/../b", "./a", "a/./b", "a//b", "a/",
            "C:/secret", "C:\\secret", "\\\\server\\share", "a\\..\\b", "a\u0000b", "a\nb", "a\tb",
            "a/\u202eb", "a\u2028b", "a/%2e%2e/b", "%2fetc", ".git/config", "src/.GIT/hooks/x",
            "~/.ssh/id", "a/.. ", "a/name.")
        for (attack in attacks) {
            val error = assertFailsWith<IllegalArgumentException> { RepositoryPath.parse(attack) }
            if (attack.length > 8) kotlin.test.assertFalse(error.message.orEmpty().contains(attack))
        }
        assertFailsWith<IllegalArgumentException> { RepositoryPath.parse("x".repeat(4097)) }
    }

    @Test fun strictBranchesRejectGitAndCommandInjection() {
        listOf("main", "feature/add-ui", "release/2026.11", "fix_123").forEach {
            assertEquals(it, BranchName.parse(it).value)
        }
        listOf("", "HEAD", "refs/heads/main", "-D", "--upload-pack=evil", "../main", "a..b", "a/../b",
            "/main", "main/", "a//b", "a.lock", "a.lock/b", ".hidden", "a/.hidden", "a.", "a@{b}",
            "a b", "a\nb", "a\u0000b", "a:b", "a\\b", "a~b", "a^b", "a?b", "a*b", "a[b", "@", "a;rm").forEach {
            assertFailsWith<IllegalArgumentException> { BranchName.parse(it) }
        }
    }
}
