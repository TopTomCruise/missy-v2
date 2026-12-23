package com.toptomcruise.missy.v2.data.handoff

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.domain.CallDirection
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OTHER_WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 票 #182：本機通話標籤從 Vault 投影到 repository 的處理中、草稿卡、草稿頁與逐字稿；
 * 換手機（同步草稿且本機無場次）與原機舊場次（有場次、無標籤）由不同欄位區分。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class CallLabelProjectionTest : AccountSwitchTestBase() {
    @Test
    fun `來電交接投影到處理中卡草稿與逐字稿，換帳號看不到`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val stored = stored(account.repository.acceptCallHandoff(handoff(source = HandoffSource.PHONE_INCOMING), open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES))))
        val recordingId = stored.recordingId

        val home = runBlocking { withTimeout(10_000) { account.repository.home().first { it.processings.any { p -> p.recordingId == recordingId } } } }
        val processingCard = home.processings.single { it.recordingId == recordingId }
        assertEquals(CallDirection.INCOMING, processingCard.callLabel?.direction)
        assertNull(processingCard.callLabel?.displayName)

        val processing = runBlocking { withTimeout(10_000) { account.repository.processing(recordingId).first() } }
        assertEquals(CallDirection.INCOMING, processing.callLabel?.direction)
        assertEquals(140_000L, processing.durationMs)

        val draft = draft("draft_call", recordingId, WORKSPACE)
        account.vault.saveDraft(draft)
        val withDraft = runBlocking { withTimeout(10_000) { account.repository.home().first { it.drafts.any { d -> d.draftId == "draft_call" } } } }
        assertEquals(CallDirection.INCOMING, withDraft.drafts.single { it.draftId == "draft_call" }.callLabel?.direction)

        val draftUi = runBlocking { withTimeout(10_000) { account.repository.draft("draft_call").first() } }
        assertNotNull(draftUi)
        assertEquals(CallDirection.INCOMING, draftUi!!.callLabel?.direction)
        assertTrue("原機有這一場 recording_session，不是換手機", draftUi.localSession)
        assertEquals(CallDirection.INCOMING, runBlocking { withTimeout(10_000) { account.repository.transcript(recordingId).first() } }.callLabel?.direction)

        // 換成乙：自己的 Vault 沒有甲的標籤，首頁也看不到甲的場次與草稿。
        app.signIn(OTHER_WORKSPACE)
        val theirs = app.currentAccount()
        assertNull(theirs.vault.callLabel(recordingId))
        assertNull(runBlocking { withTimeout(10_000) { theirs.repository.draft("draft_call").first() } })
        val theirHome = runBlocking { withTimeout(10_000) { theirs.repository.home().first() } }
        assertTrue(theirHome.processings.isEmpty())
        assertTrue(theirHome.drafts.isEmpty())
    }

    @Test
    fun `去電交接投影去電，非電話來源沒有標籤`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val out = stored(account.repository.acceptCallHandoff(handoff(handoffId = "hnd_out_label", source = HandoffSource.PHONE_OUTGOING), open()))
        val line = stored(account.repository.acceptCallHandoff(handoff(handoffId = "hnd_line_label", source = HandoffSource.LINE_CALL), open()))

        val outProcessing = runBlocking { withTimeout(10_000) { account.repository.processing(out.recordingId).first() } }
        val lineProcessing = runBlocking { withTimeout(10_000) { account.repository.processing(line.recordingId).first() } }
        assertEquals(CallDirection.OUTGOING, outProcessing.callLabel?.direction)
        assertNull("LINE 通話不是電話來電／去電，不建立通話標籤", lineProcessing.callLabel)
    }

    @Test
    fun `同步草稿且本機無場次才算換手機，有場次無標籤是原機舊場次`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()

        // 換手機：草稿同步進來了，本機沒有這一場 recording_session，也沒有標籤。
        account.vault.saveDraft(draft("draft_remote", "rec_remote_only", WORKSPACE))
        val remote = runBlocking { withTimeout(10_000) { account.repository.draft("draft_remote").first() } }
        assertNotNull(remote)
        assertFalse("同步草稿且本機無場次才是遠端", remote!!.localSession)
        assertNull(remote.callLabel)

        // 原機舊場次（D3）：有本機場次、沒有標籤，仍算本機，不能誤判成換手機。
        account.vault.saveSession(session("rec_local_legacy", WORKSPACE))
        account.vault.saveDraft(draft("draft_legacy", "rec_local_legacy", WORKSPACE))
        val legacy = runBlocking { withTimeout(10_000) { account.repository.draft("draft_legacy").first() } }
        assertNotNull(legacy)
        assertTrue(legacy!!.localSession)
        assertNull(legacy.callLabel)

        // 本機有已授權且唯一的顯示名（合成資料，只測投影）：標籤帶著名稱，但不進其他場次。
        account.vault.saveSession(session("rec_named", WORKSPACE))
        account.vault.insertCallLabelIfAbsent("rec_named", "INCOMING", "林玉芬")
        account.vault.saveDraft(draft("draft_named", "rec_named", WORKSPACE))
        val named = runBlocking { withTimeout(10_000) { account.repository.draft("draft_named").first() } }
        assertEquals(CallDirection.INCOMING, named!!.callLabel?.direction)
        assertEquals("林玉芬", named.callLabel?.displayName)
        assertTrue(named.localSession)
    }

    @Test
    fun `170 已核實名字經真收件投影到處理中草稿與逐字稿，補送不覆蓋且換帳號看不到`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val step = HandoffIntake.of(VerifiedCallerNameTest.VERIFIED_PAYLOAD) as HandoffIntake.Step.Accept
        val verifiedName = VerifiedCallerName.read(VerifiedCallerNameTest.VERIFIED_PAYLOAD, step.handoff)
        assertEquals("林小雨", verifiedName)
        val stored = stored(account.repository.acceptCallHandoff(step.handoff, HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)), verifiedCallerName = verifiedName))
        val recordingId = stored.recordingId

        val home = runBlocking { withTimeout(10_000) { account.repository.home().first { it.processings.any { p -> p.recordingId == recordingId } } } }
        assertEquals("林小雨", home.processings.single { it.recordingId == recordingId }.callLabel?.displayName)

        // 補送帶不同名字也不能覆蓋第一次成功的標籤。
        val changed = VerifiedCallerNameTest.VERIFIED_PAYLOAD.replace("\"林小雨\"", "\"王小明\"")
        val changedStep = HandoffIntake.of(changed) as HandoffIntake.Step.Accept
        val resend = stored(
            account.repository.acceptCallHandoff(
                changedStep.handoff,
                HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
                verifiedCallerName = VerifiedCallerName.read(changed, changedStep.handoff),
            ),
        )
        assertTrue(resend.duplicate)
        assertEquals("林小雨", account.vault.callLabel(recordingId)?.counterpart_name)

        account.vault.saveDraft(draft("draft_verified", recordingId, WORKSPACE))
        val withDraft = runBlocking { withTimeout(10_000) { account.repository.home().first { it.drafts.any { d -> d.draftId == "draft_verified" } } } }
        assertEquals("林小雨", withDraft.drafts.single { it.draftId == "draft_verified" }.callLabel?.displayName)
        val draftUi = runBlocking { withTimeout(10_000) { account.repository.draft("draft_verified").first() } }
        assertEquals("林小雨", draftUi!!.callLabel?.displayName)
        assertEquals(CallDirection.INCOMING, draftUi.callLabel?.direction)
        assertEquals("林小雨", runBlocking { withTimeout(10_000) { account.repository.transcript(recordingId).first() } }.callLabel?.displayName)

        app.signIn(OTHER_WORKSPACE)
        val theirs = app.currentAccount()
        assertNull(theirs.vault.callLabel(recordingId))
        assertNull(runBlocking { withTimeout(10_000) { theirs.repository.draft("draft_verified").first() } })
        val theirHome = runBlocking { withTimeout(10_000) { theirs.repository.home().first() } }
        assertTrue(theirHome.processings.isEmpty() && theirHome.drafts.isEmpty())
    }

    private fun stored(result: CallHandoffResult): CallHandoffResult.Stored {
        assertTrue("預期收下：$result", result is CallHandoffResult.Stored)
        return result as CallHandoffResult.Stored
    }

    private fun draft(draftId: String, recordingId: String, workspaceId: String) = draft {
        this.workspaceId = workspaceId
        this.draftId = draftId
        this.recordingId = recordingId
        revision = 1
        state = DraftState.DRAFT_STATE_READY
        summary = summary { conclusion = "通話摘要" }
    }

    private fun session(recordingId: String, workspaceId: String) = Recording_session(
        recording_id = recordingId,
        workspace_id = workspaceId,
        device_id = "dev_test",
        meeting_id = "",
        brand_id = "",
        started_at = HandoffFixtures.OCCURRED,
        ended_at = HandoffFixtures.OCCURRED + 60_000,
        duration_ms = 60_000,
        segment_count = 1,
        consent_version = 3,
        audio_expires_at = HandoffFixtures.OCCURRED + 7L * 86_400_000,
        transcript_expires_at = HandoffFixtures.OCCURRED + 30L * 86_400_000,
        interrupted_at = null,
    )
}
