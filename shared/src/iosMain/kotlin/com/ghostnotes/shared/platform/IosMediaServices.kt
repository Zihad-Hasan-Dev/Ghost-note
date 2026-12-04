package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.Foundation.writeToURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import platform.darwin.NSObject
import platform.posix.memcpy
import kotlin.math.max

/**
 * Camera (UIImagePickerController), photo library (PHPickerViewController, no permission needed)
 * and export (the share sheet, which includes "Save to Files" and "Save Image").
 */
class IosMediaServices : MediaPicker, FileExporter, FilePicker {
    private val log = Logger.withTag("MediaServices")
    private val mutex = Mutex()

    // Delegates are weak in UIKit, so they are kept here while a picker is open.
    private var cameraDelegate: CameraDelegate? = null
    private var libraryDelegate: LibraryDelegate? = null
    private var documentDelegate: DocumentDelegate? = null

    /** Phase 8: the Files document picker; the chosen file is copied into the app's sandbox ("asCopy"). */
    override suspend fun pickFile(mimeTypes: List<String>, maxBytes: Long): AppResult<PickedFile?> = mutex.withLock {
        withContext(Dispatchers.Main) {
            appCatching(mapError = { AppError.Storage("Could not open the file", it) }) {
                val presenter = topViewController() ?: throw AppException(AppError.Unsupported("The file picker is not available right now"))
                val types = listOfNotNull(platform.UniformTypeIdentifiers.UTTypeData)
                val picker = platform.UIKit.UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true)
                val deferred = CompletableDeferred<NSURL?>()
                val delegate = DocumentDelegate { deferred.complete(it) }
                documentDelegate = delegate
                picker.delegate = delegate
                picker.allowsMultipleSelection = false
                presenter.presentViewController(picker, animated = true, completion = null)
                val url = try { deferred.await() } finally { documentDelegate = null }
                url ?: return@appCatching null
                val data = NSData.create(contentsOfURL = url) ?: throw AppException(AppError.Storage("The selected file could not be read"))
                if (data.length.toLong() > maxBytes) throw AppException(AppError.Validation("The file is larger than ${maxBytes / (1024 * 1024)} MB"))
                PickedFile(url.lastPathComponent ?: "file", data.toByteArray())
            }
        }
    }

    /** Phase 9: copies the chosen document to [target] without loading it into memory. */
    override suspend fun pickFileTo(mimeTypes: List<String>, target: String): AppResult<String?> = mutex.withLock {
        withContext(Dispatchers.Main) {
            appCatching(mapError = { AppError.Storage("Could not open the file", it) }) {
                val presenter = topViewController() ?: throw AppException(AppError.Unsupported("The file picker is not available right now"))
                val types = listOfNotNull(platform.UniformTypeIdentifiers.UTTypeData)
                val picker = platform.UIKit.UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true)
                val deferred = CompletableDeferred<NSURL?>()
                val delegate = DocumentDelegate { deferred.complete(it) }
                documentDelegate = delegate
                picker.delegate = delegate
                picker.allowsMultipleSelection = false
                presenter.presentViewController(picker, animated = true, completion = null)
                val url = try { deferred.await() } finally { documentDelegate = null }
                url ?: return@appCatching null
                val fm = platform.Foundation.NSFileManager.defaultManager
                fm.removeItemAtPath(target, null)
                NSURL.fileURLWithPath(target).URLByDeletingLastPathComponent?.path?.let { fm.createDirectoryAtPath(it, true, null, null) }
                if (!fm.copyItemAtURL(url, NSURL.fileURLWithPath(target), null)) throw AppException(AppError.Storage("The selected file could not be read"))
                url.lastPathComponent ?: "file"
            }
        }
    }

    /** Phase 9: shares a file from a path (the share sheet's "Save to Files" saves it where the user chooses). */
    override suspend fun exportFile(suggestedName: String, mimeType: String, path: String): AppResult<Boolean> = mutex.withLock {
        withContext(Dispatchers.Main) {
            appCatching(mapError = { AppError.Storage("Could not export the file", it) }) {
                val presenter = topViewController() ?: throw AppException(AppError.Unsupported("Export is not available right now"))
                val safeName = suggestedName.filter { it.isLetterOrDigit() || it in "-_. " }.ifBlank { "ghostnotes" }
                val fm = platform.Foundation.NSFileManager.defaultManager
                val out = NSTemporaryDirectory() + safeName
                fm.removeItemAtPath(out, null)
                if (!fm.copyItemAtPath(path, out, null)) throw AppException(AppError.Storage("Could not prepare the file"))
                val deferred = CompletableDeferred<Boolean>()
                val sheet = UIActivityViewController(activityItems = listOf(NSURL.fileURLWithPath(out)), applicationActivities = null)
                sheet.completionWithItemsHandler = { _, completed, _, _ -> deferred.complete(completed) }
                sheet.popoverPresentationController?.sourceView = presenter.view
                presenter.presentViewController(sheet, animated = true, completion = null)
                deferred.await().also { fm.removeItemAtPath(out, null) }
            }
        }
    }

    override fun hasCamera(): Boolean =
        UIImagePickerController.isSourceTypeAvailable(UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera)

    override suspend fun capturePhoto(): AppResult<PickedImage?> = mutex.withLock {
        withContext(Dispatchers.Main) {
            appCatching(mapError = { AppError.Storage("Could not take the photo", it) }) {
                if (!hasCamera()) throw AppException(AppError.Unsupported("This device has no camera"))
                val presenter = topViewController() ?: throw AppException(AppError.Unsupported("The camera is not available right now"))
                val deferred = CompletableDeferred<UIImage?>()
                val delegate = CameraDelegate { deferred.complete(it) }
                cameraDelegate = delegate
                val controller = UIImagePickerController()
                controller.sourceType = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera
                controller.delegate = delegate
                presenter.presentViewController(controller, animated = true, completion = null)
                val image = try { deferred.await() } finally { cameraDelegate = null }
                image?.let { withContext(Dispatchers.Default) { normalize(it) } }
            }
        }
    }

    override suspend fun pickImage(): AppResult<PickedImage?> = mutex.withLock {
        withContext(Dispatchers.Main) {
            appCatching(mapError = { AppError.Storage("Could not import the image", it) }) {
                val presenter = topViewController() ?: throw AppException(AppError.Unsupported("The photo picker is not available right now"))
                val config = PHPickerConfiguration()
                config.filter = PHPickerFilter.imagesFilter
                config.selectionLimit = 1
                val deferred = CompletableDeferred<NSData?>()
                val delegate = LibraryDelegate { deferred.complete(it) }
                libraryDelegate = delegate
                val picker = PHPickerViewController(configuration = config)
                picker.delegate = delegate
                presenter.presentViewController(picker, animated = true, completion = null)
                val data = try { deferred.await() } finally { libraryDelegate = null }
                val image = data?.let { UIImage(data = it) } ?: return@appCatching null
                withContext(Dispatchers.Default) { normalize(image) }
            }
        }
    }

    override suspend fun export(suggestedName: String, mimeType: String, bytes: ByteArray): AppResult<Boolean> = mutex.withLock {
        withContext(Dispatchers.Main) {
            appCatching(mapError = { AppError.Storage("Could not export the file", it) }) {
                val presenter = topViewController() ?: throw AppException(AppError.Unsupported("Export is not available right now"))
                val safeName = suggestedName.filter { it.isLetterOrDigit() || it in "-_. " }.ifBlank { "ghost" }
                val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + safeName)
                if (!bytes.toNSData().writeToURL(url, atomically = true)) throw AppException(AppError.Storage("Could not prepare the file"))
                val deferred = CompletableDeferred<Boolean>()
                val sheet = UIActivityViewController(activityItems = listOf(url), applicationActivities = null)
                sheet.completionWithItemsHandler = { _, completed, _, _ -> deferred.complete(completed) }
                sheet.popoverPresentationController?.sourceView = presenter.view
                presenter.presentViewController(sheet, animated = true, completion = null)
                deferred.await().also { log.i { "Export of $safeName ${if (it) "completed" else "cancelled"}" } }
            }
        }
    }

    private fun topViewController(): UIViewController? {
        var vc = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (vc?.presentedViewController != null) vc = vc.presentedViewController
        return vc
    }

    /** Redraws upright (UIKit applies the image orientation when drawing), downscales and encodes as JPEG. */
    private fun normalize(image: UIImage): PickedImage {
        val (w, h) = image.size.useContents { width to height }
        if (w <= 0.0 || h <= 0.0) throw AppException(AppError.Validation("This image could not be decoded"))
        val scale = minOf(1.0, MediaPicker.MAX_IMAGE_DIMENSION / max(w, h))
        val tw = (w * scale).toInt().coerceAtLeast(1)
        val th = (h * scale).toInt().coerceAtLeast(1)
        val format = UIGraphicsImageRendererFormat.defaultFormat()
        format.scale = 1.0
        val renderer = UIGraphicsImageRenderer(size = CGSizeMake(tw.toDouble(), th.toDouble()), format = format)
        val upright = renderer.imageWithActions { _ -> image.drawInRect(CGRectMake(0.0, 0.0, tw.toDouble(), th.toDouble())) }
        val data = UIImageJPEGRepresentation(upright, 0.9) ?: throw AppException(AppError.Storage("Could not encode the image"))
        return PickedImage(data.toByteArray(), "image/jpeg", tw, th)
    }

    private class CameraDelegate(private val onDone: (UIImage?) -> Unit) :
        NSObject(), UIImagePickerControllerDelegateProtocol, UINavigationControllerDelegateProtocol {
        override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, *>) {
            val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
            picker.dismissViewControllerAnimated(true, completion = null)
            onDone(image)
        }

        override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
            picker.dismissViewControllerAnimated(true, completion = null)
            onDone(null)
        }
    }

    private class DocumentDelegate(private val onDone: (NSURL?) -> Unit) : NSObject(), platform.UIKit.UIDocumentPickerDelegateProtocol {
        override fun documentPicker(controller: platform.UIKit.UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
            onDone(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
        }

        override fun documentPickerWasCancelled(controller: platform.UIKit.UIDocumentPickerViewController) {
            onDone(null)
        }
    }

    private class LibraryDelegate(private val onDone: (NSData?) -> Unit) : NSObject(), PHPickerViewControllerDelegateProtocol {
        override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
            picker.dismissViewControllerAnimated(true, completion = null)
            val result = didFinishPicking.firstOrNull() as? PHPickerResult
            if (result == null) {
                onDone(null)
                return
            }
            result.itemProvider.loadDataRepresentationForTypeIdentifier("public.image") { data, _ -> onDone(data) }
        }
    }
}

internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
