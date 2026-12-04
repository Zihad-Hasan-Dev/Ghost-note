package com.ghostnotes.android

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.ghostnotes.shared.platform.AndroidMediaServices
import com.ghostnotes.shared.platform.AndroidPermissionController
import com.ghostnotes.ui.GhostNotesApp
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {
    private val permissionController: AndroidPermissionController by inject()
    private val mediaServices: AndroidMediaServices by inject()
    private val opens: com.ghostnotes.shared.platform.OpenRequestBus by inject()
    private val securePrefs: com.ghostnotes.shared.domain.security.SecurePreferences by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Must run before the activity reaches STARTED: it registers the permission result launcher.
        permissionController.bind(this)
        // Same rule for the camera, photo picker and "Save as" launchers.
        mediaServices.bind(this)
        // Phase 9: the biometric prompt needs the current activity.
        runCatching { org.koin.core.context.GlobalContext.get().getOrNull<com.ghostnotes.shared.platform.AndroidBiometrics>()?.bind(this) }
        // Phase 9 privacy screen: FLAG_SECURE blanks the recent-apps thumbnail and blocks screenshots while it is on.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.CREATED) {
                securePrefs.settings.collect { s ->
                    if (s.privacyScreen) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
        setContent { GhostNotesApp() }
        handleOpen(intent)
    }

    // A tapped notification (time capsule, memory) opens its ghost.
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleOpen(intent)
    }

    private fun handleOpen(intent: android.content.Intent?) {
        intent?.getStringExtra(com.ghostnotes.shared.platform.AndroidLocalNotifier.EXTRA_OPEN_OBJECT)?.let {
            intent.removeExtra(com.ghostnotes.shared.platform.AndroidLocalNotifier.EXTRA_OPEN_OBJECT)
            opens.request(it)
        }
    }
}
