package com.tingbook.shared.domain

/** 音频扩展名判定：云服务与 WebDAV 的差异仅在于是否包含 mp4 / m4v。 */
object AudioExtensions {

    val CLOUD_AUDIO_EXT: Set<String> = setOf(
        "mp3", "m4a", "m4b", "aac", "flac", "wav", "ogg", "opus", "wma", "ape", "mp4", "m4v"
    )

    val WEBDAV_AUDIO_EXT: Set<String> = setOf(
        "mp3", "m4a", "m4b", "aac", "flac", "wav", "ogg", "opus", "wma"
    )

    fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun titleOf(name: String): String = name.substringBeforeLast('.', name)

    fun isCloudAudio(name: String): Boolean = extOf(name) in CLOUD_AUDIO_EXT

    fun isWebDavAudio(name: String): Boolean = extOf(name) in WEBDAV_AUDIO_EXT
}
