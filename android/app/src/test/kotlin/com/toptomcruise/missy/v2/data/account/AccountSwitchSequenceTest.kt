package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.editLetterField
import com.toptomcruise.missy.v2.data.answerPending
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.processingWork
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
@Config(sdk = [35], application = TestWorkApp::class)
class AccountSwitchSequenceTest : AccountSwitchTestBase() {
    /** 4 秒復原窗要能用手上的固定時鐘走過去（連網動作只在窗過了才送）。 */
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock
    private class Model {
        val drafts = mutableSetOf<String>()
        val answers = mutableMapOf<String, String>()
        val subjects = mutableMapOf<String, String>()

        /**
         * 這封信在雲端那一版與這個帳號自己打過的主旨（每封信只有這個帳號碰得到）。
         * 認的是「值屬於誰」：別的帳號、別封信、空白都會落在這份集合之外。
         * 不隨重開清掉：資料庫那一列是「雲端已確認的版本」，一定是其中一個。
         */
        val subjectSeen = mutableMapOf<String, MutableSet<String>>()
        val recordings = mutableSetOf<String>()
        val mutations = mutableSetOf<String>()

        /** 真正放待查／信稿的那一份（另一份只放一件排得進提醒的待辦）。 */
        var mainDraft: String? = null

        /** 這個帳號的待辦：通知列上出現的待辦一定要在這一份裡。 */
        val todos = mutableSetOf<String>()

        /** 還沒傳上去的段落：場次 → 段號。 */
        val pending = mutableMapOf<String, MutableSet<Int>>()

        /** 雲端真的收過的段落：「場次#段號」，每一段只能一次。 */
        val uploaded = mutableSetOf<String>()

        /** 這支手機上，這個帳號排著一個未來的提醒（兩天後到期的那件）。 */
        var futureReminder = false

        /** 這一串動作裡真的看過一則通知（不然「通知只能是目前帳號的」等於沒驗）。 */
        var notificationSeen = false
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
        advanceWindow()
        jia.flushEdits()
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
        // 這串裡真的有「帶著通知重開 App」的一次，下面那條斷言才不是空的。
        var restartsWithNotifications = 0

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
                            model.subjectSeen.getOrPut(letterId) { mutableSetOf() } += text
                            model.mutations += id
                        }
                    }
                    // 送出：模擬背景被叫醒，手上每一組的連網動作都送一輪（不是目前那一組會被擋下、留著）。
                    4 -> for (workspace in models.keys) {
                        val group = held[workspace] ?: continue
                        advanceWindow()
                        runCatching { runBlocking { group.flushEdits() } }
                    }
                    5 -> offline = true
                    // 連線回來：斷線時失敗的動作由使用者按重試（連網動作沒有自動重送）。
                    6 -> {
                        offline = false
                        for (workspace in models.keys) {
                            val group = held[workspace] ?: continue
                            val model = models.getValue(workspace)
                            for (mutationId in model.mutations) {
                                runCatching { runBlocking { group.retryHeld(mutationId) } }
                            }
                        }
                    }
                    // 錄一場：場次記在開始錄的那一組；收尾之後就結束，不再讀「目前帳號」。
                    7 -> {
                        val account = app.account ?: return@retryBusy
                        val model = models.getValue(account.workspaceId)
                        val id = "rec_${account.workspaceId}_${recordingCounter++}"
                        val dir = java.io.File(databaseDir, "recordings/$id").apply { mkdirs() }
                        val audio = java.io.File(dir, "00000.wav").apply { writeBytes(ByteArray(16)) }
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
                        // 還沒傳完的一段：換帳號要停在原地，登回來才自己接著傳。
                        account.vault.saveSegment(
                            Recording_segment(
                                recording_id = id,
                                idx = 0,
                                start_ms = 0,
                                end_ms = 60_000,
                                file_path = audio.absolutePath,
                                local_digest = "sha256:$id",
                                state = ProcessingCoordinator.PHASE_LOCAL,
                                attempts = 0,
                                failure = null,
                                transcribed_at = null,
                                audio_removed = 0,
                            ),
                        )
                        model.recordings += id
                        model.pending[id] = mutableSetOf(0)
                    }
                    9 -> {
                        // 登出：手機上的通知與鬧鐘都該收乾淨。
                        app.signedOut()
                    }
                    10 -> {
                        // 背景工作醒來（工作帶著開錄時的那個帳號）：不是目前那一組就安靜結束。
                        val account = app.account ?: return@retryBusy
                        val model = models.getValue(account.workspaceId)
                        val recordingId = model.recordings.firstOrNull() ?: return@retryBusy
                        val reference = cloud(account.workspaceId).reference
                        reference.fallback.draft = reference.serverDraft()
                        try {
                            processingWork(app.accounts, account.workspaceId, recordingId)
                        } finally {
                            reference.fallback.draft = null
                        }
                        // 連線時上傳一定成功（回應是轉好的）；斷線時什麼都沒送出去，段落留在原地。
                        if (!offline) {
                            val sent = model.pending[recordingId].orEmpty().toSet()
                            model.pending[recordingId] = mutableSetOf()
                            model.uploaded += sent.map { "$recordingId#$it" }
                        }
                        // 雲端整理回來的新草稿會整份換掉卡片：舊的答案與主旨跟著清掉，不比舊值。
                        model.answers.clear()
                        model.subjects.clear()
                    }
                    8 -> {
                        val workspace = app.account?.workspaceId
                        // 同一個帳號重開（系統在背景把 App 關掉再叫起來）：還在的通知一則都不能被收掉。
                        val before = posted().flatMap { it.notificationOwners() }.toSet()
                        app = launchApp()
                        app.awaitAccount(workspace)
                        assertEquals(
                            "同一個帳號重開，通知跟重開前一樣（$where）",
                            before,
                            posted().flatMap { it.notificationOwners() }.toSet(),
                        )
                        if (before.isNotEmpty()) restartsWithNotifications++
                        // 連網動作只在記憶體：程序被關掉，所有帳號未送出的修改都沒了，模型回到雲端那一版。
                        models.values.forEach {
                            it.answers.clear()
                            it.subjects.clear()
                        }
                        held.clear()
                        app.account?.let { held[it.workspaceId] = it }
                    }
                }
                }
                retryBusy {
                    // 正式路徑是待辦寫入與 App 啟動時自己重算；這裡同步跑一次，斷言才不會跟背景執行緒賽跑。
                    app.account?.rescheduleNow()
                    assertInvariants(app, models, where)
                }
            }
        }

        // 守門：這一串裡真的出現過通知與上傳，上面的斷言才不是空的。
        assertTrue("這串動作裡要有真的通知", models.values.any { it.notificationSeen })
        assertTrue("這串動作裡要有一次帶著通知重開 App", restartsWithNotifications > 0)
        assertTrue("這串動作裡要有真的上傳", models.values.any { it.uploaded.isNotEmpty() })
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

            // 雲端收到的每一段錄音都是本人的身分，而且每一段只收一次。
            val foreignUploads = cloud.uploads.filter { it.token != "token_$workspace" }
            assertTrue("$workspace 的雲端收到別人身分的錄音：$foreignUploads（$where）", foreignUploads.isEmpty())
            val strangerUploads = cloud.uploads.filter { it.recordingId !in model.recordings }
            assertTrue("$workspace 的雲端收到不是它的場次：$strangerUploads（$where）", strangerUploads.isEmpty())
            assertEquals(
                "$workspace 收到的段落跟模型對不上（$where）",
                model.uploaded,
                cloud.uploads.map { "${it.recordingId}#${it.index}" }.toSet(),
            )
            val uploadedTwice = cloud.uploads.groupingBy { "${it.recordingId}#${it.index}" }.eachCount().filterValues { it > 1 }
            assertTrue("同一段錄音送了兩次：$uploadedTwice（$where）", uploadedTwice.isEmpty())
        }

        val current = app.account
        val shown = posted().flatMap { it.notificationOwners() }
        val scheduled = alarms()
        if (current == null) {
            assertTrue("沒有帳號時通知列要是空的：$shown（$where）", shown.isEmpty())
            assertTrue("沒有帳號時不能有鬧鐘（$where）", scheduled.isEmpty())
            return
        }

        val model = models.getValue(current.workspaceId)
        val other = models.getValue(if (current.workspaceId == "ws_jia") "ws_yi" else "ws_jia")
        if (shown.isNotEmpty()) model.notificationSeen = true
        // 手機上的通知只能是目前帳號自己的；鬧鐘也只有它的那一個。
        val foreignNotifications = shown.filter { it !in model.drafts && it !in model.todos }
        assertTrue("通知列出現不是目前帳號的東西：$foreignNotifications（$where）", foreignNotifications.isEmpty())
        assertEquals(
            "${current.workspaceId} 的鬧鐘跟模型對不上（$where）",
            if (model.futureReminder) 1 else 0,
            scheduled.size,
        )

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

        val draftId = model.mainDraft
        if (draftId != null) {
            val ui = current.repository.draft(draftId).first()
                ?: error("${current.workspaceId} 讀不到自己的草稿 $draftId（$where）")
            for ((pendingId, text) in model.answers) {
                assertEquals("${current.workspaceId} 看到的答案跟模型不同（$where）", text, ui.localAnswers[pendingId])
            }
            for ((letterId, text) in model.subjects) {
                val letter = ui.letters.firstOrNull { it.letterId == letterId }
                    ?: error("${current.workspaceId} 讀不到自己的信 $letterId（$where）")
                // 連網送出：按下立刻變的是畫面（本機稿或還在路上的那一筆），雲端收下才寫進資料庫那一列；
                // 被拒就回到已確認內容（這一刻不比對模型打的那一句，送出成功後由補拉對上）。
                val pending = current.draftEditor.onlineLetterAction(letterId)
                    ?.takeIf { it.phase != com.toptomcruise.missy.v2.data.draft.OnlineActionPhase.FAILED }
                if (pending != null) {
                    assertEquals("${current.workspaceId} 看到的主旨跟模型不同（$where）", text, pending.text)
                } else {
                    // 不在路上時資料庫那一列是雲端已確認的版本：只能是雲端那一版或這個帳號打過的字。
                    // 別的帳號、別封信的主旨、空白都在集合之外（非空句擋不住錯帳號的主旨）。
                    val allowed = model.subjectSeen[letterId].orEmpty()
                    assertTrue(
                        "${current.workspaceId} 的主旨不是這個帳號的那一份（$where）：" +
                            "實際=${letter.subject}，可接受=$allowed",
                        letter.subject in allowed,
                    )
                }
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
        val reference = cloud(workspace).reference
        val draft = reference.serverDraft()
        if (vault.draftRow(draft.draftId) == null) vault.saveDraft(draft)
        for (letter in draft.lettersList) {
            model.subjectSeen.getOrPut(letter.letterId) { mutableSetOf() } += letter.subject
        }
        model.mainDraft = draft.draftId
        model.drafts += draft.draftId
        reference.fallback.uploadResponse = { call ->
            transcribed(workspace, call.recordingId, call.index, call.startMs, call.endMs, call.digest)
        }

        // 一件真的排得進提醒的待辦（兩天後到期）：手機上因此有一個鬧鐘，換帳號要收掉。
        val dueDraftId = "draft_due_$workspace"
        if (vault.draftRow(dueDraftId) == null) {
            vault.saveDraft(
                com.toptomcruise.missy.v2.Draft.newBuilder()
                    .setWorkspaceId(workspace)
                    .setDraftId(dueDraftId)
                    .setRecordingId("rec_due_$workspace")
                    .setRevision(1)
                    .addTodos(
                        com.toptomcruise.missy.v2.todoCard {
                            this.workspaceId = workspace
                            this.draftId = dueDraftId
                            todoId = "todo_due_$workspace"
                            text = "整理欄位對照表"
                            state = com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED
                            revision = 1
                            due = com.toptomcruise.missy.v2.todoDue {
                                state = com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_FIXED
                                source = com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT
                                dueDate = java.time.LocalDate.now().plusDays(2).toString()
                            }
                        },
                    )
                    .build(),
            )
        }
        model.drafts += dueDraftId
        model.todos += "todo_due_$workspace"
        model.futureReminder = true
    }

    /** 轉好的一段：講者、時間、原話都給，整理草稿才有內容。 */
    private fun transcribed(
        workspaceId: String,
        recordingId: String,
        index: Int,
        startMs: Long,
        endMs: Long,
        digest: String,
    ) = com.toptomcruise.missy.v2.segmentUploadResponse {
        segment = com.toptomcruise.missy.v2.recordingSegment {
            this.workspaceId = workspaceId
            this.recordingId = recordingId
            this.index = index
            this.startMs = startMs
            this.endMs = endMs
            localDigest = digest
            state = com.toptomcruise.missy.v2.SegmentState.SEGMENT_STATE_TRANSCRIBED
        }
        text = "第 $index 段"
        segments.add(
            com.toptomcruise.missy.v2.transcriptSegment {
                speakerLabel = "講者 1"
                this.startMs = startMs
                this.endMs = endMs
                this.text = "第 $index 段"
            },
        )
    }

    /** 這一組自己的草稿；還沒放進自己的資料庫就先放一份。 */
    private fun ownDraft(account: AccountData, model: Model): com.toptomcruise.missy.v2.Draft =
        cloud(account.workspaceId).reference.serverDraft().also {
            seedDraft(account.workspaceId, model, account.vault)
        }

    private companion object {
        const val SEED = 20_261_214L

        /** 11 種動作（含登出、處理沒傳完的錄音、斷線、連線、錄一場、重開 App）；同一顆種子產生同一串。 */
        fun sampleOps(seed: Long, samples: Int = 10, steps: Int = 12): List<List<Int>> {
            val random = Random(seed)
            return List(samples) { List(steps) { random.nextInt(11) } }
        }
    }
}
