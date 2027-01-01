package com.tingbook.shared.model

/**
 * 平移自 F:/tingbook-android/app/src/main/java/com/tingbook/app/player/TrackPlayState.kt
 * 章节卡片展示用的单集收听状态（旁路 UI 镜像）。
 */
data class TrackPlayState(
    val positionMs: Long = 0L,
    val completed: Boolean = false
) {
    /**
     * 是否"有可续听的进度"。completed=true 表示已听完，即便 positionMs 靠近片尾
     * 也不算"未听完的进度"，手动点选时应从头重播（pickResumeMs 返回 0）。
     */
    val hasUsableProgress: Boolean
        get() = !completed && positionMs > 0L
}
