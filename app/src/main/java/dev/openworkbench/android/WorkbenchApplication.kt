package dev.openworkbench.android

import android.app.Application

class WorkbenchApplication : Application() {
    lateinit var controller: WorkbenchController
        private set
    override fun onCreate() {
        super.onCreate()
        controller = WorkbenchController(this)
    }
}
