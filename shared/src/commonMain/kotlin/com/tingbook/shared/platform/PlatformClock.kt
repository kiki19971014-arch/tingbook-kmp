package com.tingbook.shared.platform

/** 平台时钟：各端提供实际实现，commonMain 只依赖该 expect 声明。 */
expect fun currentTimeMillis(): Long
