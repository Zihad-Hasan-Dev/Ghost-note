package com.ghostnotes.shared.platform

import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSDataCompressionAlgorithmZlib
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.decompressedDataUsingAlgorithm
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.UIKit.UIApplication
import kotlin.coroutines.resume

/** NSURLSession (ephemeral: no cookies, no disk cache — tiles are cached by the app's own store). */
class IosHttpClient : HttpClient {
    private val session = NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.ephemeralSessionConfiguration)

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMillis: Long): AppResult<HttpResponse> {
        if (!url.startsWith("https://")) return AppResult.Err(AppError.Validation("Only secure (https) addresses are allowed"))
        val nsUrl = NSURL.URLWithString(url) ?: return AppResult.Err(AppError.Validation("Bad address"))
        val request = NSMutableURLRequest.requestWithURL(nsUrl, NSURLRequestReloadIgnoringLocalCacheData, timeoutMillis / 1000.0)
        request.setHTTPMethod("GET")
        headers.forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
        return suspendCancellableCoroutine { cont ->
            val task = session.dataTaskWithRequest(request) { data, response, error ->
                val result: AppResult<HttpResponse> = if (error != null) {
                    AppResult.Err(AppError.Network(error.localizedDescription))
                } else {
                    val http = response as? NSHTTPURLResponse
                    val status = http?.statusCode?.toInt() ?: 0
                    AppResult.Ok(HttpResponse(status, data?.toByteArray() ?: ByteArray(0)))
                }
                if (cont.isActive) cont.resume(result)
            }
            cont.invokeOnCancellation { task.cancel() }
            task.resume()
        }
    }
}

/** Opens Apple Maps with walking directions. Only on an explicit tap. */
class IosExternalNavigator : ExternalNavigator {
    override fun openDirections(destination: GeoCoordinate, label: String): AppResult<Unit> {
        val url = NSURL.URLWithString("https://maps.apple.com/?daddr=${destination.latitude},${destination.longitude}&dirflg=w")
            ?: return AppResult.Err(AppError.Unexpected("Could not build the maps address"))
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any>(), completionHandler = null)
        return AppResult.Ok(Unit)
    }
}

/**
 * Gzip on iOS: Foundation's "zlib" algorithm is raw DEFLATE (RFC 1951), so the gzip header and
 * trailer (RFC 1952) are stripped here first.
 */
actual object Gzip {
    actual fun gunzip(bytes: ByteArray): ByteArray {
        require(isGzip(bytes) && bytes.size >= 18) { "not gzip data" }
        val flags = bytes[3].toInt()
        var pos = 10
        if (flags and 0x04 != 0) pos += 2 + ((bytes[pos].toInt() and 0xFF) or ((bytes[pos + 1].toInt() and 0xFF) shl 8))
        if (flags and 0x08 != 0) { while (bytes[pos].toInt() != 0) pos++; pos++ }
        if (flags and 0x10 != 0) { while (bytes[pos].toInt() != 0) pos++; pos++ }
        if (flags and 0x02 != 0) pos += 2
        val deflate = bytes.copyOfRange(pos, bytes.size - 8)
        val input = deflate.toNSData()
        val out = input.decompressedDataUsingAlgorithm(NSDataCompressionAlgorithmZlib, null) ?: error("gzip data could not be decoded")
        return out.toByteArray()
    }
}
