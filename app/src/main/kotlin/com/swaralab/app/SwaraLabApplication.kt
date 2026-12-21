package com.swaralab.app

import android.app.Application
import android.content.ComponentCallbacks2
import com.swaralab.app.graph.SwaraLabGraph

class SwaraLabApplication : Application() {
    lateinit var graph: SwaraLabGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = SwaraLabGraph(this)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // UI_HIDDEN: backgrounded. RUNNING_LOW and above: the low-memory killer is close.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            if (::graph.isInitialized) graph.trimMemory()
        }
    }
}
