package org.bikeble

import org.bikeble.model.AlertType
import org.bikeble.model.Brand
import org.bikeble.model.DeviceDateTime
import org.bikeble.model.DisplayLanguage
import org.bikeble.model.DistanceUnit
import org.bikeble.model.HardwareType
import org.bikeble.model.TaillightMode
import org.bikeble.protocol.AckDataType
import org.bikeble.protocol.AckResult
import org.bikeble.protocol.Bcd
import org.bikeble.protocol.CommandResponse
import org.bikeble.protocol.Commands
import org.bikeble.protocol.Crc
import org.bikeble.protocol.DropReason
import org.bikeble.protocol.EnvelopeReassembler
import org.bikeble.protocol.EnvelopeType
import org.bikeble.protocol.GattProfile
import org.bikeble.protocol.OutgoingMessage
import org.bikeble.protocol.ReassemblyResult
import org.bikeble.protocol.SensorNotification
import org.bikeble.protocol.SyncEnvelope
import org.bikeble.protocol.hexToBytes
import org.bikeble.protocol.toHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChecksumTest {
    @Test
    fun crc8MatchesOriginalJavaImplementation() {
        for ((hex, expected) in GoldenVectors.crc8Cases) {
            assertEquals(expected, Crc.crc8(hex.hexToBytes()), hex)
        }
    }

    @Test
    fun crc16MatchesOriginalJavaImplementation() {
        for ((hex, expected) in GoldenVectors.crc16Cases) {
            assertEquals(expected, Crc.crc16(hex.hexToBytes()), hex)
        }
    }

    @Test
    fun crc16StandardCheckValue() {
        // CRC-16/XMODEM of "123456789" is 0x31C3. Build a buffer where bytes 1..9 are the check string.
        val buf = ByteArray(12)
        "123456789".encodeToByteArray().copyInto(buf, 1)
        assertEquals(0x31C3, Crc.crc16(buf))
    }

    @Test
    fun setAndValidateRoundTrip() {
        val frame = ByteArray(20) { it.toByte() }
        Crc.setCrc8(frame)
        assertTrue(Crc.hasValidCrc8(frame))
        frame[5] = (frame[5] + 1).toByte()
        assertFalse(Crc.hasValidCrc8(frame))

        val env = ByteArray(200) { (it * 7).toByte() }
        Crc.setCrc16(env)
        assertTrue(Crc.hasValidCrc16(env))
        env[100] = (env[100] + 1).toByte()
        assertFalse(Crc.hasValidCrc16(env))
    }
}

class BcdAndTimeTest {
    @Test
    fun bcdRoundTrip() {
        for (n in 0..99) assertEquals(n, Bcd.decode(Bcd.encode(n)))
        assertEquals(0x59.toByte(), Bcd.encode(59))
    }

    @Test
    fun bcdRejectsNonDecimalNibbles() {
        assertNull(Bcd.decode(0x0A))
        assertNull(Bcd.decode(0xA0.toByte()))
        assertNull(Bcd.decode(0xFF.toByte()))
    }

    @Test
    fun readDateTimeAcceptsBinaryMonthForOctoberToDecember() {
        val bcd = byteArrayOf(0x24, 0x10, 0x31, 0x13, 0x05, 0x09)
        val bin = byteArrayOf(0x24, 0x0A, 0x31, 0x13, 0x05, 0x09)
        val expected = DeviceDateTime(2024, 10, 31, 13, 5, 9)
        assertEquals(expected, Bcd.readDateTime(bcd, 0))
        assertEquals(expected, Bcd.readDateTime(bin, 0))
    }

    @Test
    fun readDateTimeRejectsGarbageInsteadOfThrowing() {
        assertNull(Bcd.readDateTime(ByteArray(6) { 0xFF.toByte() }, 0))
        assertNull(Bcd.readDateTime(byteArrayOf(0x24, 0x13, 0x01, 0, 0, 0), 0)) // month 13
        assertNull(Bcd.readDateTime(byteArrayOf(0x24, 0x01, 0x01), 0)) // too short
    }

    @Test
    fun epochConversion() {
        val t = DeviceDateTime(2024, 10, 31, 12, 0, 0)
        assertEquals(1_730_376_000_000L, t.toEpochMillis(0))
        assertEquals(1_730_376_000_000L + 4 * 3_600_000L, t.toEpochMillis(-4 * 3600))
        assertEquals(t, DeviceDateTime.fromEpochMillis(1_730_376_000_000L, 0))
        assertEquals(DeviceDateTime(2024, 10, 31, 8, 0, 0), DeviceDateTime.fromEpochMillis(1_730_376_000_000L, -4 * 3600))
        // leap day and pre-epoch-style rollover
        val leap = DeviceDateTime(2024, 2, 29, 23, 59, 59)
        assertEquals(leap, DeviceDateTime.fromEpochMillis(leap.toEpochMillis(3600), 3600))
        val y2k = DeviceDateTime(2000, 1, 1, 0, 0, 0)
        assertEquals(946_684_800_000L, y2k.toEpochMillis(0))
    }

    @Test
    fun sortableKeyRoundTripAndOrdering() {
        val a = DeviceDateTime(2024, 10, 31, 13, 5, 9)
        assertEquals(20241031130509L, a.toSortableLong())
        assertEquals(a, DeviceDateTime.fromSortableLong(a.toSortableLong()))
        assertTrue(a < DeviceDateTime(2024, 11, 1, 0, 0, 0))
    }

    @Test
    fun zoneByteEncodesSignAndWholeHours() {
        assertEquals(0x00, Commands.zoneByte(0))
        assertEquals(0x0A, Commands.zoneByte(10 * 3600))
        assertEquals(0x14, Commands.zoneByte(-4 * 3600))
        assertEquals(0x05, Commands.zoneByte(5 * 3600 + 1800)) // +5:30 truncates, as the original did
        assertEquals(0x14, Commands.zoneByte(-4 * 3600 - 1800))
    }
}

class CommandBuilderTest {
    private val t = DeviceDateTime(2024, 10, 31, 13, 5, 9)

    private fun OutgoingMessage.single(): String {
        assertEquals(1, frames.size)
        return frames[0].toHex()
    }

    @Test
    fun commandFramesMatchGolden() {
        assertEquals(GoldenVectors.requestDeviceInfo, Commands.requestDeviceInfo().single())
        assertEquals(GoldenVectors.requestSummaries, Commands.requestActivitySummaries(t).single())
        assertEquals(GoldenVectors.requestData, Commands.requestActivityData(t).single())
        assertEquals(GoldenVectors.requestDataBinaryMonth, Commands.requestActivityData(t, binaryMonth = true).single())
        assertEquals(
            GoldenVectors.requestDataMay,
            Commands.requestActivityData(DeviceDateTime(2025, 5, 2, 7, 8, 9)).single(),
        )
        assertEquals(GoldenVectors.ackSaved, Commands.syncAck(AckResult.SAVED, AckDataType.SAMPLES, 258).single())
        assertEquals(GoldenVectors.ackNotSavedPreview, Commands.syncAck(AckResult.NOT_SAVED, AckDataType.SUMMARY, 0).single())
        assertEquals(GoldenVectors.clientHello, Commands.clientHello().single())
        assertEquals(GoldenVectors.alertRequest, Commands.alertRequest().single())
    }

    @Test
    fun commandsGoToTheCommandCharacteristicAndSettingsToThePropertyCharacteristic() {
        assertEquals(GattProfile.COMMAND_WRITE, Commands.requestDeviceInfo().characteristic)
        assertEquals(GattProfile.COMMAND_WRITE, Commands.clientHello().characteristic)
        assertEquals(GattProfile.PROPERTY_WRITE, Commands.setWheel(0x8A).characteristic)
        assertEquals(GattProfile.MESSAGE_WRITE, Commands.alertData(AlertType.TEXT, "a", "b").characteristic)
    }

    @Test
    fun settingFramesMatchGolden() {
        assertEquals(GoldenVectors.setTimeWest, Commands.setTime(t, -4 * 3600).single())
        assertEquals(
            GoldenVectors.setTimeEast,
            Commands.setTime(DeviceDateTime(2025, 1, 2, 3, 4, 5), 10 * 3600).single(),
        )
        assertEquals(GoldenVectors.setVibrate, Commands.setVibrateToWake(true).single())
        assertEquals(GoldenVectors.setWheel, Commands.setWheel(0x8A).single())
        assertEquals(GoldenVectors.setLanguage, Commands.setLanguage(DisplayLanguage.ENGLISH).single())
        assertEquals(GoldenVectors.setTaillight, Commands.setTaillight(TaillightMode.ON).single())
        assertEquals(GoldenVectors.setDistanceUnit, Commands.setDistanceUnit(DistanceUnit.MILES).single())
        assertEquals(GoldenVectors.setDeviceName, Commands.setDeviceName("Pixel 9").single())
    }

    @Test
    fun deviceNameNeverSplitsACharacterAndNeverOverflows() {
        // 2 ASCII + 6 euro signs (3 bytes each): only four euros fit in 16 bytes.
        assertEquals(GoldenVectors.setDeviceNameEuro, Commands.setDeviceName("ab" + "€".repeat(6)).single())
        // Surrogate pair (4 bytes) that would straddle the limit is dropped whole.
        val frame = Commands.setDeviceName("a".repeat(14) + "😀").frames[0]
        assertContentEquals("a".repeat(14).encodeToByteArray(), frame.copyOfRange(2, 16))
        assertEquals(0, frame[16].toInt())
        assertEquals(0, frame[17].toInt())
        // Later, smaller characters are NOT squeezed in after a larger one was skipped.
        val skipped = Commands.setDeviceName("a".repeat(15) + "€" + "b").frames[0]
        assertEquals(0, skipped[17].toInt())
    }

    @Test
    fun alertIsTenChunksOfTwentyBytesWithTrailingCrc16() {
        val msg = Commands.alertData(AlertType.TEXT, "Alice", "Hello there")
        assertEquals(10, msg.frames.size)
        assertTrue(msg.frames.all { it.size == 20 })
        val joined = msg.frames.fold(ByteArray(0)) { acc, f -> acc + f }
        assertEquals(GoldenVectors.alertEnvelope, joined.toHex())
        assertTrue(Crc.hasValidCrc16(joined))
    }

    @Test
    fun alertTitleAndMessageAreTruncated() {
        val joined = Commands.alertData(AlertType.CALL, "T".repeat(40), "M".repeat(400))
            .frames.fold(ByteArray(0)) { acc, f -> acc + f }
        assertEquals(200, joined.size)
        assertEquals('T'.code.toByte(), joined[17])
        assertEquals('M'.code.toByte(), joined[18])
        assertEquals('M'.code.toByte(), joined[197])
        assertTrue(Crc.hasValidCrc16(joined))
    }

    @Test
    fun wheelCodeValidated() {
        assertFailsWith<IllegalArgumentException> { Commands.setWheel(0x100) }
    }

    private inline fun <reified T : Throwable> assertFailsWith(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            assertTrue(e is T, "unexpected ${e::class}")
            return
        }
        throw AssertionError("expected ${T::class}")
    }
}

class ResponseParserTest {
    @Test
    fun parsesDeviceInfo() {
        val r = CommandResponse.parse(GoldenVectors.deviceInfo.hexToBytes())
        assertIs<CommandResponse.DeviceInfoResponse>(r)
        val i = r.info
        assertEquals(0x010203, i.firmwareVersion) // original code produced garbage here (shift precedence bug)
        assertEquals("1.2.3", i.firmwareString)
        assertEquals(50, i.frequency)
        assertEquals(DisplayLanguage.ENGLISH, i.language)
        assertEquals(80, i.backlight)
        assertEquals(77, i.batteryPercent)
        assertEquals(TaillightMode.ON, i.taillight)
        assertTrue(i.mute)
        assertTrue(i.hasGps)
        assertEquals(DistanceUnit.MILES, i.distanceUnit)
        assertEquals(HardwareType.V1, i.hardwareType)
        assertEquals(Brand.LEOPARD, i.brand)
        assertEquals(0x8A, i.wheelCode)
        assertTrue(i.allowsNotifications)
        assertEquals(90, i.favoriteCadence)
        assertTrue(i.vibrateToWake)
    }

    @Test
    fun parsesSyncCompletion() {
        val ok = CommandResponse.parse(GoldenVectors.syncDoneOk.hexToBytes())
        assertIs<CommandResponse.SyncComplete>(ok)
        assertEquals(0, ok.resultCode)
        assertFalse(ok.isKnownError)
        val nf = CommandResponse.parse(GoldenVectors.syncDoneNotFound.hexToBytes())
        assertIs<CommandResponse.SyncComplete>(nf)
        assertTrue(nf.isKnownError)
        assertEquals(CommandResponse.SyncComplete.ERROR_NOT_FOUND, nf.resultCode)
    }

    @Test
    fun rejectsBadFrames() {
        val good = GoldenVectors.deviceInfo.hexToBytes()
        assertNull(CommandResponse.parse(good.copyOf(19)))
        assertNull(CommandResponse.parse(good.copyOf().also { it[0] = 2 }))
        assertNull(CommandResponse.parse(good.copyOf().also { it[19] = (it[19] + 1).toByte() }))
    }

    @Test
    fun unknownStatusIsPreservedNotDropped() {
        val f = ByteArray(20).also { it[0] = 1; it[1] = 9; it[2] = 5 }
        Crc.setCrc8(f)
        val r = CommandResponse.parse(f)
        assertIs<CommandResponse.Other>(r)
        assertEquals(9, r.status)
    }

    @Test
    fun parsesBatterySensorFrame() {
        val r = SensorNotification.parse(GoldenVectors.battery.hexToBytes())
        assertEquals(SensorNotification.Battery(67, true), r)
        val unknown = ByteArray(20).also { it[0] = 1; it[1] = 5 }
        Crc.setCrc8(unknown)
        assertIs<SensorNotification.Unknown>(SensorNotification.parse(unknown))
    }
}

class SyncEnvelopeTest {
    @Test
    fun parsesSummaryEnvelope() {
        val e = assertNotNull(SyncEnvelope.parse(GoldenVectors.summaryEnvelope.hexToBytes()))
        assertEquals(EnvelopeType.SUMMARY, e.type)
        assertEquals(1, e.totalEnvelopes)
        assertEquals(0, e.index)
        assertTrue(e.isLast)
        assertEquals(1, e.summaries.size)
        assertEquals(0, e.undecodableFragments)
        val s = e.summaries[0]
        assertEquals(DeviceDateTime(2024, 10, 31, 13, 5, 9), s.stopTime)
        assertEquals(DeviceDateTime(2024, 10, 31, 12, 0, 0), s.startTime)
        assertEquals(10, s.sampleRate)
        assertEquals(12345L, s.totalDistance)
        assertEquals(3909L, s.totalTime)
        assertEquals(87, s.climbHeight)
        assertEquals(5, s.unknown)
        assertEquals(391, s.sampleCount)
    }

    @Test
    fun parsesSampleEnvelope() {
        val e = assertNotNull(SyncEnvelope.parse(GoldenVectors.sampleEnvelope.hexToBytes()))
        assertEquals(EnvelopeType.COMPLETE, e.type)
        assertEquals(3, e.totalEnvelopes)
        assertEquals(1, e.index)
        assertEquals(false, e.isLast)
        assertEquals(2, e.samples.size)
        val a = e.samples[0]
        assertEquals(DeviceDateTime(2024, 10, 31, 12, 0, 10), a.time)
        assertEquals(42_361_145, a.latitudeMicroDegrees)
        assertEquals(-71_057_083, a.longitudeMicroDegrees) // first byte 0x80: bit 7 = negative
        assertTrue(a.hasFix)
        assertEquals(123, a.altitude)
        assertEquals(18, a.averageSpeed)
        assertEquals(25, a.maxSpeed)
        assertEquals(1500L, a.distanceFromStart)
        assertEquals(60, a.averageCadence)
        assertEquals(80, a.maxCadence)
        assertEquals(120, a.averageHeartRate)
        assertEquals(150, a.maxHeartRate)
        assertEquals("00423611458071057083", a.rawPosition)
        val b = e.samples[1]
        assertEquals(3, b.sampleType)
        assertEquals(0, b.latitudeMicroDegrees)
        assertFalse(b.hasFix) // (0,0) is "no fix"
    }

    @Test
    fun rejectsCorruptedEnvelope() {
        val bytes = GoldenVectors.sampleEnvelope.hexToBytes()
        bytes[50] = (bytes[50] + 1).toByte()
        assertNull(SyncEnvelope.parse(bytes))
        assertNull(SyncEnvelope.parse(bytes.copyOf(199)))
    }

    @Test
    fun undecodableFragmentIsCountedNotFatal() {
        val bytes = GoldenVectors.sampleEnvelope.hexToBytes()
        // corrupt fragment 0's BCD month (offset 4 + 3) then repair the CRC
        bytes[4 + 3] = 0xFF.toByte()
        Crc.setCrc16(bytes)
        val e = assertNotNull(SyncEnvelope.parse(bytes))
        assertEquals(1, e.samples.size)
        assertEquals(1, e.undecodableFragments)
    }

    @Test
    fun unknownEnvelopeTypeIsReportedNotThrown() {
        val bytes = GoldenVectors.sampleEnvelope.hexToBytes()
        bytes[1] = 9
        Crc.setCrc16(bytes)
        val e = assertNotNull(SyncEnvelope.parse(bytes))
        assertNull(e.type)
        assertEquals(9, e.typeCode)
    }
}

class ReassemblerTest {
    private fun chunks(hex: String): List<ByteArray> = hex.hexToBytes().let { b -> List(10) { b.copyOfRange(it * 20, it * 20 + 20) } }

    @Test
    fun assemblesTenChunks() {
        val r = EnvelopeReassembler()
        val parts = chunks(GoldenVectors.sampleEnvelope)
        for (i in 0 until 9) assertEquals(ReassemblyResult.NeedMore, r.accept(parts[i], i * 10L))
        val done = r.accept(parts[9], 90)
        assertIs<ReassemblyResult.Complete>(done)
        assertEquals(GoldenVectors.sampleEnvelope, done.envelope.toHex())
    }

    @Test
    fun rejectsWrongSizedChunkAndResets() {
        val r = EnvelopeReassembler()
        val parts = chunks(GoldenVectors.sampleEnvelope)
        r.accept(parts[0], 0)
        val d = r.accept(ByteArray(19), 1)
        assertIs<ReassemblyResult.Dropped>(d)
        assertEquals(DropReason.BAD_CHUNK_LENGTH, d.reason)
        assertEquals(0, r.bufferedBytes)
    }

    @Test
    fun droppedChunkIsDetectedByCrcAndNextEnvelopeStillWorks() {
        val r = EnvelopeReassembler()
        val parts = chunks(GoldenVectors.sampleEnvelope)
        // Lose chunk 4; the envelope is therefore 10 chunks only if the *next* envelope donates one.
        val stream = parts.filterIndexed { i, _ -> i != 4 } + chunks(GoldenVectors.summaryEnvelope).take(1)
        var last: ReassemblyResult = ReassemblyResult.NeedMore
        stream.forEachIndexed { i, c -> last = r.accept(c, i.toLong()) }
        assertIs<ReassemblyResult.Dropped>(last)
        assertEquals(DropReason.BAD_CRC, (last as ReassemblyResult.Dropped).reason)
        // The chunk that was swallowed into the failed envelope was really the start of the next one, and was kept:
        // supplying the other nine chunks completes that envelope. One lost chunk cost one envelope, not two.
        var res: ReassemblyResult = ReassemblyResult.NeedMore
        chunks(GoldenVectors.summaryEnvelope).drop(1).forEachIndexed { i, c -> res = r.accept(c, 100L + i) }
        assertIs<ReassemblyResult.Complete>(res)
        assertEquals(GoldenVectors.summaryEnvelope, (res as ReassemblyResult.Complete).envelope.toHex())
    }

    @Test
    fun midEnvelopeChunkAtStartIsTreatedAsMisaligned() {
        val r = EnvelopeReassembler()
        val parts = chunks(GoldenVectors.sampleEnvelope)
        val d = r.accept(parts[3], 0)
        assertIs<ReassemblyResult.Dropped>(d)
        assertEquals(DropReason.MISALIGNED, d.reason)
    }

    @Test
    fun stalePartialEnvelopeIsDiscarded() {
        val r = EnvelopeReassembler(staleAfterMillis = 1_000)
        val old = chunks(GoldenVectors.sampleEnvelope)
        r.accept(old[0], 0)
        r.accept(old[1], 10)
        // 5 seconds later a fresh envelope starts: the stale partial must not poison it.
        var res: ReassemblyResult = ReassemblyResult.NeedMore
        chunks(GoldenVectors.summaryEnvelope).forEachIndexed { i, c -> res = r.accept(c, 5_000L + i) }
        assertIs<ReassemblyResult.Complete>(res)
    }
}

/** Frames captured from a real "Leopard Pro" (hardware V1). Anything here stopped being a hypothesis. */
class RealDeviceTest {
    @Test
    fun deviceInfoFromRealHardware() {
        val r = CommandResponse.parse(GoldenVectors.realDeviceInfo.hexToBytes())
        assertIs<CommandResponse.DeviceInfoResponse>(r) // CRC-8 and layout accepted by a real device's output
        val i = r.info
        assertEquals("1.0.15", i.firmwareString) // bytes 01 00 15 are BCD, as the official app reads them
        assertEquals(DisplayLanguage.ENGLISH, i.language)
        assertEquals(DistanceUnit.MILES, i.distanceUnit)
        assertEquals(HardwareType.V1, i.hardwareType)
        assertEquals(Brand.LEOPARD_PRO, i.brand)
        assertEquals(0xC3, i.wheelCode)
        assertEquals(TaillightMode.ON_WHEN_DARK, i.taillight)
        assertEquals(30, i.backlight)
        assertTrue(i.hasGps && i.mute && i.vibrateToWake && i.allowsNotifications)
    }

    @Test
    fun batteryAndSyncFinishedFromRealHardware() {
        assertEquals(SensorNotification.Battery(9, true), SensorNotification.parse(GoldenVectors.realBattery.hexToBytes()))
        val done = CommandResponse.parse(GoldenVectors.realSyncFinished.hexToBytes())
        assertIs<CommandResponse.SyncComplete>(done)
        assertEquals(1, done.kind)
        assertEquals(0, done.resultCode)
        assertEquals(47, done.envelopeCount)
        assertTrue(done.isSuccess)
        assertFalse(done.isKnownError)
    }

    @Test
    fun nothingNewFromRealHardwareIsNotAnError() {
        val r = CommandResponse.parse(GoldenVectors.realNothingNew.hexToBytes())
        assertIs<CommandResponse.SyncComplete>(r)
        assertEquals(2, r.resultCode)
        assertEquals(0, r.envelopeCount)
        assertTrue(r.isNothingNew)
        assertFalse(r.isKnownError)
    }

    @Test
    fun summaryFragmentFromRealHardwareDecodesAndItsTrailerIsACrc() {
        val fragment = GoldenVectors.realSummaryFragment.hexToBytes()
        val env = TestFrames.envelope(1, 1, 0, listOf(fragment))
        val parsed = assertNotNull(SyncEnvelope.parse(env))
        assertEquals(0, parsed.fragmentCrcFailures)
        val s = parsed.summaries.single()
        assertEquals(DeviceDateTime(2026, 3, 16, 18, 40, 10), s.stopTime)
        assertEquals(DeviceDateTime(2026, 3, 16, 17, 54, 8), s.startTime)
        assertEquals(10, s.sampleRate)
        assertEquals(19_438L, s.totalDistance)
        assertEquals(2_496L, s.totalTime)
        assertEquals(55, s.climbHeight)
        assertEquals(279, s.sampleCount)
        // Units: 19438 / 2496 = 7.79, and the device's own per-sample speeds averaged 7.7: metres, seconds, m/s.
        assertEquals(7.79, s.totalDistance.toDouble() / s.totalTime, 0.01)
    }

    @Test
    fun aCorruptedFragmentTrailerIsReportedNotDropped() {
        val fragment = GoldenVectors.realSummaryFragment.hexToBytes().also { it[10] = (it[10] + 1).toByte() }
        val parsed = assertNotNull(SyncEnvelope.parse(TestFrames.envelope(1, 1, 0, listOf(fragment))))
        assertEquals(1, parsed.summaries.size)
        assertEquals(1, parsed.fragmentCrcFailures)
    }

    @Test
    fun coordinatesFollowTheSignBitAndNoFixSentinel() {
        fun sample(lat: String, lon: String): org.bikeble.model.DataSample {
            val f = TestFrames.sampleFragment(DeviceDateTime(2026, 3, 16, 18, 0, 0))
            (lat + lon).hexToBytes().copyInto(f, 8)
            TestFrames.seal(f)
            return assertNotNull(SyncEnvelope.parse(TestFrames.envelope(2, 1, 0, listOf(f)))).samples.single()
        }
        val west = sample("0042361145", "8071057083") // Boston: bit 7 set means negative
        assertEquals(42_361_145, west.latitudeMicroDegrees)
        assertEquals(-71_057_083, west.longitudeMicroDegrees)
        val east = sample("8033868800", "0015120930") // 0x80 sign on the latitude: southern hemisphere
        assertEquals(-33_868_800, east.latitudeMicroDegrees)
        assertEquals(15_120_930, east.longitudeMicroDegrees)
        val none = sample("9999999999", "9999999999") // what a real device sends without GPS
        assertNull(none.latitudeMicroDegrees)
        assertFalse(none.hasFix)
        assertEquals("99999999999999999999", none.rawPosition)
    }

    @Test
    fun envelopeCountIsTheCeilingOfSampleCountOverSix() {
        // Seen on hardware: 279 samples in 47 envelopes, with 3 padding slots in the last one.
        assertEquals(47, (279 + 5) / 6)
        assertEquals(3, 47 * 6 - 279)
    }
}
