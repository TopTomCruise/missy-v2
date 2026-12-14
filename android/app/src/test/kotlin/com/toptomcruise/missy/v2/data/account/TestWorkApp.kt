package com.toptomcruise.missy.v2.data.account

import android.app.Application
import androidx.work.Configuration

/**
 * 測試用的 Application：真的 WorkManager，只是不跑裡面的工作——
 * 換帳號的測試看的是「排進去的內容對不對」，不是 Worker 跑完的結果（那條路走 [com.toptomcruise.missy.v2.data.upload.processingWork]）。
 */
class TestWorkApp : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setExecutor { }
            .setTaskExecutor { }
            .build()
}
