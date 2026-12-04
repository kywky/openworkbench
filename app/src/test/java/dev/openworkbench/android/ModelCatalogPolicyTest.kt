package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class ModelCatalogPolicyTest {
    private val channel = ModelChannel("a", "Fixture", "https://fixture.invalid/v1")
    private val secret = ChannelCredential("fixture-only-key", "fixture-profile")

    @Test fun savedKeyRequiresExactChannelAddressAndBoundProfile() {
        val request = ModelCatalogRequest("a", channel.baseUrl)
        assertTrue(ModelCatalogPolicy.mayReuseSavedKey(request, channel, secret))
        assertTrue(ModelCatalogPolicy.mayReuseSavedKey(request.copy(baseUrl = channel.baseUrl + "/"), channel, secret))
        assertFalse(ModelCatalogPolicy.mayReuseSavedKey(request.copy(channelId = "b"), channel, secret))
        assertFalse(ModelCatalogPolicy.mayReuseSavedKey(request.copy(baseUrl = "https://other.invalid/v1"), channel, secret))
        assertFalse(ModelCatalogPolicy.mayReuseSavedKey(request.copy(baseUrl = "https://fixture.invalid/other"), channel, secret))
        assertFalse(ModelCatalogPolicy.mayReuseSavedKey(request, null, secret))
        assertFalse(ModelCatalogPolicy.mayReuseSavedKey(request, channel, secret.copy(profileId = "")))
        assertFalse(ModelCatalogPolicy.mayReuseSavedKey(request, channel, secret.copy(apiKey = "")))
    }

    @Test fun requestStringNeverEchoesTemporaryKeyOrPrivateEndpoint() {
        val request = ModelCatalogRequest("a", "https://private.invalid/v1", "fixture-only-key")
        assertFalse(request.toString().contains("private.invalid"))
        assertFalse(request.toString().contains("fixture-only-key"))
    }

    @Test fun importKeepsExistingNamesAndCapabilitiesAndUsesOnlySelectedCatalogIds() {
        val existing = listOf(ModelPreset("manual", "My alias", toolsEnabled = true, reasoningMode = ReasoningMode.EFFORT, efforts = listOf("high")))
        val result = ModelCatalogPolicy.importModels(existing, setOf("auto-b", "manual"), listOf("auto-a", "manual", "auto-b"))
        assertEquals(existing.single(), result.first())
        assertEquals(listOf("manual", "auto-b"), result.map { it.id })
        assertFalse(result.last().toolsEnabled); assertEquals(ReasoningMode.NONE, result.last().reasoningMode)
        assertEquals(existing, ModelCatalogPolicy.importModels(existing, emptySet(), listOf("auto-a")))
    }

    @Test fun forgedSelectionAndChannelOverflowAreRejectedWithoutChangingDraft() {
        val existing = (1..64).map { ModelPreset("model-$it") }
        assertFailsWith<IllegalArgumentException> { ModelCatalogPolicy.importModels(existing, setOf("extra"), listOf("extra")) }
        assertFailsWith<IllegalArgumentException> { ModelCatalogPolicy.importModels(emptyList(), setOf("forged"), listOf("real")) }
        assertFailsWith<IllegalArgumentException> { ModelCatalogPolicy.importModels(emptyList(), setOf("bad id"), listOf("bad id")) }
        assertFailsWith<IllegalArgumentException> { ModelCatalogPolicy.importModels(emptyList(), setOf("\uD800"), listOf("\uD800")) }
        assertEquals(existing, ModelCatalogPolicy.importModels(existing, setOf("model-1"), listOf("model-1")))
    }

    @Test fun lateRequestCannotBecomeCurrentAfterEditNewFetchOrDispose() {
        val gate = ModelCatalogRequestGate()
        val old = gate.begin(); assertTrue(gate.accepts(old))
        gate.invalidate(); assertFalse(gate.accepts(old))
        val current = gate.begin(); assertTrue(gate.accepts(current)); assertFalse(gate.accepts(old))
        gate.invalidate(); assertFalse(gate.accepts(current)); assertFalse(gate.accepts(0))
    }

    @Test fun importsFollowServerOrderDeduplicateAndRespectTrimmedManualIds() {
        val original = listOf(ModelPreset(" manual ", "Existing draft"))
        val result = ModelCatalogPolicy.importModels(original, setOf("manual", "b", "a"), listOf("b", "manual", "b", "a"))
        assertEquals(listOf(" manual ", "b", "a"), result.map { it.id })
        assertEquals(original.first(), result.first())
    }
}
