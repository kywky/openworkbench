package dev.openworkbench.android

/** Pure local update: exact selected IDs only, never an implicit all-repositories operation. */
object BatchOrganizePolicy {
    fun apply(
        existing: Map<String, RepoDecoration>, selectedIds: Set<Long>, knownIds: Set<Long>,
        group: String?, note: String?, pinned: Boolean?,
    ): Map<String, RepoDecoration> {
        require(selectedIds.isNotEmpty() && selectedIds.size <= 500 && selectedIds.all { it > 0 && it in knownIds }) { "Select known repositories" }
        require(group != null || note != null || pinned != null) { "No changes selected" }
        group?.let { require(it.length <= 100 && it.none { c -> c.isISOControl() }) }
        note?.let { require(it.length <= 4000) }
        val result = existing.toMutableMap()
        for (id in selectedIds) {
            val key = id.toString(); val before = existing[key] ?: RepoDecoration()
            result[key] = before.copy(group = group?.trim() ?: before.group, note = note ?: before.note, pinned = pinned ?: before.pinned)
        }
        return result.toMap()
    }
}
