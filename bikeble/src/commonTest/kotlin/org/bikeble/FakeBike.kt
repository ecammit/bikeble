package org.bikeble

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.bikeble.model.ActivitySummary
import org.bikeble.model.DataSample
import org.bikeble.model.DeviceDateTime
import org.bikeble.protocol.Bcd
import org.bikeble.protocol.GattProfile
import org.bikeble.protocol.Opcodes
import org.bikeble.session.NotConnectedException
import org.bikeble.store.SyncStore
import org.bikeble.transport.BleTransport
import org.bikeble.transport.BondState
import org.bikeble.transport.LinkState
import org.bikeble.transport.Notification

/** In-memory transport plus a scriptable bike computer on the other end. */
class FakeBike(initialBond: BondState = BondState.UNKNOWN) : BleTransport {
    override val linkState = MutableStateFlow(LinkState.DISCONNECTED)
    override val bondState = MutableStateFlow(initialBond)
    private val incoming = MutableSharedFlow<Notification>(extraBufferCapacity = 4096)
    override val notifications: Flow<Notification> = incoming.asSharedFlow()

    data class Write(val characteristic: String, val bytes: ByteArray) {
        val opcode: Int get() = bytes[1].toInt() and 0xFF
    }

    val writes = mutableListOf<Write>()
    val subscriptions = mutableListOf<String>()

    // --- behaviour switches ---
    var connectOnConnect = true
    var answerDeviceInfo = true
    var answerAlertRequest = false
    var onHello: (() -> Unit)? = null
    var failWrites = false

    /** Emulates a device that only recognises a binary month byte (the retry hinted at in the original app). */
    var requireBinaryMonth = false

    /** Rides the device "holds": summary to the envelopes of samples it will send (each inner list = one envelope). */
    class Ride(val summary: ActivitySummary, val envelopes: List<List<DeviceDateTime>>)

    var rides: List<Ride> = emptyList()

    /** How the device answers for a ride whose detail it has purged. */
    enum class PurgeStyle { NOT_FOUND, EMPTY_COMPLETION, PADDING_ONLY, BUSY }

    /** Rides (by stop time) whose data the device no longer has, and how it says so. */
    val purged = LinkedHashMap<DeviceDateTime, PurgeStyle>()

    /** Per-ride scripted error for the sample request (consumed in order); `0` = success. */
    val sampleErrors = ArrayDeque<Int>()
    /** Chunk index to omit from the next sample envelope sent (then cleared). */
    var dropChunkOnce: Int? = null

    /** Ignore sync requests entirely, like a device that has gone quiet. */
    var silentOnSync = false

    // --- transfers to the device (route, A-GPS) ---
    /** Never ask for a packet after the start request, like a device that has gone quiet. */
    var otaSilent = false

    /** Ask for this packet index again (status 7, flag 3) the first time it arrives, as if its checksum failed. */
    var otaResendOnce: Int? = null

    /** Answer the start request with status 6 / code 3 ("timed out waiting") instead of asking for packets. */
    var otaTimesOut = false
    /** Answer the next start request with status 6 / code 3 ("timed out waiting"), then behave normally. */
    var otaTimeoutOnce = false

    /** Go quiet after receiving this packet index (once): the device only resumes, from the next packet, when the transfer is announced again. */
    var otaStallAfter: Int? = null
    private var resumeAt: Int? = null
    var otaStarts = 0

    /** After receiving this packet index (once), send status 6 code 3 and then ask for the same packet again, as a real unit did. */
    var otaNoticeThenRepeat: Int? = null
    var otaType = 0
    var otaTotal = 0

    /** Every complete 200-byte envelope received on the transfer characteristic, in arrival order. */
    val receivedPackets = mutableListOf<ByteArray>()
    private val chunks = mutableListOf<ByteArray>()

    var answerInfoRequests = true

    override fun connect() {
        if (connectOnConnect) linkState.value = LinkState.CONNECTED
    }

    override suspend fun enableNotifications(characteristic: String) {
        if (linkState.value != LinkState.CONNECTED) throw NotConnectedException()
        subscriptions += characteristic
    }

    override suspend fun write(characteristic: String, value: ByteArray) {
        if (linkState.value != LinkState.CONNECTED) throw NotConnectedException()
        if (failWrites) throw org.bikeble.session.GattException(133, "write failed")
        val w = Write(characteristic, value.copyOf())
        writes += w
        react(w)
    }

    override fun disconnect() {
        linkState.value = LinkState.DISCONNECTED
    }

    override fun close() = disconnect()

    // --- device side ---

    fun push(characteristic: String, bytes: ByteArray) {
        incoming.tryEmit(Notification(characteristic, bytes))
    }

    fun pushResponse(bytes: ByteArray) = push(GattProfile.COMMAND_RESPONSE, bytes)

    fun pushEnvelope(envelope: ByteArray, skipChunk: Int? = null) {
        TestFrames.chunks(envelope).forEachIndexed { i, c -> if (i != skipChunk) push(GattProfile.DATA_SYNC, c) }
    }

    private fun react(w: Write) {
        when (w.characteristic) {
            GattProfile.COMMAND_WRITE -> when (w.opcode) {
                Opcodes.REQUEST_DEVICE_INFO -> if (answerDeviceInfo) pushResponse(TestFrames.deviceInfo())
                Opcodes.CLIENT_HELLO -> onHello?.invoke()
                Opcodes.ALERT_REQUEST -> if (answerAlertRequest) pushResponse(TestFrames.phoneResponse())
                Opcodes.REQUEST_ACTIVITY_SUMMARIES -> if (!silentOnSync) sendSummaries()
                Opcodes.REQUEST_ACTIVITY_DATA -> if (!silentOnSync) sendSamples(w.bytes)
                Opcodes.REQUEST_AGPS_INFO -> if (answerInfoRequests) pushResponse(TestFrames.agpsInfo())
                Opcodes.REQUEST_DEVICE_INFO_EXT -> if (answerInfoRequests) pushResponse(TestFrames.extendedInfo())
                Opcodes.REQUEST_OTA_INFO -> if (answerInfoRequests) pushEnvelope(TestFrames.envelope(3, 1, 0, emptyList()))
                Opcodes.OTA_START -> {
                    otaType = w.bytes[2].toInt() and 0xFF
                    otaTotal = (w.bytes[6].toInt() and 0xFF) or ((w.bytes[7].toInt() and 0xFF) shl 8)
                    otaStarts++
                    chunks.clear()
                    val resume = resumeAt
                    resumeAt = null
                    if (resume == null) receivedPackets.clear()
                    when {
                        otaTimeoutOnce -> { otaTimeoutOnce = false; pushResponse(TestFrames.frame(6, byteArrayOf(3))) }
                        otaTimesOut -> pushResponse(TestFrames.frame(6, byteArrayOf(3)))
                        otaSilent -> Unit
                        else -> pushResponse(TestFrames.otaRequest(otaType, 1, resume ?: 0))
                    }
                }
            }
            GattProfile.ROUTE_OTA_WRITE -> {
                chunks += w.bytes
                if (chunks.size == 10) {
                    val envelope = chunks.reduce { a, b -> a + b }
                    chunks.clear()
                    receivedPackets += envelope
                    val index = (envelope[4].toInt() and 0xFF) or ((envelope[5].toInt() and 0xFF) shl 8)
                    when {
                        otaNoticeThenRepeat == index -> {
                            otaNoticeThenRepeat = null
                            pushResponse(TestFrames.frame(6, byteArrayOf(3)))
                            pushResponse(TestFrames.otaRequest(otaType, 1, index))
                        }
                        otaStallAfter == index -> {
                            otaStallAfter = null
                            resumeAt = index + 1
                        }
                        otaResendOnce == index -> {
                            otaResendOnce = null
                            pushResponse(TestFrames.otaRequest(otaType, 3, index))
                        }
                        index + 1 < otaTotal -> pushResponse(TestFrames.otaRequest(otaType, 1, index + 1))
                        else -> pushResponse(TestFrames.otaRequest(otaType, 2, 0))
                    }
                }
            }
        }
    }

    private fun sendSummaries() {
        if (rides.isEmpty()) {
            pushResponse(TestFrames.syncComplete(0))
            return
        }
        val groups = rides.chunked(6)
        groups.forEachIndexed { i, group ->
            val frags = group.map { TestFrames.summaryFragment(it.summary.stopTime, it.summary.startTime, it.summary.sampleCount) }
            pushEnvelope(TestFrames.envelope(1, groups.size, i, frags))
        }
    }

    private fun sendSamples(request: ByteArray) {
        val err = if (sampleErrors.isEmpty()) 0 else sampleErrors.removeFirst()
        if (err != 0) {
            pushResponse(TestFrames.syncComplete(err))
            return
        }
        if (requireBinaryMonth && (request[3].toInt() and 0xFF) >= 0x10) {
            pushResponse(TestFrames.syncComplete(17))
            return
        }
        // Match on the BCD digits the phone sent, accepting either month encoding.
        val asked = Bcd.readDateTime(request, 2)
        val style = asked?.let { purged[it] }
        if (style != null) {
            when (style) {
                PurgeStyle.NOT_FOUND -> pushResponse(TestFrames.syncComplete(17))
                PurgeStyle.EMPTY_COMPLETION -> pushResponse(TestFrames.syncComplete(0, 0))
                PurgeStyle.PADDING_ONLY -> {
                    pushEnvelope(TestFrames.envelope(2, 1, 0, emptyList()))
                    pushResponse(TestFrames.syncComplete(0, 1))
                }
                PurgeStyle.BUSY -> pushResponse(TestFrames.syncComplete(16))
            }
            return
        }
        val ride = rides.firstOrNull { it.summary.stopTime == asked }
        if (ride == null) {
            pushResponse(TestFrames.syncComplete(17))
            return
        }
        ride.envelopes.forEachIndexed { i, times ->
            val env = TestFrames.envelope(2, ride.envelopes.size, i, times.map { TestFrames.sampleFragment(it) })
            pushEnvelope(env, skipChunk = if (i == 0) dropChunkOnce.also { dropChunkOnce = null } else null)
        }
        pushResponse(TestFrames.syncComplete(0))
    }
}

/** A [SyncStore] that keeps everything in memory and records what the library told it. */
class MemoryStore : SyncStore {
    val summaries = LinkedHashMap<DeviceDateTime, ActivitySummary>()
    val downloaded = mutableSetOf<DeviceDateTime>()
    val unavailable = mutableSetOf<DeviceDateTime>()
    val samples = LinkedHashMap<DeviceDateTime, MutableList<DataSample>>()
    var summaryResult = true
    var sampleResult = true
    var throwOnSamples: Throwable? = null

    override suspend fun saveSummaries(deviceId: String, summaries: List<ActivitySummary>): Boolean {
        for (s in summaries) this.summaries.getOrPut(s.stopTime) { s } // never resets downloaded state
        return summaryResult
    }

    override suspend fun undownloadedActivities(deviceId: String): List<ActivitySummary> =
        summaries.values.filter { it.stopTime !in downloaded && it.stopTime !in unavailable }.sortedBy { it.stopTime }

    override suspend fun saveSamples(deviceId: String, activityStop: DeviceDateTime, samples: List<DataSample>): Boolean {
        throwOnSamples?.let { throw it }
        this.samples.getOrPut(activityStop) { mutableListOf() } += samples
        return sampleResult
    }

    override suspend fun markDownloaded(deviceId: String, activityStop: DeviceDateTime) {
        downloaded += activityStop
    }

    override suspend fun markDataUnavailable(deviceId: String, activityStop: DeviceDateTime) {
        unavailable += activityStop
    }
}
