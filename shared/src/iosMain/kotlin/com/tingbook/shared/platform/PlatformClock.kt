@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.tingbook.shared.platform

import platform.Foundation.NSDate

/** iOS 平台时钟：NSDate.timeIntervalSinceReferenceDate（2001-01-01）+ 978307200s = Unix epoch；Foundation iOS 2+。 */
actual fun currentTimeMillis(): Long =
    ((NSDate().timeIntervalSinceReferenceDate + 978307200.0) * 1000.0).toLong()
