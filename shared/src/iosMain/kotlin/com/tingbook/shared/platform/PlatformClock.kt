package com.tingbook.shared.platform

import platform.Foundation.NSDate

/** iOS 平台时钟：Foundation 可用自 iOS 2.0，满足 iOS 14 底线。 */
actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
