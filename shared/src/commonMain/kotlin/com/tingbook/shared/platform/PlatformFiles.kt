package com.tingbook.shared.platform

/** 读取本地文件前 maxBytes 个字节（不足则读至 EOF），供 WmaHeader.probeLocal 使用 */
expect fun readFilePrefix(path: String, maxBytes: Int): ByteArray
