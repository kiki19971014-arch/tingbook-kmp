package com.tingbook.shared.platform

/** 沙盒相对文件名访问（仅 book_snapshot.json）；不暴露绝对路径，便于 P5 iOS 沙盒落地 */
interface FileGateway {
    fun exists(fileName: String): Boolean

    /** 文件不存在或读取/解析失败返回 null */
    fun readText(fileName: String): String?

    /** 写入成功返回 true；失败返回 false，绝不抛异常打断主流程 */
    fun writeText(fileName: String, text: String): Boolean

    fun delete(fileName: String): Boolean
}
