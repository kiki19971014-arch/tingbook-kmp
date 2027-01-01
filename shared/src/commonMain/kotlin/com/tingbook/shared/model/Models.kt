package com.tingbook.shared.model

import com.tingbook.shared.platform.currentTimeMillis

/**
 * 平移自 F:/tingbook-android/app/src/main/java/com/tingbook/app/data/Models.kt
 * 纯 Kotlin 数据模型，无 Android / JVM 依赖。
 * 硬约束：bookId / Track.id 生成规则、Book.group / shortTitle 不参与 id 与进度 key。
 */

/** 一本书 = 一个文件夹（本地或 WebDAV 目录） */
data class Book(
    val id: String,            // 唯一标识：源类型 + 路径
    val title: String,         // 文件夹名
    val source: SourceType,    // 本地 / WebDAV / 夸克 / 百度
    val path: String,          // 目录路径（本地绝对路径 或 WebDAV 相对路径）
    val trackCount: Int,
    val addedAt: Long = currentTimeMillis(), // 与原端默认 System.currentTimeMillis() 一致，经 expect/actual 取平台时钟
    val cover: String = "",
    val group: String = "",
    val shortTitle: String = ""
)

enum class SourceType { LOCAL, WEBDAV, QUARK, BAIDU }

/** 一个音频章节 */
data class Track(
    val id: String,
    val title: String,
    val bookId: String,
    val bookTitle: String,
    val source: SourceType,
    val path: String,
    val index: Int,
    val size: Long = 0,
    val durationMs: Long = 0L,
    val playUa: String = "",
    val playCookie: String = "",
    val ext: String = ""
)

/** 数据源配置 */
data class WebDavConfig(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val rootPath: String = ""
)

/** 跳过片头片尾设置 */
data class SkipSettings(
    val introEnabled: Boolean = true,
    val introSeconds: Int = 45,
    val outroEnabled: Boolean = true,
    val outroSeconds: Int = 30
)

/** 每本书的收听进度记忆（key = bookId） */
data class ListenProgress(
    val bookId: String,
    val trackId: String = "",
    val trackIndex: Int = 0,
    val positionMs: Long = 0L,
    val updatedAt: Long = 0L
) {
    /** 是否已听过（有任何有效进度） */
    val hasProgress: Boolean get() = trackIndex > 0 || positionMs > 0
}
