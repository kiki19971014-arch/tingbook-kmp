package com.tingbook.shared.platform

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** commonMain 默认内存实现，供 jvmMain 与 commonTest 使用（线程安全；atomicfu locks 兼容 JVM/Native） */
class InMemoryKeyValueStore(override val name: String) : KeyValueStore {

    private val lock = SynchronizedObject()
    private val values = LinkedHashMap<String, Any>()

    override fun getString(key: String, default: String): String = synchronized(lock) {
        values[key] as? String ?: default
    }

    override fun putString(key: String, value: String, commit: Boolean) {
        synchronized(lock) { values[key] = value }
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = synchronized(lock) {
        values[key] as? Boolean ?: default
    }

    override fun putBoolean(key: String, value: Boolean, commit: Boolean) {
        synchronized(lock) { values[key] = value }
    }

    override fun getInt(key: String, default: Int): Int = synchronized(lock) {
        values[key] as? Int ?: default
    }

    override fun putInt(key: String, value: Int, commit: Boolean) {
        synchronized(lock) { values[key] = value }
    }

    override fun getLong(key: String, default: Long): Long = synchronized(lock) {
        values[key] as? Long ?: default
    }

    override fun putLong(key: String, value: Long, commit: Boolean) {
        synchronized(lock) { values[key] = value }
    }

    override fun remove(key: String, commit: Boolean) {
        synchronized(lock) { values.remove(key) }
    }

    override fun contains(key: String): Boolean = synchronized(lock) { values.containsKey(key) }

    override fun allKeys(): Set<String> = synchronized(lock) { values.keys.toSet() }
}

class InMemoryFileGateway : FileGateway {

    private val lock = SynchronizedObject()
    private val files = LinkedHashMap<String, String>()

    override fun exists(fileName: String): Boolean = synchronized(lock) { files.containsKey(fileName) }

    override fun readText(fileName: String): String? = synchronized(lock) { files[fileName] }

    override fun writeText(fileName: String, text: String): Boolean = synchronized(lock) {
        files[fileName] = text
        true
    }

    override fun delete(fileName: String): Boolean = synchronized(lock) {
        files.remove(fileName) != null
    }
}
