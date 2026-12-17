package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.pendingQuestion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * A：事實只能來自使用者看見並認可的明確陳述。
 * `CONFIRM`／`TEXT` 空白時手機端什麼都不寫（不寫本機、不進佇列、回 null）；
 * `NOT_DISCUSSED`／`NEVER_ASK_AGAIN` 一律不帶文字，也不會產生事實。
 */
class PendingAnswerFactTest {
    private lateinit var vault: Vault
    private lateinit var clock: FixedClock
    private lateinit var editor: DraftEditor
    private val scheduled = mutableListOf<Long>()
    private var counter = 0

    @BeforeEach
    fun setUp() {
        clock = FixedClock()
        vault = testVault(clock)
        counter = 0
        editor = DraftEditor(vault, FakeCloudApi(), clock, { scheduled += it }) { "cm_fact_${counter++}" }
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(DRAFT_ID)
                .setRecordingId("rec_test")
                .setRevision(1)
                .addPending(
                    pendingQuestion {
                        workspaceId = "ws_test"
                        pendingId = PENDING_ID
                        draftId = DRAFT_ID
                        reason = "沒有提到是誰"
                        status = PendingStatus.PENDING_STATUS_OPEN
                        revision = 2
                        questionKey = "budget_owner"
                    },
                )
                .build(),
        )
    }

    @Test
    fun `CONFIRM 空白不寫本機、不進佇列、回 null`() {
        assertNull(editor.startOnlinePendingAnswer(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, "", onlineNow = true))
        assertNull(editor.startOnlinePendingAnswer(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, "   \n", onlineNow = true))

        val row = vault.pendingRow(PENDING_ID)!!
        assertEquals(PendingStatus.PENDING_STATUS_OPEN.name, row.status)
        assertEquals("", row.local_answer)
        assertEquals(2, row.revision)
        assertTrue(vault.legacyWrites().isEmpty())
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun `TEXT 空白同樣擋下`() {
        assertNull(editor.startOnlinePendingAnswer(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "\t ", onlineNow = true))
        assertEquals(PendingStatus.PENDING_STATUS_OPEN.name, vault.pendingRow(PENDING_ID)!!.status)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `NOT_DISCUSSED 與 NEVER_ASK_AGAIN 一律不帶文字`() {
        val notDiscussed = editor.startOnlinePendingAnswer(
            PENDING_ID,
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
            "畫面誤帶進來的字",
            onlineNow = true,
        )!!
        assertEquals("", pendingAnswer(notDiscussed).text)
        assertEquals("", vault.pendingRow(PENDING_ID)!!.local_answer)

        val never = editor.startOnlinePendingAnswer(
            PENDING_ID,
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN,
            "畫面誤帶進來的字",
            onlineNow = true,
        )!!
        assertEquals("", pendingAnswer(never).text)
        assertEquals("", vault.pendingRow(PENDING_ID)!!.local_answer)
    }

    @Test
    fun `CONFIRM 把那一句寫進待送事實，離線再改一次用新版本當基礎`() {
        val first = editor.startOnlinePendingAnswer(
            PENDING_ID,
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            "預算由總部營運長核准",
            onlineNow = true,
        )!!
        val firstBody = pendingAnswer(first)
        assertEquals("預算由總部營運長核准", firstBody.text)
        assertEquals(0, firstBody.mutation.baseRevision)
        // 本機版本仍是已確認的雲端版本；第二次離線修改的 base 在送出時才填。
        assertEquals(2, vault.pendingRow(PENDING_ID)!!.revision)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED.name, vault.pendingRow(PENDING_ID)!!.status)
        // 確認無誤沒有「打的字」：本機答案留空，畫面才分得出確認與自行輸入。
        assertEquals("", vault.pendingRow(PENDING_ID)!!.local_answer)

        val second = editor.startOnlinePendingAnswer(
            PENDING_ID,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "改成總部財務長核准",
            onlineNow = true,
        )!!
        assertEquals(0, pendingAnswer(second).mutation.baseRevision)
        assertEquals("改成總部財務長核准", vault.pendingRow(PENDING_ID)!!.local_answer)
    }

    /** 還沒送出的連網動作：內容在記憶體裡，資料庫從頭到尾沒被改過。 */
    private fun pendingAnswer(id: String): com.toptomcruise.missy.v2.PendingAnswer {
        val action = editor.onlinePendingAnswer(id) ?: error("找不到這一筆連網動作 $id")
        return com.toptomcruise.missy.v2.PendingAnswer.newBuilder()
            .setMutation(
                com.toptomcruise.missy.v2.mutationRef {
                    clientMutationId = id
                    entityId = action.pendingId
                    baseRevision = 0
                },
            )
            .setKind(action.kind)
            .setText(action.text)
            .build()
    }

    private companion object {
        const val DRAFT_ID = "draft_fact"
        const val PENDING_ID = "pending_fact"
    }
}
