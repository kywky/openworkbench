package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class ModelConnectionPolicyTest {
    @Test fun reusingSavedKeyForAnotherServiceNeedsConfirmation() {
        assertTrue(ModelConnectionPolicy.needsKeyReuseConfirmation("https://one.example/v1", "https://two.example/v1", "existing-secret", null))
        assertTrue(ModelConnectionPolicy.needsKeyReuseConfirmation("https://one.example/v1", "https://one.example:8443/v1", "existing-secret", ""))
    }
    @Test fun sameOriginOrExplicitNewKeyDoesNotReuseSecretImplicitly() {
        assertFalse(ModelConnectionPolicy.needsKeyReuseConfirmation("https://ONE.example/v1", "https://one.example:443/v2", "existing-secret", null))
        assertFalse(ModelConnectionPolicy.needsKeyReuseConfirmation("https://one.example/v1", "https://two.example/v1", "existing-secret", "replacement-secret"))
        assertFalse(ModelConnectionPolicy.needsKeyReuseConfirmation("https://one.example/v1", "https://two.example/v1", "", null))
    }
    @Test fun credentialUrlsAndPlainHttpAreNotAccepted() {
        assertFails { ModelConnectionPolicy.needsKeyReuseConfirmation("https://one.example/v1", "http://two.example/v1", "secret", null) }
        assertFails { ModelConnectionPolicy.needsKeyReuseConfirmation("https://one.example/v1", "https://user:key@two.example/v1", "secret", null) }
        assertFails { ModelConnectionPolicy.needsKeyReuseConfirmation("https://one.example/v1", "https://two.example/v1?key=secret", "secret", null) }
    }
}
