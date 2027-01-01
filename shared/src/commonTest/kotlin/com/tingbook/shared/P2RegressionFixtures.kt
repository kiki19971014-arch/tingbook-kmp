package com.tingbook.shared

import com.tingbook.shared.net.HttpClientFactory
import kotlinx.coroutines.runBlocking
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData

/** 在 JVM/Android commonTest 下以阻塞方式执行 suspend 测试用例 */
fun runTestCompatible(block: suspend () -> Unit) = runBlocking { block() }

/** 单元测试用 MockEngine 注入（仅通过 HttpClientFactory 的内部测试钩子生效） */
object P2MockSupport {
    fun install(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        HttpClientFactory.engineFactoryOverride = object : HttpClientEngineFactory<HttpClientEngineConfig> {
            override fun create(block: HttpClientEngineConfig.() -> Unit): HttpClientEngine =
                MockEngine { request -> handler(request) }
        }
    }

    fun reset() {
        HttpClientFactory.engineFactoryOverride = null
    }
}

/**
 * P2 契约回归夹具：夸克/百度响应 JSON 与 WebDAV PROPFIND XML。
 * 覆盖 d:/D:/ns0:/无前缀、DOCTYPE 攻击样本、'+' 文件名、非法 '%'。
 */
object P2RegressionFixtures {

    val QUARK_COOKIE = "_ct_st=login; __pus=pus-value; __puus=old-signature"

    val QUARK_VALIDATE_OK = """
        {"status":200,"data":{"list":[]},"message":"success"}
    """.trimIndent()

    val QUARK_LIST_OK = """
        {
          "status": 200,
          "data": {
            "list": [
              {"fid":"f01","file_name":"第2集.mp3","size":"2048","file_type":1},
              {"fid":"f02","file_name":"第10集.mp3","size":"4096","file_type":1},
              {"fid":"d01","file_name":"第一季","dir":null,"file_type":0},
              {"fid":"c01","file_name":"三体.jpg","size":"1024","file_type":1}
            ]
          }
        }
    """.trimIndent()

    val QUARK_BATCH_OK = """
        {
          "status": 200,
          "code": 0,
          "data": [
            {"fid":"a0000000000000000000000000000001","download_url":"https://dl.quark.cn/1"},
            {"fid":"a0000000000000000000000000000002","download_url":"https://dl.quark.cn/2"}
          ]
        }
    """.trimIndent()

    val QUARK_BATCH_UNKEYED = """
        {"status":200,"code":0,"data":[
          {"download_url":"https://dl.quark.cn/u1"},
          {"download_url":"https://dl.quark.cn/u2"}
        ]}
    """.trimIndent()

    val QUARK_LIMIT_23018 = """
        {"status":400,"code":23018,
         "message":"size limit exceeded [a0000000000000000000000000000002]"}
    """.trimIndent()

    val QUARK_CONFIG_SET_COOKIE = """{"status":200,"code":0}"""

    val BAIDU_VALIDATE_OK = """{"errno":0,"errmsg":"","list":[]}"""

    val BAIDU_LIST_OK = """
        {
          "errno": 0,
          "list": [
            {"fs_id":123456789,"path":"/听书/三体/第2集.mp3","server_filename":"第2集.mp3","isdir":0,"size":2048},
            {"fs_id":987654321,"path":"/听书/三体/第10集.mp3","server_filename":"第10集.mp3","isdir":0,"size":4096},
            {"fs_id":555,"path":"/听书/三体/第一季","server_filename":"第一季","isdir":1,"size":0}
          ]
        }
    """.trimIndent()

    val BAIDU_METAS_INFO = """
        {"errno":0,"info":[
          {"fs_id":987654321,"dlink":"https://d.pcs.baidu.com/10"},
          {"fs_id":123456789,"dlink":"https://d.pcs.baidu.com/2"}
        ]}
    """.trimIndent()

    val BAIDU_METAS_LIST_FALLBACK = """
        {"errno":0,"list":[{"fs_id":123456789,"dlink":"https://d.pcs.baidu.com/2"}]}
    """.trimIndent()

    val BAIDU_LOGIN_EXPIRED = """{"errno":-3,"errmsg":"需要登录"}"""

    /** 多前缀 DAV: 命名空间、'+' 文件名、collection、中文百分号编码 */
    val WEBDAV_PROPFIND_D_PREFIX = """
        <?xml version="1.0" encoding="utf-8"?>
        <d:multistatus xmlns:d="DAV:">
          <d:response>
            <d:href>/dav/%E4%B8%89%E4%BD%93/</d:href>
            <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat>
          </d:response>
          <d:response>
            <d:href>/dav/%E4%B8%89%E4%BD%93/A+%E5%89%8D%E7%BC%80.mp3</d:href>
            <d:propstat><d:prop><d:getcontentlength>1024</d:getcontentlength></d:prop></d:propstat>
          </d:response>
          <d:response>
            <d:href>/dav/%E4%B8%89%E4%BD%93/%E7%AC%AC2%E9%9B%86.mp3</d:href>
            <d:propstat><d:prop><d:getcontentlength>2048</d:getcontentlength></d:prop></d:propstat>
          </d:response>
          <d:response>
            <d:href>/dav/%E4%B8%89%E4%BD%93/%E7%AC%AC10%E9%9B%86.mp3</d:href>
            <d:propstat><d:prop><d:getcontentlength>4096</d:getcontentlength></d:prop></d:propstat>
          </d:response>
          <d:response>
            <d:href>/dav/%E4%B8%89%E4%BD%93/bad.mp3</d:href>
            <d:propstat><d:prop><d:getcontentlength>999</d:getcontentlength></d:prop></d:propstat>
          </d:response>
        </d:multistatus>
    """.trimIndent()

    val WEBDAV_PROPFIND_NS0_PREFIX = """
        <?xml version="1.0" encoding="utf-8"?>
        <ns0:multistatus xmlns:ns0="DAV:">
          <ns0:response>
            <ns0:href>/dav/%E4%B9%A6%E5%8D%95/S+1.mp3</ns0:href>
            <ns0:propstat><ns0:prop><ns0:getcontentlength>512</ns0:getcontentlength></ns0:prop></ns0:propstat>
          </ns0:response>
        </ns0:multistatus>
    """.trimIndent()

    val WEBDAV_PROPFIND_NO_PREFIX = """
        <?xml version="1.0" encoding="utf-8"?>
        <multistatus xmlns="DAV:">
          <response>
            <href>/dav/%E4%B9%A6%E5%8D%95/%E6%97%A0%E5%89%8D%E7%BC%80.mp3</href>
            <propstat><prop><getcontentlength>768</getcontentlength></prop></propstat>
          </response>
        </multistatus>
    """.trimIndent()

    /** 非法 %ZZ 紧跟在合法条目后：仅跳过坏条，不影响正常条目 */
    val WEBDAV_PROPFIND_INVALID_PERCENT = """
        <?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
          <D:response>
            <D:href>/dav/%ZZ-broken.mp3</D:href>
          </D:response>
          <D:response>
            <D:href>/dav/good.mp3</D:href>
            <D:propstat><D:prop><D:getcontentlength>128</D:getcontentlength></D:prop></D:propstat>
          </D:response>
        </D:multistatus>
    """.trimIndent()

    /** XXE / DOCTYPE 攻击样本：必须被拒绝，解析结果为空 */
    val WEBDAV_DOCTYPE_ATTACK = """
        <?xml version="1.0" encoding="utf-8"?>
        <!DOCTYPE multistatus [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
        <D:multistatus xmlns:D="DAV:">
          <D:response><D:href>/dav/&xxe;.mp3</D:href></D:response>
        </D:multistatus>
    """.trimIndent()

    /** 合成 WMA/ASF 头：ASF_HEADER(30B) + STREAM_PROPERTIES(24+78B)，WAVEFORMATEX @payload+54 */
    fun wmaHeaderBytes(tag: Int, declaredHeaderSize: Long = 512L): ByteArray {
        val asfHeader = byteArrayOf(
            0x30, 0x26, 0xB2.toByte(), 0x75, 0x8E.toByte(), 0x66, 0xCF.toByte(), 0x11,
            0xA6.toByte(), 0xD9.toByte(), 0x00, 0xAA.toByte(), 0x00, 0x62, 0xCE.toByte(), 0x6C
        )
        val streamProps = byteArrayOf(
            0x91.toByte(), 0x07, 0xDC.toByte(), 0xB7.toByte(), 0xB7.toByte(), 0xA9.toByte(), 0xCF.toByte(), 0x11,
            0x8E.toByte(), 0xE6.toByte(), 0x00, 0xC0.toByte(), 0x0C, 0x20, 0x53, 0x65
        )
        val audioMedia = byteArrayOf(
            0x40, 0x9E.toByte(), 0x69, 0xF8.toByte(), 0x4D, 0x5B, 0xCF.toByte(), 0x11,
            0xA8.toByte(), 0xFD.toByte(), 0x00, 0x80.toByte(), 0x5F, 0x5C, 0x44, 0x2B
        )
        val payloadSize = 54 + 18 + 8
        val objSize = 24L + payloadSize
        val total = maxOf(declaredHeaderSize, 30L + objSize)
        val out = ByteArray(total.toInt())
        asfHeader.copyInto(out, 0)
        writeLe64(out, 16, declaredHeaderSize)
        writeLe64(out, 24, 1) // num objects
        streamProps.copyInto(out, 30)
        writeLe64(out, 30 + 16, objSize)
        audioMedia.copyInto(out, 30 + 24)
        val wfx = 30 + 24 + 54
        writeLe16(out, wfx, tag)
        writeLe16(out, wfx + 2, 2)
        writeLe32(out, wfx + 4, 44100)
        writeLe32(out, wfx + 8, 16000)
        writeLe16(out, wfx + 12, 2048)
        writeLe16(out, wfx + 14, 16)
        return out
    }

    private fun writeLe16(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun writeLe32(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 16) and 0xFF).toByte()
        dst[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun writeLe64(dst: ByteArray, off: Int, v: Long) {
        writeLe32(dst, off, (v and 0xFFFFFFFFL).toInt())
        writeLe32(dst, off + 4, ((v ushr 32) and 0xFFFFFFFFL).toInt())
    }
}
