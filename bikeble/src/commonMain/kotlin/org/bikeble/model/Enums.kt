package org.bikeble.model

/**
 * Hardware generation of the bike computer, as advertised in the BLE service-data UUID
 * (`0000CD1x-0000-1000-8000-00805F9B34FB`) and reported in the device-info response.
 *
 * See `docs/protocol/03-discovery-and-advertising.md`.
 */
public enum class HardwareType(
    public val code: Int,
    /** 16-bit service-data UUID advertised by this hardware generation (lowercase hex). */
    public val advertisedUuid16: String,
) {
    V0(0, "cd10"),
    V1(1, "cd11"),
    V2(2, "cd12"),
    V3(3, "cd13"),
    V4(4, "cd14");

    /** The full 128-bit service-data UUID, using the Bluetooth base UUID. */
    public val advertisedUuid: String get() = "0000$advertisedUuid16-0000-1000-8000-00805f9b34fb"

    public companion object {
        public fun fromCode(code: Int): HardwareType? = entries.firstOrNull { it.code == code }

        /** Resolves a service-data UUID (16-bit or full 128-bit form, any case). */
        public fun fromAdvertisedUuid(uuid: String): HardwareType? {
            val u = uuid.lowercase()
            return entries.firstOrNull { u == it.advertisedUuid16 || u == it.advertisedUuid }
        }
    }
}

/** Marketing brand the hardware was sold under. Reported in the device-info response. */
public enum class Brand(public val code: Int, public val displayName: String) {
    UNKNOWN(-1, "Unknown"),
    SPEEDFORCE(0, "SpeedForce"),
    MUSTANG(1, "Mustang"),
    LEOPARD(2, "Leopard"),
    LEOPARD_PRO(3, "Leopard Pro"),
    GIANT_CUSTOM(4, "Giant Custom");

    public companion object {
        public fun fromCode(code: Int): Brand = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** Language shown on the device display. */
public enum class DisplayLanguage(public val code: Int) {
    CHINESE(0),
    ENGLISH(1);

    public companion object {
        public fun fromCode(code: Int): DisplayLanguage? = entries.firstOrNull { it.code == code }
    }
}

/** Unit the device displays distance in. */
public enum class DistanceUnit(public val code: Int) {
    KILOMETERS(0),
    MILES(1);

    public companion object {
        public fun fromCode(code: Int): DistanceUnit? = entries.firstOrNull { it.code == code }
    }
}

/** Behaviour of the (optional) tail-light accessory. */
public enum class TaillightMode(public val code: Int) {
    OFF(0),
    ON_WHEN_DARK(1),
    ON(2);

    public companion object {
        public fun fromCode(code: Int): TaillightMode? = entries.firstOrNull { it.code == code }
    }
}

/** Kind of notification shown on the device by [org.bikeble.session.BikeComputer.sendAlert]. */
public enum class AlertType(public val code: Int) {
    CALL(0),
    TEXT(1),
}
