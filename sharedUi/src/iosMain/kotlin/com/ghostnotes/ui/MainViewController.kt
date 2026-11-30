package com.ghostnotes.ui

import androidx.compose.ui.window.ComposeUIViewController
import com.ghostnotes.shared.di.initGhostNotes
import com.ghostnotes.shared.di.installIosLifecycleAndCrashHandling
import com.ghostnotes.shared.di.iosPlatformModule
import com.ghostnotes.ui.di.uiModule
import platform.UIKit.UIViewController

private var initialized = false

/** Called once from Swift (`iOSApp.init`) on the main thread, before any UI is created. */
fun initGhostNotesIos() {
    if (initialized) return
    initialized = true
    val app = initGhostNotes(iosPlatformModule, listOf(uiModule))
    installIosLifecycleAndCrashHandling(app.koin)
}

/** The UIViewController that hosts the shared Compose UI. Swift wraps it in a SwiftUI view. */
fun MainViewController(): UIViewController = ComposeUIViewController { GhostNotesApp() }
