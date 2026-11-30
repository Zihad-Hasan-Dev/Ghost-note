package com.ghostnotes.android

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ghostnotes.shared.platform.AndroidMediaServices
import com.ghostnotes.shared.platform.AndroidPermissionController
import com.ghostnotes.ui.GhostNotesApp
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {
    private val permissionController: AndroidPermissionController by inject()
    private val mediaServices: AndroidMediaServices by inject()
    private val opens: com.ghostnotes.shared.platform.OpenRequestBus by inject()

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
