package com.ghostnotes.shared.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Plain HttpURLConnection: no extra library. It asks for gzip itself and decodes it transparently.
 * Only HTTPS is allowed (the manifest also forbids cleartext traffic).
 */
class AndroidHttpClient : HttpClient {
    private val log = Logger.withTag("Http")

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMillis: Long): AppResult<HttpResponse> = runInterruptible(Dispatchers.IO) {
        if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1") && !url.startsWith("http://localhost")) {
            return@runInterruptible AppResult.Err(AppError.Validation("Only secure (https) addresses are allowed"))
        }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMillis.toInt()
                readTimeout = timeoutMillis.toInt()
                instanceFollowRedirects = true
                useCaches = false
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..399) conn.inputStream else conn.errorStream
            val body = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BODY_BYTES) throw IOException("Response larger than $MAX_BODY_BYTES bytes")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: ByteArray(0)
            val responseHeaders = conn.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase(Locale.ROOT) }.mapValues { it.value.joinToString(",") }
            AppResult.Ok(HttpResponse(status, body, responseHeaders))
        } catch (e: IOException) {
            log.d { "GET failed: ${e.message}" }
            AppResult.Err(AppError.Network(e.message ?: "Network unavailable", e))
        } finally {
            conn?.disconnect()
        }
    }

    private companion object {
        const val MAX_BODY_BYTES = 8 * 1024 * 1024
    }
}

/** Opens the user's maps app with the destination. Only on an explicit tap ("Directions in maps app"). */
class AndroidExternalNavigator(private val context: Context) : ExternalNavigator {
    override fun openDirections(destination: GeoCoordinate, label: String): AppResult<Unit> {
        val lat = destination.latitude
        val lon = destination.longitude
        val name = Uri.encode(label.take(60))
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($name)")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            AppResult.Ok(Unit)
        } catch (e: ActivityNotFoundException) {
            AppResult.Err(AppError.Unsupported("No maps app is installed to give directions"))
        }
    }
}

actual object Gzip {
    actual fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(bytes.inputStream()).use { it.readBytes() }
}
