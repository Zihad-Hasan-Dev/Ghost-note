package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.DeviceProfile
import com.ghostnotes.shared.core.DeviceTraits
import com.ghostnotes.shared.core.MemoryPressure
import com.ghostnotes.shared.core.PowerMonitor
import com.ghostnotes.shared.core.TrimLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoPowerStateDidChangeNotification
import platform.Foundation.isLowPowerModeEnabled
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification

/** Phase 10: physical memory and cores of this iPhone/iPad (iOS has no per-app heap class). */
class IosDeviceProfile : DeviceProfile {
    override val traits: DeviceTraits = DeviceTraits(
        totalMemoryMb = (NSProcessInfo.processInfo.physicalMemory / 1_048_576uL).toInt(),
        cpuCores = NSProcessInfo.processInfo.activeProcessorCount.toInt(),
    )

    init {
        Logger.withTag("Device").i { "Device: $traits → ${budget.tier}" }
    }
}

/** Phase 10: Low Power Mode, followed through `NSProcessInfoPowerStateDidChangeNotification`. */
class IosPowerMonitor : PowerMonitor {
    private val state = MutableStateFlow(NSProcessInfo.processInfo.isLowPowerModeEnabled())
    override val powerSaving: StateFlow<Boolean> = state.asStateFlow()

    init {
        NSNotificationCenter.defaultCenter.addObserverForName(NSProcessInfoPowerStateDidChangeNotification, null, NSOperationQueue.mainQueue) { _ ->
            state.value = NSProcessInfo.processInfo.isLowPowerModeEnabled()
        }
    }
}

/** Forwards iOS memory warnings to the shared caches. */
fun installIosMemoryWarnings(pressure: MemoryPressure) {
    NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidReceiveMemoryWarningNotification, null, NSOperationQueue.mainQueue) { _ ->
        pressure.trim(TrimLevel.CRITICAL)
    }
}
