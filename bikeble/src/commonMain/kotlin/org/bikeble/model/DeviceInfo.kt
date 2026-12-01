package org.bikeble.model

/**
 * Snapshot of the device's configuration and identity, parsed from the device-info response
 * (command-response status `0x01`). See `docs/protocol/05-device-info.md`.
 *
 * Enum fields are `null` when the device reported a code this library does not know.
 */
public data class DeviceInfo(
    /** Three firmware bytes packed as `(b2 shl 16) or (b3 shl 8) or b4`; each byte is binary-coded decimal (see [firmwareString]). */
    val firmwareVersion: Int,
    /** Meaning unknown. */
    val frequency: Int,
    val language: DisplayLanguage?,
    val backlight: Int,
    val batteryPercent: Int,
    val taillight: TaillightMode?,
    val mute: Boolean,
    val hasGps: Boolean,
    val distanceUnit: DistanceUnit?,
    val hardwareType: HardwareType?,
    val brand: Brand,
    /** Wheel-size code, see [WheelSizes]. */
    val wheelCode: Int,
    val allowsNotifications: Boolean,
    /** Meaning unknown. */
    val favoriteCadence: Int,
    val vibrateToWake: Boolean,
) {
    /**
     * `major.minor.patch` rendering of [firmwareVersion]. Each byte is BCD, as the official app reads it: a device
     * that sends `01 00 15` runs firmware 1.0.15, not 1.0.21. A byte that is not valid BCD is shown as plain decimal.
     */
    val firmwareString: String
        get() = listOf(16, 8, 0).joinToString(".") { shift ->
            val b = (firmwareVersion shr shift) and 0xFF
            val hi = b shr 4
            val lo = b and 0xF
            (if (hi <= 9 && lo <= 9) hi * 10 + lo else b).toString()
        }
}

/** Battery level reported by the sensor characteristic. */
public data class BatteryStatus(val percent: Int, val charging: Boolean)
