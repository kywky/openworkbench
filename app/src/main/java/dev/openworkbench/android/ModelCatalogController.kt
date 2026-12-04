package dev.openworkbench.android

import dev.openworkbench.core.agent.OpenAiModelCatalogClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Invoked only by the editor's explicit fetch button; never on typing, opening or saving. */
suspend fun WorkbenchController.fetchModelCatalog(request: ModelCatalogRequest): ModelCatalogUiResult {
    if (!state.value.ready) return ModelCatalogUiResult(error = "本机配置尚未读取完成。")
    val capturedEpoch = securityEpoch
    val savedChannel = state.value.stored.channels.firstOrNull { it.id == request.channelId }
    val savedCredential = credentials.channelCredentials[request.channelId]
    val supplied = request.newKey?.trim()?.takeIf(String::isNotBlank)
    val key = supplied ?: if (ModelCatalogPolicy.mayReuseSavedKey(request, savedChannel, savedCredential))
        savedCredential?.apiKey else null
    if (key.isNullOrBlank()) return ModelCatalogUiResult(error = if (savedChannel == null)
        "请先在此渠道输入 Key 再拉取；不会借用其他渠道的密钥。" else
        "无法把旧密钥用于当前地址。请输入本地址适用的新 Key，或先保存地址并明确批准复用；旧版未绑定的 Key 需重新填写。")
    val secrets = (configuredCredentialValues() + key).filter(String::isNotBlank).distinct()
    fun stillCurrent(): Boolean = securityEpoch == capturedEpoch && (supplied != null ||
        (state.value.stored.channels.firstOrNull { it.id == request.channelId } == savedChannel &&
            credentials.channelCredentials[request.channelId] == savedCredential))
    return try {
        val base = AssistantStatePolicy.validateChannel(ModelChannel(request.channelId, "目录请求", request.baseUrl)).baseUrl
        currentCoroutineContext().ensureActive()
        val snapshot = withContext(Dispatchers.IO) {
            if (!stillCurrent()) throw UserFacingException("渠道配置已变化，请重新拉取；未复用旧配置。")
            OpenAiModelCatalogClient(base, key).listModels()
        }
        currentCoroutineContext().ensureActive()
        if (!stillCurrent()) ModelCatalogUiResult(error = "拉取期间配置已变化，已丢弃旧列表。")
        else if (snapshot.ids.any { CredentialTextPolicy.contains(it, secrets) })
            ModelCatalogUiResult(error = "返回列表包含本机已知凭据，已隐藏；可手动输入模型 ID。")
        else ModelCatalogUiResult(snapshot.ids, snapshot.incomplete)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) {
        val safe = CredentialTextPolicy.redact(AssistantFailurePresentation.exception(error, secrets), secrets)
        ModelCatalogUiResult(error = "$safe\n该服务可能不提供兼容的 /models 列表；原有模型保留，可继续手填 ID。")
    }
}
