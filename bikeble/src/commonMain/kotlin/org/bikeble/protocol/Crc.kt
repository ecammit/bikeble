package org.bikeble.protocol

/**
 * The two checksums used by the protocol. Both deliberately skip byte 0 (the protocol-version byte).
 * See `docs/protocol/02-framing-and-checksums.md`.
 */
public object Crc {
    /**
     * CRC-8 (polynomial `0x07`, initial value 0, no reflection, no final XOR) over bytes
     * `1 .. size-2` of a frame; the last byte holds the checksum.
     */
    public fun crc8(frame: ByteArray): Int {
        var crc = 0
        for (i in 1..frame.size - 2) {
            crc = CRC8_TABLE[(crc xor frame.u8(i))]
        }
        return crc
    }

    /** Writes the CRC-8 into the last byte of [frame]. */
    public fun setCrc8(frame: ByteArray) {
        frame[frame.size - 1] = crc8(frame).toByte()
    }

    public fun hasValidCrc8(frame: ByteArray): Boolean = frame.size >= 3 && frame.u8(frame.size - 1) == crc8(frame)

    /**
     * CRC-16/XMODEM (polynomial `0x1021`, initial value 0, MSB first) over bytes `1 .. size-3`
     * of an envelope; the last two bytes hold the checksum, little-endian.
     */
    public fun crc16(envelope: ByteArray): Int {
        var crc = 0
        for (i in 1..envelope.size - 3) {
            crc = ((crc shl 8) xor CRC16_TABLE[((crc shr 8) xor envelope.u8(i)) and 0xFF]) and 0xFFFF
        }
        return crc
    }

    /** Writes the CRC-16 little-endian into the last two bytes of [envelope]. */
    public fun setCrc16(envelope: ByteArray) {
        val crc = crc16(envelope)
        envelope[envelope.size - 2] = crc.toByte()
        envelope[envelope.size - 1] = (crc shr 8).toByte()
    }

    public fun hasValidCrc16(envelope: ByteArray): Boolean =
        envelope.size >= 4 && envelope.u16le(envelope.size - 2) == crc16(envelope)

    private val CRC8_TABLE = IntArray(256) { n ->
        var c = n
        repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF }
        c
    }

    private val CRC16_TABLE = IntArray(256) { n ->
        var c = n shl 8
        repeat(8) { c = if (c and 0x8000 != 0) ((c shl 1) xor 0x1021) and 0xFFFF else (c shl 1) and 0xFFFF }
        c
    }
}
