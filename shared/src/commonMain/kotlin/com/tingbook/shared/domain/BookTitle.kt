package com.tingbook.shared.domain

/**
 * 平移自 F:/tingbook-android/app/src/main/java/com/tingbook/app/data/BookTitle.kt
 * 组合书名：把直接父级书名补进来（例：三体·第一季），便于书架上区分。
 */
object BookTitle {

    private val GENERIC_ROOT = setOf(
        "听书", "我的听书", "听书文件", "听书库", "书单", "夸克书单", "默认书单",
        "根目录", "有声书", "有声小说", "音频", "网盘", "下载", "分享",
        "tingbook", "books", "book", "audiobooks", "audiobook", "downloads",
        "download", "root", ""
    )

    fun isGenericRoot(name: String): Boolean = name.trim().lowercase() in GENERIC_ROOT

    fun build(parents: List<String>, name: String): String {
        val parent = parents.lastOrNull()?.takeIf { it.isNotBlank() } ?: return name
        if (name.equals(parent, ignoreCase = true) || name.contains(parent, ignoreCase = true)) {
            return name
        }
        return "$parent·$name"
    }
}
