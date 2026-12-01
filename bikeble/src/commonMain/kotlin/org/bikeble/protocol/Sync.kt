package org.bikeble.protocol

import org.bikeble.model.ActivitySummary
import org.bikeble.model.DataSample

/** Kind of data an envelope carries (byte 1 of the envelope). */
public enum class EnvelopeType(public val code: Int) {
    /** Activity summaries (the "preview" phase). */
    SUMMARY(1),

    /** Samples of one activity (the "complete" phase). */
    COMPLETE(2);

    public companion object {
        public fun fromCode(code: Int): EnvelopeType? = entries.firstOrNull { it.code == code }
    }
}

/** One 32-byte slot of an envelope that decoded to something. */
public sealed interface SyncFragment {
    public data class Summary(val summary: ActivitySummary) : SyncFragment
    public data class Sample(val sample: DataSample) : SyncFragment
}

/**
 * A 200-byte sync envelope: header, six 32-byte fragments, index and CRC-16.
 * See `docs/protocol/08-activity-sync.md`.
 */
public class SyncEnvelope internal constructor(
    /** Raw value of byte 1. */
    public val typeCode: Int,
    /** `null` if [typeCode] is neither 1 nor 2. Such envelopes should be acknowledged as not saved. */
    public val type: EnvelopeType?,
    /** Number of envelopes in this transfer. */
    public val totalEnvelopes: Int,
    /** Zero-based position of this envelope in the transfer. */
    public val index: Int,
    public val fragments: List<SyncFragment>,
    /** Fragments whose type was recognised but whose contents could not be decoded (e.g. invalid BCD). */
    public val undecodableFragments: Int,
    /**
     * Decoded fragments whose own CRC-16 (bytes 30-31) did not match. Such fragments are still returned; the envelope's
     * CRC already vouches for the transfer, and only one hardware generation has been seen to fill this field.
     */
    public val fragmentCrcFailures: Int = 0,
) {
    public val isLast: Boolean get() = index >= totalEnvelopes - 1

    public val summaries: List<ActivitySummary> get() = fragments.filterIsInstance<SyncFragment.Summary>().map { it.summary }
    public val samples: List<DataSample> get() = fragments.filterIsInstance<SyncFragment.Sample>().map { it.sample }

    override fun toString(): String =
        "SyncEnvelope(type=$type, index=$index/$totalEnvelopes, fragments=${fragments.size}, undecodable=$undecodableFragments)"

    public companion object {
        public const val SIZE: Int = 200
        public const val FRAGMENT_SIZE: Int = 32
        public const val FRAGMENTS_PER_ENVELOPE: Int = 6

        /** Parses a complete 200-byte envelope; returns `null` if length, version or CRC-16 is wrong. */
        public fun parse(bytes: ByteArray): SyncEnvelope? {
            if (bytes.size != SIZE || bytes[0] != Frame.VERSION || !Crc.hasValidCrc16(bytes)) return null
            val typeCode = bytes.u8(1)
            val total = bytes.u16le(2)
            val index = bytes.u16le(196)
            val fragments = ArrayList<SyncFragment>()
            var undecodable = 0
            var crcFailures = 0
            for (n in 0 until FRAGMENTS_PER_ENVELOPE) {
                val start = 4 + n * FRAGMENT_SIZE
                val raw = bytes.copyOfRange(start, start + FRAGMENT_SIZE)
                when (val r = Fragments.parse(raw)) {
                    is FragmentResult.Decoded -> {
                        fragments += r.fragment
                        if (!Fragments.hasValidCrc(raw)) crcFailures++
                    }
                    FragmentResult.Undecodable -> undecodable++
                    FragmentResult.Empty -> Unit
                }
            }
            return SyncEnvelope(typeCode, EnvelopeType.fromCode(typeCode), total, index, fragments, undecodable, crcFailures)
        }
    }
}

internal sealed interface FragmentResult {
    data class Decoded(val fragment: SyncFragment) : FragmentResult
    data object Undecodable : FragmentResult

    /** Padding / unused slot. */
    data object Empty : FragmentResult
}

internal object Fragments {
    /**
     * Bytes 30-31 hold a CRC-16/XMODEM of bytes 0-29 (unlike the envelope CRC, byte 0 is included), little-endian.
     * Confirmed on a real device: all 291 sample fragments and the summary fragment of one ride matched.
     */
    fun hasValidCrc(fragment: ByteArray): Boolean {
        var crc = 0
        for (i in 0 until 30) {
            crc = crc xor (fragment.u8(i) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return fragment.u16le(30) == crc
    }

    fun parse(f: ByteArray): FragmentResult {
        require(f.size == SyncEnvelope.FRAGMENT_SIZE)
        if (f.u8(0) == 4 && f.u8(1) == 0) return parseSummary(f)
        val type = f.u16le(0)
        if (type !in 1..3) return FragmentResult.Empty
        return parseSample(f, type)
    }

    private fun parseSummary(f: ByteArray): FragmentResult {
        val stop = Bcd.readDateTime(f, 2) ?: return FragmentResult.Undecodable
        val start = Bcd.readDateTime(f, 8) ?: return FragmentResult.Undecodable
        return FragmentResult.Decoded(
            SyncFragment.Summary(
                ActivitySummary(
                    stopTime = stop,
                    startTime = start,
                    sampleRate = f.u16le(14),
                    totalDistance = f.u32le(16),
                    totalTime = f.u32le(20),
                    climbHeight = f.u16le(24),
                    unknown = f.u16le(26),
                    sampleCount = f.u16le(28),
                ),
            ),
        )
    }

    private fun parseSample(f: ByteArray, type: Int): FragmentResult {
        val time = Bcd.readDateTime(f, 2) ?: return FragmentResult.Undecodable
        val position = Position.decode(f, 8)
        return FragmentResult.Decoded(
            SyncFragment.Sample(
                DataSample(
                    time = time,
                    sampleType = type,
                    latitudeMicroDegrees = position?.first,
                    longitudeMicroDegrees = position?.second,
                    altitude = f.u16le(18),
                    averageSpeed = f.u8(20),
                    maxSpeed = f.u8(21),
                    distanceFromStart = f.u32le(22),
                    averageCadence = f.u8(26),
                    maxCadence = f.u8(27),
                    averageHeartRate = f.u8(28),
                    maxHeartRate = f.u8(29),
                    rawPosition = f.copyOfRange(8, 18).toHex(),
                ),
            ),
        )
    }
}

/**
 * Decoder for the five-byte coordinate `S DD dd dd dd`.
 *
 * Seen on a real device: a latitude of `00 42 85 02 19` is +42.850219 and a longitude of `80 78 70 40 34` is
 * -78.704034, so **bit 7 of the first byte is the sign**. `99 99 99 99 99` is the "no GPS fix" value. The low seven bits
 * of the first byte are presumed to carry the hundreds of degrees (a longitude of 100 or more has no room in the BCD
 * bytes); that part is **unverified** and anything but 0 or 1 is rejected.
 */
internal object Position {
    private fun coordinate(b: ByteArray, o: Int): Int? {
        val first = b.u8(o)
        val hundreds = first and 0x7F
        if (hundreds > 1) return null
        val whole = Bcd.decode(b[o + 1]) ?: return null
        val f1 = Bcd.decode(b[o + 2]) ?: return null
        val f2 = Bcd.decode(b[o + 3]) ?: return null
        val f3 = Bcd.decode(b[o + 4]) ?: return null
        val micro = (hundreds * 100 + whole) * 1_000_000 + f1 * 10_000 + f2 * 100 + f3
        return if (first and 0x80 != 0) -micro else micro
    }

    /** Latitude then longitude (10 bytes at [offset]); `null` unless both decode and lie in range (so no-fix is `null`). */
    fun decode(b: ByteArray, offset: Int): Pair<Int, Int>? {
        val lat = coordinate(b, offset) ?: return null
        val lon = coordinate(b, offset + 5) ?: return null
        if (lat < -90_000_000 || lat > 90_000_000 || lon < -180_000_000 || lon > 180_000_000) return null
        return lat to lon
    }
}

/** Why [EnvelopeReassembler] discarded input. */
public enum class DropReason {
    /** A notification was not exactly 20 bytes. */
    BAD_CHUNK_LENGTH,

    /** The first chunk of an envelope did not look like an envelope start, so chunks were out of step. */
    MISALIGNED,

    /** The assembled 200 bytes failed the CRC-16 check. */
    BAD_CRC,
}

/** Result of feeding one chunk to [EnvelopeReassembler]. */
public sealed interface ReassemblyResult {
    /** More chunks are needed. */
    public data object NeedMore : ReassemblyResult

    /** A full, CRC-valid envelope has been assembled. */
    public class Complete(public val envelope: ByteArray) : ReassemblyResult

    /** The chunk (and possibly buffered chunks) were discarded. */
    public class Dropped(public val reason: DropReason) : ReassemblyResult
}

/**
 * Collects the ten 20-byte notifications of the data-sync characteristic into a 200-byte envelope.
 *
 * The protocol has no per-chunk sequence number, so a lost or duplicated chunk shifts every following
 * envelope. This class therefore resynchronises by: rejecting wrong-sized chunks; requiring the first
 * chunk to start with `01 01` or `01 02`; discarding a partial envelope that has gone quiet for
 * [staleAfterMillis]; and verifying the CRC-16 of every completed envelope.
 */
public class EnvelopeReassembler(private val staleAfterMillis: Long = 2_000) {
    private val buffer = ByteArray(SyncEnvelope.SIZE)
    private var filled = 0
    private var lastChunkAt = 0L

    /** Number of bytes currently buffered. */
    public val bufferedBytes: Int get() = filled

    public fun reset() {
        filled = 0
    }

    public fun accept(chunk: ByteArray, nowMillis: Long): ReassemblyResult {
        if (chunk.size != Frame.SIZE) {
            reset()
            return ReassemblyResult.Dropped(DropReason.BAD_CHUNK_LENGTH)
        }
        if (filled > 0 && nowMillis - lastChunkAt > staleAfterMillis) reset()
        if (filled == 0 && !looksLikeEnvelopeStart(chunk)) {
            return ReassemblyResult.Dropped(DropReason.MISALIGNED)
        }
        chunk.copyInto(buffer, filled)
        filled += chunk.size
        lastChunkAt = nowMillis
        if (filled < SyncEnvelope.SIZE) return ReassemblyResult.NeedMore
        filled = 0
        val complete = buffer.copyOf()
        if (Crc.hasValidCrc16(complete)) return ReassemblyResult.Complete(complete)
        // After a lost chunk this "envelope" ends with the first chunk of the *next* one. Keep it as the new start,
        // so one lost chunk costs one envelope instead of two.
        if (looksLikeEnvelopeStart(chunk)) {
            chunk.copyInto(buffer, 0)
            filled = chunk.size
        }
        return ReassemblyResult.Dropped(DropReason.BAD_CRC)
    }

    private fun looksLikeEnvelopeStart(chunk: ByteArray): Boolean = chunk.u8(0) == 1 && chunk.u8(1) in 1..3 // 3 = the answer to "request OTA info"
}
