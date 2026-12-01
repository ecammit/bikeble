package org.bikeble.protocol

/**
 * GATT service and characteristic identifiers used by the device. UUIDs are lowercase, canonical
 * 128-bit strings (the common code has no UUID type; each platform converts).
 *
 * See `docs/protocol/01-gatt-profile.md`.
 */
public object GattProfile {
    private const val PREFIX = "0751cd"
    private const val SUFFIX = "-a473-4ea1-b985-38f488de94dc"

    private fun id(xx: String) = "$PREFIX$xx$SUFFIX"

    /** Primary service containing every characteristic below. */
    public val SERVICE: String = id("10")

    // --- Notify characteristics (device -> phone) ---
    /** `…CD20`: real-time preview data. Subscribed but never decoded. */
    public val REALTIME_PREVIEW: String = id("20")

    /** `…CD22`: sensor notifications (battery). 20-byte CRC-8 frames. */
    public val SENSOR: String = id("22")

    /** `…CD24`: command responses. 20-byte CRC-8 frames. */
    public val COMMAND_RESPONSE: String = id("24")

    /** `…CD26`: bulk data sync. 20-byte chunks reassembled into 200-byte CRC-16 envelopes. */
    public val DATA_SYNC: String = id("26")

    // --- Write characteristics (phone -> device), all written without response ---
    /** `…CD23`: settings ("property write"). 20-byte CRC-8 frames. */
    public val PROPERTY_WRITE: String = id("23")

    /** `…CD27`: route / OTA write. Declared by the device, unused by this library. */
    public val ROUTE_OTA_WRITE: String = id("27")

    /** `…CD28`: commands and sync acknowledgements. 20-byte CRC-8 frames. */
    public val COMMAND_WRITE: String = id("28")

    /** `…CD29`: alert messages. 200-byte CRC-16 envelope sent as ten 20-byte writes. */
    public val MESSAGE_WRITE: String = id("29")

    /** Client Characteristic Configuration Descriptor. */
    public const val CCCD: String = "00002902-0000-1000-8000-00805f9b34fb"

    /** Value written to the CCCD to enable notifications (not indications). */
    public val ENABLE_NOTIFICATION_VALUE: ByteArray get() = byteArrayOf(0x01, 0x00)

    /** Order in which the original app subscribes after connecting. */
    public val SUBSCRIPTION_ORDER: List<String>
        get() = listOf(COMMAND_RESPONSE, DATA_SYNC, REALTIME_PREVIEW, SENSOR)
}
