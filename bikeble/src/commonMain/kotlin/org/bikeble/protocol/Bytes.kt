package org.bikeble.protocol

internal fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF

internal fun ByteArray.u16le(i: Int): Int = u8(i) or (u8(i + 1) shl 8)

internal fun ByteArray.u32le(i: Int): Long =
    u8(i).toLong() or (u8(i + 1).toLong() shl 8) or (u8(i + 2).toLong() shl 16) or (u8(i + 3).toLong() shl 24)

private const val HEX = "0123456789abcdef"

/** Lowercase hex without separators, e.g. `01ff0a`. */
public fun ByteArray.toHex(): String = buildString(size * 2) {
    for (b in this@toHex) {
        append(HEX[(b.toInt() shr 4) and 0xF])
        append(HEX[b.toInt() and 0xF])
    }
}

/** Lowercase hex with spaces between bytes, e.g. `01 ff 0a`. */
public fun ByteArray.toSpacedHex(): String = joinToString(" ") { b ->
    "${HEX[(b.toInt() shr 4) and 0xF]}${HEX[b.toInt() and 0xF]}"
}

/** Parses hex with optional whitespace, e.g. `"01 ff0a"`. */
public fun String.hexToBytes(): ByteArray {
    val clean = filterNot { it.isWhitespace() }
    require(clean.length % 2 == 0) { "odd hex length" }
    return ByteArray(clean.length / 2) { i ->
        ((HEX.indexOf(clean[2 * i].lowercaseChar()) shl 4) or HEX.indexOf(clean[2 * i + 1].lowercaseChar()))
            .also { require(it >= 0) { "invalid hex" } }
            .toByte()
    }
}
