package com.tingbook.shared

import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.platform.FileGateway
import com.tingbook.shared.platform.InMemoryFileGateway
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import com.tingbook.shared.storage.ProgressStore
import com.tingbook.shared.storage.SettingsKeys
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** 可记录 commit 语义与变更流的测试 KeyValueStore */
class RecordingKeyValueStore(override val name: String) : KeyValueStore {

    private val lock = Any()
    private val values = LinkedHashMap<String, Any>()
    private val changeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    /** "put:key" 或 "remove:key" → commit 参数 */
    val writes = mutableListOf<Pair<String, Boolean>>()

    override fun getString(key: String, default: String): String = synchronized(lock) {
        values[key] as? String ?: default
    }

    override fun putString(key: String, value: String, commit: Boolean) {
        synchronized(lock) {
            values[key] = value
            writes.add("put:$key" to commit)
        }
        changeFlow.tryEmit(Unit)
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = synchronized(lock) {
        values[key] as? Boolean ?: default
    }

    override fun putBoolean(key: String, value: Boolean, commit: Boolean) {
        synchronized(lock) {
            values[key] = value
            writes.add("put:$key" to commit)
        }
        changeFlow.tryEmit(Unit)
    }

    override fun getInt(key: String, default: Int): Int = synchronized(lock) {
        values[key] as? Int ?: default
    }

    override fun putInt(key: String, value: Int, commit: Boolean) {
        synchronized(lock) {
            values[key] = value
            writes.add("put:$key" to commit)
        }
        changeFlow.tryEmit(Unit)
    }

    override fun getLong(key: String, default: Long): Long = synchronized(lock) {
        values[key] as? Long ?: default
    }

    override fun putLong(key: String, value: Long, commit: Boolean) {
        synchronized(lock) {
            values[key] = value
            writes.add("put:$key" to commit)
        }
        changeFlow.tryEmit(Unit)
    }

    override fun remove(key: String, commit: Boolean) {
        synchronized(lock) {
            values.remove(key)
            writes.add("remove:$key" to commit)
        }
        changeFlow.tryEmit(Unit)
    }

    override fun contains(key: String): Boolean = synchronized(lock) { values.containsKey(key) }

    override fun allKeys(): Set<String> = synchronized(lock) { values.keys.toSet() }

    /** 对齐 DataStore.data 语义：订阅即发当前状态，其后每次写入发一帧 */
    override fun observe(): Flow<Unit> = flow {
        emit(Unit)
        emitAll(changeFlow.asSharedFlow())
    }

    fun raw(key: String): String? = synchronized(lock) { values[key] as? String }
}

/** 用于验证写入失败不影响主流程 */
class FailingFileGateway : FileGateway {
    val stored = mutableMapOf<String, String>()
    override fun exists(fileName: String): Boolean = stored.containsKey(fileName)
    override fun readText(fileName: String): String? = stored[fileName]
    override fun writeText(fileName: String, text: String): Boolean = false
    override fun delete(fileName: String): Boolean = false
}

object P3TestSupport {
    val namespaces = listOf(
        SettingsKeys.STORE_NAME,
        ProgressStore.STORE_NAME,
        BookSkipStore.STORE_NAME,
        BookSpeedStore.STORE_NAME,
        DownloadLinkCache.STORE_NAME,
        PlaybackCredentials.STORE_NAME
    )

    /** 为每个 namespace 注册干净的记录型 store 与内存网关，并复位 P2 桥接钩子 */
    fun resetBridge(): Map<String, RecordingKeyValueStore> {
        val stores = namespaces.associateWith { RecordingKeyValueStore(it) }
        stores.forEach { (name, store) -> PlatformBridge.registerKeyValueStore(name, store) }
        PlatformBridge.registerFileGateway(InMemoryFileGateway())
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials = RemoteCredentials()
            override fun updateQuarkCookie(cookie: String) = Unit
        })
        PlatformBridge.registerDiagnosticsSink { _, _ -> }
        return stores
    }
}

/** Android 原版 JSON 格式样本（只读对照，逐字保持） */
object P3RegressionFixtures {

    val BOOK_CACHE_V5 = """
        {"schema":5,"books":[
            {"id":"quark:f01","title":"三体·第一季","source":"QUARK","path":"f01","trackCount":1,
             "addedAt":1700000000000,"cover":"c01","group":"三体/第一季","shortTitle":"第一季"}
        ],"tracks":{
            "quark:f01":[
                {"id":"quark:f01/a1","title":"第1集","bookId":"quark:f01","bookTitle":"三体·第一季",
                 "source":"QUARK","path":"a1","index":0,"size":2048,"durationMs":123456,"ext":"mp3"}
            ]
        }}
    """.trimIndent().replace("\n", "").replace(" ", "")

    /** v4 老缓存：缺 group/shortTitle/durationMs/ext，source 非法 */
    val BOOK_CACHE_V4_LEGACY = """
        {"schema":4,"books":[
            {"id":"local:/a","title":"旧书","source":"UNKNOWN_ENUM","path":"/a",
             "trackCount":1,"addedAt":1600000000000,"cover":""}
        ],"tracks":{
            "local:/a":[
                {"id":"local:/a/1.mp3","title":"1","bookId":"local:/a","bookTitle":"旧书",
                 "source":"LOCAL","path":"/a/1.mp3","index":0,"size":100}
            ]
        }}
    """.trimIndent().replace("\n", "").replace(" ", "")

    const val BOOK_CACHE_CORRUPT = "{broken"
    const val BOOK_CACHE_NON_OBJECT = """{"schema":5,"books":[123],"tracks":{}}"""

    const val PROGRESS_JSON = """{"book1":{"trackId":"t1","trackIndex":3,"positionMs":45000,"updatedAt":111}}"""
    const val TRACK_POSITIONS_JSON = """{"t1":45000,"t2":0,"t3":-5,"t4":123}"""
    const val COMPLETED_TRACKS_JSON = """{"t1":true,"t2":false,"t3":true}"""

    const val BOOK_SKIP_JSON = """{"book1":{"introEnabled":false,"introSeconds":15,"outroEnabled":true,"outroSeconds":12}}"""
    const val BOOK_SPEED_JSON = """{"book1":{"speed":1.5},"book2":{},"__global__":1.25}"""

    fun downloadLinkEntry(expire: Long, ua: String? = "quark-cloud-drive/2.5.20", cookie: String? = "__puus=x"): String =
        buildString {
            append("""{"url":"https://dl.quark.cn/signed","expire":$expire""")
            if (ua != null) append(""","ua":"$ua"""")
            if (cookie != null) append(""","cookie":"$cookie"""")
            append("}")
        }
}
