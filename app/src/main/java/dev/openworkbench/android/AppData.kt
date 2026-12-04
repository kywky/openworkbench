package dev.openworkbench.android

import dev.openworkbench.core.github.GithubRepository
import dev.openworkbench.core.tools.GithubToolOperation
import dev.openworkbench.core.runtime.RuntimeResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.util.UUID

@Serializable
data class AppPreferences(
    val modelBaseUrl: String = "https://api.openai.com/v1",
    val model: String = "",
    val githubOauthClientId: String = "",
    val interests: List<String> = listOf("android", "kotlin", "python", "typescript"),
    val continueInBackground: Boolean = true,
    val maxParallelReads: Int = 3,
    val maxParallelBuilds: Int = 1,
    val toolsEnabled: Boolean = true,
    /** Optional Material You tint; existing saved preferences are preserved on upgrade. */
    val dynamicColor: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
)

@Serializable
data class Credentials(val githubToken: String = "", val modelApiKey: String = "", val modelProfileId: String = "", val channelCredentials: Map<String, ChannelCredential> = emptyMap()) {
    override fun toString(): String = "Credentials(redacted)"
}

@Serializable
data class RepoDecoration(val group: String = "", val note: String = "", val pinned: Boolean = false, val dismissed: Boolean = false)

@Serializable
data class CachedRepository(val repository: GithubRepository, val reason: String = "", val fetchedAt: Long = System.currentTimeMillis())

@Serializable
data class ChatLine(
    val id: String = UUID.randomUUID().toString(),
    val role: String,
    val text: String = "",
    val kind: String = "text",
    val repoId: Long? = null,
    val toolName: String? = null,
    val payload: JsonObject? = null,
    val pendingId: String? = null,
    val status: String = "complete",
    val modelScope: String = "",
    val privateRepoIds: List<Long> = emptyList(),
    val conversationId: String = "",
    val historyEligible: Boolean = true,
    val privacyAccountId: Long? = null,
)

@Serializable
data class PrivateAuthorization(val repoId: Long, val modelScope: String, val accountId: Long = 0)

@Serializable
data class DraftChange(val path: String, val before: String? = null, val after: String? = null, val beforeSha: String? = null)

@Serializable
data class DraftBundle(
    val id: String = UUID.randomUUID().toString(),
    val repoId: Long,
    val repository: String,
    val branch: String,
    val baseBranch: String,
    val baseSha: String,
    val createBranch: Boolean,
    val title: String,
    val changes: List<DraftChange>,
    val createdAt: Long = System.currentTimeMillis(),
    val state: String = "local",
    val commitSha: String? = null,
    val pullRequestUrl: String? = null,
    val lastError: String? = null,
)

@Serializable
data class TaskRecord(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val resource: String = "",
    val status: String = "queued",
    val stage: String = "",
    val detail: String = "",
    val remoteWriteInFlight: Boolean = false,
    val resultUrl: String? = null,
    val exitCode: Int? = null,
    val testsRan: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val accountId: Long? = null,
    val operationName: String = "",
    val verification: JsonObject? = null,
    val conversationId: String? = null,
)

@Serializable
data class PendingActionRecord(
    val id: String,
    val toolName: String,
    val arguments: JsonObject,
    val summary: String,
    val kind: String,
    val resource: String,
    val payloadHash: String,
    val modelScope: String = "",
    val status: String = "pending",
    val conversationId: String? = null,
)

@Serializable
data class StoredState(
    val schemaVersion: Int = 2,
    val preferences: AppPreferences = AppPreferences(),
    val decorations: Map<String, RepoDecoration> = emptyMap(),
    val cachedRepositories: List<CachedRepository> = emptyList(),
    val messages: List<ChatLine> = emptyList(),
    val privateAuthorizations: List<PrivateAuthorization> = emptyList(),
    val drafts: List<DraftBundle> = emptyList(),
    val tasks: List<TaskRecord> = emptyList(),
    val pendingActions: List<PendingActionRecord> = emptyList(),
    val selectedRepoId: Long? = null,
    val accountId: Long? = null,
    val operations: List<GithubToolOperation> = emptyList(),
    val runtimeResults: List<RuntimeResult> = emptyList(),
    val channels: List<ModelChannel> = emptyList(),
    val conversations: List<ConversationRecord> = emptyList(),
    val activeConversationId: String = "",
    val defaultModelSelection: ModelSelection? = null,
)
