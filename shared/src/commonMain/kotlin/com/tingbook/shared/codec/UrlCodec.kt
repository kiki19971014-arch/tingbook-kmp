package com.tingbook.shared.codec

/**
 * -spec- 逐字节等价编解码原语。
 *
 * urlEncodeUtf8 与主理人裁决一致：以 Java URLEncoder.encode(s, "UTF-8") 实际行为为准，
 * 即空格→'+'、'*' 不编码、'~'→"%7E"、字母数字与 "-_." 不编码、其余按 UTF-8 大写 %XX。
 */
object UrlCodec {

    private val HEX = "0123456789ABCDEF"

    fun urlEncodeUtf8(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
                    ch == '-' || ch == '_' || ch == '.' || ch == '*' -> {
                    sb.append(ch)
                    i++
                }
                ch == ' ' -> {
                    sb.append('+')
                    i++
                }
                else -> {
                    // 对 UTF-16 代理对整体编码；孤立代理由 encodeToByteArray 替换为 '?'
                    val unit = if (ch.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                        s.substring(i, i + 2)
                    } else ch.toString()
                    i += unit.length
                    val bytes = unit.encodeToByteArray()
                    for (b in bytes) {
                        val v = b.toInt() and 0xFF
                        sb.append('%').append(HEX[v shr 4]).append(HEX[v and 0x0F])
                    }
                }
            }
        }
        return sb.toString()
    }

    /** WebDAV 路径逐段编码并保留 '/'；空格使用 %20（URL 路径语义） */
    fun encodePath(path: String): String =
        path.split("/").joinToString("/") { seg -> urlEncodeUtf8(seg).replace("+", "%20") }

    /** href.replace("+","%2B") 后按 UTF-8 percent decode；非法 % 抛 IllegalArgumentException */
    fun decodeHref(href: String): String {
        val input = href.replace("+", "%2B")
        val out = ArrayList<Byte>(input.length)
        val literal = StringBuilder()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%') {
                if (i + 2 >= input.length) throw IllegalArgumentException("非法百分号编码：$href")
                val h1 = hexDigit(input[i + 1])
                val h2 = hexDigit(input[i + 2])
                if (h1 < 0 || h2 < 0) throw IllegalArgumentException("非法百分号编码：$href")
                if (literal.isNotEmpty()) {
                    out.addAll(literal.toString().encodeToByteArray().toList())
                    literal.clear()
                }
                out.add(((h1 shl 4) or h2).toByte())
                i += 3
            } else {
                literal.append(ch)
                i++
            }
        }
        if (literal.isNotEmpty()) out.addAll(literal.toString().encodeToByteArray().toList())
        return out.toByteArray().decodeToString()
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    /** java.net.URL(base, href) 等价，不做 ".." 规范化 */
    fun resolveHref(baseUrl: String, href: String): String {
        if (href.isEmpty()) return baseUrl
        // 绝对 URL（带 scheme）
        val schemeEnd = href.indexOf(':')
        if (schemeEnd > 0 && isScheme(href.substring(0, schemeEnd))) return href
        // 协议相对 URL
        if (href.startsWith("//")) {
            val scheme = schemeOf(baseUrl) ?: return href
            return scheme + ":" + href
        }
        val baseScheme = schemeOf(baseUrl) ?: return href
        val rest = baseUrl.substring(baseScheme.length + 1) // 去掉 "scheme:"
        val authStart = if (rest.startsWith("//")) rest.indexOf("//") + 2 else 0
        val authorityEnd = if (authStart > 0) {
            val idx = rest.indexOfAny(charArrayOf('/', '?', '#'), authStart)
            if (idx < 0) rest.length else idx
        } else rest.indexOfAny(charArrayOf('/', '?', '#'))
        val authority = if (authStart > 0) rest.substring(authStart, authorityEnd) else ""
        val pathStart = if (authStart > 0) authorityEnd else 0
        val basePathEnd = rest.indexOfAny(charArrayOf('?', '#'), pathStart)
        val basePathRaw = rest.substring(pathStart, if (basePathEnd < 0) rest.length else basePathEnd)
        val basePath = if (basePathRaw.isEmpty()) "/" else basePathRaw

        val fragmentIdx = href.indexOf('#')
        val beforeFragment = if (fragmentIdx >= 0) href.substring(0, fragmentIdx) else href
        val fragment = if (fragmentIdx >= 0) href.substring(fragmentIdx) else ""
        val queryIdx = beforeFragment.indexOf('?')
        val refPath = if (queryIdx >= 0) beforeFragment.substring(0, queryIdx) else beforeFragment
        val query = if (queryIdx >= 0) beforeFragment.substring(queryIdx) else ""

        val mergedPath = when {
            refPath.isEmpty() -> basePath
            refPath.startsWith("/") -> refPath
            else -> {
                val slash = basePath.lastIndexOf('/')
                if (slash < 0) "/$refPath" else basePath.substring(0, slash + 1) + refPath
            }
        }
        val prefix = if (authStart > 0) "$baseScheme://$authority" else baseScheme
        return prefix + mergedPath + query + fragment
    }

    private fun schemeOf(url: String): String? {
        val idx = url.indexOf(':')
        if (idx <= 0) return null
        val candidate = url.substring(0, idx)
        return candidate.takeIf { isScheme(it) }
    }

    private fun isScheme(s: String): Boolean {
        if (s.isEmpty() || s.first() !in 'a'..'z' && s.first() !in 'A'..'Z') return false
        return s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '+' || it == '-' || it == '.' }
    }
}
