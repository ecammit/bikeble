package org.bikeble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bikeble.model.DeviceInfo
import org.bikeble.protocol.CommandResponse
import org.bikeble.protocol.Commands
import org.bikeble.protocol.Crc
import org.bikeble.protocol.GattProfile
import org.bikeble.protocol.Opcodes
import org.bikeble.protocol.Ota
import org.bikeble.protocol.OtaProcess
import org.bikeble.protocol.RouteCodec
import org.bikeble.protocol.RouteData
import org.bikeble.protocol.RoutePoint
import org.bikeble.protocol.hexToBytes
import org.bikeble.protocol.toHex
import org.bikeble.session.BikeComputer
import org.bikeble.session.BikeConfig
import org.bikeble.session.BikeEvent
import org.bikeble.session.BikeTimeoutException
import org.bikeble.session.NotConnectedException
import org.bikeble.session.TransferException
import org.bikeble.session.TransferProgress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Vectors computed by an independent Python port of the official app's route code (see docs/protocol/13-route-upload.md). */
class RouteCodecTest {
    private val route = RouteData(
        listOf(RoutePoint(42_850_219, -78_704_034), RoutePoint(42_851_000, -78_703_000)),
        distanceMeters = 1234,
        durationSeconds = 300,
    )

    @Test
    fun coordinatesAreBcdWithTheSignInBitSeven() {
        assertEquals("0042850219", RouteCodec.coordinate(42_850_219).toHex())
        assertEquals("8078704034", RouteCodec.coordinate(-78_704_034).toHex())
        assertEquals("0100500000", RouteCodec.coordinate(100_500_000).toHex()) // the hundreds digit has its own nibble
        assertEquals("8179999999", RouteCodec.coordinate(-179_999_999).toHex())
    }

    @Test
    fun headerAndSegmentMatchTheGolden() {
        val blob = RouteCodec.encode(route)
        assertEquals(512 + 32 + 20, blob.size)
        // little-endian: checksum 0x2ac85, segment length 52, flag 1, distance 1234, duration 300, 2 points, 1 segment
        assertEquals("85ac0200" + "34000000" + "01" + "d2040000" + "2c010000" + "02000000" + "010002", blob.copyOfRange(0, 24).toHex())
        // two waypoints: the start and the destination
        assertEquals("0042850219" + "8078704034" + "0042851000" + "8078703000", blob.copyOfRange(24, 44).toHex())
        assertTrue(blob.copyOfRange(44, 512).all { it == 0.toByte() })
        assertEquals(
            "02000000000000000000000000000000000000000000000000000000000000000042850219807870403400428510008078703000",
            blob.copyOfRange(512, blob.size).toHex(),
        )
    }

    @Test
    fun waypointsFillTheHeaderUpToTheLimit() {
        val points = List(60) { RoutePoint(10_000_000 + it * 1_000, 20_000_000 + it * 500) }
        val waypoints = points.take(RouteCodec.MAX_WAYPOINTS)
        val blob = RouteCodec.encode(RouteData(points, 1_000, 200, waypoints))
        assertEquals(48, blob[23].toInt())
        assertEquals(RouteCodec.coordinate(waypoints[47].latitudeMicro).toHex(), blob.copyOfRange(24 + 470, 24 + 475).toHex())
        assertEquals(RouteCodec.coordinate(waypoints[47].longitudeMicro).toHex(), blob.copyOfRange(24 + 475, 24 + 480).toHex())
        assertTrue(blob.copyOfRange(504, 512).all { it == 0.toByte() })
        assertEquals(2, RouteCodec.encode(RouteData(points, 1_000, 200))[23].toInt()) // default: start and destination
        assertFailsWith<IllegalArgumentException> { RouteData(points, 1_000, 200, points.take(49)) }
    }

    @Test
    fun longRoutesAreCutIntoSegmentsThatShareTheirBoundaryPoint() {
        val points = List(250) { RoutePoint(10_000_000 + it * 1_000, 20_000_000 + it * 500) }
        val blob = RouteCodec.encode(RouteData(points, distanceMeters = 9_999, durationSeconds = 1_800))
        // 100 + 100 + 52 points: each segment starts on the last point of the one before.
        val sizes = listOf(100, 100, 52)
        assertEquals(512 + sizes.sumOf { 32 + it * 10 }, blob.size)
        assertEquals(sizes.size, (blob[21].toInt() and 0xFF) or ((blob[22].toInt() and 0xFF) shl 8))
        assertEquals(252L, (blob[17].toLong() and 0xFF) or ((blob[18].toLong() and 0xFF) shl 8) or ((blob[19].toLong() and 0xFF) shl 16) or ((blob[20].toLong() and 0xFF) shl 24))
        var offset = 512
        var first = 0
        for (size in sizes) {
            assertEquals(size, (blob[offset].toInt() and 0xFF) or ((blob[offset + 1].toInt() and 0xFF) shl 8))
            val firstPoint = blob.copyOfRange(offset + 32, offset + 42)
            assertEquals(RouteCodec.coordinate(points[first].latitudeMicro).toHex() + RouteCodec.coordinate(points[first].longitudeMicro).toHex(), firstPoint.toHex())
            first += size - 1
            offset += 32 + size * 10
        }
        val segments = blob.copyOfRange(512, blob.size)
        assertEquals(Ota.checksum(segments), (blob[0].toLong() and 0xFF) or ((blob[1].toLong() and 0xFF) shl 8) or ((blob[2].toLong() and 0xFF) shl 16) or ((blob[3].toLong() and 0xFF) shl 24))
        assertEquals(segments.size.toLong(), (blob[4].toLong() and 0xFF) or ((blob[5].toLong() and 0xFF) shl 8) or ((blob[6].toLong() and 0xFF) shl 16) or ((blob[7].toLong() and 0xFF) shl 24))
    }

    @Test
    fun morePointsThanTheLimitAreRefused() {
        val points = List(RouteCodec.MAX_POINTS + 1) { RoutePoint(1_000_000 + it, 2_000_000) }
        assertFailsWith<IllegalArgumentException> { RouteCodec.encode(RouteData(points, 10)) }
    }

    @Test
    fun aRouteNeedsTwoPoints() {
        assertFailsWith<IllegalArgumentException> { RouteData(listOf(RoutePoint(1, 1)), 10) }
    }

    @Test
    fun checksumIsTheSumOfLittleEndianWords() {
        assertEquals(1540L, Ota.checksum(byteArrayOf(1, 2, 3, 4))) // 0x0201 + 0x0403
        assertEquals(516L, Ota.checksum(byteArrayOf(1, 2, 3))) // 0x0201 + 0x03
        assertEquals(0L, Ota.checksum(ByteArray(0x1F001)))
    }

    @Test
    fun envelopesCarry190BytesAndAValidCrc() {
        val blob = RouteCodec.encode(route)
        assertEquals(3, Ota.packetCount(blob.size))
        val first = Ota.envelope(OtaProcess.ROUTE, blob, 0)
        assertEquals("011003000000be00", first.copyOfRange(0, 8).toHex())
        assertEquals("f738", first.copyOfRange(198, 200).toHex())
        val last = Ota.envelope(OtaProcess.ROUTE, blob, 2)
        assertEquals("011003000200b800", last.copyOfRange(0, 8).toHex()) // 184 valid bytes
        assertEquals("5ebf", last.copyOfRange(198, 200).toHex())
        assertTrue(Crc.hasValidCrc16(last))
        assertFailsWith<IllegalArgumentException> { Ota.envelope(OtaProcess.ROUTE, blob, 3) }
    }

    @Test
    fun agpsImageHasTheTimestampAtOffset508() {
        val image = Ota.agpsImage(ByteArray(10) { it.toByte() }, 1_700_000_000)
        assertEquals(512 + 10, image.size)
        assertEquals("141900000a000000", image.copyOfRange(0, 8).toHex()) // checksum 6420, length 10, little-endian
        assertEquals("00f15365", image.copyOfRange(508, 512).toHex())
        assertTrue(image.copyOfRange(8, 508).all { it == 0.toByte() })
    }

    @Test
    fun transferCommandsMatchTheGolden() {
        assertEquals("010710010001030000000000000000000000006a", Commands.otaStart(OtaProcess.ROUTE, 3).frames[0].toHex())
        assertEquals("010704010001020100000000000000000000007b", Commands.otaStart(OtaProcess.AGPS, 258).frames[0].toHex())
        assertEquals("010900000000000000000000000000000000007d", Commands.otaPacketStart().frames[0].toHex())
        assertEquals("0102000000000000000000000000000000000054", Commands.requestAgpsInfo().frames[0].toHex())
        assertEquals("01040000000000000000000000000000000000a8", Commands.requestExtendedInfo().frames[0].toHex())
    }

    @Test
    fun maxHeartRateUsesBothOfficialOpcodes() {
        assertEquals("010eb900000000000000000000000000000000e7", Commands.setMaxHeartRate(185).frames[0].toHex())
        assertEquals("010bb90000000000000000000000000000000065", Commands.setMaxHeartRateByte(185).frames[0].toHex())
    }
}

class NewResponseParsingTest {
    @Test
    fun agpsInfo() {
        val r = CommandResponse.parse("010200f1536500000000000000000000000000e8".hexToBytes())
        assertEquals(CommandResponse.AgpsInfo(1_700_000_000L), r)
    }

    @Test
    fun extendedInfo() {
        val r = CommandResponse.parse("0104aabbccddeeff00d2496bd2048051010000d9".hexToBytes())
        assertIs<CommandResponse.ExtendedInfo>(r)
        assertEquals("AA:BB:CC:DD:EE:FF", r.addressString)
        assertEquals(1_800_000_000L, r.warrantyEpochSeconds)
        assertEquals(1234, r.totalDistanceKm)
        assertEquals(86_400, r.totalTimeMinutes)
    }

    @Test
    fun otaRequests() {
        assertEquals(
            CommandResponse.OtaRequest(16, 1, 5),
            CommandResponse.parse("010710010500000000000000000000000000005b".hexToBytes()),
        )
        assertEquals(
            CommandResponse.OtaRequest(16, 2, 0),
            CommandResponse.parse("0107100200000000000000000000000000000032".hexToBytes()),
        )
        assertEquals(
            CommandResponse.OtaRequest(16, 3, 4),
            CommandResponse.parse("01071003040000000000000000000000000000ea".hexToBytes()),
        )
    }

    @Test
    fun otaWriteTimeoutAndHangUp() {
        val timeout = CommandResponse.parse("01060300000000000000000000000000000000ee".hexToBytes())
        assertIs<CommandResponse.OtaWriteResponse>(timeout)
        assertTrue(timeout.isTimeout)
        assertEquals(CommandResponse.HangUpRequest, CommandResponse.parse("0109010000000000000000000000000000000073".hexToBytes()))
        assertIs<CommandResponse.Other>(CommandResponse.parse(TestFrames.phoneResponse()))
    }

    @Test
    fun firmwareBytesAreBcd() {
        val info = (CommandResponse.parse(GoldenVectors.realDeviceInfo.hexToBytes()) as CommandResponse.DeviceInfoResponse).info
        assertEquals("1.0.15", info.firmwareString)
        assertEquals("12.34.56", info.copy(firmwareVersion = 0x123456).firmwareString)
        assertEquals("1.0.255", info.copy(firmwareVersion = 0x0100FF).firmwareString) // not BCD: shown as decimal
        assertNotNull(DeviceInfo::class)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TransferSessionTest {
    private val config = BikeConfig(deviceName = "TestPhone", commandTimeoutMillis = 1_000, transferRetryAfterMillis = 2_000, transferMaxRetries = 2, transferStartTimeoutMillis = 2_000)
    private val route = RouteData(
        listOf(RoutePoint(42_850_219, -78_704_034), RoutePoint(42_851_000, -78_703_000)),
        distanceMeters = 1234,
        durationSeconds = 300,
    )

    private fun TestScope.ready(bike: FakeBike): BikeComputer {
        val client = BikeComputer("aabbccddeeff", bike, MemoryStore(), config, CoroutineScope(backgroundScope.coroutineContext + SupervisorJob()))
        client.start(isKnownDevice = true)
        return client
    }

    @Test
    fun aRouteIsSentPacketByPacketAndTheDeviceReceivesTheImage() = runTest {
        val bike = FakeBike()
        val client = ready(bike)
        client.awaitReady()
        bike.writes.clear()
        val progress = client.uploadRoute(route).toList()
        assertEquals(
            listOf(
                TransferProgress.Started(3),
                TransferProgress.Sending(1, 3),
                TransferProgress.Sending(2, 3),
                TransferProgress.Sending(3, 3),
                TransferProgress.Finished,
            ),
            progress,
        )
        assertEquals("010710010001030000000000000000000000006a", bike.writes.first { it.opcode == Opcodes.OTA_START }.bytes.toHex())
        // each packet is preceded by the "packet start" command, then ten 20-byte writes
        val commandOps = bike.writes.filter { it.characteristic == GattProfile.COMMAND_WRITE }.map { it.opcode }
        // what the official app sends on connecting comes first, then the announcement, then one "packet start" per packet
        assertEquals(
            listOf(Opcodes.REQUEST_DEVICE_INFO_EXT, Opcodes.REQUEST_AGPS_INFO, Opcodes.REQUEST_OTA_INFO, Opcodes.OTA_START) +
                List(3) { Opcodes.OTA_PACKET_START },
            commandOps,
        )
        assertEquals(30, bike.writes.count { it.characteristic == GattProfile.ROUTE_OTA_WRITE && it.bytes.size == 20 })
        val image = bike.receivedPackets.flatMapIndexed { i, e ->
            val length = (e[6].toInt() and 0xFF) or ((e[7].toInt() and 0xFF) shl 8)
            assertTrue(Crc.hasValidCrc16(e), "packet $i")
            e.copyOfRange(8, 8 + length).toList()
        }.toByteArray()
        assertContentEquals(RouteCodec.encode(route), image)
    }

    @Test
    fun aPacketTheDeviceRejectsIsSentAgain() = runTest {
        val bike = FakeBike()
        bike.otaResendOnce = 1
        val client = ready(bike)
        client.awaitReady()
        val progress = client.uploadRoute(route).toList()
        assertEquals(TransferProgress.Finished, progress.last())
        assertEquals(listOf(0, 1, 1, 2), bike.receivedPackets.map { (it[4].toInt() and 0xFF) })
    }

    @Test
    fun aDeviceThatTimesOutFailsTheTransfer() = runTest {
        val bike = FakeBike()
        bike.otaTimesOut = true
        val client = ready(bike)
        client.awaitReady()
        assertFailsWith<BikeTimeoutException> { client.uploadRoute(route).toList() } // it never asks for a packet, however often it is asked
    }

    @Test
    fun aDeviceThatGoesQuietIsAnnouncedToAgainAndResumesWhereItLeftOff() = runTest {
        val bike = FakeBike()
        bike.otaStallAfter = 1 // gets packets 0 and 1, then says nothing
        val client = ready(bike)
        client.awaitReady()
        val progress = client.uploadRoute(route).toList()
        assertEquals(TransferProgress.Finished, progress.last())
        assertTrue(progress.contains(TransferProgress.Retrying(1, 2)))
        assertEquals(2, bike.otaStarts)
        assertEquals(listOf(0, 1, 2), bike.receivedPackets.map { it[4].toInt() and 0xFF }) // nothing was sent twice
    }

    @Test
    fun aDeviceThatTimesOutOnceIsTriedAgain() = runTest {
        val bike = FakeBike()
        bike.otaTimeoutOnce = true
        val client = ready(bike)
        client.awaitReady()
        val progress = client.uploadRoute(route).toList()
        assertEquals(TransferProgress.Finished, progress.last())
        assertEquals(TransferProgress.Retrying(1, 2), progress.first { it is TransferProgress.Retrying })
        assertEquals(2, bike.otaStarts)
    }

    @Test
    fun aTimeoutNoticeFollowedByTheDevicesOwnRepeatedRequestNeedsNoNewAnnouncement() = runTest {
        // Seen on hardware: status 6 code 3, then at once the request for the same packet again.
        val bike = FakeBike()
        bike.otaNoticeThenRepeat = 1
        val client = ready(bike)
        client.awaitReady()
        val progress = client.uploadRoute(route).toList()
        assertEquals(TransferProgress.Finished, progress.last())
        assertTrue(progress.none { it is TransferProgress.Retrying })
        assertEquals(1, bike.otaStarts)
        assertEquals(listOf(0, 1, 1, 2), bike.receivedPackets.map { it[4].toInt() and 0xFF })
    }

    @Test
    fun progressStartsOverAfterTheDeviceMadeProgress() = runTest {
        // Two stalls in a row (with a successful packet in between) do not add up to the limit of two retries.
        val bike = FakeBike()
        bike.otaStallAfter = 0
        val client = ready(bike)
        client.awaitReady()
        val first = client.uploadRoute(route).toList()
        assertEquals(TransferProgress.Finished, first.last())
        bike.otaStallAfter = 1
        val second = client.uploadRoute(route).toList()
        assertEquals(TransferProgress.Finished, second.last())
        assertEquals(TransferProgress.Retrying(1, 2), second.first { it is TransferProgress.Retrying })
    }

    @Test
    fun aSilentDeviceTimesOutAndTheQueueIsFreedAgain() = runTest {
        val bike = FakeBike()
        bike.otaSilent = true
        val client = ready(bike)
        client.awaitReady()
        assertFailsWith<BikeTimeoutException> { client.uploadRoute(route).toList() }
        bike.otaSilent = false
        assertEquals(TransferProgress.Finished, client.uploadRoute(route).toList().last())
    }

    @Test
    fun losingTheLinkAbortsTheTransfer() = runTest {
        val bike = FakeBike()
        bike.otaSilent = true
        val client = ready(bike)
        client.awaitReady()
        val result = async { runCatching { client.uploadRoute(route).toList() } }
        runCurrent()
        bike.disconnect()
        runCurrent()
        assertIs<NotConnectedException>(result.await().exceptionOrNull())
    }

    @Test
    fun anOversizedRouteIsRefusedBeforeAnythingIsSent() = runTest {
        val bike = FakeBike()
        val client = ready(bike)
        client.awaitReady()
        bike.writes.clear()
        val points = List(RouteCodec.MAX_POINTS + 1) { RoutePoint(1_000_000 + it, 2_000_000) }
        assertFailsWith<IllegalArgumentException> { client.uploadRoute(RouteData(points, 10)) }
        assertTrue(bike.writes.isEmpty())
    }

    @Test
    fun agpsDataGetsItsHeader() = runTest {
        val bike = FakeBike()
        val client = ready(bike)
        client.awaitReady()
        val data = ByteArray(400) { it.toByte() }
        val progress = client.updateAgps(data, 1_700_000_000).toList()
        assertEquals(TransferProgress.Started(Ota.packetCount(512 + 400)), progress.first())
        assertEquals(OtaProcess.AGPS, bike.receivedPackets.first()[1].toInt())
        val image = bike.receivedPackets.flatMap { e -> e.copyOfRange(8, 8 + ((e[6].toInt() and 0xFF) or ((e[7].toInt() and 0xFF) shl 8))).toList() }
        assertContentEquals(Ota.agpsImage(data, 1_700_000_000), image.toByteArray())
    }

    @Test
    fun extendedAndAgpsInfoAreRead() = runTest {
        val bike = FakeBike()
        val client = ready(bike)
        client.awaitReady()
        assertEquals("AA:BB:CC:DD:EE:FF", client.readExtendedInfo().addressString)
        assertEquals(1_700_000_000L, client.readAgpsInfo().epochSeconds)
    }

    @Test
    fun aHangUpRequestIsReportedAsAnEvent() = runTest {
        val bike = FakeBike()
        val client = ready(bike)
        client.awaitReady()
        val events = mutableListOf<BikeEvent>()
        backgroundScope.launchCollect(client.events) { events += it }
        bike.pushResponse("0109010000000000000000000000000000000073".hexToBytes())
        runCurrent()
        assertTrue(events.any { it === BikeEvent.HangUpRequested })
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class OtaInfoTest {
    @Test
    fun theOtaInfoEnvelopeIsReturnedAndKeptOutOfTheRideSync() = runTest {
        val bike = FakeBike()
        val client = BikeComputer("aabbccddeeff", bike, MemoryStore(), BikeConfig(commandTimeoutMillis = 1_000), CoroutineScope(backgroundScope.coroutineContext + SupervisorJob()))
        client.start(isKnownDevice = true)
        client.awaitReady()
        val info = client.readOtaInfo()
        assertEquals(200, info.size)
        assertEquals(3, info[1].toInt())
    }

    @Test
    fun aTransferStillStartsWhenTheUnitIgnoresTheOptionalQuestions() = runTest {
        val bike = FakeBike()
        bike.answerInfoRequests = false
        val client = BikeComputer("aabbccddeeff", bike, MemoryStore(), BikeConfig(commandTimeoutMillis = 500, transferRetryAfterMillis = 2_000), CoroutineScope(backgroundScope.coroutineContext + SupervisorJob()))
        client.start(isKnownDevice = true)
        client.awaitReady()
        val route = RouteData(listOf(RoutePoint(42_850_219, -78_704_034), RoutePoint(42_851_000, -78_703_000)), 1234)
        assertEquals(TransferProgress.Finished, client.uploadRoute(route).toList().last())
    }
}
