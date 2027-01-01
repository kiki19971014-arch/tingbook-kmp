package com.tingbook.shared.platform

import platform.Foundation.NSFileHandle
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSString
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.stringWithContentsOfFile

/**
 * 读取本地文件前 maxBytes 个字节（供 WmaHeader.probeLocal 使用）。
 * NSFileHandle / NSData / NSString 均 iOS 2+，满足 iOS 14 底线；失败返回空数组，绝不抛异常。
 */
actual fun readFilePrefix(path: String, maxBytes: Int): ByteArray {
    if (maxBytes <= 0 || path.isBlank()) return ByteArray(0)
    val handle = NSFileHandle.fileHandleForReadingAtPath(path) ?: return ByteArray(0)
    return try {
        handle.readDataOfLength(maxBytes.toULong()).toByteArray()
    } catch (_: Throwable) {
        // 回退为纯文本读取，兼容极短文件或不可 seek 的 security-scoped 路径
        runCatching {
            (NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null) as? NSString)
                ?.toString()
                ?.take(maxBytes)
                ?.toByteArray()
                ?: ByteArray(0)
        }.getOrDefault(ByteArray(0))
    } finally {
        runCatching { handle.closeFile() }
    }
}
