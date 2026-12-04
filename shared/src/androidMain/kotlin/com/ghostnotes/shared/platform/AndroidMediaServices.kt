package com.ghostnotes.shared.platform

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/**
 * Camera capture, the system photo picker, and "Save as" export, through the Activity Result APIs.
 * Like [AndroidPermissionController], launchers must be registered before the activity starts,
 * so `MainActivity` calls [bind] in `onCreate`.
 *
 * The camera uses the device's camera app (ACTION_IMAGE_CAPTURE) writing into a private cache file
 * shared through a FileProvider. The photo picker needs no storage permission.
 */
class AndroidMediaServices(private val context: Context) : MediaPicker, FileExporter, FilePicker {
    private val log = Logger.withTag("MediaServices")
    private val mutex = Mutex()
    private var takePicture: ActivityResultLauncher<Uri>? = null
    private var pickMedia: ActivityResultLauncher<PickVisualMediaRequest>? = null
    private var createDocument: ActivityResultLauncher<Pair<String, String>>? = null
    private var openDocument: ActivityResultLauncher<Array<String>>? = null
    private var pendingBool: CompletableDeferred<Boolean>? = null
    private var pendingUri: CompletableDeferred<Uri?>? = null

    fun bind(activity: ComponentActivity) {
        takePicture = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            pendingBool?.complete(ok); pendingBool = null
        }
        pickMedia = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            pendingUri?.complete(uri); pendingUri = null
        }
        createDocument = activity.registerForActivityResult(CreateDocumentWithType()) { uri ->
            pendingUri?.complete(uri); pendingUri = null
        }
        openDocument = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            pendingUri?.complete(uri); pendingUri = null
        }
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                // The activity is going away (e.g. rotation). Unblock any waiting caller.
                pendingBool?.complete(false); pendingBool = null
                pendingUri?.complete(null); pendingUri = null
                takePicture = null; pickMedia = null; createDocument = null; openDocument = null
            }
        })
    }

    override fun hasCamera(): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    override suspend fun capturePhoto(): AppResult<PickedImage?> = mutex.withLock {
        appCatching(mapError = { AppError.Storage("Could not take the photo", it) }) {
            val launcher = takePicture ?: throw AppException(AppError.Unsupported("The camera is not available right now"))
            if (!hasCamera()) throw AppException(AppError.Unsupported("This device has no camera"))
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "capture.jpg").apply { delete() }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val deferred = CompletableDeferred<Boolean>()
            pendingBool = deferred
            try {
                launcher.launch(uri)
            } catch (e: android.content.ActivityNotFoundException) {
                pendingBool = null
                throw AppException(AppError.Unsupported("No camera app is installed"))
            }
            val ok = deferred.await()
            try {
                if (!ok || !file.exists() || file.length() == 0L) null
                else withContext(Dispatchers.Default) { normalize(file.readBytes()) }
            } finally {
                file.delete()
            }
        }
    }

    override suspend fun pickImage(): AppResult<PickedImage?> = mutex.withLock {
        appCatching(mapError = { AppError.Storage("Could not import the image", it) }) {
            val launcher = pickMedia ?: throw AppException(AppError.Unsupported("The photo picker is not available right now"))
            val deferred = CompletableDeferred<Uri?>()
            pendingUri = deferred
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            val uri = deferred.await() ?: return@appCatching null
            withContext(Dispatchers.IO) {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw AppException(AppError.Storage("The selected image could not be read"))
                normalize(bytes)
            }
        }
    }

    override suspend fun export(suggestedName: String, mimeType: String, bytes: ByteArray): AppResult<Boolean> = mutex.withLock {
        appCatching(mapError = { AppError.Storage("Could not export the file", it) }) {
            val launcher = createDocument ?: throw AppException(AppError.Unsupported("Export is not available right now"))
            val deferred = CompletableDeferred<Uri?>()
            pendingUri = deferred
            launcher.launch(suggestedName to mimeType)
            val uri = deferred.await() ?: return@appCatching false
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw AppException(AppError.Storage("The chosen location could not be written"))
            }
            log.i { "Exported $suggestedName (${bytes.size} bytes)" }
            true
        }
    }

    /** Phase 9: streams the "Save as" target from a file (backups can be hundreds of MB). */
    override suspend fun exportFile(suggestedName: String, mimeType: String, path: String): AppResult<Boolean> = mutex.withLock {
        appCatching(mapError = { AppError.Storage("Could not export the file", it) }) {
            val launcher = createDocument ?: throw AppException(AppError.Unsupported("Export is not available right now"))
            val deferred = CompletableDeferred<Uri?>()
            pendingUri = deferred
            launcher.launch(suggestedName to mimeType)
            val uri = deferred.await() ?: return@appCatching false
            withContext(Dispatchers.IO) {
                val out = context.contentResolver.openOutputStream(uri) ?: throw AppException(AppError.Storage("The chosen location could not be written"))
                out.use { o -> File(path).inputStream().use { it.copyTo(o, 256 * 1024) } }
            }
            log.i { "Exported $suggestedName (${File(path).length()} bytes)" }
            true
        }
    }

    /** Phase 9: copies the chosen document into the app's cache without loading it into memory. */
    override suspend fun pickFileTo(mimeTypes: List<String>, target: String): AppResult<String?> = mutex.withLock {
        appCatching(mapError = { AppError.Storage("Could not open the file", it) }) {
            val launcher = openDocument ?: throw AppException(AppError.Unsupported("The file picker is not available right now"))
            val deferred = CompletableDeferred<Uri?>()
            pendingUri = deferred
            launcher.launch(mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray())
            val uri = deferred.await() ?: return@appCatching null
            withContext(Dispatchers.IO) {
                var name = "file"
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
                val file = File(target).apply { parentFile?.mkdirs() }
                (context.contentResolver.openInputStream(uri) ?: throw AppException(AppError.Storage("The selected file could not be read")))
                    .use { input -> file.outputStream().use { input.copyTo(it, 256 * 1024) } }
                log.i { "Copied $name (${file.length()} bytes)" }
                name
            }
        }
    }

    override suspend fun pickFile(mimeTypes: List<String>, maxBytes: Long): AppResult<PickedFile?> = mutex.withLock {
        appCatching(mapError = { AppError.Storage("Could not open the file", it) }) {
            val launcher = openDocument ?: throw AppException(AppError.Unsupported("The file picker is not available right now"))
            val deferred = CompletableDeferred<Uri?>()
            pendingUri = deferred
            launcher.launch(mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray())
            val uri = deferred.await() ?: return@appCatching null
            withContext(Dispatchers.IO) {
                var name = "file"
                var size = -1L
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.let { name = it }
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
                if (size > maxBytes) throw AppException(AppError.Validation("The file is larger than ${maxBytes / (1024 * 1024)} MB"))
                val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw AppException(AppError.Validation("The file is larger than ${maxBytes / (1024 * 1024)} MB"))
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: throw AppException(AppError.Storage("The selected file could not be read"))
                log.i { "Picked $name (${bytes.size} bytes)" }
                PickedFile(name, bytes)
            }
        }
    }

    /** "Save as" for any MIME type (the stock CreateDocument contract fixes the type at registration). */
    private class CreateDocumentWithType : ActivityResultContract<Pair<String, String>, Uri?>() {
        override fun createIntent(context: Context, input: Pair<String, String>): Intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(input.second)
                .putExtra(Intent.EXTRA_TITLE, input.first)

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
            if (resultCode == Activity.RESULT_OK) intent?.data else null
    }

    companion object {
        /** Decodes, applies EXIF orientation, downsamples and re-encodes as JPEG. */
        fun normalize(bytes: ByteArray, maxDimension: Int = MediaPicker.MAX_IMAGE_DIMENSION): PickedImage {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw AppException(AppError.Validation("This file is not a supported image"))
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw AppException(AppError.Validation("This image could not be decoded"))

            val orientation = runCatching {
                ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            }
            val longest = max(decoded.width, decoded.height)
            if (longest > maxDimension) {
                val s = maxDimension.toFloat() / longest
                matrix.postScale(s, s)
            }
            val upright = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            val out = ByteArrayOutputStream()
            upright.compress(Bitmap.CompressFormat.JPEG, 90, out)
            val result = PickedImage(out.toByteArray(), "image/jpeg", upright.width, upright.height)
            if (upright !== decoded) decoded.recycle()
            upright.recycle()
            return result
        }
    }
}
