package com.tingbook.shared.remote

import com.tingbook.shared.codec.CookieMerge
import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.domain.AudioExtensions
import com.tingbook.shared.domain.BookTitle
import com.tingbook.shared.domain.CoverMatcher
import com.tingbook.shared.domain.UNGROUPED_GROUP
import com.tingbook.shared.domain.naturalCompare
import com.tingbook.shared.model.Book
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.net.HttpClientFactory
import com.tingbook.shared.net.SetCookieParser
import com.tingbook.shared.platform.currentTimeMillis
import com.tingbook.shared.playback.RemoteProfile
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType

/**
 * 夸克网盘直连：用 WebView 登录后保存的 Cookie 调夸克 clouddrive 接口。
 *
 * 认证要点：
 * 1. 下载接口靠 __puus「下载签名」判定登录态，缺了按游客处理触发 code=23018（50MB 限制）；
 * 2. __puus 会在任意接口的 Set-Cookie 里滚动下发，须每次响应回写且仅在变化时回调；
 * 3. 取链前锁定 Cookie 快照，响应滚动更新后播放端必须用该快照，否则签名失配；
 * 4. 取链 UA 会写进签名，uaByFid 必须把成功 UA 原样回传。
 */
class QuarkSource(
    initialCookie: String,
    private val onCookieUpdated: ((String) -> Unit)? = null
) : RemoteSource {

    private var cookie: String = initialCookie
    val currentCookie: String get() = cookie
    override val sourceType: SourceType = SourceType.QUARK
    private val base = "https://drive-h.quark.cn"

    /** scan() 递归列目录复用同一个 HttpClient，避免每目录重建 NSURLSession + TLS 握手 */
    private var listHttpClient: HttpClient? = null

    private fun listClient(): HttpClient =
        listHttpClient ?: HttpClientFactory.create().also { listHttpClient = it }

    /** 释放列目录复用的客户端；scan() 在 finally 中调用，单次 list() 由调用方负责 */
    fun close() {
        listHttpClient?.close()
        listHttpClient = null
    }

    companion object {
        const val WEB_UA: String = RemoteProfile.WEB_UA
        const val CLIENT_UA: String = RemoteProfile.QUARK_CLIENT_UA
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/112.0.5615.165 Safari/537.36"
        val DOWNLOAD_UAS = listOf(CLIENT_UA, DESKTOP_UA, WEB_UA)
        const val BATCH = 5
        const val CODE_SIZE_LIMIT = 23018
        val FID_IN_MESSAGE = Regex("\\[([a-fA-F0-9]{32})\\]")
    }

    data class QFile(val fid: String, val name: String, val isDir: Boolean, val size: Long)

    private data class BatchResult(val urls: Map<String, String>, val ua: String, val cookie: String)

    private class LimitException(val fid: String?, val code: Int, msg: String) : Exception(msg)

    private fun headers(ua: String = WEB_UA, overrideCookie: String? = null): Map<String, String> =
        mapOf(
            "Cookie" to (overrideCookie ?: cookie),
            "Referer" to "https://pan.quark.cn/",
            "Origin" to "https://pan.quark.cn",
            "accept" to "application/json, text/plain, */*",
            "user-agent" to ua
        )

    /** 解析响应 Set-Cookie 并合并回当前 Cookie；仅变化时回调 */
    private fun absorbSetCookie(rawSetCookies: List<String>) {
        val normalized = SetCookieParser.normalize(rawSetCookies)
        val merged = CookieMerge.absorbSetCookie(cookie, normalized)
        if (merged != cookie) {
            cookie = merged
            onCookieUpdated?.invoke(cookie)
        }
    }

    /** 续签 __puus：保留 __pus 等底层登录 Cookie，只省略 __puus 调配置接口重新下发签名 */
    private suspend fun refreshSignature() {
        val without = CookieMerge.stripCookie(cookie, "__puus")
        val urls = listOf(
            "$base/1/clouddrive/config?pr=ucpro&fr=pc",
            "https://drive-pc.quark.cn/1/clouddrive/config?pr=ucpro&fr=pc",
            "$base/1/clouddrive/member?pr=ucpro&fr=pc"
        )
        val client = HttpClientFactory.create()
        try {
            for (u in urls) {
                try {
                    val response = client.request(u) {
                        method = HttpMethod.Get
                        headers(CLIENT_UA, without).forEach { (k, v) -> header(k, v) }
                    }
                    absorbSetCookie(response.headers.getAll("Set-Cookie").orEmpty())
                    if (cookie.contains("__puus")) return
                } catch (_: Exception) { /* 换下一个候选 */ }
            }
        } finally {
            client.close()
        }
    }

    override suspend fun validate(): Result<String> {
        val client = HttpClientFactory.create()
        return try {
            val t = currentTimeMillis()
            val url = "$base/1/clouddrive/file/sort?pr=ucpro&fr=pc&uc_param_str=&pdir_fid=0" +
                    "&force=0&_page=1&_size=1&_fetch_banner=0&_fetch_share=0&_fetch_total=1" +
                    "&_sort=file_name:asc&__dt=68577&__t=$t"
            val response = client.request(url) {
                method = HttpMethod.Get
                headers().forEach { (k, v) -> header(k, v) }
            }
            absorbSetCookie(response.headers.getAll("Set-Cookie").orEmpty())
            if (response.status.value == 404) {
                Result.failure(Exception("接口地址失效，请更新 App"))
            } else {
                val body = response.bodyAsText()
                if (body.isBlank()) {
                    Result.failure(Exception("服务器无响应 (HTTP ${response.status.value})"))
                } else {
                    val json = JsonOpt.parseObject(body)
                        ?: throw IllegalArgumentException("Invalid JSON response")
                    when (JsonOpt.optInt(json, "status", -1)) {
                        200 -> Result.success("夸克用户")
                        401, 403 -> Result.failure(Exception("登录已失效，请重新登录"))
                        else -> Result.failure(Exception("验证失败：${JsonOpt.optString(json, "message", "未知错误")}"))
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception("验证失败：${e.message}"))
        } finally {
            client.close()
        }
    }

    /** 列出目录全部内容（可靠分页），200/页、maxPages=100；复用实例内共享 client */
    suspend fun list(fid: String = "0"): Result<List<QFile>> {
        val client = listClient()
        return try {
            val result = mutableListOf<QFile>()
            var page = 1
            val pageSize = 200
            val maxPages = 100
            while (page <= maxPages) {
                val t = currentTimeMillis()
                val url = "$base/1/clouddrive/file/sort?pr=ucpro&fr=pc&uc_param_str=&pdir_fid=$fid" +
                        "&force=0&_page=$page&_size=$pageSize&_fetch_banner=0&_fetch_share=0&_fetch_total=1" +
                        "&_sort=file_name:asc&__dt=68577&__t=$t"
                val response = client.request(url) {
                    method = HttpMethod.Get
                    headers().forEach { (k, v) -> header(k, v) }
                }
                absorbSetCookie(response.headers.getAll("Set-Cookie").orEmpty())
                val json = JsonOpt.parseObject(response.bodyAsText())
                    ?: throw IllegalArgumentException("Invalid JSON response")
                if (JsonOpt.optInt(json, "status", -1) != 200) {
                    return Result.failure(Exception("读取失败：${JsonOpt.optString(json, "message")}"))
                }
                val data = JsonOpt.optJSONObject(json, "data")
                val arr = JsonOpt.optJSONArray(data, "list")
                if (arr == null || arr.isEmpty()) return Result.success(result)
                for (i in 0 until arr.size) {
                    val o = JsonOpt.elementAt(arr, i) ?: continue
                    val fileType = JsonOpt.optInt(o, "file_type", -1)
                    val isDir = when {
                        JsonOpt.has(o, "dir") -> JsonOpt.optBoolean(o, "dir")
                        fileType >= 0 -> fileType == 0
                        else -> false
                    }
                    result.add(
                        QFile(
                            fid = JsonOpt.optString(o, "fid"),
                            name = JsonOpt.optString(o, "file_name"),
                            isDir = isDir,
                            size = if (isDir) 0 else (JsonOpt.optString(o, "size", "0").toLongOrNull() ?: 0)
                        )
                    )
                }
                if (arr.size < pageSize) return Result.success(result)
                page++
            }
            Result.success(result)
        } catch (e: Exception) {
            Result.failure(Exception("读取目录失败：${e.message}"))
        }
    }

    /** 一次 download 请求；BatchResult 携带发请求前的 Cookie 快照 */
    private suspend fun requestBatch(batch: List<String>, ua: String): BatchResult {
        val body = """{"fids":${JsonOpt.compactJsonArray(batch)}}"""
        val requestCookie = cookie
        val client = HttpClientFactory.create()
        try {
            val response = client.request("$base/1/clouddrive/file/download?pr=ucpro&fr=pc") {
                method = HttpMethod.Post
                headers(ua).forEach { (k, v) -> header(k, v) }
                contentType(ContentType.Application.Json.withParameter("charset", "utf-8"))
                setBody(body)
            }
            absorbSetCookie(response.headers.getAll("Set-Cookie").orEmpty())
            val text = response.bodyAsText()
            val json = JsonOpt.parseObject(text) ?: JsonOpt.EMPTY_OBJECT
            val status = JsonOpt.optInt(json, "status", -1)
            val code = JsonOpt.optInt(json, "code", -1)
            val message = JsonOpt.optString(json, "message", "")
            if (status != 200) {
                val fid = FID_IN_MESSAGE.find(message)?.groupValues?.get(1)
                if (code == CODE_SIZE_LIMIT ||
                    message.contains("size limit", ignoreCase = true) ||
                    message.contains("limit[", ignoreCase = true)
                ) {
                    throw LimitException(fid, code, message)
                }
                throw Exception("接口拒绝(status=$status/code=$code)：${message.ifBlank { "无提示" }}")
            }
            val data = JsonOpt.optJSONArray(json, "data")
                ?: throw Exception("未返回直链列表：${message.ifBlank { "无提示" }}")
            val map = mutableMapOf<String, String>()
            val consumed = mutableSetOf<String>()
            val unkeyed = mutableListOf<Pair<Int, String>>()
            var orderMismatch = false
            for (i in 0 until data.size) {
                val o = JsonOpt.elementAt(data, i) ?: continue
                val url = JsonOpt.optString(o, "download_url").orEmpty()
                if (url.isBlank()) continue
                val fid = JsonOpt.optString(o, "fid").trim()
                if (fid.isNotBlank()) {
                    if (fid in batch && fid !in consumed) {
                        map[fid] = url
                        consumed.add(fid)
                        if (i >= batch.size || batch[i] != fid) orderMismatch = true
                    }
                } else {
                    unkeyed.add(i to url)
                }
            }
            if (data.size == batch.size && !orderMismatch) {
                for ((i, url) in unkeyed) {
                    val fid = batch.getOrNull(i) ?: continue
                    if (fid.isNotBlank() && fid !in consumed) {
                        map[fid] = url
                        consumed.add(fid)
                    }
                }
            }
            return BatchResult(map, ua, requestCookie)
        } finally {
            client.close()
        }
    }

    /** 依次用多种 UA 尝试一批；返回成功结果或最后一次异常（优先抛 23018） */
    private suspend fun tryUas(batch: List<String>, uas: List<String> = DOWNLOAD_UAS): BatchResult {
        var last: Exception? = null
        var limitEx: LimitException? = null
        for (ua in uas) {
            try {
                return requestBatch(batch, ua)
            } catch (e: LimitException) {
                limitEx = e
                last = e
            } catch (e: Exception) {
                last = e
            }
        }
        throw limitEx ?: last ?: Exception("无法获取播放地址")
    }

    override suspend fun downloadUrl(id: String): Result<String> =
        try {
            val r = tryUas(listOf(id))
            r.urls[id]?.let { Result.success(it) }
                ?: Result.failure(Exception("未返回直链"))
        } catch (e: LimitException) {
            Result.failure(Exception("下载签名未生效(code=${e.code})，请重新登录夸克"))
        } catch (e: Exception) {
            Result.failure(Exception("取下载链接失败：${e.message}"))
        }

    /** 批量换链：小批量 + 精确隔离 + 签名续期，uaByFid/cookieByFid 覆盖所有成功分支 */
    override suspend fun downloadUrls(ids: List<String>): Result<ResolveResult> {
        val fids = ids
        if (fids.isEmpty()) return Result.success(ResolveResult())
        return try {
            val urls = mutableMapOf<String, String>()
            val uaByFid = mutableMapOf<String, String>()
            val cookieByFid = mutableMapOf<String, String>()
            val limited = mutableSetOf<String>()
            var reason = ""
            var globalPriority = 0
            var signatureRefreshed = false

            fun absorb(r: BatchResult) {
                urls.putAll(r.urls)
                r.urls.keys.forEach { fid ->
                    uaByFid[fid] = r.ua
                    cookieByFid[fid] = r.cookie
                }
            }

            fids.chunked(BATCH).forEach batch@{ batch ->
                var batchReason = ""
                var batchPriority = 0
                fun note(msg: String?, priority: Int) {
                    val m = msg?.takeIf { it.isNotBlank() } ?: return
                    if (priority > batchPriority) {
                        batchReason = m
                        batchPriority = priority
                    }
                }
                try {
                    absorb(tryUas(batch))
                } catch (e: LimitException) {
                    if (!signatureRefreshed) {
                        signatureRefreshed = true
                        refreshSignature()
                        try {
                            absorb(tryUas(batch))
                            return@batch
                        } catch (_: Exception) { /* 继续走隔离逻辑 */ }
                    }
                    val bad = e.fid
                    if (bad != null) limited.add(bad)
                    note("夸克下载签名未生效(code=${e.code})", 3)
                    val rest = batch.filter { it != bad }
                    if (rest.isNotEmpty()) {
                        try {
                            absorb(tryUas(rest))
                        } catch (e2: Exception) {
                            if (e2 is LimitException) e2.fid?.let { limited.add(it) }
                            rest.filter { !urls.containsKey(it) }.forEach { fid ->
                                try {
                                    absorb(tryUas(listOf(fid)))
                                } catch (e3: LimitException) {
                                    limited.add(fid)
                                    note("夸克下载签名未生效(code=${e3.code})", 3)
                                } catch (e3: Exception) {
                                    note(e3.message, 2)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    note(e.message, 1)
                }
                if (batchPriority > globalPriority) {
                    reason = batchReason
                    globalPriority = batchPriority
                }
            }
            Result.success(
                ResolveResult(
                    urls.toMap(), limited.toSet(), reason,
                    uaByFid.toMap(), cookieByFid.toMap()
                )
            )
        } catch (e: Exception) {
            Result.failure(Exception("批量取播放地址失败：${e.message}"))
        }
    }

    /** 递归扫描夸克目录（maxDepth=8 / visited 去重 / bookId="quark:$fid"） */
    override suspend fun scan(root: String, rootName: String): ScanResult {
        val books = mutableListOf<Book>()
        val tracksMap = mutableMapOf<String, List<Track>>()
        val visited = HashSet<String>()
        val maxDepth = 8

        fun addBook(
            fid: String,
            folderName: String,
            parents: List<String>,
            audios: List<QFile>,
            coverFid: String,
            group: String,
            shortTitle: String
        ) {
            if (audios.isEmpty()) return
            val bookId = "quark:$fid"
            if (books.any { it.id == bookId }) return
            val title = BookTitle.build(parents, folderName)
            val sorted = audios.sortedWith { a, b -> naturalCompare(a.name, b.name) }
            val tracks = sorted.mapIndexed { idx, f ->
                Track(
                    id = "$bookId/${f.fid}",
                    title = AudioExtensions.titleOf(f.name),
                    bookId = bookId,
                    bookTitle = title,
                    source = SourceType.QUARK,
                    path = f.fid,
                    index = idx,
                    size = f.size,
                    ext = AudioExtensions.extOf(f.name)
                )
            }
            books.add(
                Book(bookId, title, SourceType.QUARK, fid, tracks.size,
                    cover = coverFid, group = group, shortTitle = shortTitle)
            )
            tracksMap[bookId] = tracks
        }

        suspend fun walk(
            fid: String,
            name: String,
            depth: Int,
            parents: List<String>,
            groupPath: List<String>
        ) {
            if (depth > maxDepth || fid in visited) return
            visited.add(fid)
            val children = list(fid).getOrDefault(emptyList())
            val audios = children.filter { !it.isDir && AudioExtensions.isCloudAudio(it.name) }
            val dirs = children.filter { it.isDir }
            val coverName = CoverMatcher.pick(
                children.filter { !it.isDir }.map { it.name },
                name, parents.lastOrNull().orEmpty()
            )
            val coverFid = children.firstOrNull { it.name == coverName }?.fid.orEmpty()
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
                walk(d.fid, d.name, depth + 1, childParents, childGroupPath)
            }
            if (audios.isNotEmpty()) {
                val title = if (depth == 0) name else BookTitle.build(parents, name)
                val group = groupPath.joinToString("/").ifBlank { UNGROUPED_GROUP }
                addBook(fid, title, emptyList(), audios, coverFid, group, name)
            }
        }

        try {
            walk(root, rootName.ifBlank { "夸克书单" }, 0, emptyList(), emptyList())
            return ScanResult(books.toList(), tracksMap.toMap())
        } finally {
            close()
        }
    }
}
