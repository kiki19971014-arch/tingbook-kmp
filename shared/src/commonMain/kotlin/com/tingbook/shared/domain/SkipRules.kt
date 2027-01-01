package com.tingbook.shared.domain

import com.tingbook.shared.model.SkipSettings

/**
 * 跳过片头片尾的纯计算规则（平移自 AppState.effectiveSkip + PlayerController.skipIntro/skipOutro）。
 * 播放器的实际 seek 由各端引擎执行。
 */
object SkipRules {

    /** 当前生效设置：本书专属覆盖优先，否则全局默认 */
    fun effective(default: SkipSettings, override: SkipSettings?): SkipSettings =
        override ?: default

    /** 跳过片头的目标位置（ms） */
    fun introSeekMs(settings: SkipSettings): Long? =
        if (settings.introEnabled) settings.introSeconds * 1000L else null

    /** 跳过片尾的目标位置（ms）；无有效总时长时返回 null，由调用方切下一集 */
    fun outroSeekMs(settings: SkipSettings, durationMs: Long): Long? {
        if (!settings.outroEnabled || durationMs <= 0L) return null
        return (durationMs - settings.outroSeconds * 1000L).coerceAtLeast(0L)
    }

    /** 自动跳片头：仅当启用、且当前位置小于片头秒数时触发 */
    fun shouldAutoSkipIntro(settings: SkipSettings, positionMs: Long): Boolean =
        settings.introEnabled && positionMs >= 0L && positionMs < settings.introSeconds * 1000L

    /** 自动跳片尾：仅当启用、且剩余时长不足 outroSeconds 时触发 */
    fun shouldAutoSkipOutro(settings: SkipSettings, positionMs: Long, durationMs: Long): Boolean =
        settings.outroEnabled && durationMs > 0L &&
            positionMs >= durationMs - settings.outroSeconds * 1000L
}
