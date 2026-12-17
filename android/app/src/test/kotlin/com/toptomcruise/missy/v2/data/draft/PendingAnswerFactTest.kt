package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.undo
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
    private lateinit var cloud: FakeCloudApi
    private lateinit var editor: DraftEditor
    private val scheduled = mutableListOf<Long>()
    private var counter = 0

    @BeforeEach
    fun setUp() {
        clock = FixedClock()
        vault = testVault(clock)
        counter = 0
        cloud = FakeCloudApi()
        editor = DraftEditor(vault, cloud, clock, { scheduled += it }) { "cm_fact_${counter++}" }
        seed(confirmable = false)
    }

    /**
     * [confirmable] 決定題目有沒有「看得到、有來源」的摘要重點：沒有就沒有「確認無誤」可按，
     * 空白 CONFIRM 一定要被擋下（A 規則：不拿問句或理由頂替）。
     */
    private fun seed(confirmable: Boolean) {
        val builder = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(DRAFT_ID)
            .setRecordingId("rec_test")
            .setRevision(1)
        if (confirmable) {
            builder.setSummary(
                com.toptomcruise.missy.v2.summary {
                    conclusion = "客戶有興趣"
                    points.add(
                        com.toptomcruise.missy.v2.summaryPoint {
                            text = "預算由總部營運長核准"
                            this.pendingId = PENDING_ID
                            sourceRef = com.toptomcruise.missy.v2.localSourceRef {
                                deviceId = "dev_test"
                                recordingId = "rec_test"
                                startMs = 1_000
                                endMs = 2_000
                                localDigest = "digest"
                                excerpt = "預算由總部營運長核准"
                            }
                        },
                    )
                },
            )
        }
        vault.saveDraft(
            builder
                .addPending(
                    pendingQuestion {
                        workspaceId = "ws_test"
                        pendingId = PENDING_ID
                        draftId = DRAFT_ID
                        reason = "沒有提到是誰"
                        status = PendingStatus.PENDING_STATUS_OPEN
                        revision = 2
                        questionKey = "budget_owner"
                        this.confirmable = confirmable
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
    fun `NOT_DISCUSSED 與 NEVER_ASK_AGAIN 一律不帶文字`() = kotlinx.coroutines.runBlocking {
        val notDiscussed = editor.startOnlinePendingAnswer(
            PENDING_ID,
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
            "畫面誤帶進來的字",
            onlineNow = true,
        )!!
        assertEquals("", pendingAnswer(notDiscussed).text)
        assertEquals("", vault.pendingRow(PENDING_ID)!!.local_answer)
        // 一題同時只有一筆在路上的動作：復原第一筆（4 秒窗內什麼都沒送）再按第二種。
        assertTrue(editor.undo(notDiscussed))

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
    fun `CONFIRM 把那一句寫進待送事實，離線再改一次用新版本當基礎`() = kotlinx.coroutines.runBlocking {
        seed(confirmable = true)
        val first = editor.startOnlinePendingAnswer(
            PENDING_ID,
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            "預算由總部營運長核准",
            onlineNow = true,
        )!!
        val firstBody = pendingAnswer(first)
        assertEquals("預算由總部營運長核准", firstBody.text)
        // 還沒送出去：本機版本與狀態都還是雲端那一版。
        assertEquals(2, vault.pendingRow(PENDING_ID)!!.revision)
        assertEquals(PendingStatus.PENDING_STATUS_OPEN.name, vault.pendingRow(PENDING_ID)!!.status)
        // 4 秒內復原：這一筆等於沒發生，才能接著改成自己打的字。
        assertTrue(editor.undo(first))

        val second = editor.startOnlinePendingAnswer(
            PENDING_ID,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "改成總部財務長核准",
            onlineNow = true,
        )!!
        // 送出前都不寫本機：打的字只存在記憶體裡的這一筆。
        assertEquals("", vault.pendingRow(PENDING_ID)!!.local_answer)

        // 送出那一刻才填已確認的版本（2）：伺服器對帳看的是這個基礎，不是猜的。
        clock.now += UndoWindow.WINDOW_MS
        editor.flushOnlineDecisions()
        assertEquals(2, cloud.sentMutations.single().baseRevision)
        val sentBody = com.toptomcruise.missy.v2.PendingAnswer.newBuilder()
            .also { ProtoJson.parseInto(cloud.sentMutations.single().bodyJson, it) }
            .build()
        assertEquals("改成總部財務長核准", sentBody.text)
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
