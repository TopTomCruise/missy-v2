package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import com.toptomcruise.missy.v2.data.upload.ProcessingWorker
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 背景的錄音處理跟著帳號走：工作帶著排它的帳號，醒來時不是目前那一組就安靜結束（不算失敗），
 * 登回來自己接著傳；已傳的段不重傳、已有的草稿不重做。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountWorkTest : AccountSwitchTestBase() {
    /** 甲錄音沒傳完就換成乙：停在原地，不用乙的身分上傳，也不算失敗。 */
    @Test
    fun 甲錄音沒傳完就換成乙停在原地不算失敗() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_1", localSegments = listOf(0))

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        assertEquals(
            "不是自己的帳號就安靜結束，不是失敗",
            ListenableWorker.Result.success(),
            processingWork(app.accounts, "ws_jia", "rec_jia_1"),
        )
        assertTrue("雲端一段都不能收到", cloud("ws_jia").uploads.isEmpty())
        assertTrue("乙的雲端也什麼都沒收到", cloud("ws_yi").uploads.isEmpty())
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, jia.vault.segment("rec_jia_1", 0)!!.state)
        assertEquals("不算失敗次數", 0L, jia.vault.segment("rec_jia_1", 0)!!.attempts)
        assertNull("乙的資料庫看不到甲的場次", yi.vault.session("rec_jia_1"))
    }

    /** 甲登回來：沒傳完的自己接著傳，已傳的段不重傳、不重複產生草稿。 */
    @Test
    fun 甲登回來沒傳完的自己接著傳已傳的段不重傳也不重複產生草稿() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_1", localSegments = listOf(1), transcribedSegments = listOf(0))
        val jiaCloud = cloud("ws_jia")
        jiaCloud.reference.fallback.uploadResponse = { call -> transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest) }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId("rec_jia_1").build()

        app.signIn("ws_yi")
        assertTrue("在乙的時候沒有排甲的工作", queuedProcessing("rec_jia_1").isEmpty())

        app.signIn("ws_jia")
        awaitQueuedProcessing("rec_jia_1")
        assertEquals(
            "排進去的工作帶著甲的帳號",
            "ws_jia",
            ProcessingScheduler.request("ws_jia", "rec_jia_1").workSpec.input.getString(ProcessingWorker.KEY_WORKSPACE_ID),
        )
        jia.resumeProcessing()
        assertEquals("切回來會再排一個：新的一次不能被還在收尾的舊工作吃掉", 2, queuedProcessing("rec_jia_1").size)

        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_jia_1"))
        assertEquals("只送還沒傳完的那一段", listOf("rec_jia_1#1"), jiaCloud.uploads.map { "${it.recordingId}#${it.index}" })
        assertEquals("草稿只產生一次", 1, jiaCloud.drafts.size)
        assertEquals("已傳好的那一段逐字稿還在", 1, jia.vault.transcriptLines("rec_jia_1").count { it.segment_index == 0L })

        // 又被排到一次（例如登入兩次）：已傳的段不重傳、草稿不重做。
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_jia_1"))
        assertEquals("已傳的段不重傳", 1, jiaCloud.uploads.size)
        assertEquals("不重複產生草稿", 1, jiaCloud.drafts.size)
    }

    /** 更新前排進來、沒帶帳號的舊工作：目前帳號看得到那一場就做，看不到就安靜結束。 */
    @Test
    fun 沒帶帳號的舊錄音工作目前帳號看得到那一場才做() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_1", localSegments = listOf(0))
        val jiaCloud = cloud("ws_jia")
        jiaCloud.reference.fallback.uploadResponse = { call -> transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest) }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId("rec_jia_1").build()

        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, null, "rec_jia_1"))
        assertEquals("看得到那一場就做，而且用本人的身分", listOf("token_ws_jia"), jiaCloud.uploads.map { it.token })

        app.signIn("ws_yi")
        assertEquals(
            "看不到那一場就安靜結束",
            ListenableWorker.Result.success(),
            processingWork(app.accounts, null, "rec_jia_1"),
        )
        assertEquals("不會多送一段", 1, jiaCloud.uploads.size)
    }

    /** 排著的那一個還沒有人做時按「重試這一段」：新排的那一次一定還會再跑。 */
    @Test
    fun 工作還沒跑完時按重試之後一定會再排一次() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_1", localSegments = listOf(0))
        jia.resumeProcessing()
        awaitQueuedProcessing("rec_jia_1")
        assertEquals("排著一個還沒跑完的", 1, queuedProcessing("rec_jia_1").size)

        // 使用者按了「重試這一段」：不能因為前一個還沒跑完就沒有人做。
        jia.repository.retrySegment("rec_jia_1", 0)
        assertEquals("按了重試之後一定還會再跑一次", 2, queuedProcessing("rec_jia_1").size)

        // 真的有人接著做：用甲的身分，段真的傳出去。
        val jiaCloud = cloud("ws_jia")
        jiaCloud.reference.fallback.uploadResponse = { call -> transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest) }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId("rec_jia_1").build()
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_jia_1"))
        assertEquals(listOf("token_ws_jia"), jiaCloud.uploads.map { it.token })
    }

    /** 甲→乙→甲 切得很快：甲回來排的那一個不能被還在收尾的舊工作吃掉。 */
    @Test
    fun 甲乙甲很快切回來沒傳完的會被再排一次() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_1", localSegments = listOf(0))
        jia.resumeProcessing()
        awaitQueuedProcessing("rec_jia_1")

        app.signIn("ws_yi")
        assertEquals("甲舊的那一個還在佇列裡（醒來會因身分不符結束）", 1, queuedProcessing("rec_jia_1").size)

        app.signIn("ws_jia")
        awaitQueuedProcessing("rec_jia_1", 2)
        assertEquals("甲回來排的那一個不能被還在收尾的舊工作吃掉", 2, queuedProcessing("rec_jia_1").size)

        // 舊工作因為身分不符結束之後，新的那一個還是會跑：段落真的傳出去。
        val jiaCloud = cloud("ws_jia")
        jiaCloud.reference.fallback.uploadResponse = { call -> transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest) }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId("rec_jia_1").build()
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_jia_1"))
        assertEquals("用甲的身分送出", listOf("token_ws_jia"), jiaCloud.uploads.map { it.token })
    }

    /** App 啟動時的重排仍用 KEEP：離線時每開一次 App 不會多疊一個。 */
    @Test
    fun App啟動時的重排不會每開一次就疊一個() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        app.currentAccount().seedRecording("rec_jia_1", localSegments = listOf(0))

        val first = launchApp()
        first.awaitAccount("ws_jia")
        awaitQueuedProcessing("rec_jia_1")
        assertEquals("啟動時排一次", 1, queuedProcessing("rec_jia_1").size)

        val second = launchApp()
        second.awaitAccount("ws_jia")
        assertEquals("再開一次不會多疊一個", 1, queuedProcessing("rec_jia_1").size)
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
