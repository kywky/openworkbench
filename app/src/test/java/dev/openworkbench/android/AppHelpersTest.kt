package dev.openworkbench.android

import dev.openworkbench.core.github.GithubContent
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Test
import java.util.Base64
import kotlin.test.*

class AppHelpersTest {
    private fun content(text: ByteArray) = GithubContent("README.md", "README.md", "a".repeat(40), text.size.toLong(), "file", "base64", Base64.getEncoder().encodeToString(text))

    @Test fun decodedTextPreservesUnicodeIndentationAndLineEndings() {
        val value = "# 项目\r\n\r\n    print('你好')\r\n"
        val actual = WorkbenchController.decodeText(content(value.toByteArray(Charsets.UTF_8)))
        assertEquals(value, actual.text); assertFalse(actual.binary); assertFalse(actual.truncated)
    }
    @Test fun binaryMalformedAndOversizeFilesAreNotPretendedEditable() {
        assertTrue(WorkbenchController.decodeText(content(byteArrayOf(0, 1, 2))).binary)
        assertTrue(WorkbenchController.decodeText(content(byteArrayOf(0xC3.toByte(), 0x28))).binary)
        val large = content("x".toByteArray()).copy(size = 600_000)
        assertTrue(WorkbenchController.decodeText(large).truncated)
        assertTrue(WorkbenchController.decodeText(content("x".toByteArray()).copy(type = "symlink")).binary)
    }
    @Test fun webLinksRequireHttpsAndNoUserCredentials() {
        WorkbenchController.requireSafeHttps("https://github.com/example/repo#readme")
        assertFails { WorkbenchController.requireSafeHttps("javascript:alert(1)") }
        assertFails { WorkbenchController.requireSafeHttps("http://example.com/") }
        assertFails { WorkbenchController.requireSafeHttps("https://user:password@example.com/") }
    }
    @Test fun credentialsNeverPrintTheirValues() {
        val value = Credentials("test-github-secret", "test-model-secret", "public-profile-id")
        assertFalse(value.toString().contains("test-github-secret")); assertFalse(value.toString().contains("test-model-secret"))
    }
    @Test fun draftAdapterPreservesExactContentAndRevision() {
        val draft = DraftBundle(id = "fixed-draft", repoId = 42, repository = "user/project", branch = "work/topic", baseBranch = "main", baseSha = "a".repeat(40), createBranch = true, title = "Update docs", changes = listOf(DraftChange("README.md", "old\r\n", "新内容\r\n", "b".repeat(40))), createdAt = 123, state = "prepared")
        assertEquals(draft, draft.toCore().toApp()); assertEquals(draft.toCore().revision(), draft.toCore().toApp().toCore().revision())
    }
    @Test fun taskDefaultsDoNotClaimTestsOrSuccess() {
        val task = TaskRecord(title = "任务")
        assertFalse(task.testsRan); assertNull(task.exitCode); assertEquals("queued", task.status)
    }
    @Test fun modelProfileAndAccountScopedGrantsRoundTrip() {
        val state = StoredState(privateAuthorizations = listOf(PrivateAuthorization(42, "model-profile", 17)), messages = listOf(ChatLine(role = "assistant", text = "private result", modelScope = "model-profile", privateRepoIds = listOf(42))))
        val loaded = appJson.decodeFromString<StoredState>(appJson.encodeToString(state))
        assertEquals(17L, loaded.privateAuthorizations.single().accountId)
        assertEquals(listOf(42L), loaded.messages.single().privateRepoIds)
    }
}
