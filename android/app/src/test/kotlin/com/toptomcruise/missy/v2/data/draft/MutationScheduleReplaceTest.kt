package com.toptomcruise.missy.v2.data.draft

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 退修第 1 輪第 3 項：`MutationScheduler` 同一個名字用 `ExistingWorkPolicy.REPLACE`，
 * 另一個動作排程時會不會把**正在跑**的那一次送出取消掉（取消之後那一筆就卡在「送出中」）。
 *
 * 用官方的 WorkManager 測試工具跑真的 WorkManager、真的排程程式碼（[MutationScheduler.schedule]），
 * 不是直接取消協程。[SendingWorker] 是測試替身：真的被排起來、真的跑到一半，被取消就記下來。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class MutationScheduleReplaceTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val executor = Executors.newFixedThreadPool(2)

    @Before
    fun setUp() {
        SendingWorker.reset()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(executor)
                .setTaskExecutor(executor)
                .build(),
        )
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    @Test
    fun `排程同一個名字只有一個工作，後排的把先排的換掉`() {
        MutationScheduler.schedule(context, 60_000)
        val first = awaitOnlyScheduled()
        MutationScheduler.schedule(context, 60_000)
        val second = awaitOnlyScheduled()
        assertEquals("同一個名字只留一個工作", 1, uniqueWork().size)
        assertTrue("後排的是一個新的工作（先排的被換掉）", second != first)
    }

    @Test
    fun `正在跑的那一次會被後排的同名工作取消`() {
        val running = OneTimeWorkRequestBuilder<SendingWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.REPLACE, running)
            .result.get(10, TimeUnit.SECONDS)
        requireNotNull(WorkManagerTestInitHelper.getTestDriver(context)).setAllConstraintsMet(running.id)
        assertTrue("工作要真的跑起來", SendingWorker.started.await(10, TimeUnit.SECONDS))

        // 另一個動作排程：正式路徑是 MutationScheduler.schedule，同一個名字、同一個 REPLACE。
        MutationScheduler.schedule(context, 0)

        assertTrue("被換掉的那一次要收到取消", SendingWorker.stopped.await(10, TimeUnit.SECONDS))
        assertTrue("取消是從 coroutine 那一側看到的", SendingWorker.cancelled)
        val state = awaitState(running.id)
        // REPLACE 會取消並刪掉前一件：它一定不能留在 RUNNING。
        assertTrue("那一件工作不能留在 RUNNING（CANCELLED 或已被 REPLACE 刪掉）：$state", state == null || state == WorkInfo.State.CANCELLED)
    }

    // ------------------------------------------------------------ 測試工具

    private fun uniqueWork(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(UNIQUE_NAME).get(10, TimeUnit.SECONDS)

    /** 等排程真的落地（WorkManager 在背景執行緒做），回傳那一個工作的 id。 */
    private fun awaitOnlyScheduled(): UUID {
        repeat(1000) {
            val infos = uniqueWork()
            if (infos.size == 1) return infos.single().id
            Thread.sleep(10)
        }
        error("排程沒有落地：${uniqueWork()}")
    }

    private fun awaitState(id: UUID): WorkInfo.State? {
        repeat(1000) {
            idleMain()
            val state = WorkManager.getInstance(context).getWorkInfoById(id).get(10, TimeUnit.SECONDS)?.state
            if (state == WorkInfo.State.CANCELLED || state == WorkInfo.State.FAILED || state?.isFinished == true) return state
            Thread.sleep(10)
        }
        return WorkManager.getInstance(context).getWorkInfoById(id).get(10, TimeUnit.SECONDS)?.state
    }

    private fun idleMain() {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private companion object {
        /** 跟 `MutationScheduler` 用的同一個名字：上面的測試證明產品排程就是用這一個。 */
        const val UNIQUE_NAME = "mutation-sync"
    }
}

/** 真的跑起來、停在半路等工作被取消的替身工作。 */
class SendingWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        started.countDown()
        try {
            awaitCancellation()
        } finally {
            cancelled = true
            stopped.countDown()
        }
    }

    companion object {
        @Volatile
        var cancelled: Boolean = false

        @Volatile
        lateinit var started: CountDownLatch

        @Volatile
        lateinit var stopped: CountDownLatch

        fun reset() {
            cancelled = false
            started = CountDownLatch(1)
            stopped = CountDownLatch(1)
        }
    }
}
