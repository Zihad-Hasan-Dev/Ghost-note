package com.ghostnotes.shared.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.lang.ref.WeakReference

/**
 * Runtime permissions on Android.
 *
 * Activity Result launchers must be registered before the activity starts, so [MainActivity]
 * calls [bind] in `onCreate`. Requests made while no activity is bound do not prompt; they just
 * return the current status.
 */
class AndroidPermissionController(private val context: Context) : PermissionController {
    private val log = Logger.withTag("Permissions")
    private val prefs = context.getSharedPreferences("ghostnotes_permission_state", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private var activityRef: WeakReference<ComponentActivity>? = null
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var pending: CompletableDeferred<Map<String, Boolean>>? = null

    private val _changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val changes: Flow<Unit> = _changes

    fun bind(activity: ComponentActivity) {
        activityRef = WeakReference(activity)
        launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            pending?.complete(result)
            pending = null
            _changes.tryEmit(Unit)
        }
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            // Returning from system Settings may have changed a permission.
            override fun onResume(owner: LifecycleOwner) { _changes.tryEmit(Unit) }
            override fun onDestroy(owner: LifecycleOwner) {
                if (activityRef?.get() === activity) {
                    activityRef = null
                    launcher = null
                    pending?.complete(emptyMap())
                    pending = null
                }
            }
        })
    }

    private fun manifestPermissions(p: AppPermission): Array<String> = when (p) {
        AppPermission.CAMERA -> arrayOf(Manifest.permission.CAMERA)
        AppPermission.LOCATION -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        AppPermission.MICROPHONE -> arrayOf(Manifest.permission.RECORD_AUDIO)
        // Android 13+. Older versions have no runtime prompt (notifications are on unless the user turned them off).
        AppPermission.NOTIFICATIONS -> if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
    }

    private fun granted(perm: String) = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    override fun status(permission: AppPermission): PermissionStatus {
        if (permission == AppPermission.NOTIFICATIONS) {
            val enabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
            if (android.os.Build.VERSION.SDK_INT < 33) return if (enabled) PermissionStatus.GRANTED else PermissionStatus.DENIED_PERMANENTLY
            if (granted(Manifest.permission.POST_NOTIFICATIONS)) return if (enabled) PermissionStatus.GRANTED else PermissionStatus.DENIED_PERMANENTLY
        }
        if (permission == AppPermission.LOCATION) {
            if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) return PermissionStatus.GRANTED
            if (granted(Manifest.permission.ACCESS_COARSE_LOCATION)) return PermissionStatus.GRANTED_APPROXIMATE
        } else if (manifestPermissions(permission).all(::granted)) {
            return PermissionStatus.GRANTED
        }
        val asked = prefs.getBoolean(askedKey(permission), false)
        if (!asked) return PermissionStatus.NOT_DETERMINED
        val activity = activityRef?.get() ?: return PermissionStatus.DENIED
        val canAskAgain = manifestPermissions(permission).any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        // After a second denial Android stops showing the dialog and the rationale flag goes false.
        return if (canAskAgain) PermissionStatus.DENIED else PermissionStatus.DENIED_PERMANENTLY
    }

    override suspend fun request(permission: AppPermission): PermissionStatus = mutex.withLock {
        val current = status(permission)
        if (current == PermissionStatus.GRANTED || current == PermissionStatus.DENIED_PERMANENTLY) return current
        if (manifestPermissions(permission).isEmpty()) return current
        val l = launcher ?: return current.also { log.w { "No activity bound; cannot prompt for $permission" } }
        val deferred = CompletableDeferred<Map<String, Boolean>>()
        pending = deferred
        prefs.edit().putBoolean(askedKey(permission), true).apply()
        log.i { "Requesting $permission" }
        l.launch(manifestPermissions(permission))
        deferred.await()
        status(permission).also { log.i { "$permission → $it" } }
    }

    override fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun askedKey(p: AppPermission) = "asked_${p.name}"
}
