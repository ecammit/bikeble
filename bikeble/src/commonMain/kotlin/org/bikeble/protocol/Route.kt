package org.bikeble.protocol

/** A point of a route in micro-degrees (degrees times 1,000,000), like the positions of recorded rides. */
public data class RoutePoint(val latitudeMicro: Int, val longitudeMicro: Int) {
    init {
        require(latitudeMicro in -90_000_000..90_000_000) { "latitude out of range" }
        require(longitudeMicro in -180_000_000..180_000_000) { "longitude out of range" }
    }
}

/**
 * A route to show on the bike computer: a polyline the device draws, with the phone's position marked on it. The
 * official app sent nothing else (no turn instructions).
 *
 * @property distanceMeters length of the route, shown by the device.
 * @property durationSeconds estimated riding time (the official app sent the routing service's estimate). The device's use of it is
 * unknown; give a realistic figure rather than 0.
 * @property waypoints positions the device may mark, written into the header (at most [RouteCodec.MAX_WAYPOINTS]). The default is the start and
 * the destination, which makes the device draw a start dot. More than two crashed a real unit (firmware 1.0.15), so leave the default.
 */
public class RouteData(
    public val points: List<RoutePoint>,
    public val distanceMeters: Int,
    public val durationSeconds: Int = 0,
    public val waypoints: List<RoutePoint> = listOf(points.first(), points.last()),
) {
    init {
        require(points.size >= 2) { "a route needs at least two points" }
        require(distanceMeters >= 0 && durationSeconds >= 0) { "distance and duration must not be negative" }
        require(waypoints.size <= RouteCodec.MAX_WAYPOINTS) { "too many waypoints: ${waypoints.size} (limit ${RouteCodec.MAX_WAYPOINTS})" }
    }
}

/**
 * Builds the byte image the device receives for a route: a 512-byte header, then one segment. Layout reconstructed from
 * the official app (`docs/protocol/13-route-upload.md`); the bytes are identical to what the official app sends for the same route (checked against a capture).
 */
public object RouteCodec {
    /**
     * The most points a route may have. The official app refused more than 2000 points on the V1 and 1000 on the later unit,
     * counting the points repeated where one segment ends and the next begins (see [SEGMENT_POINTS]); this leaves room for those.
     */
    public const val MAX_POINTS: Int = 900

    /** Points in a segment. The official app sent one segment per navigation step, which are short; a segment of this size is in that range. */
    public const val SEGMENT_POINTS: Int = 100

    public const val HEADER_SIZE: Int = 512

    /** Waypoints fit in the header from byte 24, ten bytes each: (512 - 24) / 10. */
    public const val MAX_WAYPOINTS: Int = 48
    public const val SEGMENT_HEADER_SIZE: Int = 32
    public const val POINT_SIZE: Int = 10

    /**
     * Header + segments of at most [SEGMENT_POINTS] points. Like the official app's navigation steps, each segment starts at the
     * point where the previous one ended (so that point is stored twice and no stretch of the line is missing).
     */
    public fun encode(route: RouteData): ByteArray {
        val points = route.points
        require(points.size <= MAX_POINTS) { "too many route points: ${points.size} (limit $MAX_POINTS)" }
        val segmentCount = (points.size - 1 + SEGMENT_POINTS - 2) / (SEGMENT_POINTS - 1)
        var segments = ByteArray(0) // plain Kotlin: this is common code, which also compiles for iOS
        var written = 0
        var start = 0
        repeat(segmentCount) {
            val end = minOf(start + SEGMENT_POINTS, points.size)
            val count = end - start
            val segment = ByteArray(SEGMENT_HEADER_SIZE + count * POINT_SIZE)
            segment[0] = count.toByte()
            segment[1] = (count shr 8).toByte()
            var o = SEGMENT_HEADER_SIZE
            for (i in start until end) {
                coordinate(points[i].latitudeMicro).copyInto(segment, o)
                coordinate(points[i].longitudeMicro).copyInto(segment, o + 5)
                o += POINT_SIZE
            }
            segments += segment
            written += count
            start = end - 1
        }
        val header = ByteArray(HEADER_SIZE)
        putLe32(header, 0, Ota.checksum(segments))
        putLe32(header, 4, segments.size.toLong())
        header[8] = 1 // the official app wrote 0 for phones in mainland China and 1 elsewhere
        putLe32(header, 9, route.distanceMeters.toLong())
        putLe32(header, 13, route.durationSeconds.toLong())
        putLe32(header, 17, written.toLong())
        header[21] = segmentCount.toByte()
        header[22] = (segmentCount shr 8).toByte()
        // Waypoints, 10 bytes each from offset 24. By default the start and the destination: the official app's captured test route had
        // none, but on a real unit (firmware 1.0.15) listing at least the start is what makes the start dot appear.
        header[23] = route.waypoints.size.toByte()
        route.waypoints.forEachIndexed { i, p ->
            coordinate(p.latitudeMicro).copyInto(header, 24 + i * 10)
            coordinate(p.longitudeMicro).copyInto(header, 29 + i * 10)
        }
        return header + segments
    }

    /**
     * Five-byte coordinate, the same format the device uses for positions in ride samples: byte 0 is the hundreds digit
     * with bit 7 set for negative values, byte 1 the whole degrees (0-99), then the first, second and third pair of
     * fractional digits. Truncated, never rounded, as the official app did.
     */
    public fun coordinate(micro: Int): ByteArray {
        val negative = micro < 0
        val v = if (negative) -micro.toLong() else micro.toLong()
        val first = Bcd.encode((v / 100_000_000).toInt()).toInt() or (if (negative) 0x80 else 0)
        return byteArrayOf(
            first.toByte(),
            Bcd.encode(((v / 1_000_000) % 100).toInt()),
            Bcd.encode(((v / 10_000) % 100).toInt()),
            Bcd.encode(((v / 100) % 100).toInt()),
            Bcd.encode((v % 100).toInt()),
        )
    }

    /** Every multi-byte number in the header is little-endian (confirmed for the A-GPS header from a capture of the official app). */
    private fun putLe32(target: ByteArray, offset: Int, value: Long) {
        target[offset] = value.toByte()
        target[offset + 1] = (value shr 8).toByte()
        target[offset + 2] = (value shr 16).toByte()
        target[offset + 3] = (value shr 24).toByte()
    }
}

/** Packetising for transfers over the transfer characteristic (`…CD27`): 190 data bytes per 200-byte envelope. */
public object Ota {
    public const val PAYLOAD_SIZE: Int = 190
    public const val ENVELOPE_SIZE: Int = 200
    internal const val MAX_CHECKSUM_INPUT: Int = 0x1F000

    public fun packetCount(length: Int): Int = (length + PAYLOAD_SIZE - 1) / PAYLOAD_SIZE

    /**
     * The device's image checksum: the sum of the data as little-endian 16-bit words (an odd last byte counts as is),
     * in 32 bits without folding. `0` if [data] is longer than 126,976 bytes, as in the official app's native code.
     */
    public fun checksum(data: ByteArray): Long {
        if (data.size > MAX_CHECKSUM_INPUT) return 0
        var sum = 0L
        var i = 0
        while (i + 1 < data.size) {
            sum += data.u16le(i)
            i += 2
        }
        if (i < data.size) sum += data.u8(i)
        return sum and 0xFFFFFFFFL
    }

    /** Packet [index] of [image] as the 200-byte envelope, CRC-16 included. Data past the end is zero. */
    public fun envelope(processType: Int, image: ByteArray, index: Int): ByteArray {
        val total = packetCount(image.size)
        require(index in 0 until total) { "packet index $index out of range 0..${total - 1}" }
        val start = index * PAYLOAD_SIZE
        val length = minOf(PAYLOAD_SIZE, image.size - start)
        val e = ByteArray(ENVELOPE_SIZE)
        e[0] = 1
        e[1] = processType.toByte()
        e[2] = total.toByte()
        e[3] = (total shr 8).toByte()
        e[4] = index.toByte()
        e[5] = (index shr 8).toByte()
        e[6] = length.toByte()
        e[7] = (length shr 8).toByte()
        image.copyInto(e, 8, start, start + length)
        Crc.setCrc16(e)
        return e
    }

    /**
     * The 512-byte header the device expects in front of A-GPS data, and the data itself. Confirmed against a Bluetooth capture of the
     * official app doing an update: all numbers are **little-endian**; a checksum of the data at 0 and its length at 4 (the decompiled
     * code suggested big-endian, which the unit silently rejects), the time of the update in epoch seconds at 508, zeros elsewhere.
     */
    public fun agpsImage(data: ByteArray, timestampEpochSeconds: Long): ByteArray {
        val header = ByteArray(RouteCodec.HEADER_SIZE)
        val sum = checksum(data)
        for (i in 0..3) header[i] = (sum shr (8 * i)).toByte()
        for (i in 0..3) header[4 + i] = (data.size.toLong() shr (8 * i)).toByte()
        for (i in 0..3) header[508 + i] = (timestampEpochSeconds shr (8 * i)).toByte()
        return header + data
    }
}
