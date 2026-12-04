package com.ghostnotes.shared.core

import co.touchlab.kermit.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Phase 10: what the device can afford. Ghost Notes runs on everything from 2 GB ARCore phones to tablets; the
 * caches, the 3D detail and the AR camera are sized from these facts instead of one fixed number.
 */
enum class PerformanceTier { LOW, STANDARD, HIGH }

/** Facts read once from the platform. 0 means "unknown". */
data class DeviceTraits(
    val totalMemoryMb: Int = 0,
    /** Android: the heap the system gives this app (`ActivityManager.memoryClass`). iOS: 0. */
    val appMemoryClassMb: Int = 0,
    val cpuCores: Int = 0,
    /** Android Go / `isLowRamDevice`. */
    val lowRamDevice: Boolean = false,
)

/** Limits derived from the tier. Every field is used by the code named in its comment. */
data class PerformanceBudget(
    val tier: PerformanceTier,
    /** `MediaLoader`: decoded bitmaps kept in memory. */
    val imageCacheBytes: Long,
    /** `ModelLoader`: imported models are simplified to this many triangles for AR and previews. */
    val modelTriangles: Int,
    /** `ModelLoader`: parsed models kept in memory. */
    val modelCacheEntries: Int,
    /** `ArTextureBaker`: the largest side of a ghost card texture. */
    val arTextureMaxPx: Int,
    /** ARCore camera config: the largest camera image (long side) worth asking for. */
    val arCameraMaxPx: Int,
    /** ARCore renderer: multisample anti-aliasing (0 = off). */
    val msaaSamples: Int,
)

object DevicePerformance {
    fun tier(t: DeviceTraits): PerformanceTier = when {
        t.lowRamDevice -> PerformanceTier.LOW
        t.totalMemoryMb in 1 until 3_500 -> PerformanceTier.LOW
        t.appMemoryClassMb in 1 until 192 -> PerformanceTier.LOW
        t.cpuCores in 1..4 -> PerformanceTier.LOW
        t.totalMemoryMb >= 7_500 && (t.cpuCores == 0 || t.cpuCores >= 8) -> PerformanceTier.HIGH
        else -> PerformanceTier.STANDARD
    }

    fun budget(t: DeviceTraits): PerformanceBudget {
        val tier = tier(t)
        // Never more than an eighth of the app's heap for pictures (Android); iOS has no per-app class.
        val heapCap = if (t.appMemoryClassMb > 0) t.appMemoryClassMb.toLong() * 1_048_576 / 8 else Long.MAX_VALUE
        return when (tier) {
            PerformanceTier.LOW -> PerformanceBudget(tier, minOf(24L * MB, heapCap), 20_000, 2, 512, 1280, 0)
            PerformanceTier.STANDARD -> PerformanceBudget(tier, minOf(64L * MB, heapCap), 60_000, 4, 1024, 1920, 4)
            PerformanceTier.HIGH -> PerformanceBudget(tier, minOf(128L * MB, heapCap), 120_000, 6, 1024, 1920, 4)
        }
    }

    private const val MB = 1_048_576L
}

/** The device's traits and the budget that follows (platform implementations in androidMain/iosMain). */
interface DeviceProfile {
    val traits: DeviceTraits
    val budget: PerformanceBudget get() = DevicePerformance.budget(traits)
}

class FixedDeviceProfile(override val traits: DeviceTraits = DeviceTraits(totalMemoryMb = 6_000, appMemoryClassMb = 256, cpuCores = 8)) : DeviceProfile

/** Battery saver (Android) / Low Power Mode (iOS). While on, decorative motion stops and GPS is gentler. */
interface PowerMonitor {
    val powerSaving: StateFlow<Boolean>
}

class StaticPowerMonitor(saving: Boolean = false) : PowerMonitor {
    private val state = MutableStateFlow(saving)
    override val powerSaving: StateFlow<Boolean> = state.asStateFlow()
    fun set(saving: Boolean) { state.value = saving }
}

/** How hard the system asks for memory back. */
enum class TrimLevel {
    /** The app went to the background: drop what is cheap to rebuild. */
    BACKGROUND,
    /** The system is getting low: keep only what is on screen. */
    MODERATE,
    /** Low-memory warning / about to be killed: drop every cache. */
    CRITICAL,
}

fun interface Trimmable {
    fun trim(level: TrimLevel)
}

/**
 * Phase 10: one place the platform reports memory pressure to (`Application.onTrimMemory`, iOS memory warnings).
 * Caches register here and give memory back, so the system does not have to kill the app.
 */
class MemoryPressure {
    private val log = Logger.withTag("Memory")
    // Copy-on-write: registration happens on any thread, trimming on the main thread.
    private val members = MutableStateFlow<Map<String, Trimmable>>(emptyMap())
    private val _lastLevel = MutableStateFlow<TrimLevel?>(null)
    /** The last request (diagnostics and tests). */
    val lastLevel: StateFlow<TrimLevel?> = _lastLevel.asStateFlow()

    fun register(name: String, trimmable: Trimmable) { members.update { it + (name to trimmable) } }

    fun unregister(name: String) { members.update { it - name } }

    val registered: Set<String> get() = members.value.keys

    fun trim(level: TrimLevel) {
        _lastLevel.value = level
        val list = members.value.entries.toList()
        log.i { "Trimming ${list.size} caches ($level)" }
        for ((name, m) in list) runCatching { m.trim(level) }.onFailure { log.w(it) { "Cache $name could not be trimmed" } }
    }

    companion object {
        /** Android `ComponentCallbacks2` levels → [TrimLevel] (null = nothing to do). */
        fun fromAndroidLevel(level: Int): TrimLevel? = when {
            level >= 80 -> TrimLevel.CRITICAL // TRIM_MEMORY_COMPLETE
            level >= 60 -> TrimLevel.MODERATE // TRIM_MEMORY_MODERATE
            level >= 40 -> TrimLevel.BACKGROUND // TRIM_MEMORY_BACKGROUND
            level >= 20 -> TrimLevel.BACKGROUND // TRIM_MEMORY_UI_HIDDEN
            level >= 15 -> TrimLevel.CRITICAL // TRIM_MEMORY_RUNNING_CRITICAL
            level >= 10 -> TrimLevel.MODERATE // TRIM_MEMORY_RUNNING_LOW
            level >= 5 -> TrimLevel.BACKGROUND // TRIM_MEMORY_RUNNING_MODERATE
            else -> null
        }
    }
}

/** Decorative motion and the ambient background, given the user's setting and the battery. */
object MotionPolicy {
    fun reduceMotion(userSetting: Boolean, powerSaving: Boolean): Boolean = userSetting || powerSaving

    /**
     * The atmospheric glow drifts over 24 s; a step every [AMBIENT_FRAME_MS] is invisible but costs a fraction of
     * a 60 fps redraw. With reduced motion it does not redraw at all.
     */
    fun ambientFrameMs(reduceMotion: Boolean): Long? = if (reduceMotion) null else AMBIENT_FRAME_MS

    const val AMBIENT_FRAME_MS = 125L

    /** Slow location updates (Map, Explore) may use balanced accuracy in battery saver; AR and trails stay precise. */
    fun balancedLocation(intervalMillis: Long, powerSaving: Boolean): Boolean = powerSaving && intervalMillis >= 5_000
}

/**
 * A least-recently-used cache bounded by the total [sizeOf] of its values (bytes), not by a count. Not
 * thread-safe: callers hold their own lock.
 */
class SizedLruCache<K, V>(maxSize: Long, private val sizeOf: (V) -> Long) {
    private val map = LinkedHashMap<K, V>()
    var maxSize: Long = maxSize
        private set
    var size: Long = 0
        private set
    val count: Int get() = map.size

    operator fun get(key: K): V? {
        val v = map.remove(key) ?: return null
        map[key] = v // most recent last
        return v
    }

    fun put(key: K, value: V) {
        map.remove(key)?.let { size -= sizeOf(it) }
        val s = sizeOf(value)
        // A single value larger than the whole budget is not kept (it would evict everything).
        if (s > maxSize) return
        map[key] = value
        size += s
        trimTo(maxSize)
    }

    fun trimTo(limit: Long) {
        val it = map.entries.iterator()
        while (size > limit && it.hasNext()) {
            val e = it.next()
            size -= sizeOf(e.value)
            it.remove()
        }
    }

    fun clear() { map.clear(); size = 0 }

    /** Memory pressure: [TrimLevel.BACKGROUND] halves, [TrimLevel.MODERATE] keeps a quarter, [TrimLevel.CRITICAL] empties. */
    fun trim(level: TrimLevel) = when (level) {
        TrimLevel.BACKGROUND -> trimTo(maxSize / 2)
        TrimLevel.MODERATE -> trimTo(maxSize / 4)
        TrimLevel.CRITICAL -> clear()
    }
}
