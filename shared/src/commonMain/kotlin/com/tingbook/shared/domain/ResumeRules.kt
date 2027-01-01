package com.tingbook.shared.domain

import com.tingbook.shared.model.TrackPlayState

/**
 * 平移自 PlayerController.pickResumeMs（v5.23 定稿，老大专属规则："有进度恢复、已听完重播"）。
 *
 * 优先级：
 * 1. completed == true → 0（从头重播）
 * 2. trackPositions[trackId] 是权威，且 0 是「已明确回到开头」的有效值
 * 3. UI 镜像 trackStates 仅作无按集记录时的兜底（hasUsableProgress）
 * 4. 否则 0
 */
fun pickResumeMs(
    trackId: String,
    trackPositions: Map<String, Long>,
    trackStates: Map<String, TrackPlayState>
): Long {
    val st = trackStates[trackId]
    if (st?.completed == true) return 0L
    trackPositions[trackId]?.takeIf { it >= 0L }?.let { return it }
    if (st?.hasUsableProgress == true) return st.positionMs
    return 0L
}
