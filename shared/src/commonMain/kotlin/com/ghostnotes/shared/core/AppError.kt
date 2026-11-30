package com.ghostnotes.shared.core

import kotlinx.coroutines.CancellationException

/**
 * Typed failures used across the app. Every failure the user can see maps to one of these,
 * so the UI can choose a message and a recovery action without inspecting exception types.
 */
sealed class AppError(open val message: String, open val cause: Throwable? = null) {
    data class Database(override val message: String, override val cause: Throwable? = null) : AppError(message, cause)
    data class Storage(override val message: String, override val cause: Throwable? = null) : AppError(message, cause)
    data class Permission(val permission: String, override val message: String) : AppError(message)
    data class Location(override val message: String, override val cause: Throwable? = null) : AppError(message, cause)
    /** The network could not be reached (offline, timeout, DNS). Only map tiles use the network. */
    data class Network(override val message: String, override val cause: Throwable? = null) : AppError(message, cause)
    data class NotFound(val what: String) : AppError("$what was not found")
    data class Validation(override val message: String) : AppError(message)
    data class Unsupported(override val message: String) : AppError(message)
    data class Unexpected(override val message: String, override val cause: Throwable? = null) : AppError(message, cause)
}

/** Result type for operations that can fail in expected ways. */
sealed interface AppResult<out T> {
    data class Ok<out T>(val value: T) : AppResult<T>
    data class Err(val error: AppError) : AppResult<Nothing>

    val isOk: Boolean get() = this is Ok

    fun getOrNull(): T? = (this as? Ok)?.value
    fun errorOrNull(): AppError? = (this as? Err)?.error
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Ok -> AppResult.Ok(transform(value))
    is AppResult.Err -> this
}

/** Unwraps the value, or throws [AppException] so an outer [appCatching] can report the typed error. */
fun <T> AppResult<T>.getOrThrow(): T = when (this) {
    is AppResult.Ok -> value
    is AppResult.Err -> throw AppException(error)
}

inline fun <T> AppResult<T>.onOk(block: (T) -> Unit): AppResult<T> = also { if (it is AppResult.Ok) block(it.value) }
inline fun <T> AppResult<T>.onErr(block: (AppError) -> Unit): AppResult<T> = also { if (it is AppResult.Err) block(it.error) }

/**
 * Runs [block] and converts thrown exceptions into [AppResult.Err] using [mapError].
 * Coroutine cancellation is always rethrown so structured concurrency keeps working.
 */
inline fun <T> appCatching(
    mapError: (Throwable) -> AppError = { AppError.Unexpected(it.message ?: it::class.simpleName ?: "Unknown error", it) },
    block: () -> T,
): AppResult<T> = try {
    AppResult.Ok(block())
} catch (e: CancellationException) {
    throw e
} catch (e: AppException) {
    AppResult.Err(e.error)
} catch (e: Throwable) {
    AppResult.Err(mapError(e))
}

/** Lets code deep in a call stack fail with a typed [AppError]. [appCatching] unwraps it. */
class AppException(val error: AppError) : Exception(error.message, error.cause)
