package org.bikeble.protocol

import org.bikeble.model.Brand
import org.bikeble.model.DeviceInfo
import org.bikeble.model.DisplayLanguage
import org.bikeble.model.DistanceUnit
import org.bikeble.model.HardwareType
import org.bikeble.model.TaillightMode

/** Status codes of frames received on the command-response characteristic (byte 1). */
public object ResponseStatus {
    public const val DEVICE_INFO: Int = 1
    public const val AGPS_INFO: Int = 2
    public const val DEVICE_INFO_EXT: Int = 4
    public const val OTA_WRITE_RESPONSE: Int = 6
    public const val OTA: Int = 7
    public const val SYNC_DATA: Int = 8
    public const val PHONE: Int = 9
}

/**
 * A validated frame from the command-response characteristic (`…CD24`).
 * See `docs/protocol/05-device-info.md` and `08-activity-sync.md`.
 */
public sealed interface CommandResponse {
    /** Value of byte 1. */
    public val status: Int

    /** Device configuration (status 1). Sent in answer to [Commands.requestDeviceInfo]. */
    public data class DeviceInfoResponse(val info: DeviceInfo) : CommandResponse {
        override val status: Int get() = ResponseStatus.DEVICE_INFO
    }

    /**
     * Status 8: the device has finished a sync phase (no more envelopes will follow), or has nothing to send.
     *
     * Layout, from two real captures: byte 2 [kind] was `1` both times (meaning unknown); byte 3 is the [resultCode]
     * (`0` after a completed ride download, `2` when the device had nothing new); bytes 4-5 are a little-endian
     * [envelopeCount] (47 for the 279-sample ride that was just sent, 0 when there was nothing). The error values 16
     * (busy), 17 (not found) and 21 (timeout) come from a comment in the original source and are still **unverified**.
     * The original app ignored all of these bytes.
     */
    public data class SyncComplete(val kind: Int, val resultCode: Int, val envelopeCount: Int, val payload: ByteArray) : CommandResponse {
        override val status: Int get() = ResponseStatus.SYNC_DATA

        /** `true` if [resultCode] is one of the known error codes. */
        val isKnownError: Boolean get() = resultCode in KNOWN_ERROR_CODES

        /** `true` for result `0`, which a real device sent after a completed ride download. */
        val isSuccess: Boolean get() = resultCode == SUCCESS

        /** `true` for result `2`: the device had no ride to report (everything was already downloaded). Not an error. */
        val isNothingNew: Boolean get() = resultCode == NOTHING_NEW

        override fun equals(other: Any?): Boolean =
            other is SyncComplete && kind == other.kind && resultCode == other.resultCode && envelopeCount == other.envelopeCount &&
                payload.contentEquals(other.payload)

        override fun hashCode(): Int = 31 * (31 * (31 * kind + resultCode) + envelopeCount) + payload.contentHashCode()

        public companion object {
            public const val SUCCESS: Int = 0
            public const val NOTHING_NEW: Int = 2
            public const val ERROR_BUSY: Int = 16
            public const val ERROR_NOT_FOUND: Int = 17
            public const val ERROR_TIMEOUT: Int = 21
            internal val KNOWN_ERROR_CODES = setOf(ERROR_BUSY, ERROR_NOT_FOUND, ERROR_TIMEOUT)
        }
    }

    /**
     * Status 2: how fresh the device's A-GPS (satellite prediction) data is. [epochSeconds] is when the data was
     * produced, as a little-endian u32 at bytes 2-5 (0 if the device has none). The official app warned at 12 days.
     * Layout from the official app's native parser; never seen on a real device (**inferred**).
     */
    public data class AgpsInfo(val epochSeconds: Long) : CommandResponse {
        override val status: Int get() = ResponseStatus.AGPS_INFO
    }

    /**
     * Status 4: identity and lifetime counters. Layout from the official app's native parser (**inferred**, the field
     * names are the app's): bytes 2-7 the Bluetooth address, a u32 at 8 the [warrantyEpochSeconds] ("guarantee time"), a u16 at 12 the
     * [totalDistanceKm] and a u24 at 14 the [totalTimeMinutes] (minutes: a real unit showed 5,229 for 2,446 km, which is 87 hours at 28 km/h).
     */
    public data class ExtendedInfo(
        val address: ByteArray,
        val warrantyEpochSeconds: Long,
        val totalDistanceKm: Int,
        val totalTimeMinutes: Int,
    ) : CommandResponse {
        override val status: Int get() = ResponseStatus.DEVICE_INFO_EXT

        /** Address as `AA:BB:CC:DD:EE:FF`, in the byte order the device sent. */
        val addressString: String get() = address.joinToString(":") { it.toInt().and(0xFF).toString(16).padStart(2, '0').uppercase() }

        override fun equals(other: Any?): Boolean =
            other is ExtendedInfo && address.contentEquals(other.address) && warrantyEpochSeconds == other.warrantyEpochSeconds &&
                totalDistanceKm == other.totalDistanceKm && totalTimeMinutes == other.totalTimeMinutes

        override fun hashCode(): Int = 31 * (31 * (31 * address.contentHashCode() + warrantyEpochSeconds.hashCode()) + totalDistanceKm) + totalTimeMinutes
    }

    /**
     * Status 7: during a transfer to the device (route, A-GPS, firmware) the device asks for the next packet. [flag] 1 =
     * "send packet [packetIndex]", 2 = everything received, 3 = checksum failed (resend), 4 = type-specific cleanup.
     */
    public data class OtaRequest(val processType: Int, val flag: Int, val packetIndex: Int) : CommandResponse {
        override val status: Int get() = ResponseStatus.OTA

        public companion object {
            public const val FLAG_SEND_PACKET: Int = 1
            public const val FLAG_COMPLETE: Int = 2
            public const val FLAG_RESEND: Int = 3
            public const val FLAG_CLEANUP: Int = 4
        }
    }

    /** Status 6: the device's verdict on the packets it received. Byte 2 values 1 and 2 mean fine; 3 means it timed out waiting. */
    public data class OtaWriteResponse(val code: Int) : CommandResponse {
        override val status: Int get() = ResponseStatus.OTA_WRITE_RESPONSE

        val isTimeout: Boolean get() = code == 3
    }

    /**
     * Status 9 with byte 2 = 1: the device asks the phone to hang up the current call (its "reject call" button). The
     * official app calls `hangUpPhone()`. This is not an acknowledgement of anything the phone sent.
     */
    public data object HangUpRequest : CommandResponse {
        override val status: Int get() = ResponseStatus.PHONE
    }

    /** Any other valid frame (statuses 3, 9 with other values, and unrecognised ones); payload is bytes 2..18. */
    public data class Other(override val status: Int, val payload: ByteArray) : CommandResponse {
        override fun equals(other: Any?): Boolean =
            other is Other && status == other.status && payload.contentEquals(other.payload)

        override fun hashCode(): Int = 31 * status + payload.contentHashCode()
    }

    public companion object {
        /** Parses a 20-byte frame; returns `null` if length, version or CRC-8 is wrong. */
        public fun parse(frame: ByteArray): CommandResponse? {
            if (!Frame.isValid(frame)) return null
            val payload = frame.copyOfRange(2, 19)
            return when (val status = frame.u8(1)) {
                ResponseStatus.DEVICE_INFO -> DeviceInfoResponse(parseDeviceInfo(frame))
                ResponseStatus.SYNC_DATA -> SyncComplete(frame.u8(2), frame.u8(3), frame.u16le(4), payload)
                ResponseStatus.AGPS_INFO -> AgpsInfo(frame.u32le(2))
                ResponseStatus.DEVICE_INFO_EXT -> ExtendedInfo(
                    address = frame.copyOfRange(2, 8),
                    warrantyEpochSeconds = frame.u32le(8),
                    totalDistanceKm = frame.u16le(12),
                    totalTimeMinutes = frame.u8(14) or (frame.u8(15) shl 8) or (frame.u8(16) shl 16),
                )
                ResponseStatus.OTA -> OtaRequest(frame.u8(2), frame.u8(3), frame.u16le(4))
                ResponseStatus.OTA_WRITE_RESPONSE -> OtaWriteResponse(frame.u8(2))
                ResponseStatus.PHONE -> if (frame.u8(2) == 1) HangUpRequest else Other(status, payload)
                else -> Other(status, payload)
            }
        }

        private fun parseDeviceInfo(f: ByteArray) = DeviceInfo(
            firmwareVersion = (f.u8(2) shl 16) or (f.u8(3) shl 8) or f.u8(4),
            frequency = f.u8(5),
            language = DisplayLanguage.fromCode(f.u8(6)),
            backlight = f.u8(7),
            batteryPercent = f.u8(8),
            taillight = TaillightMode.fromCode(f.u8(9)),
            mute = f.u8(10) == 1,
            hasGps = f.u8(11) == 1,
            distanceUnit = DistanceUnit.fromCode(f.u8(12)),
            hardwareType = HardwareType.fromCode(f.u8(13)),
            brand = Brand.fromCode(f.u8(14)),
            wheelCode = f.u8(15),
            allowsNotifications = f.u8(16) == 1,
            favoriteCadence = f.u8(17),
            vibrateToWake = f.u8(18) == 1,
        )
    }
}

/** A validated frame from the sensor characteristic (`…CD22`). */
public sealed interface SensorNotification {
    /** Type 4: battery level and charging flag. */
    public data class Battery(val percent: Int, val charging: Boolean) : SensorNotification

    /** Any other type; payload is bytes 2..18. */
    public data class Unknown(val type: Int, val payload: ByteArray) : SensorNotification {
        override fun equals(other: Any?): Boolean =
            other is Unknown && type == other.type && payload.contentEquals(other.payload)

        override fun hashCode(): Int = 31 * type + payload.contentHashCode()
    }

    public companion object {
        public const val TYPE_BATTERY: Int = 4

        /** Parses a 20-byte frame; returns `null` if length, version or CRC-8 is wrong. */
        public fun parse(frame: ByteArray): SensorNotification? {
            if (!Frame.isValid(frame)) return null
            return when (val type = frame.u8(1)) {
                TYPE_BATTERY -> Battery(frame.u8(2), frame.u8(3) == 1)
                else -> Unknown(type, frame.copyOfRange(2, 19))
            }
        }
    }
}
