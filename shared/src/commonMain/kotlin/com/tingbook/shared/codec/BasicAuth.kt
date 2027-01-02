package com.tingbook.shared.codec

/** okhttp3.Credentials.basic 逐字节等价：ISO-8859-1 + 纯 Kotlin Base64 */
object BasicAuth {

    private val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** 与 Java Charsets.ISO_8859_1 逐字节等价：code <= 0xFF 取低字节，否则替 '?'(0x3F) */
    private fun iso88591(text: String): ByteArray {
        val out = ByteArray(text.length)
        for (i in text.indices) {
            val code = text[i].code
            out[i] = (if (code <= 0xFF) code else 0x3F).toByte()
        }
        return out
    }

    fun encode(username: String, password: String): String {
        val bytes = iso88591("$username:$password")
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i + 2 < bytes.size) {
            val triple = (bytes[i].toInt() and 0xFF) shl 16 or
                ((bytes[i + 1].toInt() and 0xFF) shl 8) or (bytes[i + 2].toInt() and 0xFF)
            sb.append(ALPHABET[(triple shr 18) and 0x3F])
            sb.append(ALPHABET[(triple shr 12) and 0x3F])
            sb.append(ALPHABET[(triple shr 6) and 0x3F])
            sb.append(ALPHABET[triple and 0x3F])
            i += 3
        }
        val remaining = bytes.size - i
        if (remaining == 1) {
            val b = bytes[i].toInt() and 0xFF
            sb.append(ALPHABET[b shr 2])
            sb.append(ALPHABET[(b shl 4) and 0x3F])
            sb.append("==")
        } else if (remaining == 2) {
            val value = (bytes[i].toInt() and 0xFF) shl 8 or (bytes[i + 1].toInt() and 0xFF)
            sb.append(ALPHABET[value shr 10])
            sb.append(ALPHABET[(value shr 4) and 0x3F])
            sb.append(ALPHABET[(value shl 2) and 0x3F])
            sb.append('=')
        }
        return "Basic $sb"
    }
}
