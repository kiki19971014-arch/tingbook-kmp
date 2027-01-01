package com.tingbook.shared.model

/** WebDAV 基础认证凭据（用户名/密码按 ISO-8859-1 编码后 Base64） */
data class WebDavAuth(val username: String, val password: String)

/**
 * 配置模型：P2 仅抽象数据。
 * SettingsStore / BookCache / ListeningProgress / DownloadLinkCache / PlaybackCredentials 仍留 androidMain。
 */
data class RemoteConfig(
    val quarkCookie: String = "",
    val baiduCookie: String = "",
    val webDav: WebDavConfig = WebDavConfig()
)

/** 播放/请求凭据快照（每次请求动态读取，禁止启动快照） */
data class RemoteCredentials(
    val quarkCookie: String = "",
    val baiduCookie: String = "",
    val webDavAuth: WebDavAuth? = null
)
