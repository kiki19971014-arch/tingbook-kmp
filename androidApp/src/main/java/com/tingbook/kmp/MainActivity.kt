package com.tingbook.kmp

import android.app.Activity
import android.os.Bundle
import com.tingbook.shared.domain.BookTitle

/** P0 占位 Activity：仅用于验证 shared 模块在 Android 端可正常链接。 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "TingBook KMP / " + BookTitle.isGenericRoot("听书")
    }
}
