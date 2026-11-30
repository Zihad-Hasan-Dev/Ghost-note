package com.ghostnotes.shared.core

import co.touchlab.kermit.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppLifecycleState { NOT_STARTED, FOREGROUND, BACKGROUND }

/**
 * Process-wide foreground/background state. The platform reports changes:
 * ProcessLifecycleOwner on Android, UIApplication notifications on iOS.
 *
 * Screen-bound work, such as GPS updates, already stops in the background through lifecycle-aware
 * collection (`collectAsStateWithLifecycle` + `WhileSubscribed`). This tracker is for process-level
 * work that is not tied to one screen. The AR session (Phase 3) and audio recording (Phase 2) will
 * watch it. Today it feeds Diagnostics.
 */
class AppLifecycleTracker(private val clock: AppClock = AppClock.System) {
    private val log = Logger.withTag("Lifecycle")
    private val _state = MutableStateFlow(AppLifecycleState.NOT_STARTED)
    val state: StateFlow<AppLifecycleState> = _state.asStateFlow()

    private var foregroundCount = 0
    var lastForegroundAtMillis: Long? = null
        private set

    fun onForeground() {
        if (_state.value == AppLifecycleState.FOREGROUND) return
        foregroundCount++
        lastForegroundAtMillis = clock.now().toEpochMilliseconds()
        _state.value = AppLifecycleState.FOREGROUND
        log.i { "App entered foreground (session #$foregroundCount)" }
    }

    fun onBackground() {
        if (_state.value == AppLifecycleState.BACKGROUND) return
        _state.value = AppLifecycleState.BACKGROUND
        log.i { "App entered background" }
    }

    val foregroundSessions: Int get() = foregroundCount
}
