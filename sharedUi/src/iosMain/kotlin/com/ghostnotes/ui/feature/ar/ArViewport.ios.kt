package com.ghostnotes.ui.feature.ar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIView

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun ArViewport(engine: ArEngine, modifier: Modifier) {
    val view = remember(engine) { engine.createView(Unit) as? UIView }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(engine, lifecycle) {
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (!resumed) { resumed = true; engine.onHostResumed(Unit) }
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
    if (view != null) UIKitView(factory = { view }, modifier = modifier) else Box(modifier.background(Color.Black))
}

/** ARKit is part of iOS; there is nothing to install. */
@Composable
actual fun rememberArInstallAction(engine: ArEngine): () -> Unit = remember(engine) { { engine.requestInstall(Unit) } }
