package org.bikeble.model

/**
 * Wheel-size codes understood by the device: a single byte sent with the "set wheel" setting and
 * reported in the device-info response. The high nibble groups by rim diameter (0x5x = 20", 0x8x = 26",
 * 0xCx = 700C). The table was recovered from the original app's wheel-size picker; the labels follow the
 * tyre-size notation used there. See `docs/protocol/07-settings.md`.
 */
public object WheelSizes {
    public data class Entry(val code: Int, val label: String)

    /** All known wheel sizes, in the order the original app listed them. */
    public val all: List<Entry> = listOf(
        Entry(0x00, "12 * 1.75"),
        Entry(0x01, "12 * 1.95"),
        Entry(0x10, "14 * 1.5"),
        Entry(0x11, "14 * 1.75"),
        Entry(0x20, "16 * 1.5"),
        Entry(0x21, "16 * 1.75"),
        Entry(0x22, "16 * 2.0"),
        Entry(0x23, "16 * 1-1/8"),
        Entry(0x24, "16 * 1-3/8"),
        Entry(0x30, "17 * 1-1/4(369)"),
        Entry(0x40, "18 * 1.5"),
        Entry(0x41, "18 * 1.75"),
        Entry(0x50, "20 * 1.25"),
        Entry(0x51, "20 * 1.35"),
        Entry(0x52, "20 * 1.50"),
        Entry(0x53, "20 * 1.75"),
        Entry(0x54, "20 * 1.95"),
        Entry(0x55, "20 * 1-1/8"),
        Entry(0x56, "20 * 1-3/8"),
        Entry(0x61, "22 * 1-1/2"),
        Entry(0x60, "22 * 1-3/8"),
        Entry(0x70, "24 * 1(520)"),
        Entry(0x71, "24 * 3/4 Tubular"),
        Entry(0x72, "24 * 1-1/8"),
        Entry(0x73, "24 * 1-1/4"),
        Entry(0x74, "24 * 1.75"),
        Entry(0x75, "24 * 2.00"),
        Entry(0x76, "24 * 2.125"),
        Entry(0x80, "26 * 7/8"),
        Entry(0x81, "26 * 1(559)"),
        Entry(0x82, "26 * 1(65)"),
        Entry(0x83, "26 * 1.25"),
        Entry(0x84, "26 * 1-1/8"),
        Entry(0x85, "26 * 1-3/8"),
        Entry(0x86, "26 * 1-1/2"),
        Entry(0x87, "26 * 1.40"),
        Entry(0x88, "26 * 1.50"),
        Entry(0x89, "26 * 1.75"),
        Entry(0x8A, "26 * 1.95"),
        Entry(0x8B, "26 * 2.00"),
        Entry(0x8C, "26 * 2.10"),
        Entry(0x8D, "26 * 2.125"),
        Entry(0x8E, "26 * 2.35"),
        Entry(0x8F, "26 * 3.00"),
        Entry(0x90, "27 * 1(630)"),
        Entry(0x91, "27 * 1-1/8"),
        Entry(0x92, "27 * 1-1/4"),
        Entry(0x93, "27 * 1-3/8"),
        Entry(0xA0, "29 * 2.1"),
        Entry(0xA1, "29 * 2.3"),
        Entry(0xB0, "650C Tubuler 26*7/8"),
        Entry(0xB1, "650 * 20C"),
        Entry(0xB2, "650 * 23C"),
        Entry(0xB3, "650 * 25C(26x1, 571)"),
        Entry(0xB4, "650 * 38A"),
        Entry(0xB5, "650 * 38B"),
        Entry(0xC0, "700 * 18C"),
        Entry(0xC1, "700 * 19C"),
        Entry(0xC2, "700 * 20C"),
        Entry(0xC3, "700 * 23C"),
        Entry(0xC4, "700 * 25C"),
        Entry(0xC5, "700 * 28C"),
        Entry(0xC6, "700 * 30C"),
        Entry(0xC7, "700 * 32C"),
        Entry(0xC8, "700C Tubular"),
        Entry(0xC9, "700 * 35C"),
        Entry(0xCA, "700 * 38C"),
        Entry(0xCB, "700 * 40C"),
        Entry(0xCC, "700 * 42C"),
        Entry(0xCD, "700 * 44C"),
        Entry(0xCE, "700 * 45C"),
        Entry(0xCF, "700 * 47C"),
    )

    public fun labelFor(code: Int): String? = all.firstOrNull { it.code == code }?.label

    public fun isKnown(code: Int): Boolean = all.any { it.code == code }
}
