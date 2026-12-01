package org.bikeble

import org.bikeble.model.DeviceDateTime
import org.bikeble.protocol.Bcd
import org.bikeble.protocol.Crc

/** Builders for device-side bytes, used to simulate a bike computer in tests. */
object TestFrames {
    fun frame(opcode: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val f = ByteArray(20)
        f[0] = 1
        f[1] = opcode.toByte()
        payload.copyInto(f, 2)
        Crc.setCrc8(f)
        return f
    }

    fun deviceInfo(battery: Int = 77, wheel: Int = 0x8A): ByteArray = frame(
        1,
        byteArrayOf(1, 2, 3, 50, 1, 80, battery.toByte(), 2, 1, 1, 1, 1, 2, wheel.toByte(), 1, 90, 1),
    )

    fun battery(percent: Int, charging: Boolean): ByteArray = frame(4, byteArrayOf(percent.toByte(), if (charging) 1 else 0))

    fun syncComplete(resultCode: Int = 0, envelopes: Int = 0): ByteArray =
        frame(8, byteArrayOf(1, resultCode.toByte(), envelopes.toByte(), (envelopes shr 8).toByte()))

    fun phoneResponse(): ByteArray = frame(9)

    /** Status 2 with the A-GPS data produced at 1,700,000,000. */
    fun agpsInfo(): ByteArray = frame(2, byteArrayOf(0x00, 0xF1.toByte(), 0x53, 0x65))

    /** Status 4: address AA:BB:CC:DD:EE:FF, warranty 1,800,000,000, 1234 km, 86,400 s. */
    fun extendedInfo(): ByteArray = frame(
        4,
        byteArrayOf(
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte(),
            0x00, 0xD2.toByte(), 0x49, 0x6B, 0xD2.toByte(), 0x04, 0x80.toByte(), 0x51, 0x01,
        ),
    )

    /** Status 7: the device asks for packet [index] (flag 1), says it is done (2), or asks for a resend (3). */
    fun otaRequest(processType: Int, flag: Int, index: Int): ByteArray =
        frame(7, byteArrayOf(processType.toByte(), flag.toByte(), index.toByte(), (index shr 8).toByte()))

    fun summaryFragment(stop: DeviceDateTime, start: DeviceDateTime, samples: Int = 3): ByteArray {
        val f = ByteArray(32)
        f[0] = 4
        Bcd.writeDateTime(f, 2, stop)
        Bcd.writeDateTime(f, 8, start)
        f[14] = 10
        putLe(f, 16, 12_345, 4)
        putLe(f, 20, 3_909, 4)
        putLe(f, 24, 87, 2)
        putLe(f, 26, 5, 2)
        putLe(f, 28, samples, 2)
        return seal(f)
    }

    fun sampleFragment(time: DeviceDateTime, altitude: Int = 100): ByteArray {
        val f = ByteArray(32)
        f[0] = 1
        Bcd.writeDateTime(f, 2, time)
        byteArrayOf(0, 0x42, 0x36, 0x11, 0x45).copyInto(f, 8)
        byteArrayOf(0x80.toByte(), 0x71, 0x05, 0x70, 0x83.toByte()).copyInto(f, 13)
        putLe(f, 18, altitude, 2)
        f[20] = 18
        f[21] = 25
        putLe(f, 22, 1500, 4)
        return seal(f)
    }

    /** 200-byte envelope; unused fragment slots are filled with 0xFF like a real device. */
    fun envelope(type: Int, total: Int, index: Int, fragments: List<ByteArray>): ByteArray {
        require(fragments.size <= 6)
        val e = ByteArray(200) { 0xFF.toByte() }
        e[0] = 1
        e[1] = type.toByte()
        putLe(e, 2, total, 2)
        fragments.forEachIndexed { i, f -> f.copyInto(e, 4 + 32 * i) }
        putLe(e, 196, index, 2)
        Crc.setCrc16(e)
        return e
    }

    /** Writes the CRC-16/XMODEM of bytes 0..29 into bytes 30..31, as real fragments carry. */
    fun seal(f: ByteArray): ByteArray {
        var crc = 0
        for (i in 0 until 30) {
            crc = crc xor ((f[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        putLe(f, 30, crc, 2)
        return f
    }

    fun chunks(envelope: ByteArray): List<ByteArray> = List(10) { envelope.copyOfRange(it * 20, it * 20 + 20) }

    private fun putLe(target: ByteArray, offset: Int, value: Int, bytes: Int) {
        for (i in 0 until bytes) target[offset + i] = (value shr (8 * i)).toByte()
    }
}
