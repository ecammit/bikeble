@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.bikeble.ios

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import org.bikeble.discovery.BikeScanner
import org.bikeble.discovery.DeviceIdentity
import org.bikeble.discovery.DiscoveredDevice
import org.bikeble.model.HardwareType
import org.bikeble.protocol.GattProfile
import org.bikeble.session.BikeException
import org.bikeble.session.BikeLogger
import org.bikeble.session.BlePermissionException
import org.bikeble.session.LogLevel
import org.bikeble.transport.BleTransport
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerScanOptionAllowDuplicatesKey
import platform.CoreBluetooth.CBAdvertisementDataLocalNameKey
import platform.CoreBluetooth.CBAdvertisementDataServiceDataKey
import platform.CoreBluetooth.CBManagerAuthorizationAllowedAlways
import platform.CoreBluetooth.CBManagerAuthorizationDenied
import platform.CoreBluetooth.CBManagerAuthorizationRestricted
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBPeripheral
import platform.CoreBluetooth.CBUUID
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSLock
import platform.Foundation.NSNumber
import platform.Foundation.NSUUID
import platform.darwin.NSObject
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t

/** Whether Bluetooth is usable right now. */
public enum class CentralState { UNKNOWN, POWERED_ON, POWERED_OFF, UNAUTHORIZED, UNSUPPORTED }

/**
 * Owns the app's single `CBCentralManager`, and hands out a [BikeScanner] and per-device [BleTransport]s.
 *
 * Create one for the lifetime of the app and keep a strong reference to it: CoreBluetooth only holds its
 * delegate weakly. Creating it triggers the Bluetooth permission prompt (the app's Info.plist needs
 * `NSBluetoothAlwaysUsageDescription`).
 *
 * ```swift
 * let central = CoreBluetoothCentral(logger: nil)
 * for try await device in central.scan() { ... }
 * let transport = central.transport(for: device)
 * ```
 */
public class CoreBluetoothCentral(private val logger: BikeLogger = BikeLogger.None) : BikeScanner {
    internal val queue: dispatch_queue_t = dispatch_queue_create("org.bikeble.central", null)
    private val _state = MutableStateFlow(CentralState.UNKNOWN)
    public val state: StateFlow<CentralState> = _state.asStateFlow()

    private val lock = NSLock()
    private val transports = HashMap<String, CoreBluetoothTransport>()
    private val scanSinks = HashMap<Int, (DiscoveredDevice) -> Unit>()
    private var nextSinkId = 0

    private val delegate = CentralDelegate()
    internal val manager: CBCentralManager = CBCentralManager(delegate = delegate, queue = queue)

    private inner class CentralDelegate : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            _state.value = when {
                CBCentralManager.authorization == CBManagerAuthorizationDenied ||
                    CBCentralManager.authorization == CBManagerAuthorizationRestricted -> CentralState.UNAUTHORIZED
                central.state == CBManagerStatePoweredOn -> CentralState.POWERED_ON
                central.state == platform.CoreBluetooth.CBManagerStatePoweredOff -> CentralState.POWERED_OFF
                central.state == platform.CoreBluetooth.CBManagerStateUnsupported -> CentralState.UNSUPPORTED
                central.state == platform.CoreBluetooth.CBManagerStateUnauthorized -> CentralState.UNAUTHORIZED
                else -> CentralState.UNKNOWN
            }
            logger.log(LogLevel.INFO, "central state ${_state.value}")
            if (_state.value == CentralState.POWERED_ON) {
                lock.withLock { transports.values.toList() }.forEach { it.onCentralPoweredOn() }
                // A scan requested before Bluetooth finished powering up starts now.
                if (lock.withLock { scanSinks.isNotEmpty() }) beginScan()
            }
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            val raw = advertisementData[CBAdvertisementDataServiceDataKey] as? Map<*, *> ?: return
            val serviceData = HashMap<String, ByteArray>()
            for ((k, v) in raw) {
                val uuid = (k as? CBUUID)?.UUIDString ?: continue
                serviceData[uuid] = (v as? NSData)?.toByteArray() ?: continue
            }
            val identity = DeviceIdentity.fromServiceData(serviceData) ?: return
            val name = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?: didDiscoverPeripheral.name
            val found = DiscoveredDevice(identity, name, RSSI.intValue, didDiscoverPeripheral)
            lock.withLock { scanSinks.values.toList() }.forEach { it(found) }
        }

        override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) {
            lock.withLock { transports[didConnectPeripheral.identifier.UUIDString] }?.onConnected()
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) {
            lock.withLock { transports[didFailToConnectPeripheral.identifier.UUIDString] }?.onDisconnected(error)
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) {
            lock.withLock { transports[didDisconnectPeripheral.identifier.UUIDString] }?.onDisconnected(error)
        }
    }

    /**
     * Scans for bike computers until the collector stops. Emits each advertisement (the same device repeatedly).
     * Fails with [BlePermissionException] if Bluetooth permission was denied, or [BikeException] if Bluetooth is off.
     */
    override fun scan(): Flow<DiscoveredDevice> = callbackFlow {
        when (CBCentralManager.authorization) {
            CBManagerAuthorizationDenied, CBManagerAuthorizationRestricted -> {
                close(BlePermissionException("Bluetooth permission denied"))
                return@callbackFlow
            }
            else -> Unit
        }
        val id = synchronizedAdd { trySend(it) }
        platform.darwin.dispatch_async(queue) {
            // If Bluetooth is not powered on yet, centralManagerDidUpdateState starts the scan when it is.
            if (manager.state == CBManagerStatePoweredOn) beginScan()
        }
        awaitClose {
            platform.darwin.dispatch_async(queue) { if (lock.withLock { scanSinks.isEmpty() }) manager.stopScan() }
            synchronizedRemove(id)
        }
    }

    /** Must run on [queue]. */
    private fun beginScan() {
        // Service *data* is not filterable on iOS, so scan broadly and filter in the delegate.
        manager.scanForPeripheralsWithServices(null, options = mapOf(CBCentralManagerScanOptionAllowDuplicatesKey to false))
        logger.log(LogLevel.INFO, "scan started")
    }

    private fun synchronizedAdd(sink: (DiscoveredDevice) -> Unit): Int = lock.withLock {
        val id = nextSinkId++
        scanSinks[id] = sink
        id
    }

    private fun synchronizedRemove(id: Int) {
        lock.withLock { scanSinks.remove(id) }
    }

    /** Creates the transport for a device returned by [scan] (its [DiscoveredDevice.platformHandle]). */
    public fun transport(device: DiscoveredDevice): BleTransport = transportFor(device.platformHandle as CBPeripheral)

    /**
     * Creates the transport for a device paired earlier, from the identifier saved via
     * [CoreBluetoothTransport.peripheralIdentifier]. Returns `null` if iOS no longer knows the peripheral.
     */
    public fun transport(peripheralIdentifier: String): BleTransport? {
        val uuid = NSUUID(uUIDString = peripheralIdentifier)
        val p = manager.retrievePeripheralsWithIdentifiers(listOf(uuid)).firstOrNull() as? CBPeripheral ?: return null
        return transportFor(p)
    }

    private fun transportFor(p: CBPeripheral): CoreBluetoothTransport =
        lock.withLock { transports.getOrPut(p.identifier.UUIDString) { CoreBluetoothTransport(this, p, logger) } }

    internal fun forget(transport: CoreBluetoothTransport) {
        lock.withLock { transports.remove(transport.peripheralIdentifier) }
    }

    internal fun log(level: LogLevel, message: String) = logger.log(level, message)

    internal companion object {
        val serviceUuid: CBUUID by lazy { CBUUID.UUIDWithString(GattProfile.SERVICE) }
    }
}

private inline fun <T> NSLock.withLock(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
