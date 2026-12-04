package dev.openworkbench.android

import dev.openworkbench.core.agent.ModelReasoning
import dev.openworkbench.core.github.GithubRepository
import dev.openworkbench.core.github.GithubUser
import dev.openworkbench.core.runtime.RuntimeFileChange
import dev.openworkbench.core.runtime.RuntimeFileOperation
import dev.openworkbench.core.runtime.RuntimeResult
import dev.openworkbench.core.runtime.RuntimeResultStatus
import dev.openworkbench.core.tools.GithubToolOperation
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

/** Pure local fixtures only: no Android controller, HTTP, encrypted store or private vault. */
class AssistantStatePolicyTest {
    // Deliberately fake credentials. Match the app's persistence JSON configuration locally,
    // without referring to appJson (whose containing file also defines Android controller code).
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; explicitNulls = true }
    private val channelA = ModelChannel("channel-a", "Fixture A", "https://a.example.invalid/v1", listOf(
        ModelPreset("shared-model", "Alias A", toolsEnabled = false),
    ))
    private val channelB = ModelChannel("channel-b", "Fixture B", "https://b.example.invalid/v1", listOf(
        ModelPreset("shared-model", "Alias B", toolsEnabled = true),
    ))
    private val selectionA = ModelSelection(channelA.id, "shared-model")
    private val selectionB = ModelSelection(channelB.id, "shared-model")
    private val credentials = Credentials(
        githubToken = "fixture-only-github-token-not-a-credential",
        modelApiKey = "fixture-only-stale-key-not-a-credential",
        modelProfileId = "fixture-only-stale-profile",
        channelCredentials = linkedMapOf(
            channelA.id to ChannelCredential("fixture-only-key-a-not-a-credential", "fixture-profile-a"),
            channelB.id to ChannelCredential("fixture-only-key-b-not-a-credential", "fixture-profile-b"),
        ),
    )

    private fun conversation(id: String, selection: ModelSelection? = null, generation: Long = 0) =
        ConversationRecord(id, selectedRepoId = if (id == "a") 11L else 22L,
            selection = selection, createdAt = 100L, updatedAt = 200L, generation = generation)

    private fun v2() = StoredState(
        channels = listOf(channelA, channelB),
        conversations = listOf(conversation("a", selectionA), conversation("b", selectionB)),
        activeConversationId = "a", defaultModelSelection = selectionB, selectedRepoId = 11L,
        messages = listOf(ChatLine("message-a", "user", "Fixture A", conversationId = "a"),
            ChatLine("message-b", "assistant", "Fixture B", conversationId = "b")),
    )

    private fun legacy(messages: List<ChatLine> = emptyList()) = StoredState(
        schemaVersion = 1,
        preferences = AppPreferences(modelBaseUrl = "https://legacy.example.invalid/v1",
            model = "legacy-fixture-model", toolsEnabled = false),
        messages = messages, selectedRepoId = 73L,
    )

    @Test fun schemaOneMigrationPreservesMessageIdsContentScopesAndOrder() {
        val oldLines = listOf(
            ChatLine("z-first", "user", "Line one\n中", repoId = 73L,
                modelScope = "fixture-scope-old", privateRepoIds = listOf(9L, 3L), privacyAccountId = 8L),
            ChatLine("a-second", "tool", "{\"fixture\":true}", kind = "tool", repoId = 9L,
                toolName = "read_file", payload = buildJsonObject { put("fixture", "payload") },
                pendingId = "fixture-pending", status = "interrupted", modelScope = "fixture-other-scope",
                privateRepoIds = listOf(3L, 9L), historyEligible = false),
        )
        val migrated = AssistantStatePolicy.migrate(legacy(oldLines), credentials).state
        val id = migrated.conversations.single().id
        assertEquals(2, migrated.schemaVersion)
        assertEquals(oldLines.map { it.copy(conversationId = id, historyEligible = false) }, migrated.messages)
        assertEquals(listOf("z-first", "a-second"), migrated.messages.map { it.id })
        assertEquals(73L, migrated.conversations.single().selectedRepoId)
        assertEquals(id, migrated.activeConversationId)
        assertEquals("历史对话", migrated.conversations.single().title)
    }

    @Test fun schemaOneMigrationMakesAllLegacyHistoryIneligibleAndClearsOldGrants() {
        val old = legacy(listOf(ChatLine("old", "assistant", "Fixture history", historyEligible = true))).copy(
            privateAuthorizations = listOf(PrivateAuthorization(73L, "fixture-old-scope", 8L)),
        )
        val migrated = AssistantStatePolicy.migrate(old, credentials).state
        assertTrue(migrated.messages.all { !it.historyEligible })
        assertTrue(migrated.privateAuthorizations.isEmpty())
        // The reducer is immutable: upgrading a copy cannot mutate the old record or grants.
        assertTrue(old.messages.single().historyEligible)
        assertEquals(1, old.privateAuthorizations.size)
    }

    @Test fun schemaOneEmptyProfileRemainsUnboundRatherThanBorrowingAnotherProfile() {
        val oldCredentials = credentials.copy(modelApiKey = "fixture-only-legacy-key-not-a-credential", modelProfileId = "")
        val result = AssistantStatePolicy.migrate(legacy(), oldCredentials)
        val legacySecret = result.credentials.channelCredentials.getValue("legacy-channel")
        assertEquals(oldCredentials.modelApiKey, legacySecret.apiKey)
        assertEquals("", legacySecret.profileId)
        assertEquals("", result.credentials.modelProfileId)
        assertEquals(oldCredentials.githubToken, result.credentials.githubToken)
        assertEquals(credentials.channelCredentials.getValue(channelA.id), result.credentials.channelCredentials[channelA.id])
        assertFalse(result.state.channels.single().models.single().toolsEnabled)
    }

    @Test fun schemaOneWithoutConfiguredModelDoesNotInventSelectionOrBindCredential() {
        val result = AssistantStatePolicy.migrate(legacy().copy(preferences = legacy().preferences.copy(model = "")), credentials)
        assertTrue(result.state.channels.single().models.isEmpty())
        assertNull(result.state.conversations.single().selection)
        assertNull(result.state.defaultModelSelection)
        assertEquals("新对话", result.state.conversations.single().title)
        assertEquals("", result.credentials.modelApiKey)
        assertEquals("", result.credentials.modelProfileId)
    }

    @Test fun schemaTwoMigrationIsIdempotentIncludingProjectedCredentialAliases() {
        val saved = v2().copy(privateAuthorizations = listOf(PrivateAuthorization(11L, "fixture-v2-scope", 88L)))
        val first = AssistantStatePolicy.migrate(saved, credentials)
        val second = AssistantStatePolicy.migrate(first.state, first.credentials)
        assertEquals(saved.messages, first.state.messages)
        assertEquals(saved.privateAuthorizations, first.state.privateAuthorizations)
        assertEquals(first, second)
        assertEquals(json.encodeToString(first.state), json.encodeToString(second.state))
        assertEquals(json.encodeToString(first.credentials), json.encodeToString(second.credentials))
    }

    @Test fun futureSchemaIsRejectedWithoutAlteringInput() {
        val saved = v2().copy(schemaVersion = 3)
        val before = json.encodeToString(saved)
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, credentials) }
        assertEquals(before, json.encodeToString(saved))
    }

    @Test fun duplicateChannelIdsAreRejectedEvenWithDifferentNamesAndEndpoints() {
        val saved = v2().copy(channels = listOf(channelA, channelB.copy(id = channelA.id)))
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, credentials) }
    }

    @Test fun duplicateConversationIdsAreRejected() {
        val saved = v2().copy(conversations = listOf(conversation("a", selectionA), conversation("a", selectionB)))
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, credentials) }
    }

    @Test fun duplicateMessageIdsAreRejectedAcrossDifferentConversations() {
        val saved = v2().copy(messages = listOf(
            ChatLine("duplicate", "user", "A", conversationId = "a"),
            ChatLine("duplicate", "assistant", "B", conversationId = "b"),
        ))
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, credentials) }
    }

    @Test fun everyMessageMustBelongToAnExistingConversation() {
        for (invalidOwner in listOf("", "deleted-conversation")) {
            val saved = v2().copy(messages = v2().messages + ChatLine("orphan", "tool", conversationId = invalidOwner))
            assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.migrate(saved, credentials) }
        }
        assertEquals(v2().messages, AssistantStatePolicy.migrate(v2(), credentials).state.messages)
    }

    @Test fun missingConversationIndexCannotSilentlyDiscardSavedMessages() {
        assertFailsWith<IllegalArgumentException> {
            AssistantStatePolicy.migrate(v2().copy(conversations = emptyList()), credentials)
        }
        val empty = AssistantStatePolicy.migrate(StoredState(), Credentials()).state
        assertEquals(empty.conversations.single().id, empty.activeConversationId)
        assertTrue(empty.messages.isEmpty())
    }

    @Test fun newlyConfiguredChannelWithoutKeyCannotBorrowOtherChannelsOrLegacyKey() {
        val newChannel = channelB.copy(id = "new-channel")
        val state = v2().copy(channels = v2().channels + newChannel,
            conversations = listOf(conversation("a", ModelSelection(newChannel.id, "shared-model")), conversation("b", selectionB)))
        val result = AssistantStatePolicy.project(state, credentials)
        assertEquals(newChannel.baseUrl, result.state.preferences.modelBaseUrl)
        assertEquals("shared-model", result.state.preferences.model)
        assertEquals("", result.credentials.modelApiKey)
        assertEquals("", result.credentials.modelProfileId)
        assertEquals(credentials.channelCredentials, result.credentials.channelCredentials)
    }

    @Test fun sameModelIdInDifferentChannelsResolvesDifferentKeysAndCorrectAliases() {
        val state = v2()
        assertEquals(channelA to channelA.models.single(), AssistantStatePolicy.resolve(state, selectionA))
        assertEquals(channelB to channelB.models.single(), AssistantStatePolicy.resolve(state, selectionB))
        assertEquals("Alias A", AssistantStatePolicy.resolve(state, selectionA)?.second?.name)
        assertEquals("Alias B", AssistantStatePolicy.resolve(state, selectionB)?.second?.name)
        for ((id, channel) in listOf("a" to channelA, "b" to channelB)) {
            val projected = AssistantStatePolicy.project(AssistantStatePolicy.switchTo(state, id), credentials)
            val secret = credentials.channelCredentials.getValue(channel.id)
            assertEquals(secret.apiKey, projected.credentials.modelApiKey)
            assertEquals(secret.profileId, projected.credentials.modelProfileId)
            assertEquals(channel.baseUrl, projected.state.preferences.modelBaseUrl)
            assertEquals("shared-model", projected.state.preferences.model) // alias never becomes the wire model ID
            assertEquals(channel.models.single().toolsEnabled, projected.state.preferences.toolsEnabled)
        }
    }

    @Test fun unresolvedCurrentModelClearsCredentialAliasesInsteadOfUsingDefault() {
        for (selection in listOf(null, ModelSelection("missing-channel", "shared-model"), ModelSelection(channelA.id, "missing-model"))) {
            val state = v2().copy(conversations = listOf(conversation("a", selection), conversation("b", selectionB)))
            val projected = AssistantStatePolicy.project(state, credentials)
            assertNull(AssistantStatePolicy.resolve(state, selection))
            assertEquals("", projected.state.preferences.model)
            assertEquals("", projected.credentials.modelApiKey)
            assertEquals("", projected.credentials.modelProfileId)
        }
    }

    @Test fun currentSelectionAndNewConversationDefaultHaveIndependentScopes() {
        val original = v2() // current=A; new-conversation default=B
        val changedDefault = original.copy(defaultModelSelection = selectionA)
        assertEquals(original.conversations, changedDefault.conversations)
        assertEquals(AssistantStatePolicy.project(original, credentials).credentials,
            AssistantStatePolicy.project(changedDefault, credentials).credentials)
        val changedCurrent = original.copy(conversations = original.conversations.map {
            if (it.id == "a") it.copy(selection = selectionB) else it
        })
        assertEquals(original.defaultModelSelection, changedCurrent.defaultModelSelection)
        assertEquals(original.conversations.first { it.id == "b" }, changedCurrent.conversations.first { it.id == "b" })
        assertEquals(credentials.channelCredentials.getValue(channelB.id).apiKey,
            AssistantStatePolicy.project(changedCurrent, credentials).credentials.modelApiKey)
        // Model the explicit default snapshot used for a newly created record, not a controller call.
        val newRecord = conversation("new", original.defaultModelSelection)
        val withNew = original.copy(conversations = original.conversations + newRecord)
        assertEquals(selectionB, withNew.conversations.last().selection)
        assertEquals(selectionA, withNew.conversations.first().selection)
        assertEquals(original.activeConversationId, withNew.activeConversationId)
    }

    @Test fun invalidReasoningFallsBackToPlatformDefaultWithoutChangingModelIdentity() {
        val effort = ModelPreset("shared-model", reasoningMode = ReasoningMode.EFFORT, efforts = listOf("low", "high"))
        val state = v2().copy(channels = listOf(channelA.copy(models = listOf(effort)), channelB))
        for (invalid in listOf("medium", "HIGH", "auto", " high", "{\"temperature\":0}")) {
            val normalized = AssistantStatePolicy.normalizeSelection(state, selectionA.copy(reasoning = invalid))
            assertEquals(selectionA, normalized)
            assertNull(AssistantStatePolicy.reasoning(effort, normalized.reasoning))
        }
        val valid = selectionA.copy(reasoning = "high")
        assertEquals(valid, AssistantStatePolicy.normalizeSelection(state, valid))
        assertFailsWith<IllegalArgumentException> {
            AssistantStatePolicy.normalizeSelection(state, ModelSelection("deleted", "shared-model", "high"))
        }
    }

    @Test fun noneModeOmitsReasoningEvenWhenModelNameSuggestsThinking() {
        val model = ModelPreset("fixture-reasoner-thinking", reasoningMode = ReasoningMode.NONE)
        assertNull(AssistantStatePolicy.reasoning(model, ""))
        for (invalid in listOf("none", "high", "enabled", "disabled")) {
            assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.reasoning(model, invalid) }
        }
        val state = v2().copy(channels = listOf(channelA.copy(models = listOf(model)), channelB))
        assertEquals("", AssistantStatePolicy.normalizeSelection(state,
            ModelSelection(channelA.id, model.id, "enabled")).reasoning)
    }

    @Test fun effortModeRequiresBothGlobalAndModelSpecificWhitelist() {
        val restricted = ModelPreset("fixture-effort", reasoningMode = ReasoningMode.EFFORT, efforts = listOf("low", "high"))
        assertNull(AssistantStatePolicy.reasoning(restricted, ""))
        assertEquals(ModelReasoning.Effort("low"), AssistantStatePolicy.reasoning(restricted, "low"))
        assertEquals(ModelReasoning.Effort("high"), AssistantStatePolicy.reasoning(restricted, "high"))
        for (invalid in listOf("none", "minimal", "medium", "xhigh", "HIGH", "max")) {
            assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.reasoning(restricted, invalid) }
        }
        val globallyInvalid = restricted.copy(efforts = listOf("max"))
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.reasoning(globallyInvalid, "max") }
        assertFailsWith<IllegalArgumentException> {
            AssistantStatePolicy.validateChannel(channelA.copy(models = listOf(globallyInvalid)))
        }
        assertFailsWith<IllegalArgumentException> {
            AssistantStatePolicy.validateChannel(channelA.copy(models = listOf(restricted.copy(efforts = emptyList()))))
        }
    }

    @Test fun thinkingModeMapsOnlyEnabledAndDisabledToCoreInterface() {
        val model = ModelPreset("fixture-thinking", reasoningMode = ReasoningMode.THINKING)
        assertNull(AssistantStatePolicy.reasoning(model, ""))
        assertEquals(ModelReasoning.Thinking(true), AssistantStatePolicy.reasoning(model, "enabled"))
        assertEquals(ModelReasoning.Thinking(false), AssistantStatePolicy.reasoning(model, "disabled"))
        for (invalid in listOf("true", "false", "ENABLED", "high", " disabled")) {
            assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.reasoning(model, invalid) }
        }
    }

    @Test fun switchAToBToAInvalidatesOldGenerationEvenAfterReturningToA() {
        val initial = v2().copy(conversations = listOf(conversation("a", selectionA, 7), conversation("b", selectionB, 4)))
        assertTrue(AssistantStatePolicy.isCurrent(initial, "a", 7))
        val switchedB = AssistantStatePolicy.switchTo(initial, "b")
        assertEquals(22L, switchedB.selectedRepoId)
        assertFalse(AssistantStatePolicy.isCurrent(switchedB, "a", 7))
        assertTrue(AssistantStatePolicy.isCurrent(switchedB, "b", 5))
        val returnedA = AssistantStatePolicy.switchTo(switchedB, "a")
        assertEquals(11L, returnedA.selectedRepoId)
        assertFalse(AssistantStatePolicy.isCurrent(returnedA, "a", 7))
        assertFalse(AssistantStatePolicy.isCurrent(returnedA, "b", 5))
        assertTrue(AssistantStatePolicy.isCurrent(returnedA, "a", 9))
        assertEquals(initial.messages, returnedA.messages)
    }

    @Test fun switchingToAlreadyActiveConversationDoesNotAdvanceGeneration() {
        val initial = v2()
        assertEquals(initial, AssistantStatePolicy.switchTo(initial, "a"))
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.switchTo(initial, "deleted") }
    }

    @Test fun appendRejectsCrossConversationOwner() {
        val initial = v2()
        assertFailsWith<IllegalArgumentException> {
            AssistantStatePolicy.append(initial, "a", ChatLine("new", "assistant", "Fixture", conversationId = "b"))
        }
        assertEquals(2, initial.messages.size)
    }

    @Test fun appendRejectsDeletedTargetAndDuplicateId() {
        val initial = v2()
        assertFailsWith<IllegalArgumentException> {
            AssistantStatePolicy.append(initial.copy(conversations = listOf(conversation("a", selectionA))),
                "b", ChatLine("new", "assistant", "Late fixture", conversationId = "b"))
        }
        assertFailsWith<IllegalArgumentException> {
            AssistantStatePolicy.append(initial, "a", ChatLine("message-b", "user", "Duplicate fixture"))
        }
    }

    @Test fun appendAssignsUnboundMessageAndOnlyUpdatesTargetConversation() {
        // This checks first-user auto-title; the default v2 fixture already has a user in A.
        val initial = v2().copy(messages = v2().messages.filterNot { it.conversationId == "a" })
        val line = ChatLine("new", "user", "  Fixture\nquestion\rnext  ", modelScope = "fixture-scope",
            privateRepoIds = listOf(3L), historyEligible = false)
        val appended = AssistantStatePolicy.append(initial, "a", line)
        assertEquals(initial.messages + line.copy(conversationId = "a"), appended.messages)
        assertEquals("Fixture question next", appended.conversations.first().title)
        assertEquals(initial.conversations.last(), appended.conversations.last())
        assertEquals(initial.defaultModelSelection, appended.defaultModelSelection)
        assertEquals(initial.messages.size + 1, appended.messages.size)
    }

    @Test fun conversationMessagesAreTransientAndCanonicalStoreIsSerializedOnlyOnce() {
        val initial = v2()
        val views = AssistantStatePolicy.conversations(initial)
        assertEquals(initial.messages.filter { it.conversationId == "a" }, views.first().messages)
        assertEquals(initial.messages.filter { it.conversationId == "b" }, views.last().messages)
        assertTrue(initial.conversations.all { it.messages.isEmpty() })
        val recordJson = json.parseToJsonElement(json.encodeToString(views.first())).jsonObject
        assertFalse(recordJson.containsKey("messages"))
        val persisted = json.parseToJsonElement(json.encodeToString(initial.copy(conversations = views))).jsonObject
        assertEquals(2, persisted.getValue("messages").jsonArray.size)
        assertTrue(persisted.getValue("conversations").jsonArray.all { !it.jsonObject.containsKey("messages") })
        val roundTrip = json.decodeFromString<StoredState>(persisted.toString())
        assertEquals(initial.messages, roundTrip.messages)
        assertTrue(roundTrip.conversations.all { it.messages.isEmpty() })
    }

    @Test fun appCompatibleJsonIgnoresUnknownFieldsAndKeepsDefaults() {
        val encoded = json.parseToJsonElement(json.encodeToString(v2())).jsonObject
        assertEquals(JsonPrimitive(2), encoded["schemaVersion"])
        assertEquals(JsonPrimitive(true), encoded.getValue("messages").jsonArray.first().jsonObject["historyEligible"])
        val augmented = JsonObject(encoded + ("fixtureUnknownField" to JsonPrimitive("ignored")))
        assertEquals(v2(), json.decodeFromString<StoredState>(augmented.toString()))
    }

    @Test fun migrationPreservesIndependentTasksDraftsOperationsAndOtherSavedFields() {
        val payload = buildJsonObject { put("repository", "fixture-owner/fixture-repo"); put("revision", "fixture-revision") }
        val tasks = listOf(
            TaskRecord("task-unbound", "Fixture title", "fixture-resource", "unknown", "verify", "Fixture detail",
                remoteWriteInFlight = true, resultUrl = "https://result.example.invalid/task", exitCode = 17,
                testsRan = true, createdAt = 111L, accountId = 88L, operationName = "fixture-operation", verification = payload),
            TaskRecord("task-bound", "Bound fixture", createdAt = 112L, conversationId = "existing-task-origin"),
        )
        val pending = listOf(
            PendingActionRecord("pending-unbound", "fixture_tool", payload, "Fixture summary", "write", "fixture-resource",
                "fixture-payload-hash", "fixture-model-scope", "accepted"),
            PendingActionRecord("pending-bound", "fixture_other", payload, "Other fixture", "read", "other-resource",
                "fixture-other-hash", "fixture-other-scope", "unknown", "existing-pending-origin"),
        )
        val drafts = listOf(DraftBundle("draft-fixture", 73L, "fixture-owner/fixture-repo", "fixture-branch", "main",
            "a".repeat(40), true, "Fixture draft", listOf(DraftChange("fixture.txt", "before", "after", "b".repeat(40))),
            createdAt = 113L, state = "unknown", commitSha = "c".repeat(40),
            pullRequestUrl = "https://result.example.invalid/pull/1", lastError = "Fixture draft error"))
        val operations = listOf(GithubToolOperation("operation-fixture", "fixture_write", "fixture-resource", 88L,
            "fixture-run", "fixture-model-scope", "unknown", true, payload, 114L,
            sha = "d".repeat(40), url = "https://result.example.invalid/operation", httpStatus = 202, lastError = "Fixture error"))
        val runtimeResults = listOf(RuntimeResult("runtime-fixture", RuntimeResultStatus.CODE_ERROR,
            stdout = "Fixture stdout", stderr = "Fixture stderr", result = "Fixture result",
            changedFiles = listOf(RuntimeFileChange("fixture.txt", RuntimeFileOperation.WRITE, "Fixture content")),
            message = "Fixture runtime message", untrusted = true))
        val saved = legacy().copy(
            tasks = tasks, pendingActions = pending, drafts = drafts, operations = operations, runtimeResults = runtimeResults,
            accountId = 88L, decorations = mapOf("73" to RepoDecoration("fixture-group", "Fixture note", true, true)),
            cachedRepositories = listOf(CachedRepository(GithubRepository(73L, "fixture-repo", "fixture-owner/fixture-repo",
                GithubUser("fixture-owner", 88L), isPrivate = true, topics = listOf("kotlin")), "Fixture reason", 115L)),
            preferences = legacy().preferences.copy(githubOauthClientId = "fixture-client-id", interests = listOf("fixture-topic"),
                continueInBackground = false, maxParallelReads = 2, maxParallelBuilds = 4, dynamicColor = true),
        )
        val migrated = AssistantStatePolicy.migrate(saved, credentials).state
        val owner = migrated.conversations.single().id
        assertEquals(tasks.map { it.copy(conversationId = it.conversationId ?: owner) }, migrated.tasks)
        assertEquals(pending.map { it.copy(conversationId = it.conversationId ?: owner) }, migrated.pendingActions)
        assertEquals(saved.drafts, migrated.drafts)
        assertEquals(saved.operations, migrated.operations)
        assertEquals(saved.runtimeResults, migrated.runtimeResults)
        assertEquals(saved.decorations, migrated.decorations)
        assertEquals(saved.cachedRepositories, migrated.cachedRepositories)
        assertEquals(saved.accountId, migrated.accountId)
        assertEquals(saved.selectedRepoId, migrated.selectedRepoId)
        assertEquals(saved.preferences, migrated.preferences)
        // Full object equality above covers every field, including reconciliation data and content.
        assertEquals(migrated, json.decodeFromString<StoredState>(json.encodeToString(migrated)))
    }
}
