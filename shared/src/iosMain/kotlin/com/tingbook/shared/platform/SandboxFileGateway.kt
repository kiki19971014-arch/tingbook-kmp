package com.tingbook.shared.platform

import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.stringWithContentsOfFile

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
            ?: NSFileManager.defaultManager.temporaryDirectory.path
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
        return runCatching {
            (text as NSString).writeToFile(path, true, NSUTF8StringEncoding, null)
        }.getOrDefault(false)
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
