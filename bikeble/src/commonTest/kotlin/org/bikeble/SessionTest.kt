package org.bikeble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bikeble.model.ActivitySummary
import org.bikeble.model.AlertType
import org.bikeble.model.DeviceDateTime
import org.bikeble.model.DisplayLanguage
import org.bikeble.model.DistanceUnit
import org.bikeble.protocol.GattProfile
import org.bikeble.protocol.Opcodes
import org.bikeble.protocol.toHex
import org.bikeble.session.BikeComputer
import org.bikeble.session.BikeConfig
import org.bikeble.session.BikeEvent
import org.bikeble.session.BikeTimeoutException
import org.bikeble.session.DeviceSettings
import org.bikeble.session.DeviceSyncException
import org.bikeble.session.IncompleteTransferException
import org.bikeble.session.NotConnectedException
import org.bikeble.session.PairingFailedException
import org.bikeble.session.Phase
import org.bikeble.session.StoreException
import org.bikeble.session.SyncProgress
import org.bikeble.transport.BondState
import org.bikeble.transport.LinkState
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    private val config = BikeConfig(deviceName = "TestPhone", commandTimeoutMillis = 1_000, syncIdleTimeoutMillis = 2_000, pairingTimeoutMillis = 10_000)

    private fun TestScope.newClient(
        bike: FakeBike,
        store: MemoryStore = MemoryStore(),
        cfg: BikeConfig = config,
    ) = BikeComputer("aabbccddeeff", bike, store, cfg, CoroutineScope(backgroundScope.coroutineContext + SupervisorJob()))

    private fun ride(stop: DeviceDateTime, samples: Int = 3, envelopes: Int = 1): FakeBike.Ride {
        val start = DeviceDateTime(stop.year, stop.month, stop.day, 8, 0, 0)
        val summary = ActivitySummary(stop, start, 10, 12_345, 3_909, 87, 5, samples)
        return FakeBike.Ride(summary, List(envelopes) { e -> List(samples) { s -> DeviceDateTime(stop.year, stop.month, stop.day, 8, e, s) } })
    }

    private val may = DeviceDateTime(2025, 5, 2, 9, 30, 0)
    private val oct = DeviceDateTime(2024, 10, 31, 13, 5, 9)

    // ---------------------------------------------------------------- connect / pair

    @Test
    fun knownDeviceSubscribesInOrderAndReadsInfo() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(isKnownDevice = true)
        val s = client.awaitReady()
        assertEquals(Phase.READY, s.phase)
        assertEquals(GattProfile.SUBSCRIPTION_ORDER, bike.subscriptions)
        assertEquals(77, s.info?.batteryPercent)
        assertEquals(listOf(Opcodes.REQUEST_DEVICE_INFO), bike.writes.map { it.opcode })
    }

    @Test
    fun unknownDeviceOnIosStylePlatformSendsPairingMessagesFirst() = runTest {
        val bike = FakeBike(BondState.UNKNOWN)
        val client = newClient(bike)
        client.start(isKnownDevice = false)
        client.awaitReady()
        val first = bike.writes.take(2)
        assertEquals(GattProfile.COMMAND_WRITE, first[0].characteristic)
        assertEquals(GoldenVectors.clientHello, first[0].bytes.toHex())
        assertEquals(GattProfile.PROPERTY_WRITE, first[1].characteristic)
        assertEquals(Opcodes.SET_DEVICE_NAME, first[1].opcode)
        assertTrue(first[1].bytes.copyOfRange(2, 11).decodeToString().startsWith("TestPhone"))
    }

    @Test
    fun aStaleBondOnANewDeviceStillGetsThePairingHandshake() = runTest {
        // The phone still holds a bond, but the device forgot it (e.g. it was paired with another phone since). Skipping the
        // handshake used to leave the device rejecting every connection, and the session reconnecting forever.
        val bike = FakeBike(BondState.BONDED)
        val client = newClient(bike)
        client.start(isKnownDevice = false)
        client.awaitReady()
        assertEquals(GoldenVectors.clientHello, bike.writes.first().bytes.toHex())
        assertEquals(Opcodes.SET_DEVICE_NAME, bike.writes[1].opcode)
    }

    @Test
    fun aKnownDeviceWithABondIsNotSentTheHandshakeAgain() = runTest {
        val bike = FakeBike(BondState.BONDED)
        val client = newClient(bike)
        client.start(isKnownDevice = true)
        client.awaitReady()
        assertEquals(listOf(Opcodes.REQUEST_DEVICE_INFO), bike.writes.map { it.opcode })
    }

    @Test
    fun androidStylePairingWaitsForBond() = runTest {
        val bike = FakeBike(BondState.NONE)
        bike.onHello = { bike.bondState.value = BondState.BONDING }
        val client = newClient(bike)
        val events = mutableListOf<BikeEvent>()
        backgroundScope.launchCollect(client.events) { events += it }
        client.start()
        runCurrent()
        assertEquals(Phase.PAIRING, client.state.value.phase)
        bike.bondState.value = BondState.BONDED
        client.awaitReady()
        assertTrue(events.any { it is BikeEvent.PairingCompleted })
    }

    @Test
    fun rejectedPairingFails() = runTest {
        val bike = FakeBike(BondState.NONE)
        bike.onHello = { bike.bondState.value = BondState.BONDING }
        val client = newClient(bike)
        client.start()
        runCurrent()
        bike.bondState.value = BondState.NONE
        val e = assertFailsWith<PairingFailedException> { client.awaitReady() }
        assertTrue(e.message!!.contains("rejected"))
    }

    @Test
    fun pairingTimesOutInsteadOfHangingForever() = runTest {
        val bike = FakeBike(BondState.NONE)
        val client = newClient(bike)
        client.start()
        assertFailsWith<PairingFailedException> { client.awaitReady(timeoutMillis = 60_000) }
    }

    @Test
    fun missingDeviceInfoFailsAfterRetriesAndDoesNotWedge() = runTest {
        val bike = FakeBike()
        bike.answerDeviceInfo = false
        val client = newClient(bike)
        client.start(true)
        assertFailsWith<BikeTimeoutException> { client.awaitReady() }
        assertEquals(Phase.FAILED, client.state.value.phase)
        assertEquals(3, bike.writes.count { it.opcode == Opcodes.REQUEST_DEVICE_INFO })
        // The queue is not stuck: once the device answers, reinitialising works.
        bike.answerDeviceInfo = true
        client.reinitialize()
        assertEquals(Phase.READY, client.state.value.phase)
    }

    @Test
    fun linkLossResetsAndReconnectRecovers() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        bike.linkState.value = LinkState.DISCONNECTED
        runCurrent()
        assertEquals(Phase.DISCONNECTED, client.state.value.phase)
        assertFailsWith<NotConnectedException> { client.setLanguage(DisplayLanguage.ENGLISH) }
        bike.subscriptions.clear()
        bike.linkState.value = LinkState.CONNECTED
        client.awaitReady()
        assertEquals(GattProfile.SUBSCRIPTION_ORDER, bike.subscriptions)
    }

    @Test
    fun duplicateOrUnsolicitedResponsesDoNotBreakSerialisation() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        repeat(3) { bike.pushResponse(TestFrames.deviceInfo()) }
        runCurrent()
        client.refreshDeviceInfo()
        client.refreshDeviceInfo()
        assertEquals(Phase.READY, client.state.value.phase)
    }

    @Test
    fun batteryNotificationUpdatesState() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        bike.push(GattProfile.SENSOR, TestFrames.battery(42, true))
        runCurrent()
        assertEquals(42, client.state.value.battery?.percent)
        assertEquals(true, client.state.value.battery?.charging)
    }

    @Test
    fun corruptFramesAreReportedNotCrashed() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        val warnings = mutableListOf<String>()
        backgroundScope.launchCollect(client.events) { if (it is BikeEvent.Warning) warnings += it.message }
        client.start(true)
        client.awaitReady()
        bike.push(GattProfile.SENSOR, ByteArray(20)) // bad version/CRC
        bike.push(GattProfile.COMMAND_RESPONSE, ByteArray(7))
        runCurrent()
        assertEquals(2, warnings.size)
        assertEquals(Phase.READY, client.state.value.phase)
    }

    // ---------------------------------------------------------------- settings

    @Test
    fun settersWriteToPropertyCharacteristicAndNeverNeedInfo() = runTest {
        val bike = FakeBike()
        bike.answerDeviceInfo = false
        val client = newClient(bike, cfg = BikeConfig(commandTimeoutMillis = 100, deviceInfoAttempts = 1))
        client.start(true)
        runCurrent()
        advanceTimeBy(500)
        // Info was never received (the old app NPE'd here), yet setters work.
        client.setLanguage(DisplayLanguage.CHINESE)
        client.setWheel(0x8A)
        val w = bike.writes.takeLast(2)
        assertTrue(w.all { it.characteristic == GattProfile.PROPERTY_WRITE })
        assertEquals(listOf(Opcodes.SET_LANGUAGE, Opcodes.SET_WHEEL), w.map { it.opcode })
    }

    @Test
    fun applySettingsWritesOnlyWhatChangedThenRefreshes() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady() // device reports: English, miles, taillight ON, wheel 0x8A, vibrate on
        bike.writes.clear()
        val n = client.applySettings(
            DeviceSettings(
                language = DisplayLanguage.ENGLISH, // unchanged
                distanceUnit = DistanceUnit.KILOMETERS, // changed
                wheelCode = 0x8A, // unchanged
                vibrateToWake = false, // changed
            ),
        )
        assertEquals(2, n)
        assertEquals(
            listOf(Opcodes.SET_DISTANCE_UNIT, Opcodes.SET_VIBRATE_TO_WAKE, Opcodes.REQUEST_DEVICE_INFO),
            bike.writes.map { it.opcode },
        )
        bike.writes.clear()
        assertEquals(0, client.applySettings(DeviceSettings(wheelCode = 0x8A)))
        assertTrue(bike.writes.isEmpty())
    }

    @Test
    fun syncClockSendsLocalTimeAndZoneByte() = runTest {
        val bike = FakeBike()
        val cfg = BikeConfig(localTime = { org.bikeble.model.LocalTimeSnapshot(oct, -4 * 3600) })
        val client = newClient(bike, cfg = cfg)
        client.start(true)
        client.awaitReady()
        client.syncClock()
        assertEquals(GoldenVectors.setTimeWest, bike.writes.last().bytes.toHex())
    }

    @Test
    fun alertSendsRequestThenTenChunksEvenIfDeviceStaysSilent() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        bike.writes.clear()
        client.sendAlert(AlertType.TEXT, "Alice", "Hello there")
        assertEquals(Opcodes.ALERT_REQUEST, bike.writes[0].opcode)
        val chunks = bike.writes.drop(1)
        assertEquals(10, chunks.size)
        assertTrue(chunks.all { it.characteristic == GattProfile.MESSAGE_WRITE && it.bytes.size == 20 })
        assertEquals(GoldenVectors.alertEnvelope, chunks.map { it.bytes }.reduce { a, b -> a + b }.toHex())
    }

    @Test
    fun alertWithAnsweringDeviceDoesNotWaitForTimeout() = runTest {
        val bike = FakeBike()
        bike.answerAlertRequest = true
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        val before = testScheduler.currentTime
        client.sendAlert(AlertType.CALL, "Bob", "Ringing")
        assertEquals(before, testScheduler.currentTime)
    }

    // ---------------------------------------------------------------- sync

    @Test
    fun syncWithNothingOnDeviceFinishesCleanly() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        val result = client.syncToCompletion()
        assertEquals(0, result.downloaded)
        assertEquals(0, result.failed)
        assertEquals(false, client.state.value.isSyncing)
    }

    @Test
    fun syncDownloadsSummariesThenSamplesAndAcknowledgesEverything() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may, samples = 4, envelopes = 2), ride(oct, samples = 2))
        val store = MemoryStore()
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        bike.writes.clear()

        val progress = client.sync().toList()

        assertIs<SyncProgress.Started>(progress.first())
        assertEquals(SyncProgress.Finished(2, 0), progress.last())
        assertEquals(SyncProgress.SummariesReceived(2), progress.filterIsInstance<SyncProgress.SummariesReceived>().single())
        assertEquals(2, progress.filterIsInstance<SyncProgress.ActivityCompleted>().size)
        assertEquals(setOf(may, oct), store.downloaded)
        assertEquals(8, store.samples[may]!!.size)
        assertEquals(2, store.samples[oct]!!.size)

        // Acks: one SAVED/SUMMARY (page 0), then SAVED/SAMPLES for each envelope of each ride, oldest ride first.
        val acks = bike.writes.filter { it.opcode == Opcodes.SYNC_ACK }.map { Triple(it.bytes[2].toInt(), it.bytes[3].toInt(), it.bytes[4].toInt()) }
        assertEquals(
            listOf(Triple(1, 1, 0), Triple(1, 2, 0), Triple(1, 2, 0), Triple(1, 2, 1)), // oct (1 envelope), then may (2)
            acks,
        )
        // Oldest-first download order: Oct 2024 before May 2025.
        val requests = bike.writes.filter { it.opcode == Opcodes.REQUEST_ACTIVITY_DATA }
        assertEquals(2, requests.size)
        assertEquals(0x24, requests[0].bytes[2].toInt())
        assertEquals(0x25, requests[1].bytes[2].toInt())
    }

    @Test
    fun alreadyDownloadedRideIsNotRequestedAgain() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may), ride(oct))
        val store = MemoryStore()
        store.summaries[oct] = bike.rides[1].summary
        store.downloaded += oct
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        bike.writes.clear()
        val r = client.syncToCompletion()
        assertEquals(1, r.downloaded)
        assertEquals(1, bike.writes.count { it.opcode == Opcodes.REQUEST_ACTIVITY_DATA })
        assertEquals(setOf(oct, may), store.downloaded) // re-receiving the summary did not reset oct
    }

    @Test
    fun notFoundInOctoberRetriesWithBinaryMonth() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(oct))
        bike.requireBinaryMonth = true
        val store = MemoryStore()
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        bike.writes.clear()
        val r = client.syncToCompletion()
        assertEquals(1, r.downloaded)
        val requests = bike.writes.filter { it.opcode == Opcodes.REQUEST_ACTIVITY_DATA }
        assertEquals(listOf(0x10, 0x0A), requests.map { it.bytes[3].toInt() })
    }

    @Test
    fun deviceBusyFailsOneRideButNeverMarksItDownloaded() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(oct), ride(may))
        bike.sampleErrors += 16 // first requested ride (oct) -> BUSY
        val store = MemoryStore()
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        val progress = client.sync().toList()
        val failed = progress.filterIsInstance<SyncProgress.ActivityFailed>().single()
        assertEquals(oct, failed.activity)
        assertIs<DeviceSyncException>(failed.reason)
        assertEquals(setOf(may), store.downloaded)
        assertEquals(SyncProgress.Finished(1, 1), progress.last())
    }

    @Test
    fun droppedChunkLeavesRideUndownloadedAndNextRideStillWorks() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(oct), ride(may))
        bike.dropChunkOnce = 4 // the first requested ride (oct) loses a chunk
        val store = MemoryStore()
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        val progress = client.sync().toList()
        // The device says "done", but the library knows data was lost, so it must not mark the ride downloaded.
        val failed = progress.filterIsInstance<SyncProgress.ActivityFailed>().single()
        assertEquals(oct, failed.activity)
        assertIs<IncompleteTransferException>(failed.reason)
        assertEquals(setOf(may), store.downloaded)
        assertEquals(SyncProgress.Finished(1, 1), progress.last())
        // And a later sync picks the lost ride up again.
        val again = client.syncToCompletion()
        assertEquals(1, again.downloaded)
        assertEquals(setOf(may, oct), store.downloaded)
    }

    @Test
    fun storeRefusalIsReportedToDeviceAsNotSaved() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may))
        val store = MemoryStore().also { it.sampleResult = false }
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        bike.writes.clear()
        client.sync().toList()
        val sampleAck = bike.writes.filter { it.opcode == Opcodes.SYNC_ACK }.last()
        assertEquals(2, sampleAck.bytes[2].toInt()) // NOT_SAVED
    }

    @Test
    fun refusedSamplesLeaveTheRideUndownloaded() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may))
        val store = MemoryStore().also { it.sampleResult = false }
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        val progress = client.sync().toList()
        // Previously a refused envelope was still counted as seen, so the device's "done" marked the ride downloaded.
        assertIs<IncompleteTransferException>(progress.filterIsInstance<SyncProgress.ActivityFailed>().single().reason)
        assertTrue(store.downloaded.isEmpty())
    }

    @Test
    fun partialEnvelopeFromBeforeAReconnectDoesNotPoisonTheNextSync() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        // Half an envelope arrives, then the link drops.
        TestFrames.chunks(TestFrames.envelope(1, 1, 0, listOf(TestFrames.summaryFragment(may, may)))).take(5).forEach { bike.push(GattProfile.DATA_SYNC, it) }
        runCurrent()
        bike.linkState.value = LinkState.DISCONNECTED
        runCurrent()
        bike.linkState.value = LinkState.CONNECTED
        client.awaitReady()
        // The very first message of the new connection is a "no rides" completion; it must be accepted as healthy.
        val result = client.syncToCompletion()
        assertEquals(0, result.failed)
    }

    @Test
    fun closeMarksTheSessionDisconnected() = runTest {
        val bike = FakeBike()
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        client.close()
        assertEquals(Phase.DISCONNECTED, client.state.value.phase)
    }

    private fun TestScope.purgedSetup(style: FakeBike.PurgeStyle): Triple<FakeBike, MemoryStore, BikeComputer> {
        val bike = FakeBike()
        bike.rides = listOf(ride(oct), ride(may))
        bike.purged[oct] = style // the oldest ride lost its detail; the summary is still listed
        val store = MemoryStore()
        return Triple(bike, store, newClient(bike, store))
    }

    @Test
    fun purgedRidesAreReportedAsUnavailableNotAsFailuresInEveryShapeTheDeviceMightUse() = runTest {
        for (style in listOf(FakeBike.PurgeStyle.NOT_FOUND, FakeBike.PurgeStyle.EMPTY_COMPLETION, FakeBike.PurgeStyle.PADDING_ONLY)) {
            val (bike, store, client) = purgedSetup(style)
            client.start(true)
            client.awaitReady()
            val progress = client.sync().toList()
            assertEquals(oct, progress.filterIsInstance<SyncProgress.ActivityDataUnavailable>().single().activity, "$style")
            assertEquals(0, progress.filterIsInstance<SyncProgress.ActivityFailed>().size, "$style")
            assertEquals(SyncProgress.Finished(1, 0, 1), progress.last(), "$style")
            assertEquals(setOf(oct), store.unavailable, "$style")
            assertEquals(setOf(may), store.downloaded, "$style")
            // The verdict is remembered: the next sync does not ask the device for that ride again.
            bike.writes.clear()
            client.syncToCompletion()
            assertEquals(0, bike.writes.count { it.opcode == Opcodes.REQUEST_ACTIVITY_DATA }, "$style")
            client.close()
        }
    }

    @Test
    fun aBusyDeviceIsNeverMistakenForPurgedData() = runTest {
        val (_, store, client) = purgedSetup(FakeBike.PurgeStyle.BUSY)
        client.start(true)
        client.awaitReady()
        val progress = client.sync().toList()
        assertIs<DeviceSyncException>(progress.filterIsInstance<SyncProgress.ActivityFailed>().single().reason)
        assertTrue(store.unavailable.isEmpty()) // transient errors must stay retryable
    }

    @Test
    fun aRideWhoseSummaryPromisesNoSamplesIsJustDownloadedNotPurged() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may, samples = 0))
        bike.purged[may] = FakeBike.PurgeStyle.EMPTY_COMPLETION
        val store = MemoryStore()
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        val r = client.syncToCompletion()
        assertEquals(1, r.downloaded)
        assertEquals(0, r.unavailable)
    }

    @Test
    fun storeExceptionAbortsSyncWithoutAcknowledgingAndReleasesTheQueue() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may))
        val store = MemoryStore().also { it.throwOnSamples = IllegalStateException("disk full") }
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        bike.writes.clear()
        assertFailsWith<StoreException> { client.sync().toList() }
        assertEquals(0, bike.writes.count { it.opcode == Opcodes.SYNC_ACK && it.bytes[3].toInt() == 2 })
        assertEquals(false, client.state.value.isSyncing)
        client.setLanguage(DisplayLanguage.ENGLISH) // queue is free again
    }

    @Test
    fun silentDeviceTimesOutInsteadOfHanging() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may))
        bike.silentOnSync = true
        val client = newClient(bike)
        client.start(true)
        client.awaitReady()
        assertFailsWith<BikeTimeoutException> { client.sync().toList() }
        assertEquals(false, client.state.value.isSyncing)
        bike.silentOnSync = false
        assertEquals(1, client.syncToCompletion().downloaded) // the queue is free and the session healthy
    }

    @Test
    fun linkLossMidSyncFailsFastAndFreesTheQueue() = runTest {
        val bike = FakeBike()
        bike.rides = listOf(ride(may))
        val store = MemoryStore()
        val client = newClient(bike, store)
        client.start(true)
        client.awaitReady()
        // Disconnect as soon as the device is asked for samples.
        var asked = false
        val flowResult = runCatching {
            client.sync().collect { p ->
                if (p is SyncProgress.ActivityStarted && !asked) {
                    asked = true
                    bike.linkState.value = LinkState.DISCONNECTED
                }
            }
        }
        assertIs<NotConnectedException>(flowResult.exceptionOrNull())
        assertEquals(false, client.state.value.isSyncing)
        bike.linkState.value = LinkState.CONNECTED
        client.awaitReady()
        val r = client.syncToCompletion()
        assertEquals(1, r.downloaded)
    }

    @Test
    fun syncRefusedWhenNotReady() = runTest {
        val bike = FakeBike()
        bike.connectOnConnect = false
        val client = newClient(bike)
        client.start(true)
        assertFailsWith<NotConnectedException> { client.sync().toList() }
    }

    @Test
    fun rawFrameCaptureRecordsBothDirections() = runTest {
        val bike = FakeBike()
        val client = newClient(bike, cfg = BikeConfig(captureRawFrames = true))
        val frames = mutableListOf<BikeEvent.RawFrame>()
        backgroundScope.launchCollect(client.events) { if (it is BikeEvent.RawFrame) frames += it }
        client.start(true)
        client.awaitReady()
        runCurrent()
        assertTrue(frames.any { it.direction == org.bikeble.session.Direction.SENT })
        assertTrue(frames.any { it.direction == org.bikeble.session.Direction.RECEIVED })
        assertContentEquals(TestFrames.deviceInfo(), frames.first { it.direction == org.bikeble.session.Direction.RECEIVED }.bytes)
    }
}
