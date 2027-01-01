package com.tingbook.shared.platform

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * 一个具名命名空间（对应 Android SharedPreferences 文件名 / DataStore 名 / iOS NSUserDefaults 前缀）。
 * commit=true 对齐 SharedPreferences.edit().commit()，false 对齐 apply()。
 */
interface KeyValueStore {
    val name: String

    fun getString(key: String, default: String = ""): String
    fun putString(key: String, value: String, commit: Boolean = false)

    fun getBoolean(key: String, default: Boolean = false): Boolean
    fun putBoolean(key: String, value: Boolean, commit: Boolean = false)

    fun getInt(key: String, default: Int = 0): Int
    fun putInt(key: String, value: Int, commit: Boolean = false)

    fun getLong(key: String, default: Long = 0L): Long
    fun putLong(key: String, value: Long, commit: Boolean = false)

    fun remove(key: String, commit: Boolean = false)
    fun contains(key: String): Boolean
    fun allKeys(): Set<String>

    /**
     * 变更信号流，供 SettingsStore 保持与 Android DataStore 一致的响应式语义。
     * 默认仅发一次初始信号（内存/JVM/NSUserDefaults 默认实现）；
     * DataStore-backed 实际实现必须覆盖为 context.dataStore.data.map { Unit }。
     */
    fun observe(): Flow<Unit> = flowOf(Unit)
}
