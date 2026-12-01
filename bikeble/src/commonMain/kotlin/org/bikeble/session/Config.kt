package org.bikeble.session

import org.bikeble.model.LocalTimeSnapshot
import org.bikeble.model.systemLocalTime

/** Severity for [BikeLogger]. */
public enum class LogLevel { DEBUG, INFO, WARN, ERROR }

/** Receives diagnostic messages. Pass one that forwards to `Log`/`os_log`; the default discards them. */
public fun interface BikeLogger {
    public fun log(level: LogLevel, message: String)

    public companion object {
        public val None: BikeLogger = BikeLogger { _, _ -> }
    }
}

/**
 * Ready-made loggers. (Swift cannot see the companion object of an interface, so this is where Swift callers find
 * the no-op logger: `BikeLoggers.shared.none`.)
 */
public object BikeLoggers {
    public val none: BikeLogger get() = BikeLogger.None
}

/**
 * Tunables for [BikeComputer].
 *
 * @property deviceName name written to the device during pairing so it can show which phone it is paired with.
 * @property captureRawFrames emit a [BikeEvent.RawFrame] for every byte sequence sent or received. Intended
 * for producing the packet captures requested in `docs/protocol/10-open-questions.md`.
 */
public class BikeConfig(
    public val deviceName: String = "Phone",
    public val commandTimeoutMillis: Long = 5_000,
    public val deviceInfoAttempts: Int = 3,
    public val pairingTimeoutMillis: Long = 60_000,
    /** A sync phase fails if the device is silent this long. */
    public val syncIdleTimeoutMillis: Long = 15_000,
    /**
     * During a transfer to the device (route, A-GPS data), how long the device may stay silent before the phone announces the
     * transfer again. A device that has lost its place resumes from the packet it still needs.
     */
    public val transferRetryAfterMillis: Long = 6_000,
    /** How many times in a row the transfer is announced again, without any progress in between, before it fails. */
    public val transferMaxRetries: Int = 5,
    /**
     * How long to wait for the device's first request for a packet after announcing a transfer. Longer than [transferRetryAfterMillis]
     * because a device may first have to clear the space it will store the data in.
     */
    public val transferStartTimeoutMillis: Long = 60_000,
    public val captureRawFrames: Boolean = false,
    public val logger: BikeLogger = BikeLogger.None,
    /** Source of the phone's local time for clock sync and sync requests. */
    public val localTime: () -> LocalTimeSnapshot = ::systemLocalTime,
) {
    public companion object {
        /** All defaults except the phone name. (Swift cannot use Kotlin default arguments, so call this.) */
        public fun defaults(deviceName: String = "Phone"): BikeConfig = BikeConfig(deviceName = deviceName)
    }
}
