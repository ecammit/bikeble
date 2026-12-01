package org.bikeble.discovery

import kotlinx.coroutines.flow.Flow
import org.bikeble.model.HardwareType
import org.bikeble.protocol.toHex

/**
 * Who a device is, derived from its advertisement. See `docs/protocol/03-discovery-and-advertising.md`.
 *
 * The device advertises *service data* under a 16-bit UUID that identifies its hardware generation
 * ([HardwareType.advertisedUuid16]); the first six bytes of that data are a stable per-unit identifier.
 * Neither platform exposes a stable hardware address everywhere (iOS hides it), so [id] — twelve lowercase
 * hex digits — is what applications should use as the device key, and as `deviceId` for
 * [org.bikeble.session.BikeComputer].
 */
public class DeviceIdentity(public val id: String, public val hardwareType: HardwareType) {
    /** The original app refused hardware generation V4 ("unsupported"); the protocol for it is unknown. */
    public val isSupported: Boolean get() = hardwareType != HardwareType.V4

    override fun toString(): String = "DeviceIdentity($id, $hardwareType)"
    override fun equals(other: Any?): Boolean = other is DeviceIdentity && id == other.id && hardwareType == other.hardwareType
    override fun hashCode(): Int = 31 * id.hashCode() + hardwareType.hashCode()

    public companion object {
        public const val MIN_SERVICE_DATA_BYTES: Int = 6

        /**
         * Looks through an advertisement's service-data map (UUID string to payload) for a bike-computer entry.
         * UUID keys may be 16-bit or full 128-bit, in any case. Returns `null` if none matches.
         */
        public fun fromServiceData(serviceData: Map<String, ByteArray>): DeviceIdentity? {
            for ((uuid, payload) in serviceData) {
                val hw = HardwareType.fromAdvertisedUuid(uuid) ?: continue
                if (payload.size < MIN_SERVICE_DATA_BYTES) continue
                return DeviceIdentity(payload.copyOfRange(0, MIN_SERVICE_DATA_BYTES).toHex(), hw)
            }
            return null
        }
    }
}

/** A device found while scanning. */
public class DiscoveredDevice(
    public val identity: DeviceIdentity,
    /** Advertised local name, if any. */
    public val name: String?,
    public val rssi: Int,
    /**
     * Platform handle to give to the transport: an `android.bluetooth.BluetoothDevice` on Android, a
     * `CBPeripheral` on iOS.
     */
    public val platformHandle: Any,
)

/** Finds nearby bike computers. Implemented per platform. */
public interface BikeScanner {
    /**
     * Scans until the collector stops. Emits each device when first seen and again whenever its signal
     * strength changes materially. Android needs `BLUETOOTH_SCAN`; iOS needs Bluetooth permission.
     */
    public fun scan(): Flow<DiscoveredDevice>
}
