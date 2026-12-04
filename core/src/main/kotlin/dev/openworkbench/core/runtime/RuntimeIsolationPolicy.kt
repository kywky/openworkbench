package dev.openworkbench.core.runtime

/**
 * Final dispatch gate, applied after an exact trusted main-frame READY + completed page load.
 * null multiprocess means the deprecated feature is absent, NOT that in-process is permitted.
 * Native renderer presence is Android's evidence of an out-of-process WebView on API>=30.
 */
object RuntimeIsolationPolicy {
    fun mayDispatch(
        apiLevel: Int,
        webMessageListenerSupported: Boolean,
        multiprocess: Boolean?,
        trustedPageLoaded: Boolean,
        nativeRendererPresent: Boolean,
    ): Boolean = apiLevel >= 30 && webMessageListenerSupported && multiprocess != false &&
        trustedPageLoaded && nativeRendererPresent
}
