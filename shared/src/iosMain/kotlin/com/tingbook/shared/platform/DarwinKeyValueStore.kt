@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.tingbook.shared.platform

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDefaultsDidChangeNotification
import platform.Foundation.NSString
import platform.Foundation.numberWithBool
import platform.Foundation.numberWithInt
import platform.Foundation.numberWithLong

/**
 * NSUserDefaults.standard 实现，使用 "$name:" 键前缀隔离 6 个 namespace。
 * iOS 无 Android 历史数据；commit=true 调用 synchronize()，commit=false 仅内存写入由系统合并落盘。
 * observe() 订阅即发首帧 Unit（对齐 DataStore.data 首帧），并监听 didChangeNotification。
 */
class DarwinKeyValueStore(override val name: String) : KeyValueStore {

    private val prefix: String get() = "$name:"
    private fun key(key: String): String = prefix + key
    private val defaults: NSUserDefaults get() = NSUserDefaults.standardUserDefaults

    override fun getString(key: String, default: String): String =
        defaults.stringForKey(key(key)) ?: default

    override fun putString(key: String, value: String, commit: Boolean) {
        defaults.setObject(value, key(key))
        if (commit) defaults.synchronize()
    }

    override fun getBoolean(key: String, default: Boolean): Boolean =
        (defaults.objectForKey(key(key)) as? NSNumber)?.boolValue ?: default

    override fun putBoolean(key: String, value: Boolean, commit: Boolean) {
        defaults.setObject(NSNumber.numberWithBool(value), key(key))
        if (commit) defaults.synchronize()
    }

    override fun getInt(key: String, default: Int): Int =
        (defaults.objectForKey(key(key)) as? NSNumber)?.intValue ?: default

    override fun putInt(key: String, value: Int, commit: Boolean) {
        defaults.setObject(NSNumber.numberWithInt(value), key(key))
        if (commit) defaults.synchronize()
    }

    override fun getLong(key: String, default: Long): Long =
        (defaults.objectForKey(key(key)) as? NSNumber)?.longValue ?: default

    override fun putLong(key: String, value: Long, commit: Boolean) {
        defaults.setObject(NSNumber.numberWithLong(value), key(key))
        if (commit) defaults.synchronize()
    }

    override fun remove(key: String, commit: Boolean) {
        defaults.removeObjectForKey(key(key))
        if (commit) defaults.synchronize()
    }

    override fun contains(key: String): Boolean = defaults.objectForKey(key(key)) != null

    override fun allKeys(): Set<String> =
        defaults.dictionaryRepresentation().keys.mapNotNull { key ->
            (key as? NSString)?.toString() ?: (key as? String)
        }.filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .toSet()

    override fun observe(): Flow<Unit> = callbackFlow {
        trySend(Unit)
        val center = NSNotificationCenter.defaultCenter
        val observer = center.addObserverForName(
            NSUserDefaultsDidChangeNotification,
            null,
            null
        ) { _ -> trySend(Unit) }
        awaitClose { center.removeObserver(observer) }
    }
}
