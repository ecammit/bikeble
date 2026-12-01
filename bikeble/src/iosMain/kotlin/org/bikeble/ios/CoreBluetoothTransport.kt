@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.bikeble.ios

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.bikeble.protocol.GattProfile
import org.bikeble.session.BikeException
import org.bikeble.session.BikeLogger
import org.bikeble.session.BikeTimeoutException
import org.bikeble.session.GattException
import org.bikeble.session.LogLevel
import org.bikeble.session.NotConnectedException
import org.bikeble.transport.BleTransport
import org.bikeble.transport.BondState
import org.bikeble.transport.LinkState
import org.bikeble.transport.Notification
import platform.CoreBluetooth.CBCharacteristic
import platform.CoreBluetooth.CBCharacteristicWriteWithoutResponse
import platform.CoreBluetooth.CBConnectPeripheralOptionNotifyOnConnectionKey
import platform.CoreBluetooth.CBConnectPeripheralOptionNotifyOnDisconnectionKey
import platform.CoreBluetooth.CBPeripheral
import platform.CoreBluetooth.CBPeripheralDelegateProtocol
import platform.CoreBluetooth.CBService
import platform.CoreBluetooth.CBUUID
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSLock
import platform.Foundation.create
import platform.Foundation.dataWithBytes
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.posix.memcpy

/**
 * [BleTransport] over CoreBluetooth for one peripheral. Obtain one from [CoreBluetoothCentral.transport].
 *
 * Behaviour notes (see `docs/protocol/11-platform-notes.md`):
 * - iOS exposes neither the bond state nor the hardware address, so [bondState] is always
 *   [BondState.UNKNOWN]. Pass `isKnownDevice` to [org.bikeble.session.BikeComputer.start] to say whether
 *   the pairing messages must be sent.
 * - iOS shows its pairing dialog the first time an encrypted characteristic is accessed.
 * - A pending `connect` never times out, which gives the same "connect whenever the device appears"
 *   behaviour as Android's autoConnect. After an unexpected disconnect the transport reconnects itself.
 * - **Untested on hardware**: this class compiles for iOS but has only been exercised through the shared
 *   protocol tests. See `docs/protocol/10-open-questions.md`.
 */
public class CoreBluetoothTransport internal constructor(
    private val central: CoreBluetoothCentral,
    private val peripheral: CBPeripheral,
    private val logger: BikeLogger,
) : BleTransport {

    /** Stable identifier to persist and later pass to [CoreBluetoothCentral.transport]. */
    public val peripheralIdentifier: String = peripheral.identifier.UUIDString

    private val _linkState = MutableStateFlow(LinkState.DISCONNECTED)
    override val linkState: StateFlow<LinkState> = _linkState.asStateFlow()

    override val bondState: StateFlow<BondState> = MutableStateFlow(BondState.UNKNOWN).asStateFlow()

    private val _notifications = MutableSharedFlow<Notification>(extraBufferCapacity = 1024)
    override val notifications: Flow<Notification> = _notifications.asSharedFlow()

    private val opLock = Mutex()
    private val inflight = MutableStateFlow<CompletableDeferred<NSError?>?>(null)
    private val writeReady = MutableStateFlow(0)

    private val lock = NSLock()
    private val characteristics = HashMap<String, CBCharacteristic>()
    private var wantConnected = false
    private var closed = false

    private val delegate = PeripheralDelegate()

    init {
        peripheral.delegate = delegate
    }

    private inner class PeripheralDelegate : NSObject(), CBPeripheralDelegateProtocol {
        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
            if (didDiscoverServices != null) return fail("service discovery", didDiscoverServices)
            val service = peripheral.services?.firstOrNull { (it as CBService).UUID == CoreBluetoothCentral.serviceUuid } as? CBService
            if (service == null) return fail("service discovery (bike-computer service missing)", null)
            peripheral.discoverCharacteristics(null, forService = service)
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
            if (error != null) return fail("characteristic discovery", error)
            val found = HashMap<String, CBCharacteristic>()
            for (c in didDiscoverCharacteristicsForService.characteristics.orEmpty()) {
                val ch = c as CBCharacteristic
                found[ch.UUID.UUIDString.lowercase()] = ch
            }
            lock.withLock { characteristics.clear(); characteristics.putAll(found) }
            val missing = listOf(GattProfile.COMMAND_WRITE, GattProfile.PROPERTY_WRITE, GattProfile.COMMAND_RESPONSE, GattProfile.DATA_SYNC)
                .filter { it !in found }
            if (missing.isNotEmpty()) return fail("characteristic discovery (missing $missing)", null)
            _linkState.value = LinkState.CONNECTED
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateNotificationStateForCharacteristic: CBCharacteristic, error: NSError?) {
            inflight.value?.complete(error)
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) {
            if (error != null) return
            val value = didUpdateValueForCharacteristic.value?.toByteArray() ?: return
            _notifications.tryEmit(Notification(didUpdateValueForCharacteristic.UUID.UUIDString.lowercase(), value))
        }

        override fun peripheralIsReadyToSendWriteWithoutResponse(peripheral: CBPeripheral) {
            writeReady.value = writeReady.value + 1
        }
    }

    // ---------------------------------------------------------------------------------------------------

    override fun connect() {
        check(!closed) { "transport is closed" }
        wantConnected = true
        _linkState.value = LinkState.CONNECTING
        dispatch_async(central.queue) { startConnection() }
    }

    internal fun onCentralPoweredOn() {
        if (wantConnected && _linkState.value != LinkState.CONNECTED) startConnection()
    }

    private fun startConnection() {
        if (!wantConnected) return
        central.manager.connectPeripheral(
            peripheral,
            options = mapOf(
                CBConnectPeripheralOptionNotifyOnConnectionKey to true,
                CBConnectPeripheralOptionNotifyOnDisconnectionKey to true,
            ),
        )
    }

    internal fun onConnected() {
        logger.log(LogLevel.INFO, "connected; discovering services")
        peripheral.discoverServices(listOf(CoreBluetoothCentral.serviceUuid))
    }

    internal fun onDisconnected(error: NSError?) {
        logger.log(LogLevel.INFO, "disconnected${error?.let { ": ${it.localizedDescription}" } ?: ""}")
        lock.withLock { characteristics.clear() }
        inflight.value?.completeExceptionally(NotConnectedException())
        if (wantConnected) {
            _linkState.value = LinkState.CONNECTING
            startConnection() // iOS has no autoConnect flag; a pending connect is the equivalent
        } else {
            _linkState.value = LinkState.DISCONNECTED
        }
    }

    private fun fail(what: String, error: NSError?) {
        logger.log(LogLevel.ERROR, "$what failed${error?.let { ": ${it.localizedDescription}" } ?: ""}")
        central.manager.cancelPeripheralConnection(peripheral)
    }

    override suspend fun enableNotifications(characteristic: String) {
        val ch = lookup(characteristic)
        // iOS shows its pairing dialog on the first access to an encrypted characteristic, and answers only after the
        // user has responded, so this one gets a long timeout.
        guarded("subscribe ${characteristic.take(8)}", SUBSCRIBE_TIMEOUT_MILLIS) {
            dispatch_async(central.queue) { peripheral.setNotifyValue(true, forCharacteristic = ch) }
        }
    }

    override suspend fun write(characteristic: String, value: ByteArray) {
        val ch = lookup(characteristic)
        val data = value.toNSData()
        opLock.withLock {
            var waited = 0L
            while (true) {
                if (_linkState.value != LinkState.CONNECTED) throw NotConnectedException()
                val readyTicket = writeReady.value
                // The readiness check and the write happen together on CoreBluetooth's queue; checking here and
                // writing later would let ten back-to-back writes all pass the check before any is queued.
                val sent = CompletableDeferred<Boolean>()
                dispatch_async(central.queue) {
                    if (peripheral.canSendWriteWithoutResponse) {
                        peripheral.writeValue(data, forCharacteristic = ch, type = CBCharacteristicWriteWithoutResponse)
                        sent.complete(true)
                    } else {
                        sent.complete(false)
                    }
                }
                if (sent.await()) return
                // Queue full: wait for peripheralIsReadyToSendWriteWithoutResponse (or a short poll as a safety net).
                if (waited >= OP_TIMEOUT_MILLIS) throw BikeTimeoutException("write ${characteristic.take(8)} (queue full)")
                var slept = 0L
                while (writeReady.value == readyTicket && slept < 50) {
                    delay(5)
                    slept += 5
                }
                waited += slept
            }
        }
    }

    override fun disconnect() {
        wantConnected = false
        inflight.value?.completeExceptionally(NotConnectedException())
        dispatch_async(central.queue) { central.manager.cancelPeripheralConnection(peripheral) }
        _linkState.value = LinkState.DISCONNECTED
    }

    override fun close() {
        if (closed) return
        closed = true
        disconnect()
        central.forget(this)
    }

    private fun lookup(uuid: String): CBCharacteristic {
        if (_linkState.value != LinkState.CONNECTED) throw NotConnectedException()
        return lock.withLock { characteristics[uuid] } ?: throw BikeException("characteristic $uuid not present on the device")
    }

    private suspend fun guarded(name: String, timeoutMillis: Long = OP_TIMEOUT_MILLIS, start: () -> Unit) {
        opLock.withLock {
            val done = CompletableDeferred<NSError?>()
            inflight.value = done
            try {
                start()
                val error = try {
                    withTimeout(timeoutMillis) { done.await() }
                } catch (e: TimeoutCancellationException) {
                    throw BikeTimeoutException(name)
                }
                if (error != null) throw GattException(error.code.toInt(), "$name failed: ${error.localizedDescription}")
            } finally {
                inflight.compareAndSet(done, null)
            }
        }
    }

    private companion object {
        const val OP_TIMEOUT_MILLIS = 5_000L
        const val SUBSCRIBE_TIMEOUT_MILLIS = 90_000L
    }
}

internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

internal fun ByteArray.toNSData(): NSData = memScoped {
    NSData.create(bytes = allocArrayOf(this@toNSData), length = size.toULong())
}

private inline fun <T> NSLock.withLock(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
