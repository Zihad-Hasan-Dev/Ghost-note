package com.ghostnotes.android

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.di.androidPlatformModule
import com.ghostnotes.shared.di.initGhostNotes
import com.ghostnotes.shared.di.installAndroidCrashHandler
import com.ghostnotes.ui.di.uiModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.module.Module
import kotlinx.coroutines.cancel

open class GhostNotesApplication : Application() {
    /** Test hook: JVM tests replace services that need real device hardware (ARCore). Empty in the app. */
    protected open fun overrideModules(): List<Module> = emptyList()

    private var appScope: com.ghostnotes.shared.di.ApplicationScope? = null
    private var database: com.ghostnotes.shared.data.db.DatabaseProvider? = null

    override fun onCreate() {
        super.onCreate()
        val koin = initGhostNotes(androidPlatformModule, listOf(uiModule) + overrideModules()) {
            androidContext(this@GhostNotesApplication)
        }.koin
        appScope = koin.get()
        database = koin.get()

        installAndroidCrashHandler(koin.get<CrashRecorder>())

        // Process-wide foreground/background state (see AppLifecycleTracker for who uses it).
        val tracker = koin.get<AppLifecycleTracker>()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = tracker.onForeground()
            override fun onStop(owner: LifecycleOwner) = tracker.onBackground()
        })
    }

    /** Phase 10: the system asks for memory back; image, model and mesh caches shrink or empty. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val trim = com.ghostnotes.shared.core.MemoryPressure.fromAndroidLevel(level) ?: return
        GlobalContext.getOrNull()?.getOrNull<com.ghostnotes.shared.core.MemoryPressure>()?.trim(trim)
    }

    /**
     * Never called on a device (the process is simply killed). The JVM tests call it after each test: the
     * app-wide background work (reminder planning, lock timers) is stopped and the database closed, so the
     * next test's app is not slowed or blocked by a finished one.
     */
    override fun onTerminate() {
        appScope?.scope?.cancel()
        runCatching { database?.close() }
        GlobalContext.stopKoin()
        super.onTerminate()
    }
}
