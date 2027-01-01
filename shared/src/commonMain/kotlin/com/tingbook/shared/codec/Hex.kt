package com.tingbook.shared.codec

/** 纯 Kotlin 大写十六进制格式化（"%02X" 等价） */
object Hex {
    private const val DIGITS = "0123456789ABCDEF"

    fun toUpperHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(DIGITS[v shr 4]).append(DIGITS[v and 0x0F])
        }
        return sb.toString()
    }
}
