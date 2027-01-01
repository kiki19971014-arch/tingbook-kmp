package com.tingbook.shared.remote

import com.tingbook.shared.model.Book
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track

/**
 * 统一换链结果：夸克/百度/WebDAV 共用，消除原端两个同名 ResolveResult 类的分叉。
 * limitedFids 仅表达夸克 23018 语义，百度恒空。
 */
data class ResolveResult(
    val urls: Map<String, String> = emptyMap(),
    val limitedFids: Set<String> = emptySet(),
    val reason: String = "",
    val uaByFid: Map<String, String> = emptyMap(),
    val cookieByFid: Map<String, String> = emptyMap()
)

data class ScanResult(
    val books: List<Book>,
    val tracksByBookId: Map<String, List<Track>>
)

interface RemoteSource {
    val sourceType: SourceType
    suspend fun validate(): Result<String>
    suspend fun downloadUrl(id: String): Result<String>
    suspend fun downloadUrls(ids: List<String>): Result<ResolveResult>
    suspend fun scan(root: String, rootName: String): ScanResult
}
