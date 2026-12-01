package org.bikeble.protocol

import org.bikeble.model.DeviceDateTime

/** Binary-coded-decimal helpers. The device encodes every date/time field as BCD. */
public object Bcd {
    /** Decodes one BCD byte (`0x59` -> 59), or `null` if either nibble is not a decimal digit. */
    public fun decode(b: Byte): Int? {
        val hi = (b.toInt() shr 4) and 0xF
        val lo = b.toInt() and 0xF
        return if (hi > 9 || lo > 9) null else hi * 10 + lo
    }

    /** Encodes 0..99 as one BCD byte (59 -> `0x59`). */
    public fun encode(value: Int): Byte {
        require(value in 0..99) { "BCD value out of range: $value" }
        return (((value / 10) shl 4) or (value % 10)).toByte()
    }

    /**
     * Reads six BCD bytes (`yy mm dd hh mm ss`) at [offset].
     *
     * Returns `null` if any field is not valid BCD or is out of range. As a tolerance for the behaviour
     * hinted at in the original app, a month byte of `0x0A..0x0C` is accepted as a *binary* month 10..12
     * (the two encodings cannot collide).
     */
    public fun readDateTime(bytes: ByteArray, offset: Int): DeviceDateTime? {
        if (offset < 0 || offset + 6 > bytes.size) return null
        val year = decode(bytes[offset]) ?: return null
        val monthByte = bytes.u8(offset + 1)
        val month = decode(bytes[offset + 1]) ?: if (monthByte in 10..12) monthByte else return null
        val day = decode(bytes[offset + 2]) ?: return null
        val hour = decode(bytes[offset + 3]) ?: return null
        val minute = decode(bytes[offset + 4]) ?: return null
        val second = decode(bytes[offset + 5]) ?: return null
        return DeviceDateTime.tryCreate(2000 + year, month, day, hour, minute, second)
    }

    /**
     * Writes [dateTime] as six BCD bytes at [offset].
     *
     * @param binaryMonth write the month as a plain binary number instead of BCD. Only differs for
     * October-December (`0x0A..0x0C` instead of `0x10..0x12`). Used for a retry the original app hinted at.
     */
    public fun writeDateTime(target: ByteArray, offset: Int, dateTime: DeviceDateTime, binaryMonth: Boolean = false) {
        target[offset] = encode(dateTime.year - 2000)
        target[offset + 1] = if (binaryMonth) dateTime.month.toByte() else encode(dateTime.month)
        target[offset + 2] = encode(dateTime.day)
        target[offset + 3] = encode(dateTime.hour)
        target[offset + 4] = encode(dateTime.minute)
        target[offset + 5] = encode(dateTime.second)
    }
}
