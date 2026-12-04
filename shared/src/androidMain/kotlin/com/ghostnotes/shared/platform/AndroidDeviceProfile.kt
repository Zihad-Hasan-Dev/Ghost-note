package com.ghostnotes.shared.platform

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.DeviceProfile
import com.ghostnotes.shared.core.DeviceTraits
import com.ghostnotes.shared.core.PowerMonitor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Phase 10: memory, heap class and cores of this Android device, read once. */
class AndroidDeviceProfile(context: Context) : DeviceProfile {
    override val traits: DeviceTraits = run {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        DeviceTraits(
            totalMemoryMb = (info.totalMem / 1_048_576L).toInt(),
            appMemoryClassMb = am?.memoryClass ?: 0,
            cpuCores = Runtime.getRuntime().availableProcessors(),
            lowRamDevice = am?.isLowRamDevice == true,
        )
    }

    init {
        Logger.withTag("Device").i { "Device: $traits → ${budget.tier}" }
    }
}

/** Phase 10: Android battery saver, followed live through `ACTION_POWER_SAVE_MODE_CHANGED`. */
class AndroidPowerMonitor(context: Context) : PowerMonitor {
    private val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val state = MutableStateFlow(power?.isPowerSaveMode == true)
    override val powerSaving: StateFlow<Boolean> = state.asStateFlow()

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                state.value = power?.isPowerSaveMode == true
                Logger.withTag("Power").i { "Battery saver ${if (state.value) "on" else "off"}" }
            }
        }
        // A protected system broadcast: no other app can send it, so the receiver is not exported.
        runCatching {
            ContextCompat.registerReceiver(context.applicationContext, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { Logger.withTag("Power").w(it) { "Battery saver changes cannot be followed" } }
    }
}
