package dev.openworkbench.android

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner

/**
 * Instrumentation-only application isolation.
 * Loading the production Application would construct a controller, read its vault and fetch GitHub
 * before a UI test could install recording callbacks. Delegate framework attachment to the parent
 * runner, but substitute Android's plain Application for the target's application class.
 */
class WorkbenchTestRunner : AndroidJUnitRunner() {
    override fun newApplication(
        cl: ClassLoader?,
        className: String?,
        context: Context?,
    ): Application = super.newApplication(cl, Application::class.java.name, context)
}
