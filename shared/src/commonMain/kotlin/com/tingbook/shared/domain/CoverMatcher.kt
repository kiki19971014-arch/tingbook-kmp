package com.tingbook.shared.domain

/**
 * 平移自 F:/tingbook-android/app/src/main/java/com/tingbook/app/data/CoverMatcher.kt
 * 从书所在目录的文件名里挑一张最像封面的图片。
 */
object CoverMatcher {

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
    private val PREFERRED = listOf(
        "cover", "folder", "front", "封面", "专辑封面", "art", "album",
        "poster", "thumb", "bookcover", "coverimage"
    )

    fun isImage(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXT

    /** titles 按顺序传入：本目录名、父级书名… 越靠前优先级越高 */
    fun pick(names: List<String>, vararg titles: String): String? =
        names.filter { isImage(it) }
            .minWithOrNull(
                compareBy<String> { score(it, titles) }.thenBy { it.lowercase() }
            )

    private fun score(name: String, titles: Array<out String>): Int {
        val base = name.substringBeforeLast('.', name).lowercase()
        val exact = titles.indexOfFirst { it.isNotBlank() && base == it.lowercase() }
        if (exact >= 0) return exact
        val idx = PREFERRED.indexOfFirst { base == it || base.contains(it) }
        return if (idx >= 0) 10 + idx else 100
    }
}
