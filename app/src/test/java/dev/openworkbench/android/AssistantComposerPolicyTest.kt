package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class AssistantComposerPolicyTest {
    @Test fun emptyDraftReceivesExactPromptWithoutSubmissionOrExtraWhitespace() {
        assertEquals("Fixture prompt", AssistantComposerPolicy.addPrompt("", "Fixture prompt"))
        assertEquals("Fixture prompt", AssistantComposerPolicy.addPrompt("  \n", "Fixture prompt"))
    }

    @Test fun existingDraftIncludingWhitespaceAndUnicodeIsPreservedBeforePrompt() {
        val draft = "我的问题 😀\n保留这个结尾  "
        assertEquals(draft + "\n\nFixture prompt", AssistantComposerPolicy.addPrompt(draft, "Fixture prompt"))
        assertEquals(draft, AssistantComposerPolicy.addPrompt(draft, "  "))
    }

    @Test fun composerStartsLargerAndKeepsBoundedGrowth() {
        assertEquals(3, AssistantComposerPolicy.MIN_LINES)
        assertEquals(8, AssistantComposerPolicy.MAX_LINES)
        assertTrue(AssistantComposerPolicy.MAX_LINES > AssistantComposerPolicy.MIN_LINES)
    }
}
