package com.tingbook.shared.android

import android.content.Context
import com.tingbook.shared.platform.FileGateway
import com.tingbook.shared.platform.KeyValueStore
import java.io.File

/**
 * Android 平台存储工厂：仅依赖 android.content.Context，禁止 import com.tingbook.app.*。
 * 宿主在 P4 通过 AndroidBridge.bindHost 注入，保持原磁盘格式与 key 不变。
 */
object AndroidStorage {

    /** commit=true → SharedPreferences.edit().commit()；commit=false → apply() */
    fun sharedPreferencesKeyValueStore(context: Context, name: String): KeyValueStore =
        SharedPreferencesKeyValueStore(context.applicationContext, name)

    /** 根目录 = context.applicationContext.filesDir */
    fun filesDirFileGateway(context: Context): FileGateway =
        FilesDirFileGateway(context.applicationContext.filesDir)

    private class SharedPreferencesKeyValueStore(
        context: Context,
        override val name: String
    ) : KeyValueStore {
        private val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)

        override fun getString(key: String, default: String): String =
            sp.getString(key, default) ?: default

        override fun putString(key: String, value: String, commit: Boolean) {
            val editor = sp.edit().putString(key, value)
            if (commit) editor.commit() else editor.apply()
        }

        override fun getBoolean(key: String, default: Boolean): Boolean =
            sp.getBoolean(key, default)

        override fun putBoolean(key: String, value: Boolean, commit: Boolean) {
            val editor = sp.edit().putBoolean(key, value)
            if (commit) editor.commit() else editor.apply()
        }

        override fun getInt(key: String, default: Int): Int = sp.getInt(key, default)

        override fun putInt(key: String, value: Int, commit: Boolean) {
            val editor = sp.edit().putInt(key, value)
            if (commit) editor.commit() else editor.apply()
        }

        override fun getLong(key: String, default: Long): Long = sp.getLong(key, default)

        override fun putLong(key: String, value: Long, commit: Boolean) {
            val editor = sp.edit().putLong(key, value)
            if (commit) editor.commit() else editor.apply()
        }

        override fun remove(key: String, commit: Boolean) {
            val editor = sp.edit().remove(key)
            if (commit) editor.commit() else editor.apply()
        }

        override fun contains(key: String): Boolean = sp.contains(key)

        override fun allKeys(): Set<String> = sp.all.keys.toSet()
    }

    private class FilesDirFileGateway(private val root: File) : FileGateway {
        private fun resolve(fileName: String): File? {
            if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') ||
                fileName == "." || fileName == ".."
            ) return null
            return try { File(root, fileName) } catch (_: Exception) { null }
        }

        override fun exists(fileName: String): Boolean = resolve(fileName)?.exists() ?: false

        override fun readText(fileName: String): String? = try {
            resolve(fileName)?.takeIf { it.exists() }?.readText()
        } catch (_: Exception) {
            null
        }

        override fun writeText(fileName: String, text: String): Boolean = try {
            val file = resolve(fileName) ?: return false
            file.writeText(text)
            true
        } catch (_: Exception) {
            false
        }

        override fun delete(fileName: String): Boolean = try {
            resolve(fileName)?.delete() ?: false
        } catch (_: Exception) {
            false
        }
    }
}
