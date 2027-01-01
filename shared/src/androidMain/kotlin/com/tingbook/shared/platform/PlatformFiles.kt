package com.tingbook.shared.platform

import java.io.RandomAccessFile

actual fun readFilePrefix(path: String, maxBytes: Int): ByteArray =
    RandomAccessFile(path, "r").use { f ->
        val buf = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val n = f.read(buf, total, maxBytes - total)
            if (n < 0) break
            total += n
        }
        if (total == maxBytes) buf else buf.copyOf(total)
    }
