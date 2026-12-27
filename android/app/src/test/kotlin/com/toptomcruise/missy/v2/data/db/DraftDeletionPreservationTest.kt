package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.brandFactSource
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #484：一般草稿刪除保留已處理待辦、提醒與已確認案情；4 秒復原完整，舊 #415 不變。 */
class DraftDeletionPreservationTest {
    private val workspace = "ws_draft_preserve"
    private val clock = FixedClock(1_766_000_000_000L)

    @Test
    fun `一般草稿刪除保留已處理待辦提醒與已確認案情_只刪未確認內容`() {
        val vault = testVault(clock)
        val draftKey = "draft_manual_keep"
        val recordingId = "rec_manual_keep"
        val addedId = "todo_manual_keep_0"
        val suggestedId = "todo_extra_suggested"
        val doneId = "todo_extra_done"
        val dealKey = "deal_keep"
        val pendingId = "pending_keep_fact"
        val factKeepId = "bfact_keep"
        val hopeId = "bfact_hope"
        val letterId = "letter_manual_keep_email"
        val pendingKeep = pendingQuestion {
            workspaceId = this@DraftDeletionPreservationTest.workspace
            this.pendingId = pendingId
            this.draftId = draftKey
            questionKey = "budget_owner"
            reason = "誰付預算"
            status = PendingStatus.PENDING_STATUS_ANSWERED
            brandFactId = factKeepId
            revision = 1
        }
        val factKeep = brandFact {
            workspaceId = this@DraftDeletionPreservationTest.workspace
            brandFactId = factKeepId
            brandId = "brand_1"
            this.pendingId = pendingId
            this.dealId = dealKey
            text = "老闆確認預算足夠"
            state = BrandFactState.BRAND_FACT_STATE_CONFIRMED
            revision = 1
            source = brandFactSource {
                kind = BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING
                this.draftId = draftKey
                quote = "逐字稿原話"
            }
        }
        val factHope = brandFact {
            workspaceId = this@DraftDeletionPreservationTest.workspace
            brandFactId = hopeId
            brandId = "brand_1"
            this.dealId = dealKey
            text = "客戶希望先試用"
            state = BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE
            revision = 1
            source = brandFactSource {
                kind = BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING
                this.draftId = draftKey
                quote = "希望先試用"
            }
        }
        val added = todoCard {
            workspaceId = this@DraftDeletionPreservationTest.workspace
            todoId = addedId
            this.draftId = draftKey
            this.dealId = dealKey
            text = "週五寄時程"
            state = TodoState.TODO_STATE_ADDED
            revision = 1
        }
        val suggested = todoCard {
            workspaceId = this@DraftDeletionPreservationTest.workspace
            todoId = suggestedId
            this.draftId = draftKey
            this.dealId = dealKey
            text = "未確認待辦"
            state = TodoState.TODO_STATE_SUGGESTED
            revision = 1
        }
        val done = todoCard {
            workspaceId = this@DraftDeletionPreservationTest.workspace
            todoId = doneId
            this.draftId = draftKey
            this.dealId = dealKey
            text = "已完成待辦"
            state = TodoState.TODO_STATE_DONE
            revision = 1
        }
        val draftProto = draft {
            workspaceId = this@DraftDeletionPreservationTest.workspace
            this.draftId = draftKey
            this.recordingId = recordingId
            brandId = "brand_1"
            this.dealId = dealKey
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
            todos.add(added)
            todos.add(suggested)
            todos.add(done)
            pending.add(pendingKeep)
            brandFacts.add(factKeep)
            brandFacts.add(factHope)
            letters.add(
                letter {
                    this.letterId = letterId
                    this.draftId = draftKey
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    subject = "寄導入時程"
                    revision = 1
                    paragraphs.add(letterParagraph { text = "您好" })
                    ownership.add(fieldOwnership { field = com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_BODY; owner = com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN })
                },
            )
        }
        vault.saveDraft(draftProto)
        vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 1_000, "逐字稿原話")
        vault.putDueReminder(addedId, "2027-01-02", DueReminderState.PENDING)
        vault.putDueReminder(suggestedId, "2027-01-03", DueReminderState.PENDING)
        val deal = Deal.newBuilder()
            .setWorkspaceId(workspace).setDealId(dealKey).setBrandId("brand_1")
            .setShortName("保留商機").setRevision(1).build()
        vault.saveDeal(deal)
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(workspace).setDeal(deal)
                .addFacts(factKeep).addFacts(factHope)
                .addTodos(added).addTodos(done).addTodos(suggested)
                .addDraftIds(draftKey).build(),
        )

        val token = "draft-delete:keep-test"
        assertTrue(vault.beginDraftDeletion(draftKey, token, clock.nowMs(), clock.nowMs() + 4_000))
        assertNull(vault.draftRow(draftKey))
        assertTrue(vault.transcriptLines(recordingId).isEmpty())
        assertTrue(vault.letters(draftKey).isEmpty())
        assertTrue(vault.pendingCards(draftKey).isEmpty())
        assertNull(vault.todo(suggestedId))
        assertEquals("", vault.todo(addedId)?.draftId)
        assertNotNull(vault.todo(doneId))
        assertEquals(listOf(addedId), vault.dueReminders().map { it.todoId })
        val snapshot = requireNotNull(vault.dealSnapshot(dealKey))
        assertEquals(listOf(factKeepId), snapshot.factsList.map { it.brandFactId })
        assertEquals("", snapshot.factsList.single().pendingId)
        assertFalse(snapshot.factsList.single().hasSource())
        assertEquals(listOf(addedId, doneId), snapshot.todosList.map { it.todoId })
        assertTrue(snapshot.todosList.all { it.draftId.isEmpty() })

        vault.saveTodo(vault.todo(addedId)!!.toBuilder().setText("改過的待辦").setRevision(2).build())
        assertEquals("改過的待辦", vault.todo(addedId)?.text)
        vault.saveBrandFactEverywhere(factKeep.toBuilder().setText("改過的案情").setRevision(2).build())
        assertEquals("改過的案情", vault.dealSnapshot(dealKey)?.factsList?.single()?.text)

        clock.now += 3_999
        assertTrue(vault.restorePrivateDeletion(token, clock.nowMs()))
        assertNotNull(vault.draftRow(draftKey))
        assertEquals(draftKey, vault.todo(addedId)?.draftId)
        assertNotNull(vault.todo(suggestedId))
        assertTrue(vault.letters(draftKey).isNotEmpty())
        assertTrue(vault.transcriptLines(recordingId).isNotEmpty())
        assertTrue(vault.pendingCards(draftKey).any { it.pendingId == pendingId })

        val second = "draft-delete:keep-test-2"
        assertTrue(vault.beginDraftDeletion(draftKey, second, clock.nowMs(), clock.nowMs() + 4_000))
        clock.now += 4_001
        assertFalse(vault.restorePrivateDeletion(second, clock.nowMs()))
        assertNull(vault.todo(suggestedId))
        assertEquals("", vault.todo(addedId)?.draftId)
        assertNotNull(vault.todo(doneId))
        assertEquals(listOf(addedId), vault.dueReminders().map { it.todoId })
        assertEquals(listOf(factKeepId), vault.dealSnapshot(dealKey)?.factsList?.map { it.brandFactId })
        assertEquals(DELETION_KIND_DRAFT, vault.cloudDeletions.pending().single().deletionKind)
    }
}
