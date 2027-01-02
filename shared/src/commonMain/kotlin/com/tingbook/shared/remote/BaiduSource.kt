package com.tingbook.shared.remote

import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.codec.UrlCodec
import com.tingbook.shared.domain.AudioExtensions
import com.tingbook.shared.domain.BookTitle
import com.tingbook.shared.domain.CoverMatcher
import com.tingbook.shared.domain.UNGROUPED_GROUP
import com.tingbook.shared.domain.naturalCompare
import com.tingbook.shared.model.Book
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.net.HttpClientFactory
import com.tingbook.shared.playback.RemoteProfile
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonArray

/**
 * 百度网盘直连（crack 接口 + BDUSS）。
 * 接口调用仅用 WEB_UA，播放 dlink 仅用 PAN_UA=pan.baidu.com；
 * 鉴权失败 errno=-3/110 只写 reason，不用 limitedFids 表达。
 */
class BaiduSource(
    private val cookie: String,
    @Suppress("UNUSED_PARAMETER") private val onCookieUpdated: ((String) -> Unit)? = null
) : RemoteSource {

    companion object {
        const val WEB_UA: String = RemoteProfile.WEB_UA
        const val PAN_UA: String = RemoteProfile.PAN_UA
        const val BASE = "https://pan.baidu.com"
        const val CLIENT_PARAMS = "web=5&origin=dlna"
        val LOGIN_ERRORS = setOf(-3, 110)
    }

    data class BaiduFile(
        val fsId: String,
        val path: String,
        val name: String,
        val isDir: Boolean,
        val size: Long
    )

    val currentCookie: String get() = cookie
    override val sourceType: SourceType = SourceType.BAIDU

    /** scan() 递归列目录复用同一个 HttpClient，避免每目录重建 NSURLSession + TLS 握手 */
    private var listHttpClient: HttpClient? = null

    private fun listClient(): HttpClient =
        listHttpClient ?: HttpClientFactory.create().also { listHttpClient = it }

    /** 释放列目录复用的客户端；scan() 在 finally 中调用，单次 list() 由调用方负责 */
    fun close() {
        listHttpClient?.close()
        listHttpClient = null
    }

    /** crack 接口统一请求头：五头缺一返回 errno=-9 */
    private fun headers(): Map<String, String> = mapOf(
        "Cookie" to cookie,
        "User-Agent" to WEB_UA,
        "Referer" to "https://pan.baidu.com/disk/main?channel=chunlei",
        "Origin" to "https://pan.baidu.com",
        "X-Requested-With" to "XMLHttpRequest"
    )

    private fun encode(s: String): String = UrlCodec.urlEncodeUtf8(s)

    private fun isLoginError(errno: Int): Boolean = errno in LOGIN_ERRORS

    override suspend fun validate(): Result<String> {
        val client = HttpClientFactory.create()
        return try {
            val url = "$BASE/api/list?dir=${encode("/")}&start=0&limit=1&web=web&order=name&desc=0"
            val response = client.request(url) {
                method = HttpMethod.Get
                headers().forEach { (k, v) -> header(k, v) }
            }
            val body = response.bodyAsText()
            if (body.isBlank()) {
                Result.failure(Exception("服务器无响应 (HTTP ${response.status.value})"))
            } else {
                val json = JsonOpt.parseObject(body)
                    ?: throw IllegalArgumentException("Invalid JSON response")
                val errno = JsonOpt.optInt(json, "errno", -1)
                when {
                    errno == 0 -> Result.success("百度用户")
                    isLoginError(errno) -> Result.failure(Exception("登录已失效，请重新登录百度网盘"))
                    else -> Result.failure(Exception("验证失败：${JsonOpt.optString(json, "errmsg", "未知错误")}"))
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception("验证失败：${e.message}"))
        } finally {
            client.close()
        }
    }

    suspend fun list(dirPath: String): Result<List<BaiduFile>> {
        val client = listClient()
        return try {
            val result = mutableListOf<BaiduFile>()
            var start = 0
            val limit = 200
            val maxPages = 100
            while (start < maxPages * limit) {
                val url = "$BASE/api/list?dir=${encode(dirPath)}&start=$start&limit=$limit" +
                        "&web=web&order=name&desc=0"
                val response = client.request(url) {
                method = HttpMethod.Get
                headers().forEach { (k, v) -> header(k, v) }
            }
                val json = JsonOpt.parseObject(response.bodyAsText()) ?: JsonOpt.EMPTY_OBJECT
                val errno = JsonOpt.optInt(json, "errno", -1)
                if (errno != 0) {
                    return if (isLoginError(errno)) {
                        Result.failure(Exception("登录已失效，请重新登录百度网盘"))
                    } else {
                        Result.failure(Exception("读取失败：${JsonOpt.optString(json, "errmsg", "未知错误")}"))
                    }
                }
                val arr = JsonOpt.optJSONArray(json, "list")
                if (arr == null || arr.isEmpty()) return Result.success(result)
                for (i in 0 until arr.size) {
                    val o = JsonOpt.elementAt(arr, i) ?: continue
                    val fsId = JsonOpt.optLong(o, "fs_id").toString()
                    val path = JsonOpt.optString(o, "path")
                    val name = JsonOpt.optString(o, "server_filename").ifBlank {
                        path.substringAfterLast('/')
                    }
                    val isDir = JsonOpt.optInt(o, "isdir", 0) == 1
                    val size = JsonOpt.optLong(o, "size", 0L)
                    result.add(BaiduFile(fsId, path, name, isDir, size))
                }
                if (arr.size < limit) return Result.success(result)
                start += limit
            }
            Result.success(result)
        } catch (e: Exception) {
            Result.failure(Exception("读取目录失败：${e.message}"))
        }
    }

    override suspend fun downloadUrl(id: String): Result<String> {
        val result = downloadUrls(listOf(id))
        if (result.isFailure) return Result.failure(result.exceptionOrNull() ?: Exception("换链失败"))
        val r = result.getOrThrow()
        if (r.urls.isEmpty() && r.reason.isNotBlank()) return Result.failure(Exception(r.reason))
        return r.urls[id]?.let { Result.success(it) }
            ?: Result.failure(Exception("未返回直链"))
    }

    override suspend fun downloadUrls(ids: List<String>): Result<ResolveResult> {
        if (ids.isEmpty()) return Result.success(ResolveResult())
        val fsIds = ids
        val client = HttpClientFactory.create()
        return try {
            // 已编码参数必须以完整 URL 字符串传入，禁止 URLBuilder.parameters.append 二次编码
            val url = "$BASE/api/filemetas?fsids=${encode(JsonOpt.compactJsonArray(fsIds))}" +
                    "&dlink=1&$CLIENT_PARAMS"
            val response = client.request(url) {
                method = HttpMethod.Get
                headers().forEach { (k, v) -> header(k, v) }
            }
            val body = response.bodyAsText()
            if (body.isBlank()) {
                return Result.failure(Exception("服务器无响应 (HTTP ${response.status.value})"))
            }
            val json = JsonOpt.parseObject(body) ?: JsonOpt.EMPTY_OBJECT
            val errno = JsonOpt.optInt(json, "errno", -1)
            if (errno != 0) {
                val reason = if (isLoginError(errno)) {
                    "登录已失效，请重新登录百度网盘"
                } else {
                    JsonOpt.optString(json, "errmsg", "换链失败")
                }
                return Result.success(ResolveResult(reason = reason))
            }
            // 主解析 info[]（crack 接口），list[] 兜底（官方 xpan 接口）
            val info = JsonOpt.optJSONArray(json, "info")
                ?: JsonOpt.optJSONArray(json, "list")
                ?: JsonArray(emptyList())
            val urls = mutableMapOf<String, String>()
            val consumed = mutableSetOf<String>()
            val unkeyed = mutableListOf<Pair<Int, String>>()
            var orderMismatch = false
            for (i in 0 until info.size) {
                val o = JsonOpt.elementAt(info, i) ?: continue
                val dlink = JsonOpt.optString(o, "dlink")
                if (dlink.isBlank()) continue
                val rawKey = norm(JsonOpt.optString(o, "fs_id"))
                if (rawKey.isNotBlank()) {
                    val requestKey = fsIds.firstOrNull { norm(it) == rawKey }
                    if (requestKey != null && requestKey !in consumed) {
                        urls[requestKey] = dlink
                        consumed.add(requestKey)
                        if (i >= fsIds.size || fsIds[i] != requestKey) orderMismatch = true
                    }
                } else {
                    unkeyed.add(i to dlink)
                }
            }
            if (info.size == fsIds.size && !orderMismatch) {
                for ((i, dlink) in unkeyed) {
                    val key = fsIds.getOrNull(i) ?: continue
                    if (key.isNotBlank() && key !in consumed) {
                        urls[key] = dlink
                        consumed.add(key)
                    }
                }
            }
            Result.success(ResolveResult(urls = urls.toMap()))
        } catch (e: Exception) {
            Result.failure(Exception("批量取播放地址失败：${e.message}"))
        } finally {
            client.close()
        }
    }

    private fun norm(s: String): String = s.trim().let { t ->
        if (t.isEmpty() || t == "0" || t.equals("null", true)) ""
        else t.toLongOrNull()?.toString() ?: t
    }

    override suspend fun scan(root: String, rootName: String): ScanResult {
        val books = mutableListOf<Book>()
        val tracksMap = mutableMapOf<String, List<Track>>()
        val visited = HashSet<String>()
        val maxDepth = 8

        fun addBook(
            fsId: String,
            path: String,
            folderName: String,
            parents: List<String>,
            audios: List<BaiduFile>,
            coverFsId: String,
            group: String,
            shortTitle: String
        ) {
            if (audios.isEmpty()) return
            val idToken = fsId.ifBlank { path }
            val bookId = "baidu:$idToken"
            if (books.any { it.id == bookId }) return
            val title = BookTitle.build(parents, folderName)
            val sorted = audios.sortedWith { a, b -> naturalCompare(a.name, b.name) }
            val tracks = sorted.mapIndexed { idx, f ->
                Track(
                    id = "$bookId/${f.fsId}",
                    title = AudioExtensions.titleOf(f.name),
                    bookId = bookId,
                    bookTitle = title,
                    source = SourceType.BAIDU,
                    path = f.fsId,
                    index = idx,
                    size = f.size,
                    ext = AudioExtensions.extOf(f.name)
                )
            }
            books.add(
                Book(bookId, title, SourceType.BAIDU, path, tracks.size,
                    cover = coverFsId, group = group, shortTitle = shortTitle)
            )
            tracksMap[bookId] = tracks
        }

        suspend fun walk(
            fsId: String,
            path: String,
            name: String,
            depth: Int,
            parents: List<String>,
            groupPath: List<String>
        ) {
            val visitedKey = fsId.ifBlank { path }
            if (depth > maxDepth || visitedKey in visited) return
            visited.add(visitedKey)
            val children = list(path).getOrDefault(emptyList())
            val audios = children.filter { !it.isDir && AudioExtensions.isCloudAudio(it.name) }
            val dirs = children.filter { it.isDir }
            val coverName = CoverMatcher.pick(
                children.filter { !it.isDir }.map { it.name },
                name, parents.lastOrNull().orEmpty()
            )
            val coverFsId = children.firstOrNull { it.name == coverName }?.fsId.orEmpty()
            val childParents = if (depth == 0) {
                if (BookTitle.isGenericRoot(name)) emptyList() else listOf(name)
            } else parents + name
            for (d in dirs) {
                val childGroupPath = if (depth == 0) {
                    if (BookTitle.isGenericRoot(d.name)) emptyList() else listOf(d.name)
                } else if (BookTitle.isGenericRoot(d.name)) {
                    groupPath
                } else {
                    groupPath + d.name
                }
                walk(d.fsId, d.path, d.name, depth + 1, childParents, childGroupPath)
            }
            if (audios.isNotEmpty()) {
                val title = if (depth == 0) name else BookTitle.build(parents, name)
                val group = groupPath.joinToString("/").ifBlank { UNGROUPED_GROUP }
                addBook(fsId, path, title, emptyList(), audios, coverFsId, group, name)
            }
        }

        try {
            walk("", root, rootName.ifBlank { "书单" }, 0, emptyList(), emptyList())
            return ScanResult(books.toList(), tracksMap.toMap())
        } finally {
            close()
        }
    }
}
