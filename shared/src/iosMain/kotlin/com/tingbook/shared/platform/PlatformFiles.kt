@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.UnsafeNumber::class)

package com.tingbook.shared.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.open
import platform.posix.read

/**
 * 读取本地文件前 maxBytes 个字节（供 WmaHeader.probeLocal 使用）。
 * 使用 Darwin POSIX open/read/close（iOS 2+，避开 NSFileHandle/NSData 的 K/N 命名差异），
 * 失败返回空数组，绝不抛异常。
 */
actual fun readFilePrefix(path: String, maxBytes: Int): ByteArray {
    if (maxBytes <= 0 || path.isBlank()) return ByteArray(0)
    val fd = open(path, O_RDONLY)
    if (fd < 0) return ByteArray(0)
    return try {
        memScoped {
            val buffer = allocArray<ByteVar>(maxBytes)
            val count = read(fd, buffer, maxBytes.convert())
            if (count <= 0) ByteArray(0)
            else ByteArray(count.toInt()) { index -> buffer[index] }
        }
    } catch (_: Throwable) {
        ByteArray(0)
    } finally {
        close(fd)
    }
}
