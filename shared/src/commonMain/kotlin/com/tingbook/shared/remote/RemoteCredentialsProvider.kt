package com.tingbook.shared.remote

import com.tingbook.shared.model.RemoteCredentials

/** 宿主凭据动态读取接口；PlatformBridge 注册后由 RemoteProfile 每次请求实时读取 */
interface RemoteCredentialsProvider {
    fun current(): RemoteCredentials

    /** 夸克 __puus 滚动更新回调；仅当 Cookie 实际变化时才由 QuarkSource 触发 */
    fun updateQuarkCookie(cookie: String)
}
