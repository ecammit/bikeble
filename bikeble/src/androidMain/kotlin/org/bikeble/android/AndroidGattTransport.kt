package org.bikeble.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.bikeble.protocol.GattProfile
import org.bikeble.session.BikeException
import org.bikeble.session.BikeLogger
import org.bikeble.session.BikeTimeoutException
import org.bikeble.session.BlePermissionException
import org.bikeble.session.GattException
import org.bikeble.session.LogLevel
import org.bikeble.session.NotConnectedException
import org.bikeble.transport.BleTransport
import org.bikeble.transport.BondState
import org.bikeble.transport.LinkState
import org.bikeble.transport.Notification
import java.util.UUID

/**
 * [BleTransport] over Android's [BluetoothGatt].
 *
 * Requires the `BLUETOOTH_CONNECT` runtime permission on Android 12+ (API 31); [connect] throws
 * [BlePermissionException] without it. Obtain the [device] from a CompanionDeviceManager association,
 * from [AndroidBikeScanner], or from `BluetoothAdapter.getRemoteDevice`.
 *
 * Behaviour notes (see `docs/protocol/11-platform-notes.md`):
 * - Connects with `autoConnect = true` by default, so the system reconnects whenever the device returns.
 *   [linkState] goes back to [LinkState.CONNECTING] (not DISCONNECTED) after an unexpected drop.
 * - All GATT operations are serialised and each has a 5 s guard, so a lost callback cannot wedge the queue.
 * - The default 23-byte MTU is deliberately kept: the protocol is built around 20-byte payloads.
 * - Bonding is left to the platform (the device triggers it), exactly as the original app did. Pass
 *   `createBondExplicitly = true` to call [BluetoothDevice.createBond] before pairing messages instead.
 * - Pass `forgetExistingBond = true` when pairing a device that is new to this app. If the phone still holds a bond that the
 *   device has since forgotten (pairing it with another phone can evict this one), every encrypted connection fails and the
 *   session loops forever; the stale bond is removed first so the device can bond afresh. (`BluetoothDevice.removeBond` is
 *   a hidden API, reached by reflection; if it is unavailable the bond stays, and the user must "forget" the device in the
 *   system Bluetooth settings.)
 */
@SuppressLint("MissingPermission")
public class AndroidGattTransport(
    context: Context,
    private val device: BluetoothDevice,
    private val autoConnect: Boolean = true,
    private val logger: BikeLogger = BikeLogger.None,
    private val createBondExplicitly: Boolean = false,
    private val forgetExistingBond: Boolean = false,
) : BleTransport {

    private val appContext: Context = context.applicationContext

    private val _linkState = MutableStateFlow(LinkState.DISCONNECTED)
    override val linkState: StateFlow<LinkState> = _linkState.asStateFlow()

    private val _bondState = MutableStateFlow(device.bondState.toBondState())
    override val bondState: StateFlow<BondState> = _bondState.asStateFlow()

    private val _notifications = MutableSharedFlow<Notification>(extraBufferCapacity = 1024)
    override val notifications: Flow<Notification> = _notifications.asSharedFlow()

    private val opLock = Mutex()
    private class Op(val key: String, val done: CompletableDeferred<Int>)

    private val inflight = MutableStateFlow<Op?>(null)

    /**
     * Operations that timed out or were cancelled while the stack still had them outstanding. Their callbacks
     * will arrive late; each is swallowed so it cannot complete a *later* operation with the wrong status.
     */
    private val staleCallbacks = MutableStateFlow(0)

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var wantConnected = false
    @Volatile private var closed = false
    private var receiverRegistered = false
    private var bondForgotten = false
    @Volatile private var waitingForBondRemoval = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val openAfterBondRemoval = Runnable { waitingForBondRemoval = false; if (wantConnected && !closed) openGatt() }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val changed = intent.bluetoothDevice() ?: return
            if (changed.address != device.address) return
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
            _bondState.value = state.toBondState()
            logger.log(LogLevel.INFO, "bond state -> ${_bondState.value}")
            if (waitingForBondRemoval && state == BluetoothDevice.BOND_NONE) {
                mainHandler.removeCallbacks(openAfterBondRemoval)
                openAfterBondRemoval.run()
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // BleTransport
    // ---------------------------------------------------------------------------------------------------

    override fun connect() {
        check(!closed) { "transport is closed" }
        requireConnectPermission()
        wantConnected = true
        registerBondReceiver()
        _bondState.value = device.bondState.toBondState()
        val existing = gatt
        if (existing != null) {
            if (_linkState.value == LinkState.CONNECTED) return // already up: idempotent, and no callback would follow
            _linkState.value = LinkState.CONNECTING
            if (!existing.connect()) logger.log(LogLevel.WARN, "BluetoothGatt.connect() returned false")
            return
        }
        _linkState.value = LinkState.CONNECTING
        if (forgetExistingBond && !bondForgotten && device.bondState == BluetoothDevice.BOND_BONDED) {
            bondForgotten = true
            if (removeBond()) {
                // Removal is asynchronous: connect once the system reports the bond gone, or after a short grace period.
                logger.log(LogLevel.INFO, "removing a stale bond before pairing")
                waitingForBondRemoval = true
                mainHandler.postDelayed(openAfterBondRemoval, BOND_REMOVAL_GRACE_MILLIS)
                return
            }
            logger.log(LogLevel.WARN, "could not remove the existing bond; if pairing loops, forget the device in Bluetooth settings")
        }
        openGatt()
    }

    private fun openGatt() {
        gatt = try {
            device.connectGatt(appContext, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            _linkState.value = LinkState.DISCONNECTED
            throw BlePermissionException("BLUETOOTH_CONNECT denied", e)
        }
        if (gatt == null) {
            _linkState.value = LinkState.DISCONNECTED
            throw BikeException("connectGatt returned null")
        }
    }

    /** `BluetoothDevice.removeBond()` is a hidden API; reflection is the only way to call it. `false` if it is unavailable. */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    private fun removeBond(): Boolean = try {
        BluetoothDevice::class.java.getMethod("removeBond").invoke(device) as? Boolean ?: false
    } catch (e: Exception) {
        logger.log(LogLevel.WARN, "removeBond unavailable: $e")
        false
    }

    override suspend fun enableNotifications(characteristic: String) {
        val g = connectedGatt()
        val ch = characteristicOf(g, characteristic)
        val cccd = ch.getDescriptor(UUID.fromString(GattProfile.CCCD))
            ?: throw BikeException("characteristic $characteristic has no CCCD")
        guarded("subscribe ${characteristic.take(8)}", "d:$characteristic") {
            if (!g.setCharacteristicNotification(ch, true)) return@guarded false
            writeDescriptorCompat(g, cccd, GattProfile.ENABLE_NOTIFICATION_VALUE)
        }
    }

    override suspend fun write(characteristic: String, value: ByteArray) {
        val g = connectedGatt()
        val ch = characteristicOf(g, characteristic)
        guarded("write ${characteristic.take(8)}", "c:$characteristic") { writeCharacteristicCompat(g, ch, value) }
    }

    override fun disconnect() {
        wantConnected = false
        failInflight(NotConnectedException())
        gatt?.let {
            try {
                it.disconnect()
            } catch (e: SecurityException) {
                logger.log(LogLevel.WARN, "disconnect without permission: ${e.message}")
            }
        }
        _linkState.value = LinkState.DISCONNECTED
    }

    override fun close() {
        if (closed) return
        closed = true
        wantConnected = false
        mainHandler.removeCallbacks(openAfterBondRemoval)
        waitingForBondRemoval = false
        failInflight(NotConnectedException("Closed"))
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: SecurityException) {
            logger.log(LogLevel.WARN, "close without permission: ${e.message}")
        }
        gatt = null
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(bondReceiver) }
            receiverRegistered = false
        }
        _linkState.value = LinkState.DISCONNECTED
    }

    // ---------------------------------------------------------------------------------------------------
    // Operation plumbing
    // ---------------------------------------------------------------------------------------------------

    /** Runs one GATT operation: starts it, then waits for the matching callback (max [OP_TIMEOUT_MILLIS]). */
    private suspend fun guarded(name: String, key: String, start: () -> Boolean) {
        opLock.withLock {
            val done = CompletableDeferred<Int>()
            val op = Op(key, done)
            inflight.value = op
            var accepted = false
            try {
                accepted = try {
                    start()
                } catch (e: SecurityException) {
                    throw BlePermissionException("BLUETOOTH_CONNECT denied", e)
                }
                if (!accepted) throw GattException(-1, "$name rejected by the Bluetooth stack")
                val status = try {
                    withTimeout(OP_TIMEOUT_MILLIS) { done.await() }
                } catch (e: TimeoutCancellationException) {
                    throw BikeTimeoutException(name)
                }
                if (status != BluetoothGatt.GATT_SUCCESS) throw GattException(status, "$name failed")
            } catch (e: Throwable) {
                // The stack accepted the operation but we are leaving without its callback (timeout, cancellation):
                // remember to ignore that callback when it eventually arrives.
                if (accepted && !done.isCompleted) staleCallbacks.update { it + 1 }
                throw e
            } finally {
                inflight.compareAndSet(op, null)
            }
        }
    }

    private fun failInflight(cause: BikeException) {
        inflight.value?.done?.completeExceptionally(cause)
        staleCallbacks.value = 0 // a dropped link abandons whatever the stack still owed us
    }

    /** Completes the in-flight operation if [key] is the one that finished; swallows callbacks of abandoned operations. */
    private fun operationFinished(key: String, status: Int) {
        while (true) {
            val stale = staleCallbacks.value
            if (stale <= 0) break
            if (staleCallbacks.compareAndSet(stale, stale - 1)) return
        }
        inflight.value?.takeIf { it.key == key }?.done?.complete(status)
    }

    private fun connectedGatt(): BluetoothGatt {
        if (_linkState.value != LinkState.CONNECTED) throw NotConnectedException()
        return gatt ?: throw NotConnectedException()
    }

    private fun characteristicOf(g: BluetoothGatt, uuid: String): BluetoothGattCharacteristic {
        val service = g.getService(UUID.fromString(GattProfile.SERVICE))
            ?: throw BikeException("bike-computer service not present on the device")
        return service.getCharacteristic(UUID.fromString(uuid))
            ?: throw BikeException("characteristic $uuid not present on the device")
    }

    @Suppress("DEPRECATION")
    private fun writeCharacteristicCompat(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            ch.value = value
            g.writeCharacteristic(ch)
        }

    @Suppress("DEPRECATION")
    private fun writeDescriptorCompat(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        } else {
            d.value = value
            g.writeDescriptor(d)
        }

    private fun requireConnectPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            throw BlePermissionException("BLUETOOTH_CONNECT permission has not been granted")
        }
    }

    private fun registerBondReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Bond changes are protected system broadcasts, so the receiver must be exported to get them.
            appContext.registerReceiver(bondReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            appContext.registerReceiver(bondReceiver, filter)
        }
        receiverRegistered = true
    }

    // ---------------------------------------------------------------------------------------------------
    // GATT callbacks (binder threads)
    // ---------------------------------------------------------------------------------------------------

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            logger.log(LogLevel.INFO, "connection state: status=$status newState=$newState")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    _bondState.value = device.bondState.toBondState()
                    try {
                        if (!g.discoverServices()) logger.log(LogLevel.WARN, "discoverServices() returned false")
                    } catch (e: SecurityException) {
                        logger.log(LogLevel.ERROR, "discoverServices without permission")
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    failInflight(NotConnectedException())
                    if (wantConnected && autoConnect) {
                        // The platform keeps trying to reconnect on its own.
                        _linkState.value = LinkState.CONNECTING
                    } else {
                        _linkState.value = LinkState.DISCONNECTED
                        if (!wantConnected) {
                            runCatching { g.close() }
                            if (gatt === g) gatt = null
                        }
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && g.getService(UUID.fromString(GattProfile.SERVICE)) != null) {
                _linkState.value = LinkState.CONNECTED
                if (createBondExplicitly && device.bondState == BluetoothDevice.BOND_NONE) {
                    try {
                        device.createBond()
                    } catch (e: SecurityException) {
                        logger.log(LogLevel.WARN, "createBond without permission")
                    }
                }
            } else {
                logger.log(LogLevel.ERROR, "service discovery failed (status $status) or bike-computer service missing")
                try {
                    g.disconnect()
                } catch (_: SecurityException) {
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            operationFinished("c:${characteristic.uuid.toString().lowercase()}", status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            operationFinished("d:${descriptor.characteristic.uuid.toString().lowercase()}", status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            _notifications.tryEmit(Notification(characteristic.uuid.toString().lowercase(), value))
        }

        @Deprecated("Replaced by the overload with a value parameter on API 33+")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                _notifications.tryEmit(Notification(characteristic.uuid.toString().lowercase(), characteristic.value ?: return))
            }
        }
    }

    private companion object {
        const val OP_TIMEOUT_MILLIS = 5_000L
        const val BOND_REMOVAL_GRACE_MILLIS = 3_000L
    }
}

private fun Int.toBondState(): BondState = when (this) {
    BluetoothDevice.BOND_BONDED -> BondState.BONDED
    BluetoothDevice.BOND_BONDING -> BondState.BONDING
    else -> BondState.NONE
}

@Suppress("DEPRECATION")
private fun Intent.bluetoothDevice(): BluetoothDevice? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
    } else {
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
    }
