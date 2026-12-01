package org.bikeble.model

/**
 * Summary of one recorded ride, as sent by the device during the "summaries" phase of a sync.
 *
 * Units of [sampleRate], [totalDistance], [totalTime] and [climbHeight] are **unverified**; see
 * `docs/protocol/10-open-questions.md`. Values are exposed exactly as the device sent them.
 */
public data class ActivitySummary(
    /** Identifies the activity. The device addresses rides by this exact value. */
    val stopTime: DeviceDateTime,
    val startTime: DeviceDateTime,
    val sampleRate: Int,
    val totalDistance: Long,
    val totalTime: Long,
    val climbHeight: Int,
    /** Field at offset 26 of the summary fragment; meaning unknown. */
    val unknown: Int,
    val sampleCount: Int,
)

/**
 * One recorded point of a ride, from the "samples" phase of a sync.
 *
 * Position is decoded as `S DD dd dd dd`: bit 7 of the first byte is the sign, and four BCD bytes give `DD.dddddd`
 * degrees (verified against a real device, including the all-`0x99` "no fix" value). Longitudes of 100° or more
 * are presumed to use the low bits of the first byte and are **unverified**; [rawPosition] retains the ten undecoded
 * bytes so applications can re-interpret them.
 */
public data class DataSample(
    val time: DeviceDateTime,
    /** Fragment type: `1` first sample of the ride, `2` an ordinary sample, `3` the last sample (seen on hardware). */
    val sampleType: Int,
    /** Latitude in micro-degrees, or `null` if the device reported no valid fix. */
    val latitudeMicroDegrees: Int?,
    /** Longitude in micro-degrees, or `null` if the device reported no valid fix. */
    val longitudeMicroDegrees: Int?,
    val altitude: Int,
    val averageSpeed: Int,
    val maxSpeed: Int,
    val distanceFromStart: Long,
    val averageCadence: Int,
    val maxCadence: Int,
    val averageHeartRate: Int,
    val maxHeartRate: Int,
    /** Lowercase hex of the 10 undecoded position bytes (latitude then longitude). */
    val rawPosition: String,
) {
    val latitude: Double? get() = latitudeMicroDegrees?.let { it / 1_000_000.0 }
    val longitude: Double? get() = longitudeMicroDegrees?.let { it / 1_000_000.0 }

    /** `true` when a valid, non-(0,0) position was reported. */
    val hasFix: Boolean
        get() = latitudeMicroDegrees != null && longitudeMicroDegrees != null &&
            !(latitudeMicroDegrees == 0 && longitudeMicroDegrees == 0)
}
