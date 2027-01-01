package com.tingbook.shared.codec

/**
 * 夸克 Set-Cookie 滚动合并：LinkedHashMap 保序，仅在值实际变化时返回新串。
 * 调用方据此触发 onCookieUpdated，避免无意义持久化。
 */
object CookieMerge {

    fun absorbSetCookie(current: String, setCookieHeaders: List<String>): String {
        val merged = LinkedHashMap<String, String>()
        current.split(";").forEach { part ->
            val kv = part.trim().split("=", limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) merged[kv[0]] = kv[1]
        }
        var changed = false
        setCookieHeaders.forEach { raw ->
            val first = raw.split(";").firstOrNull()?.trim() ?: return@forEach
            val kv = first.split("=", limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank() && merged[kv[0]] != kv[1]) {
                merged[kv[0]] = kv[1]
                changed = true
            }
        }
        return if (changed) merged.entries.joinToString("; ") { "${it.key}=${it.value}" } else current
    }

    /** 剔除指定 Cookie 名（refreshSignature 剔除 __puus、保留 __pus） */
    fun stripCookie(cookie: String, name: String): String =
        cookie.split(";").map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("$name=") }
            .joinToString("; ")
}
