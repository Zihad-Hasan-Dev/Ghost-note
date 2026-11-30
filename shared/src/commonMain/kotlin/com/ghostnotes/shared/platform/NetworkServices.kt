package com.ghostnotes.shared.platform

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.spatial.GeoCoordinate

/**
 * The only network access in Ghost Notes: downloading map tiles, and only while the user has the
 * street map turned on. Nothing the user creates is ever sent. Implemented with HttpURLConnection
 * (Android) and NSURLSession (iOS).
 */
interface HttpClient {
    /** GET [url]. A failure to connect is an [com.ghostnotes.shared.core.AppError.Network]; HTTP errors come back as a status. */
    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMillis: Long = 15_000): AppResult<HttpResponse>
}

class HttpResponse(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
    val isSuccess: Boolean get() = status in 200..299
}

/** Hands a destination to the device's maps app for turn-by-turn directions (only when the user asks). */
interface ExternalNavigator {
    fun openDirections(destination: GeoCoordinate, label: String): AppResult<Unit>
}

/** Gzip decoding for tile servers that store tiles pre-compressed. */
expect object Gzip {
    fun gunzip(bytes: ByteArray): ByteArray
}

fun isGzip(bytes: ByteArray): Boolean = bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
