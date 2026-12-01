package org.bikeble.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** State of the GATT link to one device. */
public enum class LinkState {
    DISCONNECTED,

    /** A connection attempt is in progress (including waiting for an auto-connect to succeed). */
    CONNECTING,

    /** Connected, services discovered, and the bike-computer service was found. Safe to read/write. */
    CONNECTED,
}

/** Bond (pairing) state of the device as seen by the operating system. */
public enum class BondState {
    /** The platform cannot tell (CoreBluetooth never exposes it). */
    UNKNOWN,
    NONE,
    BONDING,
    BONDED,
}

/** A value pushed by the device on a notify characteristic. */
public class Notification(
    /** Lowercase 128-bit characteristic UUID, as in [org.bikeble.protocol.GattProfile]. */
    public val characteristic: String,
    public val value: ByteArray,
)

/**
 * The platform's BLE connection to a single bike computer. Implemented by `AndroidGattTransport` and
 * `CoreBluetoothTransport`; tests use a fake.
 *
 * Implementations must serialise GATT operations themselves, report failures by throwing a
 * [org.bikeble.session.BikeException] subclass, and keep [linkState] accurate across automatic
 * reconnections. See `docs/guides/writing-a-transport.md`.
 */
public interface BleTransport {
    public val linkState: StateFlow<LinkState>
    public val bondState: StateFlow<BondState>

    /** Hot stream of every notification from every subscribed characteristic. Must not drop under normal load. */
    public val notifications: Flow<Notification>

    /**
     * Starts connecting and keeps trying (auto-reconnect) until [disconnect] or [close]. Returns immediately;
     * observe [linkState] for progress. Idempotent.
     */
    public fun connect()

    /** Enables notifications on [characteristic]; returns once the descriptor write has completed. */
    public suspend fun enableNotifications(characteristic: String)

    /**
     * Writes [value] to [characteristic] **without response** and returns once the platform has accepted it
     * for transmission (Android: `onCharacteristicWrite`; iOS: when the write queue has room).
     */
    public suspend fun write(characteristic: String, value: ByteArray)

    /** Drops the connection and stops reconnecting. The transport can be [connect]ed again. */
    public fun disconnect()

    /** Releases every platform resource. The transport cannot be used afterwards. */
    public fun close()
}
