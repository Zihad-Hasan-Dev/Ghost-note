package com.ghostnotes.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.app.AppInitializer
import com.ghostnotes.shared.app.StartupState
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.ui.designsystem.ErrorState
import com.ghostnotes.ui.designsystem.GhostBackground
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.navigation.GhostAppShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/**
 * Runs [AppInitializer] once and exposes the result. It lives in a ViewModel, so a configuration
 * change (such as rotating the screen) does not run startup again.
 */
class StartupViewModel(private val initializer: AppInitializer, settings: SettingsRepository) : ViewModel() {
    private val _state = MutableStateFlow<StartupState>(StartupState.Starting)
    val state: StateFlow<StartupState> = _state.asStateFlow()
    val settings: StateFlow<AppSettings> = settings.settings

    init { start() }

    fun start() {
        _state.value = StartupState.Starting
        viewModelScope.launch { _state.value = initializer.initialize() }
    }
}

/** The single root composable shared by Android (MainActivity) and iOS (MainViewController). */
@Composable
fun GhostNotesApp() {
    val vm: StartupViewModel = koinViewModel()
    val startup by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()

    GhostTheme(reduceMotion = settings.reduceMotion) {
        GhostBackground {
            Crossfade(targetState = startup::class, label = "startup") { phase ->
                when (phase) {
                    StartupState.Starting::class -> Splash()
                    StartupState.Failed::class -> {
                        val failed = startup as? StartupState.Failed
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            ErrorState(
                                title = "Ghost Notes couldn't start",
                                message = (failed?.error?.message ?: "Unknown error") +
                                    ". Your data has not been changed. Try again, or restart the app if this keeps happening.",
                                details = failed?.error?.cause?.message,
                                onRetry = vm::start,
                            )
                        }
                    }
                    else -> GhostAppShell()
                }
            }
        }
    }
}

@Composable
private fun Splash() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(GhostIcons.Ghost, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
        Text("Ghost Notes", style = MaterialTheme.typography.headlineMedium)
        LoadingState("Preparing your ghost layer…")
    }
}
