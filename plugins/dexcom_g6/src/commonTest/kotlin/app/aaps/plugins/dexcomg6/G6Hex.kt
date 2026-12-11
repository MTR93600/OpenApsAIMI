package app.aaps.plugins.dexcomg6

internal fun String.g6Hex(): ByteArray {
    val text = replace(" ", "")
    return ByteArray(text.length / 2) { index ->
        text.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

internal fun ByteArray.g6Hex(): String = buildString {
    for (byte in this@g6Hex) {
        val value = byte.toInt() and 0xff
        append(nibble(value shr 4))
        append(nibble(value and 0xf))
    }
}

private fun nibble(value: Int): Char = if (value < 10) '0' + value else 'a' + (value - 10)
