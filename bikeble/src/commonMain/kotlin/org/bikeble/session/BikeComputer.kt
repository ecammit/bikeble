package org.bikeble.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.bikeble.model.ActivitySummary
import org.bikeble.model.AlertType
import org.bikeble.model.BatteryStatus
import org.bikeble.model.DeviceDateTime
import org.bikeble.model.DisplayLanguage
import org.bikeble.model.DistanceUnit
import org.bikeble.model.TaillightMode
import org.bikeble.protocol.AckDataType
import org.bikeble.protocol.AckResult
import org.bikeble.protocol.CommandResponse
import org.bikeble.protocol.Commands
import org.bikeble.protocol.EnvelopeReassembler
import org.bikeble.protocol.EnvelopeType
import org.bikeble.protocol.GattProfile
import org.bikeble.protocol.Ota
import org.bikeble.protocol.OtaProcess
import org.bikeble.protocol.OutgoingMessage
import org.bikeble.protocol.ReassemblyResult
import org.bikeble.protocol.ResponseStatus
import org.bikeble.protocol.RouteCodec
import org.bikeble.protocol.RouteData
import org.bikeble.protocol.SensorNotification
import org.bikeble.protocol.SyncEnvelope
import org.bikeble.store.SyncStore
import org.bikeble.transport.BleTransport
import org.bikeble.transport.BondState
import org.bikeble.transport.LinkState
import org.bikeble.transport.Notification
import kotlin.time.TimeSource

/**
 * Client for one bike computer: pairing, settings, alerts and activity download.
 *
 * Create one per device, call [start], then observe [state]. All public functions are safe to call from any
 * thread. Commands are executed one at a time in the order they were issued; a download ([sync]) holds the
 * queue until it finishes, so commands issued meanwhile wait for it.
 *
 * Unlike the app this was extracted from, nothing here can wedge: every wait has a timeout, every write
 * checks its result, and a dropped connection fails whatever was in flight and resets the protocol state.
 *
 * @param deviceId identifier of the device, used as the key when talking to [store] (see [org.bikeble.discovery.DeviceIdentity]).
 */
public class BikeComputer(
    public val deviceId: String,
    private val transport: BleTransport,
    private val store: SyncStore,
    private val config: BikeConfig = BikeConfig(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _state = MutableStateFlow(DeviceState())

    /** Connection phase, battery, device info and sync flag. */
    public val state: StateFlow<DeviceState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<BikeEvent>(extraBufferCapacity = 256)

    /** Diagnostics: raw frames (if enabled) and warnings. */
    public val events: SharedFlow<BikeEvent> = _events.asSharedFlow()

    private val commandLock = Mutex()
    private val reassembler = EnvelopeReassembler()
    private val reassemblerReset = MutableStateFlow(false)
    private val pending = MutableStateFlow<Pending?>(null)
    private val activeSync = MutableStateFlow<Channel<SyncSignal>?>(null)
    private val activeTransfer = MutableStateFlow<Channel<TransferSignal>?>(null)
    private val otaInfoWaiter = MutableStateFlow<CompletableDeferred<ByteArray>?>(null)
    private val startedAt = TimeSource.Monotonic.markNow()
    private var started = false
    private var closed = false

    private class Pending(val status: Int, val waiter: CompletableDeferred<CommandResponse>)

    private sealed interface SyncSignal {
        class Envelope(val envelope: SyncEnvelope) : SyncSignal
        class Complete(val response: CommandResponse.SyncComplete) : SyncSignal

        /** Data was lost or corrupted on the sync characteristic. */
        class Corrupt(val reason: String) : SyncSignal
    }

    private sealed interface TransferSignal {
        class Request(val request: CommandResponse.OtaRequest) : TransferSignal
        class DeviceTimeout : TransferSignal
    }

    // ---------------------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------------------

    /**
     * Begins connecting and keeps the session alive across reconnections.
     *
     * @param isKnownDevice `true` if this phone has paired with the device before. A device that is *not* known always gets the
     * pairing messages, whatever the platform says about an existing bond: the operating system may still hold a bond that
     * the device itself has forgotten (it keeps only a few, and pairing it with another phone can evict this one), and
     * skipping the handshake then leaves the device rejecting the connection forever. A known device is not sent them again.
     */
    public fun start(isKnownDevice: Boolean = false) {
        check(!closed) { "closed" }
        if (started) return
        started = true

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.notifications.collect { handleNotification(it) }
        }
        transport.bondState.onEach { b -> _state.update { it.copy(bond = b) } }.launchIn(scope)
        scope.launch {
            transport.linkState.collectLatest { link ->
                when (link) {
                    LinkState.DISCONNECTED -> onLinkLost(Phase.DISCONNECTED)
                    LinkState.CONNECTING -> {
                        onLinkLost(Phase.CONNECTING)
                    }
                    LinkState.CONNECTED -> {
                        establish(isKnownDevice)
                        awaitCancellation()
                    }
                }
            }
        }
        transport.connect()
    }

    /** Suspends until the session is [Phase.READY] (or fails). */
    public suspend fun awaitReady(timeoutMillis: Long = 90_000): DeviceState {
        val result = withTimeoutOrNull(timeoutMillis) {
            state.first { it.phase == Phase.READY || it.phase == Phase.FAILED }
        } ?: throw BikeTimeoutException("device to become ready")
        if (result.phase == Phase.FAILED) throw result.lastError ?: BikeException("Initialisation failed")
        return result
    }

    /** Re-runs subscription and device-info reading after a [Phase.FAILED]. */
    public suspend fun reinitialize() {
        requireLink()
        establish(isKnownDevice = true)
    }

    /** Disconnects but keeps the object usable; call [start]-ed sessions again with a new instance or [reconnect]. */
    public fun disconnect() {
        transport.disconnect()
    }

    /** Reconnects after [disconnect]. */
    public fun reconnect() {
        transport.connect()
    }

    /** Disconnects, cancels all work and releases the transport. The instance cannot be reused. */
    public fun close() {
        if (closed) return
        closed = true
        failEverything(NotConnectedException("Closed"))
        _state.update { it.copy(phase = Phase.DISCONNECTED, isSyncing = false) }
        scope.cancel()
        transport.close()
    }

    private fun onLinkLost(phase: Phase) {
        failEverything(NotConnectedException())
        _state.update { it.copy(phase = phase, isSyncing = false) }
    }

    private fun failEverything(cause: BikeException) {
        pending.value?.waiter?.completeExceptionally(cause)
        activeSync.value?.close(cause)
        activeTransfer.value?.close(cause)
        otaInfoWaiter.value?.completeExceptionally(cause)
        reassemblerReset.value = true
    }

    private suspend fun establish(isKnownDevice: Boolean) {
        try {
            val bond = transport.bondState.value
            val needsPairing = bond == BondState.NONE || !isKnownDevice
            if (bond == BondState.BONDING) awaitBond()
            if (needsPairing) pair()
            _state.update { it.copy(phase = Phase.INITIALIZING, lastError = null) }
            commandLock.withLock {
                for (characteristic in GattProfile.SUBSCRIPTION_ORDER) transport.enableNotifications(characteristic)
                requestDeviceInfoWithRetries()
            }
            _state.update { it.copy(phase = Phase.READY) }
            config.logger.log(LogLevel.INFO, "ready")
        } catch (e: CancellationException) {
            throw e
        } catch (e: BikeException) {
            config.logger.log(LogLevel.ERROR, "initialisation failed: ${e.message}")
            _state.update { it.copy(phase = Phase.FAILED, lastError = e) }
        } catch (e: Throwable) {
            // Anything else (a platform exception from a transport) must not kill the link-monitoring coroutine,
            // or reconnection would silently stop for the life of this object.
            config.logger.log(LogLevel.ERROR, "initialisation crashed: $e")
            _state.update { it.copy(phase = Phase.FAILED, lastError = BikeException("Initialisation failed: $e", e)) }
        }
    }

    private suspend fun pair() {
        _state.update { it.copy(phase = Phase.PAIRING) }
        commandLock.withLock {
            write(Commands.clientHello())
            write(Commands.setDeviceName(config.deviceName))
        }
        if (transport.bondState.value != BondState.UNKNOWN) awaitBond()
        _events.tryEmit(BikeEvent.PairingCompleted)
    }

    /** Waits for the OS bond to complete; fails if it is rejected or takes too long. */
    private suspend fun awaitBond() {
        var sawBonding = transport.bondState.value == BondState.BONDING
        val outcome = withTimeoutOrNull(config.pairingTimeoutMillis) {
            transport.bondState.first { s ->
                if (s == BondState.BONDING) sawBonding = true
                s == BondState.BONDED || (s == BondState.NONE && sawBonding)
            }
        }
        when (outcome) {
            BondState.BONDED -> Unit
            null -> throw PairingFailedException("Pairing timed out")
            else -> throw PairingFailedException("Pairing was rejected")
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // Settings and queries
    // ---------------------------------------------------------------------------------------------------

    /** Asks the device for its configuration and waits for the answer (retrying on timeout). */
    public suspend fun refreshDeviceInfo() {
        requireLink()
        commandLock.withLock { requestDeviceInfoWithRetries() }
    }

    /** Sets the device clock to the phone's current local time and zone. */
    public suspend fun syncClock() {
        val now = config.localTime()
        send(Commands.setTime(now.dateTime, now.utcOffsetSeconds))
    }

    public suspend fun setLanguage(language: DisplayLanguage): Unit = send(Commands.setLanguage(language))
    public suspend fun setDistanceUnit(unit: DistanceUnit): Unit = send(Commands.setDistanceUnit(unit))
    public suspend fun setTaillight(mode: TaillightMode): Unit = send(Commands.setTaillight(mode))
    public suspend fun setWheel(wheelCode: Int): Unit = send(Commands.setWheel(wheelCode))
    public suspend fun setVibrateToWake(enabled: Boolean): Unit = send(Commands.setVibrateToWake(enabled))
    public suspend fun setDeviceName(name: String): Unit = send(Commands.setDeviceName(name))

    /**
     * Writes every field of [settings] that differs from the last known [DeviceState.info] (all of them if
     * the info is unknown), then re-reads the device info. Returns how many settings were written.
     */
    public suspend fun applySettings(settings: DeviceSettings): Int {
        requireLink()
        var written = 0
        commandLock.withLock {
            val current = state.value.info
            settings.language?.takeIf { it != current?.language }?.let { write(Commands.setLanguage(it)); written++ }
            settings.distanceUnit?.takeIf { it != current?.distanceUnit }?.let { write(Commands.setDistanceUnit(it)); written++ }
            settings.taillight?.takeIf { it != current?.taillight }?.let { write(Commands.setTaillight(it)); written++ }
            settings.wheelCode?.takeIf { it != current?.wheelCode }?.let { write(Commands.setWheel(it)); written++ }
            settings.vibrateToWake?.takeIf { it != current?.vibrateToWake }?.let { write(Commands.setVibrateToWake(it)); written++ }
            if (written > 0) requestDeviceInfoWithRetries()
        }
        return written
    }

    /**
     * Shows a notification on the device: an "alert request" followed immediately by the ten-write alert envelope, as the
     * official app does. (The device does not answer the request; status 9 is its own "hang up" request.)
     */
    public suspend fun sendAlert(type: AlertType, title: String, message: String) {
        requireLink()
        commandLock.withLock {
            write(Commands.alertRequest())
            write(Commands.alertData(type, title, message))
        }
    }

    /** Reads the device's address, warranty date and lifetime counters. Throws [BikeTimeoutException] if it does not answer. */
    public suspend fun readExtendedInfo(): CommandResponse.ExtendedInfo {
        requireLink()
        return commandLock.withLock {
            request(Commands.requestExtendedInfo(), ResponseStatus.DEVICE_INFO_EXT, config.commandTimeoutMillis)
        } as CommandResponse.ExtendedInfo
    }

    /** Reads when the device's A-GPS data was produced (0 epoch seconds when it has none). */
    public suspend fun readAgpsInfo(): CommandResponse.AgpsInfo {
        requireLink()
        return commandLock.withLock {
            request(Commands.requestAgpsInfo(), ResponseStatus.AGPS_INFO, config.commandTimeoutMillis)
        } as CommandResponse.AgpsInfo
    }

    /**
     * Asks the device for the firmware information of its parts and returns the raw 200-byte envelope (layout in
     * `docs/protocol/14-ota-agps.md`). Mostly of use for diagnosis.
     */
    public suspend fun readOtaInfo(): ByteArray {
        requireLink()
        return commandLock.withLock { requestOtaInfoLocked() }
    }

    private suspend fun requestOtaInfoLocked(): ByteArray {
        val waiter = CompletableDeferred<ByteArray>()
        otaInfoWaiter.value = waiter
        try {
            write(Commands.requestOtaInfo())
            return try {
                withTimeout(config.commandTimeoutMillis) { waiter.await() }
            } catch (e: TimeoutCancellationException) {
                throw BikeTimeoutException("OTA info")
            }
        } finally {
            otaInfoWaiter.compareAndSet(waiter, null)
        }
    }

    /**
     * What the official app has always done on connecting, before it ever sent anything to the device: ask for the extended info,
     * the age of the A-GPS data and the OTA information. Whether a unit needs this first is **Unknown**; it is cheap, and each
     * answer is optional here.
     */
    private suspend fun prepareForTransfer() {
        try { request(Commands.requestExtendedInfo(), ResponseStatus.DEVICE_INFO_EXT, config.commandTimeoutMillis) } catch (e: BikeTimeoutException) { warn("no answer to the extended info request before a transfer") }
        try { request(Commands.requestAgpsInfo(), ResponseStatus.AGPS_INFO, config.commandTimeoutMillis) } catch (e: BikeTimeoutException) { warn("no answer to the A-GPS info request before a transfer") }
        try { requestOtaInfoLocked() } catch (e: BikeTimeoutException) { warn("no answer to the OTA info request before a transfer") }
    }

    // ---------------------------------------------------------------------------------------------------
    // Transfers to the device
    // ---------------------------------------------------------------------------------------------------

    /**
     * Sends [route] to the device for display. Collect the returned flow to run it; cancelling the collection stops the
     * transfer (the device is not told, and discards a partial route on its own).
     *
     * Holds the command queue for the whole run, like [sync]: do not call other `BikeComputer` functions from inside the
     * collector. Hardware support: V0, V1 and V3 per the official app; V2 hides the feature.
     *
     * @throws IllegalArgumentException if the route has more than [org.bikeble.protocol.RouteCodec.MAX_POINTS] points.
     */
    public fun uploadRoute(route: RouteData): Flow<TransferProgress> =
        transfer(OtaProcess.ROUTE, RouteCodec.encode(route))

    /**
     * Sends A-GPS data (the u-blox `.alp` file) so the device finds a GPS fix faster. [producedAtEpochSeconds] is the time of this update
     * (the official app stamped the moment of sending; the device reports it back as the data's age). See [uploadRoute] for how the flow behaves.
     */
    public fun updateAgps(data: ByteArray, producedAtEpochSeconds: Long): Flow<TransferProgress> {
        require(data.isNotEmpty()) { "empty A-GPS data" }
        return transfer(OtaProcess.AGPS, Ota.agpsImage(data, producedAtEpochSeconds))
    }

    private fun transfer(processType: Int, image: ByteArray): Flow<TransferProgress> = flow {
        if (state.value.phase != Phase.READY && state.value.phase != Phase.FAILED) throw NotConnectedException()
        requireLink()
        val total = Ota.packetCount(image.size)
        commandLock.withLock {
            val channel = Channel<TransferSignal>(Channel.UNLIMITED)
            activeTransfer.value = channel
            try {
                prepareForTransfer()
                write(Commands.otaStart(processType, total))
                emit(TransferProgress.Started(total))
                var delivered = 0 // packets the device has been given, counting each index once however often it asked for it
                var retries = 0 // announcements repeated since the device last made progress
                var heardFromDevice = false
                suspend fun announceAgain(reason: String) {
                    if (retries >= config.transferMaxRetries) {
                        throw if (reason == "silent") BikeTimeoutException("transfer to the device") else TransferException("the device keeps timing out")
                    }
                    if (reason != "silent") kotlinx.coroutines.delay(1_000) // give a device that gave up a moment before asking it again
                    retries++
                    warn("transfer: the device was $reason; announcing the transfer again ($retries of ${config.transferMaxRetries})")
                    emit(TransferProgress.Retrying(retries, config.transferMaxRetries))
                    write(Commands.otaStart(processType, total))
                }
                while (true) {
                    val signal = try {
                        // The first request may take a while: a device can first have to clear the space it will store the data in.
                        withTimeout(if (heardFromDevice) config.transferRetryAfterMillis else config.transferStartTimeoutMillis) { channel.receive() }
                    } catch (e: TimeoutCancellationException) {
                        announceAgain("silent")
                        continue
                    } catch (e: ClosedReceiveChannelException) {
                        throw NotConnectedException()
                    }
                    when (signal) {
                        // The unit says this, then asks for the same packet again by itself (seen on hardware); only if it then stays
                        // silent is the transfer announced again.
                        is TransferSignal.DeviceTimeout -> warn("transfer: the device reported a timeout waiting for a packet")
                        is TransferSignal.Request -> {
                            val r = signal.request
                            if (r.processType != processType) continue
                            heardFromDevice = true
                            when (r.flag) {
                                CommandResponse.OtaRequest.FLAG_SEND_PACKET, CommandResponse.OtaRequest.FLAG_RESEND -> {
                                    retries = 0
                                    if (r.packetIndex !in 0 until total) {
                                        throw TransferException("the device asked for packet ${r.packetIndex} of $total")
                                    }
                                    if (r.packetIndex < delivered) {
                                        warn("the device asked for packet ${r.packetIndex} again (flag ${r.flag}); sending it again")
                                    }
                                    write(Commands.otaPacketStart())
                                    writeFrames(GattProfile.ROUTE_OTA_WRITE, "OtaPacket", Ota.envelope(processType, image, r.packetIndex))
                                    delivered = maxOf(delivered, r.packetIndex + 1)
                                    emit(TransferProgress.Sending(delivered, total))
                                }
                                CommandResponse.OtaRequest.FLAG_COMPLETE -> {
                                    emit(TransferProgress.Finished)
                                    return@withLock
                                }
                                else -> config.logger.log(LogLevel.DEBUG, "transfer: ignoring status 7 flag ${r.flag}")
                            }
                        }
                    }
                }
            } finally {
                activeTransfer.value = null
            }
        }
    }

    /** Writes a 200-byte envelope as ten 20-byte writes. */
    private suspend fun writeFrames(characteristic: String, name: String, envelope: ByteArray) {
        write(OutgoingMessage(characteristic, List(envelope.size / 20) { envelope.copyOfRange(it * 20, it * 20 + 20) }, name))
    }

    private suspend fun send(message: OutgoingMessage) {
        requireLink()
        commandLock.withLock { write(message) }
    }

    private fun requireLink() {
        if (transport.linkState.value != LinkState.CONNECTED) throw NotConnectedException()
    }

    private suspend fun requestDeviceInfoWithRetries() {
        var last: BikeTimeoutException? = null
        repeat(config.deviceInfoAttempts.coerceAtLeast(1)) {
            try {
                request(Commands.requestDeviceInfo(), ResponseStatus.DEVICE_INFO, config.commandTimeoutMillis)
                return
            } catch (e: BikeTimeoutException) {
                last = e
            }
        }
        throw last!!
    }

    // ---------------------------------------------------------------------------------------------------
    // Sync
    // ---------------------------------------------------------------------------------------------------

    /**
     * Downloads new rides: first asks the device for summaries, then fetches the samples of every ride the
     * [SyncStore] reports as not yet downloaded. Collect the returned flow to run it; cancelling the
     * collection aborts the transfer.
     *
     * Rides that fail individually emit [SyncProgress.ActivityFailed] and stay un-downloaded for the next
     * attempt. Link loss, storage failure and a silent device abort the whole flow with an exception.
     *
     * The command queue is held for the whole run, including while your `collect` lambda executes. **Do not call other
     * `BikeComputer` functions from inside the lambda** (they would wait for the queue and deadlock); launch them
     * elsewhere, or after the flow completes. Likewise a [org.bikeble.store.SyncStore] that blocks indefinitely
     * blocks every command behind it.
     */
    public fun sync(): Flow<SyncProgress> = flow {
        if (state.value.phase != Phase.READY && state.value.phase != Phase.FAILED) throw NotConnectedException()
        requireLink()
        commandLock.withLock {
            val channel = Channel<SyncSignal>(Channel.UNLIMITED)
            activeSync.value = channel
            _state.update { it.copy(isSyncing = true) }
            try {
                emit(SyncProgress.Started)
                write(Commands.requestActivitySummaries(config.localTime().dateTime))
                val received = receiveSummaries(channel)
                emit(SyncProgress.SummariesReceived(received))

                val todo = storeCall { store.undownloadedActivities(deviceId) }
                emit(SyncProgress.Planned(todo.size))
                var downloaded = 0
                var failed = 0
                var unavailable = 0
                for ((i, activity) in todo.withIndex()) {
                    emit(SyncProgress.ActivityStarted(activity, i, todo.size))
                    try {
                        if (downloadSamples(channel, activity)) {
                            downloaded++
                            emit(SyncProgress.ActivityCompleted(activity.stopTime))
                        } else {
                            unavailable++
                            emit(SyncProgress.ActivityDataUnavailable(activity.stopTime))
                        }
                    } catch (e: DeviceSyncException) {
                        failed++
                        emit(SyncProgress.ActivityFailed(activity.stopTime, e))
                    } catch (e: IncompleteTransferException) {
                        failed++
                        emit(SyncProgress.ActivityFailed(activity.stopTime, e))
                    } catch (e: BikeTimeoutException) {
                        failed++
                        emit(SyncProgress.ActivityFailed(activity.stopTime, e))
                    }
                }
                emit(SyncProgress.Finished(downloaded, failed, unavailable))
            } finally {
                activeSync.value = null
                channel.close()
                _state.update { it.copy(isSyncing = false) }
            }
        }
    }

    /** Runs [sync] to the end and returns the totals; throws on abort. */
    public suspend fun syncToCompletion(onProgress: (SyncProgress) -> Unit = {}): SyncResult {
        val failures = ArrayList<BikeException>()
        var downloaded = 0
        var failed = 0
        var unavailable = 0
        sync().collect { p ->
            onProgress(p)
            when (p) {
                is SyncProgress.ActivityFailed -> failures += p.reason
                is SyncProgress.Finished -> {
                    downloaded = p.downloaded
                    failed = p.failed
                    unavailable = p.unavailable
                }
                else -> Unit
            }
        }
        return SyncResult(downloaded, failed, failures, unavailable)
    }

    private suspend fun receiveSummaries(channel: Channel<SyncSignal>): Int {
        var stored = 0
        while (true) {
            when (val signal = nextSignal(channel, "activity summaries")) {
                is SyncSignal.Complete -> {
                    throwIfError(signal.response)
                    return stored
                }
                is SyncSignal.Corrupt -> warn("summary data lost: ${signal.reason}")
                is SyncSignal.Envelope -> {
                    val env = signal.envelope
                    when (env.type) {
                        EnvelopeType.SUMMARY -> {
                            val ok = storeCall { store.saveSummaries(deviceId, env.summaries) }
                            if (env.undecodableFragments > 0) warn("${env.undecodableFragments} undecodable summary fragment(s)")
                            stored += env.summaries.size
                            ack(ok, AckDataType.SUMMARY, env.index)
                            // The device sends no completion message after the last summary envelope.
                            if (env.isLast) return stored
                        }
                        null -> {
                            warn("envelope with unknown type ${env.typeCode} during summaries")
                            ack(false, AckDataType.SUMMARY, env.index)
                        }
                        EnvelopeType.COMPLETE -> warn("sample envelope ignored during summaries")
                    }
                }
            }
        }
    }

    /** Returns `true` if the ride was downloaded, `false` if the device has purged its data (and the store was told). */
    private suspend fun FlowCollector<SyncProgress>.downloadSamples(channel: Channel<SyncSignal>, activity: ActivitySummary): Boolean {
        var binaryMonth = false
        while (true) {
            while (channel.tryReceive().isSuccess) { /* discard */ } // discard leftovers from an earlier, aborted transfer
            write(Commands.requestActivityData(activity.stopTime, binaryMonth))
            val seen = HashSet<Int>()
            val sampleTimes = HashSet<Long>()
            var expected = -1
            var corrupt: String? = null
            var refused = false
            while (true) {
                when (val signal = nextSignal(channel, "activity samples")) {
                    is SyncSignal.Corrupt -> corrupt = signal.reason
                    is SyncSignal.Envelope -> {
                        val env = signal.envelope
                        when (env.type) {
                            EnvelopeType.COMPLETE -> {
                                expected = env.totalEnvelopes
                                val ok = storeCall { store.saveSamples(deviceId, activity.stopTime, env.samples) }
                                if (ok) seen += env.index else refused = true
                                env.samples.forEach { sampleTimes += it.time.toSortableLong() }
                                if (env.fragmentCrcFailures > 0) warn("${env.fragmentCrcFailures} fragment CRC mismatch(es) in envelope ${env.index}")
                                if (env.undecodableFragments > 0) {
                                    // The envelope is acknowledged (its CRC was fine), but samples were lost, so the ride is incomplete.
                                    warn("${env.undecodableFragments} undecodable sample fragment(s)")
                                    corrupt = "${env.undecodableFragments} undecodable sample fragment(s) in envelope ${env.index}"
                                }
                                ack(ok, AckDataType.SAMPLES, env.index)
                                emit(SyncProgress.ActivityProgress(activity.stopTime, env.index + 1, env.totalEnvelopes))
                            }
                            null -> {
                                warn("envelope with unknown type ${env.typeCode} during samples")
                                ack(false, AckDataType.SAMPLES, env.index)
                            }
                            EnvelopeType.SUMMARY -> warn("summary envelope ignored during samples")
                        }
                    }
                    is SyncSignal.Complete -> {
                        val r = signal.response
                        // Original-app hint: on "not found" the request is retried with a binary month.
                        // It only differs from BCD for October-December.
                        if (r.resultCode == CommandResponse.SyncComplete.ERROR_NOT_FOUND && !binaryMonth && activity.stopTime.month >= 10) {
                            binaryMonth = true
                            break
                        }
                        // The device listed this ride's summary but has no data for it: it purges the detail of its oldest
                        // rides. Two shapes are recognised: an explicit "not found", and a clean completion that delivered no
                        // samples although the summary promises some. (Neither has been observed on hardware yet; both
                        // are conservative: a timeout, busy or unknown error code is never read as "purged".)
                        if (r.resultCode == CommandResponse.SyncComplete.ERROR_NOT_FOUND) {
                            storeCall { store.markDataUnavailable(deviceId, activity.stopTime) }
                            return false
                        }
                        throwIfError(r)
                        if (!r.isSuccess && !r.isNothingNew) throw DeviceSyncException(r.resultCode)
                        if (sampleTimes.isEmpty() && activity.sampleCount > 0 && !refused && corrupt == null) {
                            warn("ride ${activity.stopTime} has no data on the device (summary says ${activity.sampleCount} samples); treating as purged")
                            storeCall { store.markDataUnavailable(deviceId, activity.stopTime) }
                            return false
                        }
                        // The device only says "done"; make sure nothing went missing before believing it.
                        // Seen on hardware: the summary's sample count equals the number of real fragments sent, and the
                        // envelope total is ceil(count / 6). Informational only; other firmware may differ.
                        if (sampleTimes.size != activity.sampleCount) {
                            warn("ride has ${sampleTimes.size} distinct samples but its summary says ${activity.sampleCount}")
                        }
                        if (refused) throw IncompleteTransferException("the store refused part of the data")
                        if (corrupt != null) throw IncompleteTransferException(corrupt)
                        if (expected >= 0 && seen.size < expected) {
                            throw IncompleteTransferException("received ${seen.size} of $expected envelopes")
                        }
                        storeCall { store.markDownloaded(deviceId, activity.stopTime) }
                        return true
                    }
                }
            }
        }
    }

    private fun throwIfError(r: CommandResponse.SyncComplete) {
        if (r.isKnownError) throw DeviceSyncException(r.resultCode)
        if (!r.isSuccess && !r.isNothingNew) warn("sync completed with unrecognised result code ${r.resultCode}; treating as success")
    }

    private suspend fun nextSignal(channel: Channel<SyncSignal>, what: String): SyncSignal =
        try {
            withTimeout(config.syncIdleTimeoutMillis) { channel.receive() }
        } catch (e: TimeoutCancellationException) {
            throw BikeTimeoutException(what)
        }

    private suspend fun ack(saved: Boolean, type: AckDataType, page: Int) {
        write(Commands.syncAck(if (saved) AckResult.SAVED else AckResult.NOT_SAVED, type, page))
    }

    private suspend fun <T> storeCall(block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: BikeException) {
            throw e
        } catch (e: Throwable) {
            throw StoreException(e)
        }

    // ---------------------------------------------------------------------------------------------------
    // Wire I/O
    // ---------------------------------------------------------------------------------------------------

    private suspend fun write(message: OutgoingMessage) {
        for (frame in message.frames) {
            tap(Direction.SENT, message.characteristic, frame)
            transport.write(message.characteristic, frame)
        }
        config.logger.log(LogLevel.DEBUG, "sent ${message.name}")
    }

    private suspend fun request(message: OutgoingMessage, status: Int, timeoutMillis: Long): CommandResponse {
        val waiter = CompletableDeferred<CommandResponse>()
        val entry = Pending(status, waiter)
        pending.value = entry
        try {
            write(message)
            return try {
                withTimeout(timeoutMillis) { waiter.await() }
            } catch (e: TimeoutCancellationException) {
                throw BikeTimeoutException(message.name)
            }
        } finally {
            pending.compareAndSet(entry, null)
        }
    }

    private fun handleNotification(n: Notification) {
        // A link loss asks for the reassembler to be cleared; apply it before looking at anything new, so a partial
        // envelope from the old connection can never absorb or poison the first message of the new one.
        if (reassemblerReset.compareAndSet(true, false)) reassembler.reset()
        tap(Direction.RECEIVED, n.characteristic, n.value)
        when (n.characteristic) {
            GattProfile.SENSOR -> handleSensor(n.value)
            GattProfile.COMMAND_RESPONSE -> handleResponse(n.value)
            GattProfile.DATA_SYNC -> handleSyncChunk(n.value)
            GattProfile.REALTIME_PREVIEW -> Unit // subscribed because the device expects it; never decoded
            else -> warn("notification from unexpected characteristic ${n.characteristic}")
        }
    }

    private fun handleSensor(bytes: ByteArray) {
        when (val s = SensorNotification.parse(bytes)) {
            is SensorNotification.Battery -> _state.update { it.copy(battery = BatteryStatus(s.percent, s.charging)) }
            is SensorNotification.Unknown -> warn("unknown sensor notification type ${s.type}")
            null -> warn("invalid sensor frame (length/version/CRC)")
        }
    }

    private fun handleResponse(bytes: ByteArray) {
        val response = CommandResponse.parse(bytes)
        if (response == null) {
            warn("invalid command-response frame (length/version/CRC)")
            return
        }
        if (response is CommandResponse.DeviceInfoResponse) {
            _state.update { it.copy(info = response.info) }
        }
        when (response) {
            is CommandResponse.OtaRequest -> activeTransfer.value?.trySend(TransferSignal.Request(response))
            is CommandResponse.OtaWriteResponse -> if (response.isTimeout) activeTransfer.value?.trySend(TransferSignal.DeviceTimeout())
            is CommandResponse.HangUpRequest -> _events.tryEmit(BikeEvent.HangUpRequested)
            else -> Unit
        }
        if (response is CommandResponse.SyncComplete) {
            // A completion message is a transfer boundary: a half-assembled envelope can never finish now.
            if (reassembler.bufferedBytes > 0) {
                reassembler.reset()
                activeSync.value?.trySend(SyncSignal.Corrupt("partial envelope discarded at end of transfer"))
            }
            activeSync.value?.trySend(SyncSignal.Complete(response))
        }
        val waiting = pending.value
        if (waiting != null && waiting.status == response.status) waiting.waiter.complete(response)
    }

    private fun handleSyncChunk(chunk: ByteArray) {
        when (val r = reassembler.accept(chunk, startedAt.elapsedNow().inWholeMilliseconds)) {
            ReassemblyResult.NeedMore -> Unit
            is ReassemblyResult.Dropped -> {
                warn("sync chunk dropped: ${r.reason}")
                activeSync.value?.trySend(SyncSignal.Corrupt(r.reason.name))
            }
            is ReassemblyResult.Complete -> {
                // The answer to "request OTA info" (type 3) is not a ride envelope; hand it to whoever asked.
                if (r.envelope.size > 1 && (r.envelope[1].toInt() and 0xFF) == 3 && otaInfoWaiter.value != null) {
                    otaInfoWaiter.value?.complete(r.envelope.copyOf())
                    return
                }
                val envelope = SyncEnvelope.parse(r.envelope)
                val sync = activeSync.value
                when {
                    envelope == null -> {
                        warn("could not parse a CRC-valid sync envelope")
                        sync?.trySend(SyncSignal.Corrupt("unparseable envelope"))
                    }
                    sync == null -> warn("sync envelope received while no sync is running; ignored")
                    else -> sync.trySend(SyncSignal.Envelope(envelope))
                }
            }
        }
    }

    private fun tap(direction: Direction, characteristic: String, bytes: ByteArray) {
        if (config.captureRawFrames) {
            _events.tryEmit(
                BikeEvent.RawFrame(direction, characteristic, bytes.copyOf(), startedAt.elapsedNow().inWholeMilliseconds),
            )
        }
    }

    private fun warn(message: String) {
        config.logger.log(LogLevel.WARN, message)
        _events.tryEmit(BikeEvent.Warning(message))
    }

    public companion object {
        private const val ALERT_REQUEST_WAIT_MILLIS = 2_000L

        /** Convenience for Swift and other callers that don't want to supply a scope. */
        public fun create(deviceId: String, transport: BleTransport, store: SyncStore, config: BikeConfig = BikeConfig()): BikeComputer =
            BikeComputer(deviceId, transport, store, config)
    }
}

private inline fun <T> MutableStateFlow<T>.update(transform: (T) -> T) {
    while (true) {
        val prev = value
        if (compareAndSet(prev, transform(prev))) return
    }
}
