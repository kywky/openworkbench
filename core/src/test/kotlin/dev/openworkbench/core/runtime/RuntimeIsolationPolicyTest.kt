package dev.openworkbench.core.runtime

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RuntimeIsolationPolicyTest {
    @Test fun api26To29AreAlwaysDeniedEvenIfAProviderClaimsMultiprocess() {
        for (api in 26..29) {
            assertFalse(RuntimeIsolationPolicy.mayDispatch(api, true, true, true, true))
            assertFalse(RuntimeIsolationPolicy.mayDispatch(api, true, null, true, true))
        }
    }

    @Test fun absentDeprecatedBitRequiresRealRendererAndCompletedTrustedPage() {
        assertTrue(RuntimeIsolationPolicy.mayDispatch(30, true, null, true, true))
        assertTrue(RuntimeIsolationPolicy.mayDispatch(35, true, null, true, true))
        assertFalse(RuntimeIsolationPolicy.mayDispatch(35, true, null, true, false))
        assertFalse(RuntimeIsolationPolicy.mayDispatch(35, true, null, false, true))
        assertFalse(RuntimeIsolationPolicy.mayDispatch(35, false, null, true, true))
    }

    @Test fun explicitFalseOrQueryFailureNeverUsesRendererFallback() {
        assertFalse(RuntimeIsolationPolicy.mayDispatch(35, true, false, true, true))
        assertFalse(RuntimeIsolationPolicy.mayDispatch(30, true, false, true, true))
    }

    @Test fun evenSupportedMultiprocessRequiresPerTaskNativeRenderer() {
        assertTrue(RuntimeIsolationPolicy.mayDispatch(30, true, true, true, true))
        assertFalse(RuntimeIsolationPolicy.mayDispatch(30, true, true, true, false))
        assertFalse(RuntimeIsolationPolicy.mayDispatch(30, true, true, false, true))
    }
}
