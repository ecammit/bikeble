package org.bikeble.session

/** Base class of everything this library throws. */
public open class BikeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The link dropped, or was never up, when an operation needed it. */
public class NotConnectedException(message: String = "Not connected to the bike computer") : BikeException(message)

/** The device did not answer in time. */
public class BikeTimeoutException(public val operation: String) : BikeException("Timed out waiting for: $operation")

/** A GATT operation failed. [status] is the platform's status code (Android `BluetoothGatt.GATT_*`). */
public class GattException(public val status: Int, message: String) : BikeException("$message (status $status)")

/** The platform refused for lack of permission (Android `BLUETOOTH_CONNECT`/`BLUETOOTH_SCAN`). */
public class BlePermissionException(message: String, cause: Throwable? = null) : BikeException(message, cause)

/** The user (or the device) rejected pairing, or it timed out. */
public class PairingFailedException(message: String) : BikeException(message)

/** The device ended a sync phase with an error status. [resultCode] is unverified; see the protocol docs. */
public class DeviceSyncException(public val resultCode: Int) :
    BikeException("Device reported sync error $resultCode")

/** The application's [org.bikeble.store.SyncStore] threw. The sync is aborted so no data is acknowledged but lost. */
public class StoreException(cause: Throwable) : BikeException("Sync store failed: ${cause.message}", cause)

/**
 * The device said a ride was fully sent, but envelopes were lost or corrupted on the way. The ride is left
 * un-downloaded so the next sync retries it.
 */
public class IncompleteTransferException(public val detail: String) : BikeException("Incomplete transfer: $detail")

/** The device rejected or abandoned a transfer to it (route, A-GPS data), or asked for a packet that does not exist. */
public class TransferException(public val detail: String) : BikeException("Transfer failed: $detail")
