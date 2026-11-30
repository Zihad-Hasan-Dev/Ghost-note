package com.ghostnotes.shared.domain.special

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppLifecycleState
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.platform.LocalNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/**
 * Keeps the system's scheduled notifications in step with the user's capsules and memories: whenever
 * they change, and each time the app comes to the foreground (a yearly memory moves on, the time zone
 * may have changed), the next [ReminderPlanner.MAX_ALERTS] notifications are planned and handed over.
 */
class ReminderScheduler(
    private val library: LibraryRepository,
    private val moments: MomentRepository,
    private val locks: CollectionLockService,
    private val notifier: LocalNotifier,
    private val lifecycle: AppLifecycleTracker,
    private val scope: CoroutineScope,
    private val clock: AppClock = AppClock.System,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    private val log = Logger.withTag("Reminders")
    private val _planned = MutableStateFlow<List<LocalAlert>>(emptyList())
    /** What is scheduled with the system now (for Settings → Reminders). */
    val planned: StateFlow<List<LocalAlert>> = _planned.asStateFlow()
    private var started = false
    private val tick = MutableStateFlow(0)

    @OptIn(FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        scope.launch {
            lifecycle.state.filter { it == AppLifecycleState.FOREGROUND }.collect { tick.value++ }
        }
        scope.launch {
            combine(library.observeAllObjects(), moments.observeAll(), locks.lockedMembers, tick) { o, m, p, _ -> Triple(o, m, p) }
                .debounce(300)
                .collectLatest { (objects, list, private) ->
                    val alerts = ReminderPlanner.plan(objects, list, clock.now().toEpochMilliseconds(), zone(), private)
                    runCatching { notifier.replaceAll(alerts) }
                        .onSuccess { _planned.value = alerts; log.i { "Scheduled ${alerts.size} notification(s)" } }
                        .onFailure { log.w(it) { "Could not schedule notifications" } }
                }
        }
    }
}
