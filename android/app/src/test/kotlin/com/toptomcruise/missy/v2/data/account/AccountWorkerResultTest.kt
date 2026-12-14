package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 背景工作的結果只說「這一輪做完了」或「等一下再叫我」：
 * 回 failure 會讓 WorkManager 把排在後面的工作（正是使用者剛按的重試）一起作廢，
 * 那一段就永遠沒有人傳。這裡一律用真的 WorkManager 把前後兩個工作都跑到終態。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountWorkerResultTest : AccountSwitchTestBase() {
    /** 傳到一半換成乙：這一輪安靜結束（不是失敗），甲登回來排的那一個真的把剩下的傳完。 */
    @Test
    fun 跑到一半換成乙的工作算做完了接回來的工作真的把剩下的傳完() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        startRealProcessingWorker { app.accounts }
        val jia = app.currentAccount()
        val recId = "rec_takeover"
        jia.seedRecording(recId, localSegments = listOf(0, 1))

        val jiaCloud = cloud("ws_jia")
        val seg0Started = CountDownLatch(1)
        val releaseSeg0 = CountDownLatch(1)
        jiaCloud.reference.fallback.uploadResponse = { call ->
            if (call.index == 0) {
                seg0Started.countDown()
                assertTrue("第 0 段的上傳沒有開始", releaseSeg0.await(10, TimeUnit.SECONDS))
            }
            transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest)
        }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId(recId).build()

        ProcessingScheduler.enqueue(context, "ws_jia", recId)
        val first = queuedProcessing(recId).single().id
        runWork(first)
        assertTrue("第一個工作沒有開始", seg0Started.await(10, TimeUnit.SECONDS))

        // 傳到一半使用者換成乙：下一個請求拿不到甲的 token。
        app.signIn("ws_yi")
        releaseSeg0.countDown()
        awaitWorksFinished(first)

        assertEquals("停下來的那一輪算做完了，不是失敗", WorkInfo.State.SUCCEEDED, workState(first))
        assertEquals("第 1 段留在原地，等甲回來", ProcessingCoordinator.PHASE_LOCAL, jia.vault.segment(recId, 1)!!.state)
        assertEquals("不算失敗次數", 0L, jia.vault.segment(recId, 1)!!.attempts)

        // 甲登回來：自己重排一個新的工作，真的接著傳完。
        app.signIn("ws_jia")
        val second = awaitNewProcessing(recId, first)
        testDriver.setAllConstraintsMet(second)
        awaitWorksFinished(second)

        assertEquals(WorkInfo.State.SUCCEEDED, workState(second))
        assertEquals("兩個工作都真的跑了", 2, workerRuns.get())
        assertEquals(ProcessingCoordinator.PHASE_TRANSCRIBED, jia.vault.segment(recId, 1)!!.state)
        assertNotNull("傳完之後才產生草稿", jia.vault.draftForRecording(recId))
    }

    /** 工作還在跑第 2 段時按第 1 段的重試：第 2 段失敗也不會吃掉那一次重試。 */
    @Test
    fun 工作正在跑時按的重試之後真的會再跑一次() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        startRealProcessingWorker { app.accounts }
        val jia = app.currentAccount()
        val recId = "rec_retry_takeover"
        jia.seedRecording(recId, localSegments = listOf(0, 1))
        // 第 0 段先前就失敗了：等使用者按重試。
        jia.vault.updateSegment(recId, 0, ProcessingCoordinator.PHASE_FAILED, 3, "upstream", null, false)

        val jiaCloud = cloud("ws_jia")
        val seg1Started = CountDownLatch(1)
        val releaseSeg1 = CountDownLatch(1)
        jiaCloud.reference.fallback.uploadResponse = { call ->
            if (call.index == 1) {
                seg1Started.countDown()
                assertTrue("第 1 段的上傳沒有開始", releaseSeg1.await(10, TimeUnit.SECONDS))
                throw ApiException("bad_audio", 400, "這段聽不懂")
            }
            transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest)
        }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId(recId).build()

        ProcessingScheduler.enqueue(context, "ws_jia", recId)
        val first = queuedProcessing(recId).single().id
        runWork(first)
        assertTrue("第一個工作沒有開始", seg1Started.await(10, TimeUnit.SECONDS))

        // 使用者就在這時候按了第 0 段的「重試這一段」。
        jia.repository.retrySegment(recId, 0)
        awaitQueuedProcessing(recId, 2)
        val second = queuedProcessing(recId).first { it.id != first }.id

        releaseSeg1.countDown()
        awaitWorksFinished(first)
        assertEquals("第 2 段失敗也只是這一輪做完了", WorkInfo.State.SUCCEEDED, workState(first))

        runWork(second)
        awaitWorksFinished(second)
        assertEquals("使用者按重試排進去的那一個真的跑了", WorkInfo.State.SUCCEEDED, workState(second))
        assertEquals("兩個工作都真的跑了", 2, workerRuns.get())
        assertEquals("第 2 段照舊顯示失敗", ProcessingCoordinator.PHASE_FAILED, jia.vault.segment(recId, 1)!!.state)
        assertEquals("第 1 段真的被傳好了", ProcessingCoordinator.PHASE_TRANSCRIBED, jia.vault.segment(recId, 0)!!.state)
    }

    /** 額度用完：畫面上的額度狀態跟以前一樣，只是不再擋住排在後面的工作。 */
    @Test
    fun 額度用完只記在資料庫排在後面的工作照樣跑() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        startRealProcessingWorker { app.accounts }
        val jia = app.currentAccount()
        val recId = "rec_quota"
        jia.seedRecording(recId, localSegments = listOf(0))
        jia.vault.updateSegment(recId, 0, ProcessingCoordinator.PHASE_FAILED, 3, "upstream", null, false)

        val jiaCloud = cloud("ws_jia")
        val uploadStarted = CountDownLatch(1)
        val releaseUpload = CountDownLatch(1)
        jiaCloud.reference.fallback.uploadResponse = { call ->
            uploadStarted.countDown()
            assertTrue("上傳沒有開始", releaseUpload.await(10, TimeUnit.SECONDS))
            transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest)
        }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId(recId).build()
        jiaCloud.draftFailure = ApiException("quota_exceeded", 429, "今天的額度用完了", resetsAt = "2026-01-01T00:00:00Z")

        // 第 0 段是失敗的，先把它按回待傳，排第一個工作。
        jia.repository.retrySegment(recId, 0)
        val first = queuedProcessing(recId).single().id
        runWork(first)
        assertTrue("第一個工作沒有開始", uploadStarted.await(10, TimeUnit.SECONDS))

        // 還在跑的時候再按一次重試：這一個不能被前面的工作吃掉。
        jia.repository.retrySegment(recId, 0)
        awaitQueuedProcessing(recId, 2)
        val second = queuedProcessing(recId).first { it.id != first }.id

        releaseUpload.countDown()
        awaitWorksFinished(first)
        assertEquals("額度用完也只是這一輪做完了", WorkInfo.State.SUCCEEDED, workState(first))
        assertEquals(
            "額度狀態跟以前一樣",
            ProcessingCoordinator.PHASE_QUOTA,
            runCatching { jia.vault.processing(recId)?.phase }.getOrNull(),
        )

        runWork(second)
        awaitWorksFinished(second)
        assertEquals(WorkInfo.State.SUCCEEDED, workState(second))
        assertEquals("兩個工作都真的跑了", 2, workerRuns.get())
        assertEquals(
            "第二個工作跑完，額度狀態還是額度用完",
            ProcessingCoordinator.PHASE_QUOTA,
            jia.vault.processing(recId)?.phase,
        )
    }

    /** 登入過期（還是甲）：這一輪安靜結束，重新登入後自己接著傳，不能沒有人接手。 */
    @Test
    fun 登入過期的工作安靜結束登回來自己接著傳() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        startRealProcessingWorker { app.accounts }
        val jia = app.currentAccount()
        val recId = "rec_expired"
        jia.seedRecording(recId, localSegments = listOf(0))

        val jiaCloud = cloud("ws_jia")
        jiaCloud.reference.fallback.uploadResponse = { call ->
            transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest)
        }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId(recId).build()

        // token 過期：伺服器回 401，段本身不算失敗次數。
        session.saved = SessionPair("token_expired", "ws_jia")
        ProcessingScheduler.enqueue(context, "ws_jia", recId)
        val first = queuedProcessing(recId).single().id
        runWork(first)
        awaitWorksFinished(first)

        assertEquals("登入過期也只是這一輪做完了", WorkInfo.State.SUCCEEDED, workState(first))
        assertEquals("一段都沒有送出去", 0, jiaCloud.uploads.size)
        assertEquals("不算失敗次數", 0L, jia.vault.segment(recId, 0)!!.attempts)
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, jia.vault.segment(recId, 0)!!.state)

        // 重新登入同一個帳號：resync 自己重排，接著傳。
        app.signedOut()
        app.signIn("ws_jia")
        val second = awaitNewProcessing(recId, first)
        testDriver.setAllConstraintsMet(second)
        awaitWorksFinished(second)

        assertEquals(WorkInfo.State.SUCCEEDED, workState(second))
        assertEquals(ProcessingCoordinator.PHASE_TRANSCRIBED, jia.vault.segment(recId, 0)!!.state)
        assertNotNull("傳完之後才產生草稿", jia.vault.draftForRecording(recId))
    }

    private fun transcribed(
        workspaceId: String,
        recordingId: String,
        index: Int,
        startMs: Long,
        endMs: Long,
        localDigest: String,
    ) = segmentUploadResponse {
        segment = recordingSegment {
            this.workspaceId = workspaceId
            this.recordingId = recordingId
            this.index = index
            this.startMs = startMs
            this.endMs = endMs
            this.localDigest = localDigest
            state = SegmentState.SEGMENT_STATE_TRANSCRIBED
        }
        text = "第 $index 段"
        segments.add(
            transcriptSegment {
                speakerLabel = "講者 1"
                this.startMs = startMs
                this.endMs = endMs
                this.text = "第 $index 段"
            },
        )
    }
}
