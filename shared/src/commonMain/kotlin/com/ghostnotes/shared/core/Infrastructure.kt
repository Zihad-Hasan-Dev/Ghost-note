package com.ghostnotes.shared.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Dispatchers are injected so tests can run on a test scheduler. */
interface DispatcherProvider {
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
    val main: CoroutineDispatcher
}

object DefaultDispatcherProvider : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher get() = Dispatchers.Main
}

/** Time is injected so tests are deterministic. */
fun interface AppClock {
    fun now(): Instant

    companion object {
        val System: AppClock = AppClock { Clock.System.now() }
    }
}

fun interface IdGenerator {
    fun newId(): String

    companion object {
        val Uuid: IdGenerator = IdGenerator { kotlin.uuid.Uuid.random().toString() }
    }
}

/** Static facts about the running build and device, shown in Diagnostics. */
data class AppInfo(
    val appName: String,
    val versionName: String,
    val versionCode: Int,
    val isDebugBuild: Boolean,
    val platform: Platform,
    val osVersion: String,
    val deviceModel: String,
)

enum class Platform(val displayName: String) { ANDROID("Android"), IOS("iOS") }
