package com.tingbook.shared.net

/**
 * Darwin 引擎可能把多条 Set-Cookie 合并成一个逗号串；仅按非属性名边界拆分。
 * 例如 "a=1; Expires=Wed, 21 Oct 2015 07:28:00 GMT, b=2" → ["a=1; Expires=...", "b=2"]。
 */
object SetCookieParser {

    private val ATTRIBUTES = setOf(
        "expires", "max-age", "domain", "path", "secure", "httponly",
        "samesite", "priority", "partitioned", "comment", "version"
    )

    fun normalize(rawHeaders: List<String>): List<String> {
        val result = mutableListOf<String>()
        for (raw in rawHeaders) {
            val parts = raw.split(Regex(",\\s*"))
            for (part in parts) {
                if (part.isBlank()) continue
                if (result.isNotEmpty() && !startsNewCookie(part)) {
                    result[result.lastIndex] = result[result.lastIndex] + ", " + part.trim()
                } else {
                    result.add(part.trim())
                }
            }
        }
        return result
    }

    /** 逗号后片段只有形如 "cookiename=value" 且非属性名时才是新 Cookie；日期续片无 '=' 需合并 */
    private fun startsNewCookie(part: String): Boolean {
        val head = part.substringBefore(';').trim()
        val name = head.substringBefore('=', "").trim()
        if (name.isEmpty() || name.lowercase() in ATTRIBUTES) return false
        return head.contains('=')
    }
}
