package com.tingbook.shared.remote

import com.tingbook.shared.codec.BasicAuth
import com.tingbook.shared.codec.UrlCodec
import com.tingbook.shared.domain.AudioExtensions
import com.tingbook.shared.domain.BookTitle
import com.tingbook.shared.domain.CoverMatcher
import com.tingbook.shared.domain.UNGROUPED_GROUP
import com.tingbook.shared.domain.naturalCompare
import com.tingbook.shared.model.Book
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.net.HttpClientFactory
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import nl.adaptivity.xmlutil.EventType
import nl.adaptivity.xmlutil.XmlStreaming

/**
 * WebDAV 数据源：对接 OpenList / AList / CloudDrive2 暴露的 WebDAV 服务。
 * xmlutil streaming 仅按 localName 且 namespaceUri=="DAV:" 匹配，遇 DOCTYPE 直接终止解析。
 */
class WebDavSource(private val config: WebDavConfig) : RemoteSource {

    override val sourceType: SourceType = SourceType.WEBDAV

    private fun authHeader(): String = BasicAuth.encode(config.username, config.password)

    fun fileUrl(relativePath: String): String {
        val base = config.serverUrl.trimEnd('/')
        return "$base/${UrlCodec.encodePath(relativePath.trimStart('/'))}"
    }

    private suspend fun propfind(url: String, depth: String): String? {
        val client = HttpClientFactory.create()
        return try {
            val response = client.request(url) {
                method = HttpMethod("PROPFIND")
                header("Authorization", authHeader())
                header("Depth", depth)
            }
            if (response.status.value in 200..299) response.bodyAsText() else null
        } catch (_: Exception) {
            null
        } finally {
            client.close()
        }
    }

    suspend fun test(): Result<Unit> {
        val client = HttpClientFactory.create()
        return try {
            val response = client.request(fileUrl(config.rootPath)) {
                method = HttpMethod("PROPFIND")
                header("Authorization", authHeader())
                header("Depth", "0")
            }
            when (response.status.value) {
                in 200..299 -> Result.success(Unit)
                401 -> Result.failure(Exception("账号或密码错误"))
                404 -> Result.failure(Exception("目录不存在，请检查 WebDAV 路径"))
                else -> Result.failure(Exception("连接失败：HTTP ${response.status.value}"))
            }
        } catch (e: Exception) {
            Result.failure(Exception("无法连接：${e.message}"))
        } finally {
            client.close()
        }
    }

    override suspend fun validate(): Result<String> = test().map { "WebDAV" }

    override suspend fun downloadUrl(id: String): Result<String> = Result.success(fileUrl(id))

    override suspend fun downloadUrls(ids: List<String>): Result<ResolveResult> =
        Result.success(ResolveResult(urls = ids.associateWith { fileUrl(it) }))

    override suspend fun scan(root: String, rootName: String): ScanResult = scan()

    suspend fun scan(): ScanResult {
        val books = mutableListOf<Book>()
        val tracksMap = mutableMapOf<String, List<Track>>()
        val visited = HashSet<String>()
        val maxDepth = 6

        suspend fun walk(
            url: String,
            name: String,
            path: String,
            depth: Int,
            parents: List<String>,
            isRoot: Boolean,
            groupPath: List<String>
        ) {
            if (depth > maxDepth || !visited.add(url)) return
            val xml = propfind(url, "1") ?: return
            val entries = parsePropfind(xml, url)
            val audios = entries.filter { !it.isDir && AudioExtensions.isWebDavAudio(it.name) }
                .sortedWith { a, b -> naturalCompare(a.name, b.name) }
            val dirs = entries.filter {
                it.isDir && it.name !in listOf(".", "..") &&
                    it.href.trimEnd('/') != url.trimEnd('/')
            }
            val childParents = if (isRoot) {
                val rootNameFromPath = config.rootPath.trimEnd('/').substringAfterLast('/')
                if (BookTitle.isGenericRoot(rootNameFromPath)) emptyList() else listOf(rootNameFromPath)
            } else parents + name
            for (d in dirs) {
                val childGroupPath = if (isRoot) {
                    if (BookTitle.isGenericRoot(d.name)) emptyList() else listOf(d.name)
                } else if (BookTitle.isGenericRoot(d.name)) {
                    groupPath
                } else {
                    groupPath + d.name
                }
                walk(d.href, d.name, d.path, depth + 1, childParents, false, childGroupPath)
            }

            if (audios.isNotEmpty()) {
                val bookId = if (isRoot) "webdav:__root__" else "webdav:$path"
                val title = if (isRoot) "默认书单" else BookTitle.build(parents, name)
                if (books.none { it.id == bookId }) {
                    val tracks = audios.mapIndexed { idx, e ->
                        Track(
                            id = "$bookId/${e.name}",
                            title = AudioExtensions.titleOf(e.name),
                            bookId = bookId,
                            bookTitle = title,
                            source = SourceType.WEBDAV,
                            path = e.href,
                            index = idx,
                            size = e.size,
                            ext = AudioExtensions.extOf(e.name)
                        )
                    }
                    val coverName = CoverMatcher.pick(
                        entries.filter { !it.isDir }.map { it.name },
                        name, parents.lastOrNull().orEmpty()
                    )
                    val cover = entries.firstOrNull { it.name == coverName }?.href.orEmpty()
                    val group = groupPath.joinToString("/").ifBlank { UNGROUPED_GROUP }
                    val shortTitle = if (isRoot) "默认书单" else name
                    books.add(
                        Book(bookId, title, SourceType.WEBDAV, path, tracks.size,
                            cover = cover, group = group, shortTitle = shortTitle)
                    )
                    tracksMap[bookId] = tracks
                }
            }
        }

        walk(fileUrl(config.rootPath), "默认书单", config.rootPath, 0, emptyList(), true, emptyList())
        val rootBook = books.indexOfFirst { it.id == "webdav:__root__" }
        if (rootBook > 0) books.add(0, books.removeAt(rootBook))
        return ScanResult(books.toList(), tracksMap.toMap())
    }

    internal data class Entry(
        val href: String,
        val name: String,
        val isDir: Boolean,
        val path: String,
        val size: Long
    )

    /** 按 localName + DAV: 命名空间解析 PROPFIND；DOCTYPE 直接拒绝（防 XXE/SSRF） */
    internal fun parsePropfind(xml: String, baseUrl: String): List<Entry> {
        if (xml.isBlank() || xml.contains("<!DOCTYPE", ignoreCase = true)) return emptyList()
        val result = mutableListOf<Entry>()
        try {
            val source: CharSequence = xml
            val reader = XmlStreaming.newReader(source)
            try {
                var responseDepth: Int? = null
                var href = ""
                var isDir = false
                var size = 0L
                var capture: String? = null
                val text = StringBuilder()
                while (reader.hasNext()) {
                    when (reader.next()) {
                        EventType.DOCDECL -> return emptyList()
                        EventType.START_ELEMENT -> {
                            val local = reader.localName
                            val ns = reader.namespaceURI
                            val depth = reader.depth
                            val rd = responseDepth
                            if (rd == null) {
                                if (local == "response" && ns == "DAV:") {
                                    responseDepth = depth
                                    href = ""
                                    isDir = false
                                    size = 0L
                                    capture = null
                                    text.clear()
                                }
                            } else if (depth > rd && ns == "DAV:") {
                                // DOM getElementsByTagNameNS 语义：在 response 子树内按 localName 匹配任意层级
                                when (local) {
                                    "href", "resourcetype", "getcontentlength" -> {
                                        capture = local
                                        text.clear()
                                    }
                                    "collection" -> if (capture == "resourcetype") isDir = true
                                }
                            }
                        }
                        EventType.TEXT, EventType.CDSECT -> {
                            if (capture == "href" || capture == "getcontentlength") {
                                text.append(reader.text)
                            }
                        }
                        EventType.END_ELEMENT -> {
                            val rd = responseDepth ?: continue
                            val depth = reader.depth
                            if (reader.namespaceURI == "DAV:" && reader.localName == capture) {
                                when (capture) {
                                    "href" -> href = text.toString().trim()
                                    "getcontentlength" -> size = text.toString().trim().toLongOrNull() ?: 0L
                                }
                                capture = null
                                text.clear()
                            } else if (depth == rd && reader.localName == "response" &&
                                reader.namespaceURI == "DAV:"
                            ) {
                                responseDepth = null
                                if (href.isEmpty()) continue
                                if (href.endsWith("/")) isDir = true
                                // '+' 是文件名字符；非法 % 仅跳该条，不让一条坏 href 毁掉整批
                                val decoded = try {
                                    UrlCodec.decodeHref(href)
                                } catch (_: IllegalArgumentException) {
                                    continue
                                }
                                val name = decoded.trimEnd('/').substringAfterLast('/')
                                if (name.isEmpty()) continue
                                val fullUrl = try {
                                    UrlCodec.resolveHref(baseUrl, href)
                                } catch (_: Exception) {
                                    href
                                }
                                result.add(Entry(fullUrl, name, isDir, decoded.trimStart('/'), size))
                            }
                        }
                        EventType.ENTITY_REF -> return emptyList()
                        else -> Unit
                    }
                }
            } finally {
                reader.close()
            }
        } catch (_: Exception) {
            // 解析失败返回空，不影响其它源
        }
        return result
    }
}
