package org.bikeble.protocol

import org.bikeble.model.AlertType
import org.bikeble.model.DeviceDateTime
import org.bikeble.model.DisplayLanguage
import org.bikeble.model.DistanceUnit
import org.bikeble.model.TaillightMode
import kotlin.math.abs

/**
 * A message ready to be written to the device: the target characteristic plus one or more
 * 20-byte writes, already checksummed. Build instances with [Commands].
 */
public class OutgoingMessage internal constructor(
    public val characteristic: String,
    /** Writes to perform, in order. One for commands and settings, ten for alerts. */
    public val frames: List<ByteArray>,
    /** Human-readable name for logs. */
    public val name: String,
) {
    override fun toString(): String = "OutgoingMessage($name -> ${characteristic.substring(4, 8)}, ${frames.size} write(s))"
}

/** Process types of a transfer to the device (byte 2 of [Commands.otaStart]). */
public object OtaProcess {
    public const val AGPS: Int = 4
    public const val ROUTE: Int = 16
}

/** Outcome reported to the device when acknowledging a sync envelope. */
public enum class AckResult(public val code: Int) { SAVED(1), NOT_SAVED(2) }

/** Which sync phase an acknowledgement refers to. */
public enum class AckDataType(public val code: Int) { SUMMARY(1), SAMPLES(2), FIRMWARE(3) }

/** Opcodes of the 20-byte command frames (byte 1). */
public object Opcodes {
    // Command characteristic (…CD28)
    public const val REQUEST_DEVICE_INFO: Int = 1
    public const val REQUEST_AGPS_INFO: Int = 2
    public const val REQUEST_DEVICE_INFO_EXT: Int = 4
    public const val REQUEST_OTA_INFO: Int = 14
    public const val REQUEST_ACTIVITY_SUMMARIES: Int = 5
    public const val REQUEST_ACTIVITY_DATA: Int = 6
    public const val OTA_START: Int = 7
    public const val OTA_PACKET_START: Int = 9
    public const val SYNC_ACK: Int = 11
    public const val CLIENT_HELLO: Int = 12
    public const val ALERT_REQUEST: Int = 13

    // Property characteristic (…CD23)
    public const val SET_TIME: Int = 1
    public const val SET_VIBRATE_TO_WAKE: Int = 2
    public const val SET_WHEEL: Int = 3
    public const val SET_LANGUAGE: Int = 6
    public const val SET_TAILLIGHT: Int = 7
    public const val SET_UNKNOWN_8: Int = 8
    public const val SET_ALERTS_ALLOWED: Int = 9
    public const val SET_DEVICE_NAME: Int = 10
    /** One byte, sent by the official app only to hardware types 2 and 3 (after [SET_MAX_HEART_RATE_2]). */
    public const val SET_MAX_HEART_RATE: Int = 11
    public const val SET_DISTANCE_UNIT: Int = 12

    /** The maximum heart rate as a little-endian u16. */
    public const val SET_MAX_HEART_RATE_2: Int = 14
}

/** Builders for every message the phone can send. See `docs/protocol/06-commands.md` and `07-settings.md`. */
public object Commands {
    /**
     * The 10-byte ASCII string the device expects in the first frame of a pairing attempt. The original
     * app sends it to every device it pairs with, so it is a protocol constant rather than a secret.
     */
    public const val CLIENT_HELLO_TEXT: String = "0Yxa8Wxp!X"

    public const val MAX_DEVICE_NAME_BYTES: Int = 16
    public const val MAX_ALERT_TITLE_BYTES: Int = 16
    public const val MAX_ALERT_MESSAGE_BYTES: Int = 180

    // --- Command characteristic ---------------------------------------------------------------------

    public fun requestDeviceInfo(): OutgoingMessage = command("RequestDeviceInfo", Opcodes.REQUEST_DEVICE_INFO)

    /** Asks the device to send summaries of its recorded rides. The BCD time field carries the phone's current local time; its exact meaning to the device is unverified. */
    public fun requestActivitySummaries(now: DeviceDateTime): OutgoingMessage =
        command("RequestActivitySummaries", Opcodes.REQUEST_ACTIVITY_SUMMARIES) { Bcd.writeDateTime(it, 2, now) }

    /**
     * Asks for the samples of the ride that stopped at [stopTime].
     *
     * @param binaryMonth encode the month in plain binary rather than BCD (see [Bcd.writeDateTime]).
     */
    public fun requestActivityData(stopTime: DeviceDateTime, binaryMonth: Boolean = false): OutgoingMessage =
        command("RequestActivityData", Opcodes.REQUEST_ACTIVITY_DATA) {
            Bcd.writeDateTime(it, 2, stopTime, binaryMonth)
        }

    /** Acknowledges (or rejects) one received sync envelope. [page] is the envelope's zero-based index. */
    public fun syncAck(result: AckResult, dataType: AckDataType, page: Int): OutgoingMessage =
        command("SyncAck", Opcodes.SYNC_ACK) {
            it[2] = result.code.toByte()
            it[3] = dataType.code.toByte()
            it[4] = page.toByte()
            it[5] = (page shr 8).toByte()
        }

    /** Asks for the age of the A-GPS data (answered with status 2, [CommandResponse.AgpsInfo]). */
    public fun requestAgpsInfo(): OutgoingMessage = command("RequestAgpsInfo", Opcodes.REQUEST_AGPS_INFO)

    /**
     * Asks for the firmware information of the device's parts (answered with a type 3 envelope on the data characteristic). The
     * official app sends it, after ops 4, 1 and 2, every time it connects, before any transfer to the device.
     */
    public fun requestOtaInfo(): OutgoingMessage = command("RequestOtaInfo", Opcodes.REQUEST_OTA_INFO)

    /** Asks for the address, warranty date and lifetime counters (answered with status 4, [CommandResponse.ExtendedInfo]). */
    public fun requestExtendedInfo(): OutgoingMessage = command("RequestExtendedInfo", Opcodes.REQUEST_DEVICE_INFO_EXT)

    /**
     * Announces a transfer to the device (a route, A-GPS data, or firmware). [processType] is one of [OtaProcess]; the
     * three version bytes are `1.0.1` for routes and A-GPS data, as the official app sent them; [packetCount] is how many
     * 190-byte packets will be requested.
     */
    public fun otaStart(processType: Int, packetCount: Int): OutgoingMessage {
        require(packetCount in 1..0xFFFF) { "packet count out of range: $packetCount" }
        return command("OtaStart", Opcodes.OTA_START) {
            it[2] = processType.toByte()
            it[3] = 1
            it[4] = 0
            it[5] = 1
            it[6] = packetCount.toByte()
            it[7] = (packetCount shr 8).toByte()
        }
    }

    /** Sent after the device asked for a packet and before that packet is written to the transfer characteristic. */
    public fun otaPacketStart(): OutgoingMessage = command("OtaPacketStart", Opcodes.OTA_PACKET_START)

    /** First message of the pairing flow. See `docs/protocol/04-pairing-and-bonding.md`. */
    public fun clientHello(): OutgoingMessage = command("ClientHello", Opcodes.CLIENT_HELLO) {
        val text = CLIENT_HELLO_TEXT.encodeToByteArray()
        text.copyInto(it, destinationOffset = 2, endIndex = minOf(text.size, 17))
    }

    /** Announces that an alert follows on the message characteristic. */
    public fun alertRequest(): OutgoingMessage = command("AlertRequest", Opcodes.ALERT_REQUEST)

    // --- Message characteristic ---------------------------------------------------------------------

    /**
     * Builds the 200-byte alert envelope split into ten 20-byte writes. Send [alertRequest] first.
     * [title] is truncated to 16 UTF-8 bytes and [message] to 180, never splitting a character.
     */
    public fun alertData(type: AlertType, title: String, message: String): OutgoingMessage {
        val envelope = ByteArray(200)
        envelope[0] = 1
        envelope[1] = type.code.toByte()
        Utf8.truncate(title, MAX_ALERT_TITLE_BYTES).copyInto(envelope, 2)
        Utf8.truncate(message, MAX_ALERT_MESSAGE_BYTES).copyInto(envelope, 18)
        Crc.setCrc16(envelope)
        return OutgoingMessage(
            GattProfile.MESSAGE_WRITE,
            List(10) { envelope.copyOfRange(it * 20, it * 20 + 20) },
            "AlertData",
        )
    }

    // --- Property characteristic (settings) ---------------------------------------------------------

    /**
     * Sets the device clock to [localTime] (wall-clock) and declares the zone offset in the last byte.
     *
     * The zone byte holds the offset in *whole hours*: low nibble = |hours|, `0x10` bit set when west of
     * UTC. Fractional offsets (e.g. +5:30) are truncated toward zero, as the original app did.
     */
    public fun setTime(localTime: DeviceDateTime, utcOffsetSeconds: Int): OutgoingMessage =
        setting("SetTime", Opcodes.SET_TIME) {
            Bcd.writeDateTime(it, 2, localTime)
            it[8] = zoneByte(utcOffsetSeconds).toByte()
        }

    public fun setVibrateToWake(enabled: Boolean): OutgoingMessage =
        setting("SetVibrateToWake", Opcodes.SET_VIBRATE_TO_WAKE) { it[2] = if (enabled) 1 else 0 }

    public fun setWheel(wheelCode: Int): OutgoingMessage {
        require(wheelCode in 0..0xFF) { "wheel code out of range: $wheelCode" }
        return setting("SetWheel", Opcodes.SET_WHEEL) { it[2] = wheelCode.toByte() }
    }

    public fun setLanguage(language: DisplayLanguage): OutgoingMessage =
        setting("SetLanguage", Opcodes.SET_LANGUAGE) { it[2] = language.code.toByte() }

    public fun setTaillight(mode: TaillightMode): OutgoingMessage =
        setting("SetTaillight", Opcodes.SET_TAILLIGHT) { it[2] = mode.code.toByte() }

    public fun setDistanceUnit(unit: DistanceUnit): OutgoingMessage =
        setting("SetDistanceUnit", Opcodes.SET_DISTANCE_UNIT) { it[2] = unit.code.toByte() }

    /** Name shown for the phone on the device. UTF-8, at most 16 bytes, never splitting a character. */
    public fun setDeviceName(name: String): OutgoingMessage =
        setting("SetDeviceName", Opcodes.SET_DEVICE_NAME) {
            Utf8.truncate(name, MAX_DEVICE_NAME_BYTES).copyInto(it, 2)
        }

    /** Never exercised by the original app; layout inferred from its (unused) builder. */
    public fun setAlertsAllowed(allowed: Boolean): OutgoingMessage =
        setting("SetAlertsAllowed", Opcodes.SET_ALERTS_ALLOWED) { it[2] = if (allowed) 1 else 0 }

    /** Maximum heart rate as a little-endian u16 (opcode 14), as the official app's heart-rate screen sent it. */
    public fun setMaxHeartRate(bpm: Int): OutgoingMessage {
        require(bpm in 0..0xFFFF) { "heart rate out of range: $bpm" }
        return setting("SetMaxHeartRate", Opcodes.SET_MAX_HEART_RATE_2) {
            it[2] = bpm.toByte()
            it[3] = (bpm shr 8).toByte()
        }
    }

    /** The one-byte form (opcode 11) the official app also sent, 500 ms later, but only to hardware types 2 and 3. */
    public fun setMaxHeartRateByte(bpm: Int): OutgoingMessage {
        require(bpm in 0..0xFF) { "heart rate out of range: $bpm" }
        return setting("SetMaxHeartRateByte", Opcodes.SET_MAX_HEART_RATE) { it[2] = bpm.toByte() }
    }

    // --- helpers --------------------------------------------------------------------------------------

    /** Encodes the whole-hour zone byte: sign in bit 4, |hours| in the low nibble. */
    public fun zoneByte(utcOffsetSeconds: Int): Int {
        val hours = utcOffsetSeconds / 3600 // truncates toward zero
        val magnitude = minOf(abs(hours), 0xF)
        return if (hours >= 0) magnitude else 0x10 or magnitude
    }

    private fun command(name: String, opcode: Int, fill: (ByteArray) -> Unit = {}): OutgoingMessage =
        frame(GattProfile.COMMAND_WRITE, name, opcode, fill)

    private fun setting(name: String, opcode: Int, fill: (ByteArray) -> Unit = {}): OutgoingMessage =
        frame(GattProfile.PROPERTY_WRITE, name, opcode, fill)

    private fun frame(characteristic: String, name: String, opcode: Int, fill: (ByteArray) -> Unit): OutgoingMessage {
        val bytes = ByteArray(Frame.SIZE)
        bytes[0] = Frame.VERSION
        bytes[1] = opcode.toByte()
        fill(bytes)
        Crc.setCrc8(bytes)
        return OutgoingMessage(characteristic, listOf(bytes), name)
    }
}

/** Constants for the 20-byte frames shared by commands, settings, responses and sensor notifications. */
public object Frame {
    public const val SIZE: Int = 20
    public const val VERSION: Byte = 1

    /** `true` if [bytes] is exactly 20 bytes, starts with version 1 and carries a correct CRC-8. */
    public fun isValid(bytes: ByteArray): Boolean =
        bytes.size == SIZE && bytes[0] == VERSION && Crc.hasValidCrc8(bytes)
}

internal object Utf8 {
    /** UTF-8 encodes [text], keeping as many whole code points as fit in [maxBytes]. */
    fun truncate(text: String, maxBytes: Int): ByteArray {
        val out = ByteArray(maxBytes)
        var written = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val len = if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
            val encoded = text.substring(i, i + len).encodeToByteArray()
            if (written + encoded.size > maxBytes) break
            encoded.copyInto(out, written)
            written += encoded.size
            i += len
        }
        return out
    }
}
