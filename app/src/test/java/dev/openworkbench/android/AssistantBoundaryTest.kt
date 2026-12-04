package dev.openworkbench.android

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure immutable fixtures: no controller, production data, HTTP client or credential vault. */
class AssistantBoundaryTest {
    private val channel = ModelChannel(
        "fixture-channel", "Fixture channel", "https://boundary.example.invalid/v1",
        listOf(ModelPreset("fixture-model", "Fixture model")),
    )
    private val choice = ModelSelection(channel.id, channel.models.single().id)
    private val credentials = Credentials(
        modelApiKey = "fixture-onlykey-legacy",
        modelProfileId = "fixture-only-profile-legacy",
        channelCredentials = mapOf(channel.id to ChannelCredential("fixture-onlykey-channel", "fixture-only-profile")),
    )

    private fun conversation(id: String, generation: Long = 0) = ConversationRecord(
        id, selection = choice, createdAt = 100L, updatedAt = 100L, generation = generation,
    )

    private fun schemaTwo() = StoredState(
        preferences = AppPreferences(modelBaseUrl = channel.baseUrl),
        channels = listOf(channel),
        conversations = listOf(conversation("fixture-a"), conversation("fixture-b")),
        activeConversationId = "fixture-a", defaultModelSelection = choice,
    )

    private fun schemaOne() = StoredState(
        schemaVersion = 1,
        preferences = AppPreferences(modelBaseUrl = "https://legacy.example.invalid/v1", model = "fixture-model"),
    )

    @Test
    fun legacyWhitespaceModelUsesNormalizedIdInBothChoicesAndProjection() {
        val original = schemaOne().copy(preferences = schemaOne().preferences.copy(model = " \tfixture-model\n "))
        val migrated = AssistantStatePolicy.migrate(original, credentials)
        val normalizedModel = migrated.state.channels.single().models.single()
        val normalizedChoice = ModelSelection("legacy-channel", "fixture-model")

        assertEquals("fixture-model", normalizedModel.id)
        assertEquals(normalizedChoice, migrated.state.conversations.single().selection)
        assertEquals(normalizedChoice, migrated.state.defaultModelSelection)
        assertEquals("fixture-model", migrated.state.preferences.model)
        assertNotNull(AssistantStatePolicy.resolve(migrated.state, normalizedChoice))
        assertEquals("fixture-onlykey-legacy", migrated.credentials.modelApiKey)
        assertEquals(" \tfixture-model\n ", original.preferences.model)
    }

    @Test
    fun invalidPortsCredentialsAndQueryAreRejectedWithoutEchoingUrlOrSecret() {
        val urls = listOf(
            "https://boundary.example.invalid:0/v1",
            "https://boundary.example.invalid:99999/v1",
            "https://fixture-user:fixture-onlykey-url@boundary.example.invalid/v1",
            "https://boundary.example.invalid/v1?api_key=fixture-onlykey-query",
        )
        urls.forEach { url ->
            val input = channel.copy(baseUrl = url)
            val error = assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.validateChannel(input) }
            val message = assertNotNull(error.message)
            assertTrue(message.isNotBlank())
            assertFalse(message.contains(url))
            assertFalse(message.contains("boundary.example.invalid"))
            assertFalse(message.contains("fixture-user"))
            assertFalse(message.contains("fixture-onlykey"))
            assertEquals(url, input.baseUrl)
        }
    }

    @Test
    fun schemaOneRejectsEitherNewDirectoryInsteadOfReplacingIt() {
        val legacy = schemaOne()
        val conflictingStates = listOf(
            legacy.copy(channels = listOf(channel)),
            legacy.copy(conversations = listOf(conversation("fixture-existing"))),
            legacy.copy(channels = listOf(channel), conversations = listOf(conversation("fixture-existing"))),
        )
        conflictingStates.forEach { saved ->
            val channelsBefore = saved.channels.toList()
            val conversationsBefore = saved.conversations.toList()
            val secretsBefore = credentials.channelCredentials.toMap()
            assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, credentials) }
            assertEquals(1, saved.schemaVersion)
            assertEquals(channelsBefore, saved.channels)
            assertEquals(conversationsBefore, saved.conversations)
            assertEquals(secretsBefore, credentials.channelCredentials)
        }
    }

    @Test
    fun schemaOneRejectsLegacyChannelKeyOrProfileConflictWithoutOverwritingSecret() {
        val expected = ChannelCredential(credentials.modelApiKey, credentials.modelProfileId)
        val conflicts = listOf(
            expected.copy(apiKey = "fixture-onlykey-conflicting"),
            expected.copy(profileId = "fixture-only-conflicting-profile"),
        )
        conflicts.forEach { conflict ->
            val saved = schemaOne()
            val secrets = credentials.copy(channelCredentials = credentials.channelCredentials + ("legacy-channel" to conflict))
            val before = secrets.channelCredentials.toMap()
            val error = assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, secrets) }
            assertEquals(before, secrets.channelCredentials)
            assertEquals(conflict, secrets.channelCredentials["legacy-channel"])
            assertEquals(1, saved.schemaVersion)
            assertTrue(saved.channels.isEmpty())
            assertFalse(error.message.orEmpty().contains("fixture-onlykey"))
        }
        // An identical entry is not a conflict; migration may preserve it unchanged.
        val matching = credentials.copy(channelCredentials = credentials.channelCredentials + ("legacy-channel" to expected))
        assertEquals(expected, AssistantStatePolicy.migrate(schemaOne(), matching).credentials.channelCredentials["legacy-channel"])
    }

    @Test
    fun schemaTwoRejectsNoncanonicalChannelNameEndpointAndModelFields() {
        val noncanonical = listOf(
            channel.copy(name = " ${channel.name} "),
            channel.copy(baseUrl = " ${channel.baseUrl} "),
            channel.copy(models = listOf(channel.models.single().copy(id = " fixture-model "))),
            channel.copy(models = listOf(channel.models.single().copy(name = " Fixture model "))),
        )
        noncanonical.forEach { entry ->
            // Individually valid after normalization, but persisted schema 2 must already be canonical.
            assertEquals(channel, AssistantStatePolicy.validateChannel(entry))
            val saved = schemaTwo().copy(channels = listOf(entry))
            val before = saved.channels.toList()
            assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, credentials) }
            assertEquals(before, saved.channels)
            assertEquals(choice, saved.defaultModelSelection)
        }
    }

    @Test
    fun generationOverflowRejectsSwitchForEitherBoundaryConversationWithoutMutation() {
        assertEquals(Long.MAX_VALUE, AssistantStatePolicy.nextGeneration(Long.MAX_VALUE - 1))
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.nextGeneration(Long.MAX_VALUE) }
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.nextGeneration(-1) }
        listOf("fixture-a", "fixture-b").forEach { overflowingId ->
            val saved = schemaTwo().copy(conversations = schemaTwo().conversations.map {
                if (it.id == overflowingId) it.copy(generation = Long.MAX_VALUE) else it
            })
            val before = saved.conversations.toList()
            assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.switchTo(saved, "fixture-b") }
            assertEquals("fixture-a", saved.activeConversationId)
            assertEquals(before, saved.conversations)
        }
    }

    @Test
    fun negativeGenerationIsNeverCurrentEvenIfStoredRecordMatchesIt() {
        val saved = schemaTwo().copy(conversations = listOf(conversation("fixture-a", -1)))
        assertFalse(AssistantStatePolicy.isCurrent(saved, "fixture-a", -1))
        assertFalse(AssistantStatePolicy.isCurrent(saved, "fixture-a", Long.MIN_VALUE))
        assertFalse(AssistantStatePolicy.isCurrent(schemaTwo(), "fixture-a", -1))
        assertTrue(AssistantStatePolicy.isCurrent(schemaTwo(), "fixture-a", 0))
    }

    @Test
    fun firstUserEmojiTitleKeepsWholeUnicodeCodePointsAndLaterUserCannotRename() {
        val saved = schemaTwo()
        // The 32nd code point is supplementary: UTF-16 take(32) would split this emoji.
        val expectedTitle = "题".repeat(31) + "😀"
        val text = "  ${expectedTitle}🚀 后续内容  "
        val withAssistant = AssistantStatePolicy.append(saved, "fixture-a", ChatLine("fixture-intro", "assistant", "Fixture intro"))
        assertEquals("新对话", withAssistant.conversations.first().title)
        val first = AssistantStatePolicy.append(withAssistant, "fixture-a", ChatLine("fixture-user-first", "user", text))
        val title = first.conversations.first().title
        assertEquals(expectedTitle, title)
        assertEquals(32, title.codePointCount(0, title.length))
        assertEquals(0x1F600, title.codePointAt(title.offsetByCodePoints(0, 31)))
        assertFalse(Character.isHighSurrogate(title.last()))
        val later = AssistantStatePolicy.append(first, "fixture-a", ChatLine("fixture-user-later", "user", "另一个标题 🚀"))
        assertEquals(expectedTitle, later.conversations.first().title)
        assertEquals(saved.conversations.last(), later.conversations.last())
        assertEquals(text, later.messages.first { it.id == "fixture-user-first" }.text)
        assertEquals("新对话", saved.conversations.first().title)
    }

    @Test
    fun resolveRejectsDuplicateChannelOrDuplicateModelReferencesRatherThanPickingFirst() {
        val saved = schemaTwo()
        assertEquals(channel to channel.models.single(), AssistantStatePolicy.resolve(saved, choice))
        val duplicateChannel = channel.copy(name = "Other fixture", baseUrl = "https://other.example.invalid/v1")
        assertNull(AssistantStatePolicy.resolve(saved.copy(channels = listOf(channel, duplicateChannel)), choice))
        val duplicateModel = channel.models.single().copy(name = "Other fixture model")
        assertNull(AssistantStatePolicy.resolve(saved.copy(channels = listOf(channel.copy(
            models = listOf(channel.models.single(), duplicateModel),
        ))), choice))
        val differentChannel = duplicateChannel.copy(id = "other-fixture-channel")
        assertEquals(channel to channel.models.single(), AssistantStatePolicy.resolve(
            saved.copy(channels = listOf(channel, differentChannel)), choice,
        ))
        assertNull(AssistantStatePolicy.resolve(saved, null))
    }
}
