package com.tingbook.shared.domain

/**
 * 自然排序：第2集排在 第10集 前面。
 * 逐行平移自 F:/tingbook-android/app/src/main/java/com/tingbook/app/data/LocalSource.kt:18-30。
 */
fun naturalCompare(a: String, b: String): Int {
    val regex = Regex("(\\d+)")
    val ma = regex.findAll(a).toList()
    val mb = regex.findAll(b).toList()
    var i = 0
    while (i < minOf(ma.size, mb.size)) {
        val na = ma[i].value.toIntOrNull() ?: 0
        val nb = mb[i].value.toIntOrNull() ?: 0
        if (na != nb) return na.compareTo(nb)
        i++
    }
    return a.compareTo(b, ignoreCase = true)
}
