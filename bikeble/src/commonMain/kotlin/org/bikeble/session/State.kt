package org.bikeble.session

import org.bikeble.model.ActivitySummary
import org.bikeble.model.BatteryStatus
import org.bikeble.model.DeviceDateTime
import org.bikeble.model.DeviceInfo
import org.bikeble.model.DisplayLanguage
import org.bikeble.model.DistanceUnit
import org.bikeble.model.TaillightMode
import org.bikeble.transport.BondState

/** Where [BikeComputer] is in its connection lifecycle. */
public enum class Phase {
    DISCONNECTED,
    CONNECTING,

    /** Sending the pairing messages and waiting for the OS to bond. */
    PAIRING,

    /** Subscribing to notifications and reading device info. */
    INITIALIZING,

    /** Fully set up; commands and sync are available. */
    READY,

    /** Connected, but initialisation failed (see [DeviceState.lastError]). Call [BikeComputer.reinitialize]. */
    FAILED,
}

public data class DeviceState(
    val phase: Phase = Phase.DISCONNECTED,
    val bond: BondState = BondState.UNKNOWN,
    val battery: BatteryStatus? = null,
    val info: DeviceInfo? = null,
    val isSyncing: Boolean = false,
    val lastError: BikeException? = null,
) {
    val isReady: Boolean get() = phase == Phase.READY
}

/** Settings to change. `null` means "leave as is". Only fields that differ from the device are written. */
public data class DeviceSettings(
    val language: DisplayLanguage? = null,
    val distanceUnit: DistanceUnit? = null,
    val taillight: TaillightMode? = null,
    val wheelCode: Int? = null,
    val vibrateToWake: Boolean? = null,
)

public enum class Direction { SENT, RECEIVED }

/** Side-channel notifications. State changes are in [BikeComputer.state]; these are for diagnostics. */
public sealed interface BikeEvent {
    /** Emitted for every frame when [BikeConfig.captureRawFrames] is on. */
    public class RawFrame(
        public val direction: Direction,
        public val characteristic: String,
        public val bytes: ByteArray,
        public val timestampMillis: Long,
    ) : BikeEvent

    public data object PairingCompleted : BikeEvent

    /** The device asked the phone to hang up the current call (status 9). The phone app decides whether it can. */
    public data object HangUpRequested : BikeEvent

    /** Something unexpected but survivable happened (bad CRC, dropped chunk, unknown status...). */
    public class Warning(public val message: String) : BikeEvent
}

/** Progress of [BikeComputer.sync]. */
public sealed interface SyncProgress {
    public data object Started : SyncProgress

    /** The summary phase finished: [received] summaries were stored this run. */
    public data class SummariesReceived(val received: Int) : SyncProgress

    /** [total] rides are waiting to be downloaded. */
    public data class Planned(val total: Int) : SyncProgress

    public data class ActivityStarted(val activity: ActivitySummary, val index: Int, val total: Int) : SyncProgress

    /** [envelopesDone] of [envelopesTotal] envelopes of the current ride are stored. */
    public data class ActivityProgress(val activity: DeviceDateTime, val envelopesDone: Int, val envelopesTotal: Int) : SyncProgress

    public data class ActivityCompleted(val activity: DeviceDateTime) : SyncProgress

    public data class ActivityFailed(val activity: DeviceDateTime, val reason: BikeException) : SyncProgress

    /**
     * The device has the ride's summary but no recorded data for it (it purges the detail of its oldest rides when its
     * memory fills up). Not an error and not retried; see [org.bikeble.store.SyncStore.markDataUnavailable].
     */
    public data class ActivityDataUnavailable(val activity: DeviceDateTime) : SyncProgress

    public data class Finished(val downloaded: Int, val failed: Int, val unavailable: Int = 0) : SyncProgress
}

/** Final tally of [BikeComputer.syncToCompletion]. */
public data class SyncResult(val downloaded: Int, val failed: Int, val failures: List<BikeException>, val unavailable: Int = 0)

/** Progress of [BikeComputer.uploadRoute] and [BikeComputer.updateAgps]. */
public sealed interface TransferProgress {
    /** The device was told to expect [totalPackets] packets. */
    public data class Started(val totalPackets: Int) : TransferProgress

    /** The device went quiet, or said it timed out; the transfer was announced again (attempt [attempt] of [max]) and should resume. */
    public data class Retrying(val attempt: Int, val max: Int) : TransferProgress

    /** The device has been given [sent] of [total] packets (each counted once, even if it asked for one again). */
    public data class Sending(val sent: Int, val total: Int) : TransferProgress

    /** The device confirmed it received everything. */
    public data object Finished : TransferProgress
}
