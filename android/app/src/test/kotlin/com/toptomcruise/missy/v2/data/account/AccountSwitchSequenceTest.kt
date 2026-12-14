package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.recording.RecorderState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Random

/**
 * 隨機序列屬性測試：甲登入、乙登入、改一筆、改信、送出、斷線、連線、錄一場、重開 App 任意排列。
 *
 * 不變式（每一步都驗，跟每個帳號自己的模型比，不是「不含某個 id」這種永真句）：
 * 1. 目前帳號首頁看得到的草稿，等於它自己模型裡的那幾份；開著的那份內容也是模型裡的值。
 * 2. 雲端收到的每一筆，身分都是寫那筆的人；不是它寫的 id 不會出現。
 * 3. 同一個 clientMutationId 最多生效一次（回執不重複）。
 *
 * 種子固定：同一顆種子產生同一串動作，紅燈時直接印出種子、第幾串、第幾步與整串動作。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class AccountSwitchSequenceTest : AccountSwitchTestBase() {
    private class Model {
        val drafts = mutableSetOf<String>()
        val answers = mutableMapOf<String, String>()
        val subjects = mutableMapOf<String, String>()
        val recordings = mutableSetOf<String>()
        val mutations = mutableSetOf<String>()
    }

    @After
    fun clearRecordingFlags() {
        RecorderState.capturing = false
        RecorderState.workspaceId = null
    }

    /**
     * 守門：雲端忘記收過這個 id（同一個 id 真的被套用兩次）時，計數要抓得到。
     * 這條紅就代表「同一個 id 最多生效一次」的斷言其實抓不到重複套用。
     */
    @Test
    fun 同一筆真的被雲端套用兩次時計數抓得到() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val jiaCloud = cloud("ws_jia")
        val draft = jiaCloud.reference.serverDraft()
        jia.vault.saveDraft(draft)
        val pendingId = draft.pendingList.first().pendingId

        val id = jia.repository.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "第一次")!!
        jia.mutationSender.flush()
        assertEquals("第一次套用只記一次", listOf(id), jiaCloud.applied)

        // 雲端忘記收過這個 id：清掉回執，同一個 id 用對得上的版本再送一次，真的會再套用。
        val revisionBefore = jiaCloud.reference.pendingRevision
        val mutation = jiaCloud.reference.attempts.first()
        jiaCloud.reference.receipts.clear()
        val receipt = jiaCloud.sendMutation(mutation.copy(baseRevision = revisionBefore))
        assertEquals("雲端確實再次套用了同一個 id", revisionBefore + 1, receipt.revision)

        val appliedTwice = jiaCloud.applied.groupingBy { it }.eachCount().filterValues { it > 1 }
        assertTrue(
            "同一個 id 被套用兩次時計數要抓得到（實際 applied=${jiaCloud.applied}）",
            appliedTwice.isNotEmpty(),
        )
    }

    @Test
    fun 同一顆種子產生同一串動作() {
        assertEquals(sampleOps(SEED), sampleOps(SEED))
    }

    @Test
    fun 隨機換帳號序列下每個帳號只看得到自己的資料且雲端只收到本人的請求() = runBlocking {
        var app = launchApp()
        val models = listOf("ws_jia", "ws_yi").associateWith { Model() }
        val held = mutableMapOf<String, AccountData>()
        var recordingCounter = 0

        for ((sampleIndex, ops) in sampleOps(SEED).withIndex()) {
            for ((step, op) in ops.withIndex()) {
                val where = "seed=$SEED sample=$sampleIndex step=$step ops=$ops"
                retryBusy {
                when (op) {
                    0, 1 -> {
                        val workspace = if (op == 0) "ws_jia" else "ws_yi"
                        app.signIn(workspace)
                        held[workspace] = app.currentAccount()
                        seedDraft(workspace, models.getValue(workspace), held.getValue(workspace).vault)
                    }
                    2 -> {
                        val account = app.account ?: return@retryBusy
                        val model = models.getValue(account.workspaceId)
                        val draft = ownDraft(account, model)
                        val pendingId = draft.pendingList.first().pendingId
                        val text = "第 $sampleIndex-$step 筆"
                        val id = account.repository.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, text)
                        if (id != null) {
                            model.answers[pendingId] = text
                            model.mutations += id
                        }
                    }
                    3 -> {
                        val account = app.account ?: return@retryBusy
                        val model = models.getValue(account.workspaceId)
                        val draft = ownDraft(account, model)
                        val letterId = draft.lettersList.first().letterId
                        val field = com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_SUBJECT
                        val text = "主旨 $sampleIndex-$step"
                        val id = account.repository.editLetterField(letterId, field, text)
                        if (id != null) {
                            model.subjects[letterId] = text
                            model.mutations += id
                        }
                    }
                    // 送出：模擬背景被叫醒，手上每一組的佇列都試一次（不是目前那一組會被擋下、留著）。
                    4 -> for (workspace in models.keys) {
                        val group = held[workspace] ?: continue
                        runCatching { group.mutationSender.flush() }
                    }
                    5 -> offline = true
                    6 -> offline = false
                    // 錄一場：場次記在開始錄的那一組；收尾之後就結束，不再讀「目前帳號」。
                    7 -> {
                        val account = app.account ?: return@retryBusy
                        val model = models.getValue(account.workspaceId)
                        val id = "rec_${account.workspaceId}_${recordingCounter++}"
                        account.vault.saveSession(
                            Recording_session(
                                recording_id = id,
                                workspace_id = account.workspaceId,
                                device_id = "device_test",
                                meeting_id = "",
                                brand_id = "",
                                started_at = clock.nowMs(),
                                ended_at = null,
                                duration_ms = 0,
                                segment_count = 0,
                                consent_version = 1,
                                audio_expires_at = clock.nowMs() + 86_400_000,
                                transcript_expires_at = clock.nowMs() + 86_400_000,
                                interrupted_at = null,
                            ),
                        )
                        RecorderState.capturing = true
                        RecorderState.workspaceId = account.workspaceId
                        account.vault.finishSession(
                            recordingId = id,
                            endedAt = clock.nowMs() + 1_000,
                            durationMs = 1_000,
                            segmentCount = 0,
                            interruptedAt = null,
                        )
                        RecorderState.capturing = false
                        RecorderState.workspaceId = null
                        model.recordings += id
                    }
                    8 -> {
                        val workspace = app.account?.workspaceId
                        app = launchApp()
                        app.awaitAccount(workspace)
                        held.clear()
                        app.account?.let { held[it.workspaceId] = it }
                    }
                }
                }
                retryBusy { assertInvariants(app, models, where) }
            }
        }
    }

    private suspend fun assertInvariants(app: AppContainer, models: Map<String, Model>, where: String) {
        for ((workspace, model) in models) {
            val cloud = cloud(workspace)
            val foreign = cloud.received.filter { it.token != "token_$workspace" }
            assertTrue("$workspace 的雲端收到別人的身分：$foreign（$where）", foreign.isEmpty())
            val strangers = cloud.received.map { it.clientMutationId }.filter { it !in model.mutations }
            assertTrue("$workspace 的雲端收到不是它寫的 id：$strangers（$where）", strangers.isEmpty())
            val appliedTwice = cloud.applied.groupingBy { it }.eachCount().filterValues { it > 1 }
            assertTrue("同一個 id 生效不只一次：$appliedTwice（$where）", appliedTwice.isEmpty())
        }

        val current = app.account
        if (current == null) {
            assertNull("沒有帳號時不該有組", app.account)
            return
        }
        val model = models.getValue(current.workspaceId)
        val other = models.getValue(if (current.workspaceId == "ws_jia") "ws_yi" else "ws_jia")
        val home = current.repository.home().first()
        assertEquals(
            "${current.workspaceId} 首頁的草稿跟自己的模型對不上（$where）",
            model.drafts,
            home.drafts.map { it.draftId }.toSet(),
        )
        assertTrue(
            "${current.workspaceId} 首頁出現另一個帳號的草稿（$where）",
            home.drafts.none { it.draftId in other.drafts },
        )

        val draftId = model.drafts.firstOrNull()
        if (draftId != null) {
            val ui = current.repository.draft(draftId).first()
                ?: error("${current.workspaceId} 讀不到自己的草稿 $draftId（$where）")
            for ((pendingId, text) in model.answers) {
                assertEquals("${current.workspaceId} 看到的答案跟模型不同（$where）", text, ui.localAnswers[pendingId])
            }
            for ((letterId, text) in model.subjects) {
                val letter = ui.letters.firstOrNull { it.letterId == letterId }
                    ?: error("${current.workspaceId} 讀不到自己的信 $letterId（$where）")
                assertEquals("${current.workspaceId} 看到的主旨跟模型不同（$where）", text, letter.subject)
            }
        }
        assertEquals(
            "${current.workspaceId} 的錄音場次跟模型不同（$where）",
            model.recordings,
            current.vault.allSessions().map { it.recording_id }.toSet(),
        )
    }

    /** 每個帳號自己那一份草稿（伺服器上的事實各自一份，id 也各自不同）。 */
    private fun seedDraft(workspace: String, model: Model, vault: Vault) {
        val draft = cloud(workspace).reference.serverDraft()
        if (vault.draftRow(draft.draftId) == null) vault.saveDraft(draft)
        model.drafts += draft.draftId
    }

    /** 這一組自己的草稿；還沒放進自己的資料庫就先放一份。 */
    private fun ownDraft(account: AccountData, model: Model): com.toptomcruise.missy.v2.Draft =
        cloud(account.workspaceId).reference.serverDraft().also {
            seedDraft(account.workspaceId, model, account.vault)
        }

    private companion object {
        const val SEED = 20_261_214L

        /** 9 種動作（含斷線、連線、錄一場、重開 App）；同一顆種子產生同一串。 */
        fun sampleOps(seed: Long, samples: Int = 10, steps: Int = 12): List<List<Int>> {
            val random = Random(seed)
            return List(samples) { List(steps) { random.nextInt(9) } }
        }
    }
}
