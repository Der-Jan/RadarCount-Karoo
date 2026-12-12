package io.github.aryeh95.radarcount.engine

import android.content.Context
import android.util.Log
import io.github.aryeh95.radarcount.data.SettingsRepository
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.OnStreamState
import io.hammerhead.karooext.models.StreamState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Listens to the Karoo's RADAR stream and turns each packet into the
 * [status] the fields show, the ride's pass count and the nearest car's
 * closing speed, with [TargetTracker] deciding what counts as a pass.
 *
 * Every stream event is handled on the SDK's callback thread under one
 * lock, so two packets delivered back to back can never be applied out
 * of order or half-applied.
 */
class RadarFeed(
    private val karoo: KarooSystemService,
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: SettingsRepository
) {
    data class Speed(val closingMps: Double?, val absoluteMps: Double? = null)

    // Include a sequence so repeated clear frames still reach the Karoo sensor.
    internal data class RearVueFrame(val address: String, val packet: RadarPacket, val sequence: Long)

    private val _rearVueFrame = MutableStateFlow<RearVueFrame?>(null)
    internal val rearVueFrame: StateFlow<RearVueFrame?> = _rearVueFrame.asStateFlow()
    private var rearVueSequence = 0L

    private companion object {
        const val TAG = "RadarFeed"
    }

    private val parser = RadarParser(
        levelKey = DataType.Field.RADAR_THREAT_LEVEL,
        errorKey = DataType.Field.RADAR_ERROR,
        rangeKeys = with(DataType.Field) {
            listOf(
                RADAR_TARGET_1_RANGE, RADAR_TARGET_2_RANGE, RADAR_TARGET_3_RANGE, RADAR_TARGET_4_RANGE,
                RADAR_TARGET_5_RANGE, RADAR_TARGET_6_RANGE, RADAR_TARGET_7_RANGE, RADAR_TARGET_8_RANGE,
            )
        },
    )
    private val targetTracker = TargetTracker()
    private val lock = Any()
    /** The RADAR stream's consumer id while it is open. Read and written under [lock]. */
    private var streamId: String? = null
    private var bleJob: Job? = null
    private var active = false
    private var sourceGeneration = 0
    private var rearVueAddress: String? = null
    private var lastRadarRiderSpeed: Pair<Double, Long>? = null
    /** Remembers whether the current source has been live so a later dropout reads as Lost. */
    private var heardRadar = false
    /** False while the ride is paused: passes are still tracked but not counted, since the FIT file cannot carry them. */
    @Volatile private var countingEnabled = true

    private val _status = MutableStateFlow<RadarStatus>(RadarStatus.Off)
    val status: StateFlow<RadarStatus> = _status.asStateFlow()

    private val _rearVueLinkDetail = MutableStateFlow<String?>(null)
    val rearVueLinkDetail: StateFlow<String?> = _rearVueLinkDetail.asStateFlow()

    private val _rearVueLightControl = MutableStateFlow<RearVueLightControl?>(null)
    internal val rearVueLightControl = _rearVueLightControl.asStateFlow()

    private val _rearVueBatteryPercent = MutableStateFlow<Int?>(null)
    internal val rearVueBatteryPercent = _rearVueBatteryPercent.asStateFlow()

    /**
     * The last packet while the radar is up, for the FIT file; null after
     * an error, a dropout or [stop]. A Searching spell keeps it.
     */
    @Volatile var packet: RadarPacket? = null
        private set

    /**
     * The ranges of the cars being tracked after the last packet, counted cars' ghosts left out
     * (see [TargetTracker.trackedRangesM]); empty with [packet]. The FIT file's range field
     * comes from these rather than the raw packet, so the site counts each car once.
     */
    @Volatile var trackedRangesM: List<Int> = emptyList()
        private set

    /** Vehicles that have passed the rider this ride. */
    private val _passCount = MutableStateFlow(0)
    val passCount: StateFlow<Int> = _passCount.asStateFlow()

    private val _speed = MutableStateFlow(Speed(null))
    val speed: StateFlow<Speed> = _speed.asStateFlow()

    private val _sizeCounts = MutableStateFlow<Map<VehicleSize, Int>>(emptyMap())
    val sizeCounts: StateFlow<Map<VehicleSize, Int>> = _sizeCounts.asStateFlow()

    private val _nearestSize = MutableStateFlow<VehicleSize?>(null)
    val nearestSize: StateFlow<VehicleSize?> = _nearestSize.asStateFlow()

    /**
     * The last pass and its speed (see [TargetTracker.lastPass]), or null.
     * Published while the ride is paused too; null after a radar error,
     * disconnect, search, stop or ride reset.
     */
    private val _lastPass = MutableStateFlow<TargetTracker.Pass?>(null)
    val lastPass: StateFlow<TargetTracker.Pass?> = _lastPass.asStateFlow()

    // Diagnostics written to the FIT file in beta builds so a missed count can
    // be explained from the ride file rather than reconstructed.
    /** Times the tracker was wiped by a radar error or disconnect this ride. */
    @Volatile var trackerClears = 0
        private set
    private val packetsSinceRead = AtomicInteger(0)
    /** The rider's speed in m/s, recorded with each pass so a held absolute speed does not drift. */
    @Volatile var riderSpeedMps = 0.0
    /** Last heading fed to the tracker, or -1 if none yet. */
    @Volatile var lastHeadingDeg = -1.0
        private set

    /** Packets received since the previous call; the FIT writer calls this once a second. */
    fun takePacketCount(): Int = packetsSinceRead.getAndSet(0)
    val turnCount: Int get() = targetTracker.turnCount
    val rejectedTurnedAway: Int get() = targetTracker.rejectedTurnedAway
    val rejectedCrossingAfterTurn: Int get() = targetTracker.rejectedCrossingAfterTurn
    val rejectedNotPass: Int get() = targetTracker.rejectedNotPass

    /** Route tracker trace lines to a sink (a file, in beta builds). */
    fun setTrace(sink: ((String) -> Unit)?) {
        targetTracker.trace = sink
    }

    /** Select one source so the same vehicles cannot be counted by both feeds. */
    fun selectRearVue(address: String?) = synchronized(lock) {
        if (rearVueAddress == address) return@synchronized
        rearVueAddress = address
        heardRadar = false
        if (active) {
            closeSource()
            openSource()
        }
    }

    fun start() = synchronized(lock) {
        if (active) return@synchronized
        active = true
        openSource()
    }

    fun stop() = synchronized(lock) {
        if (!active) return@synchronized
        active = false
        closeSource()
    }

    private fun openSource() {
        val generation = sourceGeneration
        val address = rearVueAddress
        if (address == null) {
            streamId = karoo.addConsumer(OnStreamState.StartStreaming(DataType.Type.RADAR)) { event: OnStreamState ->
                synchronized(lock) {
                    if (sourceGeneration == generation) onStreamState(event.state)
                }
            }
            return
        }

        _status.value = RadarStatus.Searching
        bleJob = scope.launch(Dispatchers.IO) {
            var lastFailure: String? = null
            while (isActive) {
                var stage = "Bluetooth connection"
                try {
                    RearVueBluetooth.stream(
                        context = context,
                        address = address,
                        readLightMode = { settings.rearVueLightMode(address) },
                        saveLightMode = { settings.saveRearVueLightMode(address, it) },
                        onStage = { nextStage ->
                            stage = nextStage
                            synchronized(lock) {
                                if (sourceGeneration == generation && lastFailure == null) {
                                    _rearVueLinkDetail.value = nextStage
                                }
                            }
                        },
                        onBatteryPercent = { percent ->
                            synchronized(lock) {
                                if (sourceGeneration == generation) _rearVueBatteryPercent.value = percent
                            }
                        },
                        onLightControl = { control ->
                            synchronized(lock) {
                                if (sourceGeneration == generation) _rearVueLightControl.value = control
                            }
                        }
                    ) { measurement ->
                        synchronized(lock) {
                            if (sourceGeneration == generation) {
                                if (measurement is RearVuePacket.Targets) {
                                    lastFailure = null
                                    _rearVueLinkDetail.value = null
                                }
                                onRearVuePacket(address, measurement)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "RearVue connection ended during $stage", e)
                    lastFailure = "$stage: ${e.message ?: e.javaClass.simpleName}"
                    synchronized(lock) {
                        if (sourceGeneration == generation) {
                            val status = if (heardRadar) RadarStatus.Lost else RadarStatus.Searching
                            forgetTargets(status, fault = packet != null)
                            _rearVueLinkDetail.value = lastFailure
                        }
                    }
                }
                delay(3_000)
            }
        }
    }

    private fun closeSource() {
        sourceGeneration++
        streamId?.let { karoo.removeConsumer(it) }
        streamId = null
        bleJob?.cancel()
        bleJob = null
        _rearVueLinkDetail.value = null
        _rearVueLightControl.value = null
        forgetTargets(RadarStatus.Off, fault = false)
    }

    private fun onStreamState(state: StreamState) {
        when (state) {
            is StreamState.Streaming -> onPacket(state.dataPoint.values)
            is StreamState.NotAvailable -> forgetTargets(if (heardRadar) RadarStatus.Lost else RadarStatus.Off, fault = true)
            is StreamState.Searching -> {
                // Passes during the dropout go unrecorded: no stale held speed after it.
                targetTracker.dropPass()
                _lastPass.value = null
                _status.value = RadarStatus.Searching
            }
            // Nothing to show until it streams, searches or fails.
            is StreamState.Idle -> Unit
        }
    }

    private fun onPacket(values: Map<String, Double>) {
        packetsSinceRead.incrementAndGet()
        parser.errorCode(values)?.let { code ->
            Log.w(TAG, "Radar sent error code $code")
            forgetTargets(RadarStatus.Lost, fault = true)
            return
        }
        val next = parser.parse(values)
        val passed = targetTracker.update(next.rangesM, Clock.nowMs(), next.level, riderMps = riderSpeedMps)
        publish(next, passed)
    }

    private fun onRearVuePacket(address: String, measurement: RearVuePacket) {
        val now = Clock.nowMs()
        if (measurement is RearVuePacket.RiderSpeed) {
            lastRadarRiderSpeed = measurement.mps to now
            return
        }
        val targets = (measurement as RearVuePacket.Targets).targets
        val behind = targets.filter { it.distanceM >= 0.0 }.distinctBy { it.id }
        val level = if (behind.isEmpty()) 0 else 1
        val next = RadarPacket(level, behind.map { it.distanceM.toInt().coerceAtLeast(1) })
        val riderSpeed = lastRadarRiderSpeed?.takeIf { now - it.second <= 5_000 }?.first ?: riderSpeedMps
        val passed = targetTracker.updateBle(behind, now, level, riderSpeed)
        packetsSinceRead.incrementAndGet()
        _nearestSize.value = targetTracker.nearestSize().takeIf { behind.isNotEmpty() }
        publish(next, passed)
        _rearVueFrame.value = RearVueFrame(address, next, ++rearVueSequence)
    }

    private fun publish(next: RadarPacket, passed: Int) {
        if (passed > 0 && countingEnabled) {
            _passCount.value += passed
            if (targetTracker.passedSizes.isNotEmpty()) {
                _sizeCounts.value = _sizeCounts.value.toMutableMap().apply {
                    for (size in targetTracker.passedSizes) put(size, getOrDefault(size, 0) + 1)
                }
            }
            Log.d(TAG, "Counted $passed, ride total ${_passCount.value}")
        }
        _speed.value = Speed(targetTracker.nearestClosingSpeedMps(), targetTracker.nearestAbsoluteSpeedMps())
        _lastPass.value = targetTracker.lastPass
        packet = next
        trackedRangesM = targetTracker.trackedRangesM()
        heardRadar = true
        _status.value = RadarStatus.Live.of(next)
    }

    /**
     * Drop every tracked target and what was shown from them. [fault] marks
     * an error or dropout, which the FIT diagnostics count.
     */
    private fun forgetTargets(status: RadarStatus, fault: Boolean) {
        packet = null
        _rearVueFrame.value = null
        _rearVueBatteryPercent.value = null
        trackedRangesM = emptyList()
        targetTracker.clear()
        if (fault) trackerClears++
        _speed.value = Speed(null)
        lastRadarRiderSpeed = null
        _nearestSize.value = null
        _lastPass.value = null
        _status.value = status
    }

    /** Count passes (true) or only track them (false, while the ride is paused). */
    fun setCountingEnabled(enabled: Boolean) {
        countingEnabled = enabled
    }

    /** Feed the rider's heading so the tracker can tell a turn from a pass. */
    fun updateHeading(degrees: Double) {
        lastHeadingDeg = degrees
        synchronized(lock) { targetTracker.updateHeading(degrees, Clock.nowMs()) }
    }

    /** Change how eager the pass counter is. Takes effect on the next packet. */
    fun setSensitivity(closeThresholdM: Int) {
        targetTracker.closeThresholdM = closeThresholdM
    }

    /** Reset the ride pass count (start of a new ride). */
    fun resetPassCounts() {
        synchronized(lock) {
            targetTracker.clear()
            trackedRangesM = emptyList()
            targetTracker.resetHeading()
            targetTracker.resetDiagnostics()
            trackerClears = 0
            _passCount.value = 0
            _sizeCounts.value = emptyMap()
            _speed.value = Speed(null)
            _nearestSize.value = null
            _lastPass.value = null
        }
    }
}
