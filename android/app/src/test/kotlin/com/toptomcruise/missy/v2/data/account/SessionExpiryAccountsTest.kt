package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.answerPending
import androidx.work.ListenableWorker
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.processingWork
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 登入過期（票 #40 手機那一半）：雲端回 401 只是一個記號，不是登出。
 * 這一組的資料、錄音與背景工作都留著；同一個帳號登回來就自己接著送，各只生效一次。
 *
 * 驗收只看兩邊：Repository／Vault 對外看得到的東西，以及雲端實際收到的請求。
 */
class SessionExpiryAccountsTest : AccountSwitchTestBase() {
    /** 4 秒復原窗要能用手上的固定時鐘走過去（連網動作只在窗過了才送）。 */
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock

    /** 帶登入的請求回 401：記成過期，但登入、草稿、佇列、錄音全部留在手機上。 */
    @Test
    fun 請求回401記成過期但資料與佇列都留著() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedServerDraft(jia)
        jia.seedRecording("rec_jia", localSegments = listOf(0))
        val id = jia.draftEditor.startOnlinePendingAnswer(
            draft.pendingList.first().pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "甲補的內容",
            onlineNow = true,
        )!!

        cloud("ws_jia").expiredSession = true
        advanceWindow()
        assertTrue("401 要照舊丟出來", runCatching { runBlocking { jia.flushEdits() } }.isFailure)
        // 背景工作碰到 401：安靜結束、不算失敗（回 failure 會連累排在後面的工作）。
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_jia"))

        assertTrue("記號存下來", session.expired())
        assertTrue("過期不是登出", app.auth.state.value.signedIn)
        assertEquals("ws_jia", app.auth.state.value.workspaceId)
        assertEquals("畫面照樣讀得到草稿", draft.draftId, jia.vault.draftRow(draft.draftId)?.draft_id)
        assertEquals("沒送出的修改停在等重試", 1, jia.heldForRetry(listOf(id)).size)
        assertTrue("連網動作不進資料庫", jia.vault.legacyWrites().isEmpty())
        assertEquals("段還在手機上等補傳", ProcessingCoordinator.PHASE_LOCAL, jia.vault.segment("rec_jia", 0)?.state)
        assertTrue("雲端什麼都沒套用", cloud("ws_jia").applied.isEmpty())
    }

    /** 背景工作在 App 沒開時碰到 401：記號照樣存下，下次打開就看得到。 */
    @Test
    fun 背景工作碰到401後重開App還是過期() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedServerDraft(jia)
        val id = queueAnAnswer(jia, draft)
        cloud("ws_jia").expiredSession = true
        advanceWindow()
        runCatching { jia.flushEdits() }
        assertTrue("401 才會有記號：${session.markedExpired}", session.expired())
        assertEquals("等重試的修改還在記憶體", 1, jia.heldForRetry(listOf(id)).size)

        val reopened = launchApp()

        assertTrue("重開還是過期：state=${reopened.auth.state.value}", reopened.auth.state.value.expired)
        assertTrue(reopened.auth.state.value.signedIn)
        assertEquals("ws_jia", reopened.auth.state.value.workspaceId)
    }

    /** 同一個帳號登回來：錄音段與修改都自己接著送，各只生效一次。 */
    @Test
    fun 同一個帳號登回來沒傳完的段與沒送出的修改各只送到一次() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedServerDraft(jia)
        jia.seedRecording("rec_jia", localSegments = listOf(0))
        val id = jia.draftEditor.startOnlinePendingAnswer(
            draft.pendingList.first().pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "甲補的內容",
            onlineNow = true,
        )!!
        val jiaCloud = cloud("ws_jia")
        jiaCloud.reference.fallback.draft = draft
        jiaCloud.reference.fallback.uploadResponse = { call ->
            transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest)
        }
        jiaCloud.expiredSession = true
        processWithRetry(app, "rec_jia")
        advanceWindow()
        runCatching { jia.flushEdits() }
        assertTrue(session.expired())

        // 同一個帳號登回來：自己接著送，畫面不用重開。
        jiaCloud.expiredSession = false
        val wakeBefore = wakeRequests.size
        app.signIn("ws_jia")

        assertFalse("登回來就不算過期", app.auth.state.value.expired)
        awaitWake(app, wakeBefore, SyncWake.SwitchBack)
        awaitQueuedProcessing("rec_jia")
        // 工作本體（正式路徑由 WorkManager 叫它）跑一輪：錄音段自己補傳。
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_jia"))
        assertEquals(1, jiaCloud.uploads.count { it.recordingId == "rec_jia" && it.index == 0 })
        assertTrue("登回來按重試送出去", jia.retryHeld(id))
        assertEquals(1, jiaCloud.reference.facts.size)
        assertNull("收尾後動作收掉", jia.draftEditor.onlinePendingAnswer(id))

        // 再叫一次也不會多送一次：同一個 clientMutationId，雲端只生效一次。
        jia.resumeProcessing(SyncWake.SwitchBack)
        runBlocking { jia.awaitResume() }
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_jia"))
        runBlocking { jia.flushEdits() }
        assertEquals("錄音段只送一次", 1, jiaCloud.uploads.count { it.recordingId == "rec_jia" })
        assertEquals("修改只生效一次", 1, jiaCloud.reference.facts.size)
    }

    /** 「只有目前這一個登入才記過期」：甲那一組晚回來的 401 不能把乙記成過期。 */
    @Test
    fun 換成乙之後甲晚到的401不會記在乙身上() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        seedServerDraft(app.currentAccount())

        app.signIn("ws_yi")
        assertEquals("ws_yi", app.currentAccount().workspaceId)
        // 甲的請求現在才回來：帶著甲當時的 token，乙已經登入。
        app.auth.observed("token_ws_jia", 401, null)

        assertFalse("乙沒有過期", app.auth.state.value.expired)
        assertFalse("手機上不留別人的記號", session.expired())
        assertEquals("ws_yi", app.auth.state.value.workspaceId)
    }

    /** 用另一個帳號登入：走現有的換帳號流程，原帳號的東西原封不動，登回來再接著送。 */
    @Test
    fun 換到另一個帳號再登回來原本的修改與錄音段都還在() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedServerDraft(jia)
        jia.seedRecording("rec_jia", localSegments = listOf(0))
        val id = jia.draftEditor.startOnlinePendingAnswer(
            draft.pendingList.first().pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "甲補的內容",
            onlineNow = true,
        )!!
        cloud("ws_jia").expiredSession = true
        processWithRetry(app, "rec_jia")
        advanceWindow()
        runCatching { jia.flushEdits() }
        assertTrue(session.expired())

        app.signIn("ws_yi")
        assertFalse("換了帳號就沒有過期記號", session.expired())
        assertNull("乙看不到甲的修改", app.currentAccount().draftEditor.onlinePendingAnswer(id))
        assertNull("乙看不到甲的錄音", app.currentAccount().vault.segment("rec_jia", 0))

        // 甲登回來：東西都還在，還沒送出的自己接著送。
        val jiaCloud = cloud("ws_jia")
        jiaCloud.expiredSession = false
        val wakeBefore = wakeRequests.size
        app.signIn("ws_jia")
        assertEquals("甲的修改還在等重試", 1, jia.heldForRetry(listOf(id)).size)
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, jia.vault.segment("rec_jia", 0)?.state)
        awaitWake(app, wakeBefore, SyncWake.AccountSwitched)
        assertTrue("登回來按重試送出去", jia.retryHeld(id))
        assertEquals(1, jiaCloud.reference.facts.size)
    }

    /** 雲端收到一段就回逐字稿（跟真的 STT 一樣），上傳才算完成。 */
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

    /** 一份待查回答先放進佇列（4 秒窗內不送），之後的 flush 才真的會出門。 */
    private fun queueAnAnswer(account: AccountData, draft: com.toptomcruise.missy.v2.Draft): String =
        requireNotNull(
            account.draftEditor.startOnlinePendingAnswer(
                draft.pendingList.first().pendingId,
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                "甲補的內容",
                onlineNow = true,
            ),
        )

    /**
     * 等「登回來」把這一組的工作叫醒（正式路徑是背景的，畫面不等它），並確認叫醒的原因。
     * 只看這次登入之後新排的叫醒：之前換組排的那幾個不算。
     */
    private fun awaitWake(app: AppContainer, since: Int, expected: SyncWake) {
        repeat(400) {
            val after = wakeRequests.drop(since)
            if (after.isNotEmpty()) {
                assertEquals("叫醒背景同步的原因", expected, after.first())
                runBlocking { app.account?.awaitResume() }
                return
            }
            Thread.sleep(5)
        }
        error("登回來沒有叫醒工作：${wakeRequests.drop(since)}（全部：$wakeRequests）")
    }

    /** 背景處理跑一輪；401 不該留下失敗，段要留在手機上等補傳。 */
    private fun processWithRetry(app: AppContainer, recordingId: String) {
        val outcome = runBlocking { processingWork(app.accounts, "ws_jia", recordingId) }
        assertEquals(
            "401 只是等人登回來，不是處理失敗",
            ListenableWorker.Result.success(),
            outcome,
        )
    }
}
