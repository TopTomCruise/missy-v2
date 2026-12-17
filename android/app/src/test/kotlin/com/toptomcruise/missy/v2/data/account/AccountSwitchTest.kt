package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.state.RetryOutcome
import com.toptomcruise.missy.v2.data.answerPending
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.auth.SignInFailure
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.upload.ProcessOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 情境表（GitHub #25）每一列一條正式測試。
 * 驗收只從兩邊看：Repository 對外讀寫，以及雲端（[RecordingCloud]）實際收到的請求。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountSwitchTest : AccountSwitchTestBase() {
    /** 4 秒復原窗要能用手上的固定時鐘走過去（連網動作只在窗過了才送）。 */
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock
    /** 1. 甲有草稿，乙登入：首頁是乙的，甲的什麼都讀不到。 */
    @Test
    fun 甲有草稿乙登入後只看得到乙的資料() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = cloud("ws_jia").reference.serverDraft()
        seed(jia, draft)

        // 甲自己看得到：首頁一張草稿，逐字稿、記住的詞、設定都在。
        assertEquals(listOf(draft.draftId), jia.repository.home().first().drafts.map { it.draftId })
        assertTrue(jia.vault.transcriptLines(draft.recordingId).isNotEmpty())
        assertTrue(jia.vault.rememberedTerms().isNotEmpty())

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        assertEquals("ws_yi", yi.workspaceId)

        val home = yi.repository.home().first()
        assertEquals("乙的首頁不能出現甲的草稿", emptyList<String>(), home.drafts.map { it.draftId })
        assertTrue(home.snoozedDrafts.isEmpty())
        assertTrue(home.handledToday.isEmpty())
        assertTrue(home.handledEarlier.isEmpty())
        assertNull("甲的草稿不能讀得到", yi.vault.draftRow(draft.draftId))
        assertNull("甲的信稿不能讀得到", yi.vault.letter(draft.lettersList.first().letterId))
        assertNull("甲的待辦不能讀得到", yi.vault.todo(draft.todosList.first().todoId))
        assertTrue("甲的逐字稿不能讀得到", yi.vault.transcriptLines(draft.recordingId).isEmpty())
        assertTrue("甲記住的用詞不能讀得到", yi.vault.rememberedTerms().isEmpty())
        assertNull("甲的設定不能讀得到", yi.vault.setting(KEY_FROM_JIA))
    }

    /** 3. 甲離線改了三樣，乙登入並連線：一樣都不送；甲登回來後自己接著送，各只生效一次。 */
    @Test
    fun 甲離線改了三樣乙登入連線後一樣都不送甲回來自己接著送各只生效一次() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedDraft(jia)
        offline = true
        val ids = editThreeThings(jia, draft.pendingList.first().pendingId, draft.todosList.first().todoId, draft.lettersList.first().letterId)
        advanceWindow()
        jia.flushEdits()

        // 甲離線：三筆都停在等重試（只在記憶體），雲端什麼都沒收到，資料庫沒有佇列列。
        assertEquals(3, jia.heldForRetry(ids).size)
        assertTrue(cloud("ws_jia").received.isEmpty())
        assertTrue("連網動作不進資料庫", jia.vault.legacyWrites().isEmpty())

        // 乙登入並連線：乙沒有甲的動作，甲那一組被背景叫醒也只能拿到「不是自己」。
        offline = false
        app.signIn("ws_yi")
        val yi = app.currentAccount()
        assertEquals(0, yi.heldForRetry(ids).size)
        assertEquals(0, runBlocking { yi.legacyDrain.drain() }.sent)
        runCatching { runBlocking { jia.flushEdits() } }
        assertTrue("甲的三筆不能用乙的身分送出", cloud("ws_jia").received.isEmpty())
        assertTrue("甲的動作要留著等重試", jia.heldForRetry(ids).size == 3)

        // 甲登回來：使用者按重試接著送，各只生效一次。
        app.signIn("ws_jia")
        val back = app.currentAccount()
        assertEquals(3, back.heldForRetry(ids).size)
        ids.forEach { id ->
            assertTrue("重試要送得出去：$id", back.retryHeld(id))
        }
        assertEquals(ids.toSet(), cloud("ws_jia").received.map { it.clientMutationId }.toSet())
        assertOnlyOwnIdentity(back)
        assertEquals(1, cloud("ws_jia").reference.facts.size)
        // 再按一次：沒有東西可送，雲端事實不變（同一個 id 只生效一次）。
        assertEquals(0, back.heldForRetry(ids).size)
        ids.forEach { id ->
            assertTrue("收掉之後不能再重試：$id", !back.retryHeld(id))
        }
        assertEquals(1, cloud("ws_jia").reference.facts.size)
    }

    /** 4. 甲的請求已送出、回應還沒回來，這時換成乙：回應只寫進甲的資料。 */
    @Test
    fun 甲的回應在換成乙之後才回來只寫進甲的資料() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedDraft(jia)
        val pendingId = draft.pendingList.first().pendingId
        val id = jia.draftEditor.startOnlinePendingAnswer(
            pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "甲補的內容",
            onlineNow = true,
        )!!
        val jiaCloud = cloud("ws_jia")
        // 伺服器套用後把回應弄丟：手機沒拿到回執，這一筆停在等重試。
        jiaCloud.reference.loseNextResponse = true
        jiaCloud.gate = CompletableDeferred()
        advanceWindow()
        val inFlight = launch(Dispatchers.IO) { jia.flushEdits() }
        jiaCloud.awaitReceived(id)

        // 已送出、還沒回來：這時換成乙，回應才會到。
        app.signIn("ws_yi")
        val yi = app.currentAccount()
        jiaCloud.gate?.complete(Unit)
        inFlight.join()

        assertEquals(1, jiaCloud.reference.facts.size)
        assertNull("甲那一筆不能出現在乙的記憶體", yi.draftEditor.onlinePendingAnswer(id))
        assertNull("甲那一筆不能出現在乙的資料", yi.vault.pendingRow(pendingId))
        assertTrue("乙的資料庫沒有佇列列", yi.vault.legacyWrites().isEmpty())
        assertNull(yi.vault.draftRow(draft.draftId))

        // 甲登回來：同一筆重試收尾，雲端只生效一次。
        app.signIn("ws_jia")
        assertTrue(jia.retryHeld(id))
        assertEquals(1, jiaCloud.reference.facts.size)
        assertEquals(1, jiaCloud.reference.receipts.size)
        assertNull("收尾後動作收掉", jia.draftEditor.onlinePendingAnswer(id))
    }

    /** 5. 甲的背景工作在乙登入時被叫醒：找不到那筆就安靜結束，不送、不閃退。 */
    @Test
    fun 甲的背景工作在乙登入時被叫醒就安靜結束() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedDraft(jia)
        offline = true
        val ids = editThreeThings(jia, draft.pendingList.first().pendingId, draft.todosList.first().todoId, draft.lettersList.first().letterId)
        advanceWindow()
        jia.flushEdits()
        offline = false

        app.signIn("ws_yi")
        // 背景醒來看到的是乙那一組：找不到甲的場次與動作，安靜結束。
        val woke = app.currentAccount()
        assertEquals("ws_yi", woke.workspaceId)
        assertEquals(0, woke.vault.legacyWrites().size)
        assertEquals(ProcessOutcome.NothingToDo, woke.processing.process(draft.recordingId))
        assertEquals(0, runBlocking { woke.legacyDrain.drain() }.sent)
        assertTrue(cloud("ws_jia").received.isEmpty())
        assertEquals(3, jia.heldForRetry(ids).size)
    }

    /** 7. 換到一半 App 被關掉：重開後是完整的甲或完整的乙，不會是甲的資料配乙的身分。 */
    @Test
    fun 換帳號途中被關掉重開後只會是完整的一個帳號() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedDraft(jia)

        // 換到一半被殺：session 已經寫成乙，這次啟動還沒換組就被關掉。
        session.saved = SessionPair("token_ws_yi", "ws_yi")
        val restartedAsYi = launchApp()
        restartedAsYi.awaitAccount("ws_yi")
        val yi = restartedAsYi.currentAccount()
        assertTrue("重開後是完整的乙，不是甲配乙的身分", yi.repository.home().first().drafts.isEmpty())
        assertNull(yi.vault.draftRow(draft.draftId))

        // 再重開一次，session 還是乙：仍然是完整的乙。
        val restartedAgain = launchApp()
        restartedAgain.awaitAccount("ws_yi")
        assertTrue(restartedAgain.currentAccount().repository.home().first().drafts.isEmpty())

        // 甲的資料沒有被搬走或弄丟：換回甲就回來。
        session.saved = SessionPair("token_ws_jia", "ws_jia")
        val restartedAsJia = launchApp()
        restartedAsJia.awaitAccount("ws_jia")
        assertEquals(listOf(draft.draftId), restartedAsJia.currentAccount().repository.home().first().drafts.map { it.draftId })
    }

    /** 8. 從現有版本更新，只有一個帳號：資料都在，不閃退。 */
    @Test
    fun 從現有版本更新後資料都還在() = runBlocking {
        createLegacyDatabase("ws_jia")
        session.saved = SessionPair("token_ws_jia", "ws_jia")
        val app = launchApp()
        val jia = app.currentAccount()
        assertEquals(listOf(LEGACY_DRAFT), jia.repository.home().first().drafts.map { it.draftId })
        assertEquals(LEGACY_DRAFT, jia.repository.latestDraftId())
    }

    /** 9. 更新時是登出狀態，之後由另一個帳號先登入：舊資料不會歸給他。 */
    @Test
    fun 更新時登出之後由另一個帳號先登入不會拿到舊資料() = runBlocking {
        createLegacyDatabase("ws_jia")
        val app = launchApp()
        assertNull("沒登入就沒有帳號那一組", app.account)

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        assertTrue("舊資料不會歸給先登入的另一個帳號", yi.repository.home().first().drafts.isEmpty())
        assertNull(yi.vault.draftRow(LEGACY_DRAFT))

        app.signIn("ws_jia")
        val jia = app.currentAccount()
        assertEquals("舊資料在甲自己的帳號下", listOf(LEGACY_DRAFT), jia.repository.home().first().drafts.map { it.draftId })
    }

    /** 10. 甲 → 乙 → 甲：甲的資料與換走前一樣。 */
    @Test
    fun 甲換到乙再換回甲資料與換走前一樣() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = seedDraft(jia)
        val ids = editThreeThings(jia, draft.pendingList.first().pendingId, draft.todosList.first().todoId, draft.lettersList.first().letterId)
        val before = jia.repository.home().first()

        app.signIn("ws_yi")
        assertTrue(app.currentAccount().repository.home().first().drafts.isEmpty())
        app.signIn("ws_jia")

        val back = app.currentAccount()
        val after = back.repository.home().first()
        assertEquals(before.drafts.map { it.draftId }, after.drafts.map { it.draftId })
        assertEquals(before.handledToday.map { it.draftId }, after.handledToday.map { it.draftId })
        assertEquals(ids.toSet(), back.heldEdits(ids))
    }

    /** 錄音中不能換成另一個帳號：停在原帳號，同一個帳號重新登入不受限。 */
    @Test
    fun 錄音中不能換成另一個帳號() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        RecorderState.capturing = true
        try {
            assertEquals(SignInFailure.RecordingActive, app.auth.signInWithGoogle { "sign:ws_yi" })
            assertEquals("要停在原帳號", "ws_jia", app.account?.workspaceId)
            assertEquals("session 也不能換", "ws_jia", session.session()?.workspaceId)

            // 同一個帳號重新登入不受限。
            assertNull(app.auth.signInWithGoogle { "sign:ws_jia" })
            assertEquals("ws_jia", app.account?.workspaceId)
        } finally {
            RecorderState.capturing = false
        }
    }

    /**
     * 舊檔裡沒有任何錄音紀錄時，主人也只能判一次：登出更新後乙先登入並建立自己的資料，
     * 重開 App 之後乙不能拿到甲的舊檔，也不能把自己原本那份弄丟。
     */
    @Test
    fun 登出更新且舊庫沒有錄音紀錄時乙重開不會搶走舊庫也不會丟掉自己的資料() = runBlocking {
        val legacyVault = Vault(database("missy.db"), clock)
        legacyVault.saveDraft(
            com.toptomcruise.missy.v2.Draft.newBuilder()
                .setWorkspaceId("ws_jia")
                .setDraftId(LEGACY_DRAFT)
                .setRecordingId("rec_missing")
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "甲的舊草稿（舊檔裡沒有錄音紀錄）" })
                .build(),
        )
        legacyVault.rememberTerm("甲舊詞", "甲新詞")

        val firstLaunch = launchApp()
        assertNull("更新後第一次開是登出狀態", firstLaunch.account)

        firstLaunch.signIn("ws_yi")
        val yiFirst = firstLaunch.currentAccount()
        assertNull("乙不該看到舊檔的草稿", yiFirst.vault.draftRow(LEGACY_DRAFT))
        yiFirst.vault.saveDraft(
            com.toptomcruise.missy.v2.Draft.newBuilder()
                .setWorkspaceId("ws_yi")
                .setDraftId("draft_yi_own")
                .setRecordingId("rec_yi_1")
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "乙自己的草稿" })
                .build(),
        )

        val restarted = launchApp()
        restarted.awaitAccount("ws_yi")
        val yiAfterRestart = restarted.currentAccount()
        assertNull("重開後乙不能拿到甲的舊檔", yiAfterRestart.vault.draftRow(LEGACY_DRAFT))
        assertTrue("乙自己的資料要還在", yiAfterRestart.vault.draftRow("draft_yi_own") != null)
        assertTrue("乙不該讀到甲舊檔記住的詞", yiAfterRestart.vault.rememberedTerms().isEmpty())
    }

    /** 錄音中連登出都不行：session 與那一組都留在甲，同樣的提示。 */
    @Test
    fun 錄音中不能登出也不能換成另一個帳號() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        RecorderState.capturing = true
        RecorderState.workspaceId = "ws_jia"
        try {
            assertEquals(SignInFailure.RecordingActive, app.auth.signOut())
            assertEquals("登出被擋下，還在甲", "ws_jia", app.account?.workspaceId)
            assertEquals("session 也不能被清掉", "ws_jia", session.session()?.workspaceId)

            assertEquals(SignInFailure.RecordingActive, app.auth.signInWithGoogle { "sign:ws_yi" })
            assertEquals("要停在原帳號", "ws_jia", app.account?.workspaceId)
        } finally {
            RecorderState.capturing = false
            RecorderState.workspaceId = null
        }
    }

    /** 甲的錄音錯誤帶著帳號：換成乙之後，乙的畫面不會出現甲留下的那一則。 */
    @Test
    fun 甲的錄音錯誤不會跟著換到乙() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        com.toptomcruise.missy.v2.data.recording.RecordingRuntime.fail("ws_jia", "麥克風打不開")
        assertEquals("甲自己要看得到", "麥克風打不開", jia.repository.recordingError.value)

        app.signIn("ws_yi")
        assertNull("乙不該看到甲留下的錄音錯誤", app.currentAccount().repository.recordingError.value)

        app.signIn("ws_jia")
        assertEquals("甲回來還看得到自己的那一則", "麥克風打不開", app.currentAccount().repository.recordingError.value)
    }

    /** 甲的一場錄音＋草稿：走真的 Repository 與 Vault，雲端是 [ReferenceCloud]。 */
    private fun seedDraft(account: AccountData): com.toptomcruise.missy.v2.Draft {
        val draft = cloud(account.workspaceId).reference.serverDraft()
        seed(account, draft)
        return draft
    }

    /** 舊版那一個 missy.db：裡面有一場甲的錄音與一份草稿。 */
    private fun createLegacyDatabase(workspaceId: String) {
        val vault = Vault(database("missy.db"), clock)
        vault.saveSession(legacySession(workspaceId))
        vault.saveDraft(
            com.toptomcruise.missy.v2.Draft.newBuilder()
                .setWorkspaceId(workspaceId)
                .setDraftId(LEGACY_DRAFT)
                .setRecordingId(LEGACY_RECORDING)
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "更新前就有的結論" })
                .build(),
        )
    }

    private fun legacySession(workspaceId: String) = Recording_session(
        recording_id = LEGACY_RECORDING,
        workspace_id = workspaceId,
        device_id = "device_test",
        meeting_id = "",
        brand_id = "",
        started_at = clock.nowMs() - 60_000,
        ended_at = clock.nowMs(),
        duration_ms = 60_000,
        segment_count = 1,
        consent_version = 3,
        audio_expires_at = clock.nowMs() + 7L * 24 * 60 * 60_000,
        transcript_expires_at = clock.nowMs() + 30L * 24 * 60 * 60_000,
        interrupted_at = null,
    )

    private fun seed(jia: AccountData, draft: com.toptomcruise.missy.v2.Draft) {
        val recordingId = draft.recordingId
        jia.vault.saveSession(legacySession(jia.workspaceId).copy(recording_id = recordingId))
        jia.vault.appendTranscriptLine(
            recordingId = recordingId,
            ordinal = 0,
            segmentIndex = 0,
            speakerLabel = "講者 1",
            startMs = 0,
            endMs = 5_000,
            text = "甲這一場的逐字稿",
        )
        jia.vault.saveDraft(draft)
        jia.vault.rememberTerm("欄位", "POS 欄位")
        jia.vault.putSetting(KEY_FROM_JIA, "甲的值")
    }

    private companion object {
        const val KEY_FROM_JIA = "jia_only_setting"
        const val LEGACY_DRAFT = "draft_legacy"
        const val LEGACY_RECORDING = "rec_legacy"
    }
}
