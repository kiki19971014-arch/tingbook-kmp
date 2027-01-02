@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.UnsafeNumber::class)

package com.tingbook.shared.platform

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.stringWithContentsOfFile
import platform.posix.O_CREAT
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.close
import platform.posix.open
import platform.posix.write

/**
 * iOS 沙盒 Application Support/tingbook/ 下的相对文件名访问。
 * 与 Android filesDirFileGateway 一致：只接受纯相对文件名，拒绝 "/"、"\\"、".." 路径穿越。
 */
class SandboxFileGateway : FileGateway {

    private val directory: String by lazy {
        val paths = NSSearchPathForDirectoriesInDomains(
            NSApplicationSupportDirectory,
            NSUserDomainMask,
            true
        )
        val base = (paths.firstOrNull() as? NSString)?.toString()
            ?: NSTemporaryDirectory()
            ?: "/tmp"
        "$base/tingbook"
    }

    private fun resolve(fileName: String): String? {
        if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') ||
            fileName.contains("..") || fileName == "."
        ) return null
        return "$directory/$fileName"
    }

    private fun ensureDirectory(): Boolean = runCatching {
        val fm = NSFileManager.defaultManager
        if (fm.fileExistsAtPath(directory)) true
        else fm.createDirectoryAtPath(directory, true, null, null)
    }.getOrDefault(false)

    override fun exists(fileName: String): Boolean {
        val path = resolve(fileName) ?: return false
        return NSFileManager.defaultManager.fileExistsAtPath(path)
    }

    override fun readText(fileName: String): String? {
        val path = resolve(fileName) ?: return null
        return runCatching {
            (NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null) as? NSString)?.toString()
        }.getOrNull()
    }

    override fun writeText(fileName: String, text: String): Boolean {
        val path = resolve(fileName) ?: return false
        if (!ensureDirectory()) return false
        val bytes = text.encodeToByteArray()
        val fd = open(path, O_WRONLY or O_CREAT or O_TRUNC, 0x1A4u)
        if (fd < 0) return false
        return try {
            var offset = 0
            while (offset < bytes.size) {
                val written = bytes.usePinned { pinned ->
                    write(fd, pinned.addressOf(offset), (bytes.size - offset).convert())
                }
                if (written <= 0) return false
                offset += written.toInt()
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            close(fd)
        }
    }

    override fun delete(fileName: String): Boolean {
        val path = resolve(fileName) ?: return false
        return runCatching {
            val fm = NSFileManager.defaultManager
            if (!fm.fileExistsAtPath(path)) false
            else fm.removeItemAtPath(path, null)
        }.getOrDefault(false)
    }
}
