package dev.openworkbench.android

import java.util.concurrent.ConcurrentHashMap

/** One model continuation (including pending consent) per conversation. Native runs are separate. */
internal class ConversationRunGate {
    private val owners = ConcurrentHashMap<String, String>()

    fun reserve(conversationId: String, runId: String): Boolean {
        require(conversationId.isNotBlank() && runId.isNotBlank())
        return owners.putIfAbsent(conversationId, runId) == null
    }

    fun owns(conversationId: String, runId: String): Boolean = owners[conversationId] == runId
    fun isBusy(conversationId: String): Boolean = owners.containsKey(conversationId)
    fun release(conversationId: String, runId: String): Boolean = owners.remove(conversationId, runId)
    fun invalidate(): Set<String> = owners.values.toSet().also { owners.clear() }

    companion object {
        /** Canonical text only; unknown legacy provenance and orphan tool protocol are never replayed. */
        fun safeHistoryLines(saved: StoredState, conversationId: String, modelScope: String, accountId: Long?): List<ChatLine> =
            saved.messages.filter { line ->
                line.conversationId == conversationId && line.kind == "text" && line.status == "complete" &&
                    line.historyEligible && line.modelScope == modelScope && line.role in setOf("user", "assistant") &&
                    (line.privateRepoIds.isEmpty() || (accountId != null && accountId > 0 && line.privacyAccountId == accountId &&
                        line.privateRepoIds.all { repoId -> saved.privateAuthorizations.any {
                            it.repoId == repoId && it.accountId == accountId && it.modelScope == modelScope
                        } }))
            }
    }
}
