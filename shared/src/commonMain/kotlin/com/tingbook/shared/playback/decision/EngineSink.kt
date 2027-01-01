package com.tingbook.shared.playback.decision

/**
 * 平台媒体引擎唯一对接契约：不暴露 Media3 / VLCKit / AVPlayer 等任何平台类型。
 * P5/P6 由 Android 薄适配（Media3/VLC 格式分流）与 iOS 薄适配（全量 MobileVLCKit）实现。
 */
interface EngineSink {
    fun loadPlaylist(command: PlaybackCommand.LoadPlaylist)
    fun seekTo(command: PlaybackCommand.SeekTo)
    fun replaceItems(command: PlaybackCommand.ReplaceItems)
    fun pause(reason: PlaybackCommand.PauseReason)
    fun play()
    fun setSpeed(speed: Float)
    fun setAudioFocus(enabled: Boolean)
    fun clearError()
    fun onError(message: String)
}
