package com.ghostnotes.ui.feature.ar

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ghostnotes.shared.domain.spatial.ar.ArEngine

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
actual fun ArViewport(engine: ArEngine, modifier: Modifier) {
    val activity = LocalContext.current.findActivity()
    if (activity == null) {
        Box(modifier.background(Color.Black))
        return
    }
    val view = remember(engine, activity) { engine.createView(activity) as? View }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(engine, activity, lifecycle) {
        var resumed = false
        // ARCore wants resume/pause from the Activity's onResume/onPause, which is exactly this.
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (!resumed) { resumed = true; engine.onHostResumed(activity) }
                Lifecycle.Event.ON_PAUSE -> if (resumed) { resumed = false; engine.onHostPaused() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (resumed) engine.onHostPaused()
        }
    }
    if (view != null) AndroidView(factory = { view }, modifier = modifier) else Box(modifier.background(Color.Black))
}

/** Lets the screen start the AR runtime install flow, which needs the Activity. */
@Composable
actual fun rememberArInstallAction(engine: ArEngine): () -> Unit {
    val activity = LocalContext.current.findActivity()
    return remember(engine, activity) { { activity?.let { engine.requestInstall(it) } } }
}
