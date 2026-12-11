package com.toptomcruise.missy.v2

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

/**
 * T1 只交付資料層；畫面下一段由另一位實作者依示意稿做。
 * 這裡保留一個能啟動的殼，讓 assembleDebug 與日後的 Compose 入口有地方接。
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            TextView(this).apply {
                text = getString(R.string.app_name)
                gravity = Gravity.CENTER
                textSize = 22f
            },
        )
    }
}
