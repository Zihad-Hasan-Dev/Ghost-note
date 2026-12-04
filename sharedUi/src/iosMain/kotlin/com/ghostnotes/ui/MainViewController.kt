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
    installPrivacyCover(app.koin.get())
}

/**
 * Phase 9 privacy screen on iOS: while the app is inactive (app switcher snapshot, control centre) a blur covers the
 * window when "Hide content in recent apps" is on. (iOS does not let apps block screenshots.)
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
private fun installPrivacyCover(prefs: com.ghostnotes.shared.domain.security.SecurePreferences) {
    val center = platform.Foundation.NSNotificationCenter.defaultCenter
    var cover: platform.UIKit.UIView? = null
    center.addObserverForName(platform.UIKit.UIApplicationWillResignActiveNotification, null, platform.Foundation.NSOperationQueue.mainQueue) { _ ->
        if (!prefs.settings.value.privacyScreen || cover != null) return@addObserverForName
        val window = platform.UIKit.UIApplication.sharedApplication.keyWindow ?: return@addObserverForName
        val blur = platform.UIKit.UIVisualEffectView(effect = platform.UIKit.UIBlurEffect.effectWithStyle(platform.UIKit.UIBlurEffectStyle.UIBlurEffectStyleDark))
        blur.setFrame(window.bounds)
        window.addSubview(blur)
        cover = blur
    }
    center.addObserverForName(platform.UIKit.UIApplicationDidBecomeActiveNotification, null, platform.Foundation.NSOperationQueue.mainQueue) { _ ->
        cover?.removeFromSuperview()
        cover = null
    }
}

/** The UIViewController that hosts the shared Compose UI. Swift wraps it in a SwiftUI view. */
fun MainViewController(): UIViewController = ComposeUIViewController { GhostNotesApp() }
