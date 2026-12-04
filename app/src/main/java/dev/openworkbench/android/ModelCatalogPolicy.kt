package dev.openworkbench.android

/** Ephemeral UI request. Keys must never enter saved state or diagnostic string output. */
data class ModelCatalogRequest(val channelId: String, val baseUrl: String, val newKey: String? = null) {
    override fun toString(): String = "ModelCatalogRequest(redacted)"
}

data class ModelCatalogUiResult(val ids: List<String> = emptyList(), val incomplete: Boolean = false, val error: String? = null)

internal class ModelCatalogRequestGate {
    private var generation = 0L
    fun begin(): Long { check(generation < Long.MAX_VALUE); return ++generation }
    fun invalidate() { check(generation < Long.MAX_VALUE); generation++ }
    fun accepts(token: Long): Boolean = token > 0 && token == generation
}

internal object ModelCatalogPolicy {
    fun mayReuseSavedKey(request: ModelCatalogRequest, saved: ModelChannel?, credential: ChannelCredential?): Boolean =
        saved != null && saved.id == request.channelId && !credential?.apiKey.isNullOrBlank() &&
            !credential?.profileId.isNullOrBlank() && saved.baseUrl.trim().trimEnd('/') == request.baseUrl.trim().trimEnd('/')

    private fun validId(id: String): Boolean {
        if (id.isBlank() || id.length > 256 || id.any { it.isWhitespace() || it.isISOControl() }) return false
        var index = 0
        while (index < id.length) {
            val c = id[index++]
            if (Character.isHighSurrogate(c)) {
                if (index >= id.length || !Character.isLowSurrogate(id[index++])) return false
            } else if (Character.isLowSurrogate(c)) return false
        }
        return true
    }

    fun importModels(existing: List<ModelPreset>, selected: Set<String>, catalog: List<String>): List<ModelPreset> {
        require(selected.all { it in catalog }) { "选择不属于当前模型列表。" }
        val oldIds = existing.map { it.id.trim() }.toSet()
        val added = catalog.distinct().filter { it in selected && it !in oldIds }
        require(added.all(::validId)) { "模型 ID 无效。" }
        require(existing.size + added.size <= 64) { "单渠道最多配置 64 个模型。" }
        // Catalog metadata does not prove tool/reasoning support; users configure capabilities later.
        return existing + added.map { ModelPreset(it, toolsEnabled = false) }
    }
}
