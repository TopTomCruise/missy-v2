package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.draft.mutationWork
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.upload.processingWork
import androidx.work.ListenableWorker
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #484 真的路：手動錄音與通話草稿都從首頁卡與詳情頁刪除；確認面板預設純刪除、
 * 4 秒復原、勾選才建規則並一起退回；已存聯絡人／無法核實對象不顯示勾選。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftDeleteEndToEndTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val appClock get() = clock
    private val workspace = HandoffFixtures.WORKSPACE

    @After
    fun tearDown() {
        presenterScope.cancel()
    }

    private data class Seeded(val recordingId: String, val draftId: String)

    private fun AccountData.draftWithContent(draftId: String, recordingId: String): Draft =
        draft {
            workspaceId = this@draftWithContent.workspaceId
            this.draftId = draftId
            this.recordingId = recordingId
            brandId = "brand_1"
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
            todos.add(
                todoCard {
                    workspaceId = this@draftWithContent.workspaceId
                    todoId = "todo_${draftId.removePrefix("draft_")}_0"
                    this.draftId = draftId
                    text = "週五寄時程"
                    state = TodoState.TODO_STATE_ADDED
                    revision = 1
                },
            )
            letters.add(
                letter {
                    letterId = "letter_${draftId.removePrefix("draft_")}_email"
                    this.draftId = draftId
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    subject = "門市導入時程"
                    revision = 1
                    paragraphs.add(letterParagraph { text = "林經理您好" })
                    ownership.add(fieldOwnership { field = com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_BODY; owner = com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN })
                },
            )
        }

    private fun uploadResponse(workspaceId: String): (com.toptomcruise.missy.v2.data.FakeCloudApi.UploadCall) -> com.toptomcruise.missy.v2.SegmentUploadResponse = { upload ->
        segmentUploadResponse {
            segment = recordingSegment {
                this.workspaceId = workspaceId
                recordingId = upload.recordingId
                index = upload.index
                startMs = upload.startMs
                endMs = upload.endMs
                localDigest = upload.digest
                state = SegmentState.SEGMENT_STATE_TRANSCRIBED
            }
            text = "我們先用POS。"
            segments.add(
                transcriptSegment {
                    speakerLabel = "講者 1"
                    startMs = upload.startMs
                    endMs = upload.startMs + 1_200
                    text = "我們先用POS。"
                },
            )
        }
    }

    private suspend fun AppContainer.seedManual(key: String, startedAtMs: Long = clock.nowMs() - 600_000): Seeded {
        val account = currentAccount()
        val item = Seeded("rec_manual_$key", "draft_manual_$key")
        account.seedRecording(item.recordingId, localSegments = emptyList(), transcribedSegments = listOf(0), startedAtMs = startedAtMs)
        val fallback = cloud(account.workspaceId).reference.fallback
        fallback.draft = account.draftWithContent(item.draftId, item.recordingId)
        fallback.uploadResponse = uploadResponse(account.workspaceId)
        processingWork(accounts, account.workspaceId, item.recordingId)
        assertNotNull(account.vault.draftForRecording(item.recordingId))
        return item
    }

    private suspend fun AppContainer.seedCall(
        key: String,
        phone: String? = "0912-345-678",
        name: String? = "陳怡君",
        source: HandoffSource = HandoffSource.PHONE_INCOMING,
    ): Seeded {
        val account = currentAccount()
        val fallback = cloud(account.workspaceId).reference.fallback
        fallback.judgementResponse = {
            CallJudgementResponse.newBuilder()
                .setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
                .build()
        }
        val handoffId = "hnd_ui_$key"
        val stored = account.repository.acceptCallHandoff(
            handoff = HandoffFixtures.handoff(
                handoffId = handoffId,
                source = source,
                segments = 1,
                segmentMs = 70_000L,
            ).copy(occurredAtMs = this@DraftDeleteEndToEndTest.clock.now - 60_000, durationMs = 70_000L),
            open = HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = if (source == HandoffSource.PHONE_INCOMING || source == HandoffSource.PHONE_OUTGOING) name else null,
            verifiedPhoneNumber = if (source == HandoffSource.PHONE_INCOMING || source == HandoffSource.PHONE_OUTGOING) phone else null,
            verifiedLineName = if (source == HandoffSource.LINE_CALL) name else null,
        ) as CallHandoffResult.Stored
        val draftId = "draft_$handoffId"
        fallback.draft = account.draftWithContent(draftId, stored.recordingId)
        fallback.uploadResponse = uploadResponse(account.workspaceId)
        processingWork(accounts, account.workspaceId, stored.recordingId)
        assertNotNull(account.vault.draftForRecording(stored.recordingId))
        return Seeded(stored.recordingId, draftId)
    }

    private fun awaitIdle(condition: () -> Boolean) {
        repeat(500) {
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(20)
        }
        error("畫面狀態沒有到")
    }

    private fun click(matcher: SemanticsMatcher, scroll: Boolean = false) {
        val node = if (scroll) compose.onNode(matcher).performScrollTo() else compose.onNode(matcher)
        node.performClick()
        compose.waitForIdle()
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }

    private fun present(app: AppContainer): T1Presenter {
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        return presenter
    }

    private suspend fun AppContainer.wake(): ListenableWorker.Result = mutationWork(context, currentAccount())

    @Test
    fun `手動草稿從首頁卡刪除_先不要不動_4秒復原_到期送雲端`() {
        val app = launchApp()
        app.signIn(workspace)
        val account = app.currentAccount()
        val draft = runBlocking { app.seedManual("ui") }
        val presenter = present(app)
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-swipe:${draft.draftId}"), 10_000)

        compose.longPressCard("draft-swipe:${draft.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        compose.onAllNodes(hasTestTag("always-skip")).assertCountEquals(0)
        click(hasTestTag("draft-delete-cancel"))
        compose.waitUntilDoesNotExist(hasTestTag("draft-delete-cancel"), 5_000)
        assertNotNull(account.vault.draftRow(draft.draftId))

        compose.longPressCard("draft-swipe:${draft.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        click(hasTestTag("draft-delete-confirm"))
        awaitIdle { account.vault.draftRow(draft.draftId) == null }
        assertTrue(account.vault.isDraftDeleted(draft.draftId))
        assertTrue(account.vault.transcriptLines(draft.recordingId).isEmpty())
        assertTrue(account.vault.callSkips.rules().isEmpty())
        compose.waitUntilAtLeastOneExists(hasText("已刪除草稿"), 5_000)

        click(hasText("復原") and hasClickAction())
        awaitIdle { account.vault.draftRow(draft.draftId) != null }
        assertNotNull(account.vault.processing(draft.recordingId))
        assertTrue(account.vault.transcriptLines(draft.recordingId).isNotEmpty())
        assertTrue(account.vault.todos(draft.draftId).isNotEmpty())
        assertTrue(account.vault.letters(draft.draftId).isNotEmpty())
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-swipe:${draft.draftId}"), 5_000)

        compose.longPressCard("draft-swipe:${draft.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        click(hasTestTag("draft-delete-confirm"))
        awaitIdle { account.vault.draftRow(draft.draftId) == null }
        val token = presenter.ui.value.notice?.undo?.clientMutationId
        assertNotNull(token)
        account.vault.forceExpirePrivateDeletion(token!!)
        clock.now += 4_001
        runBlocking { app.wake() }
        assertEquals(draft.recordingId, cloud(workspace).deletions.single().recordingId)
        assertTrue(account.vault.transcriptLines(draft.recordingId).isEmpty())
    }

    @Test
    fun `通話草稿首頁卡純刪不建規則_詳情頁勾以後都略過才建規則並一起復原`() {
        val app = launchApp()
        app.signIn(workspace)
        val account = app.currentAccount()
        val draft = runBlocking { app.seedCall("call_ui") }
        val presenter = present(app)
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-swipe:${draft.draftId}"), 10_000)

        // 首頁卡純刪：預設不勾、只刪草稿，不建規則也不進略過清單。
        compose.longPressCard("draft-swipe:${draft.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        compose.onNodeWithTag("always-skip").assertIsOff()
        click(hasTestTag("draft-delete-confirm"))
        awaitIdle { account.vault.draftRow(draft.draftId) == null }
        assertTrue(account.vault.callSkips.rules().isEmpty())
        assertTrue(account.vault.callSkips.allSkipped().isEmpty())
        compose.waitUntilAtLeastOneExists(hasText("已刪除草稿"), 5_000)
        click(hasText("復原") and hasClickAction())
        awaitIdle { account.vault.draftRow(draft.draftId) != null }
        assertTrue(account.vault.callSkips.rules().isEmpty())
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-card:${draft.draftId}"), 5_000)

        // 詳情頁右上角 ⋯ 刪除；沒有私人通話選項；勾選才建規則。
        click(hasTestTag("draft-card:${draft.draftId}"), scroll = true)
        compose.waitUntilAtLeastOneExists(hasTestTag("topbar-more"), 10_000)
        compose.onAllNodes(hasText("這是私人通話")).assertCountEquals(0)
        compose.openTopBarMenu()
        compose.onAllNodes(hasText("這是私人通話")).assertCountEquals(0)
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasTestTag("always-skip"), 5_000)
        compose.onNodeWithTag("always-skip").assertIsOff()
        click(hasTestTag("always-skip"))
        compose.onNodeWithTag("always-skip").assertIsOn()
        click(hasTestTag("draft-delete-confirm"))
        awaitIdle { account.vault.draftRow(draft.draftId) == null }
        assertEquals(listOf("陳怡君"), account.vault.callSkips.rules().map { it.displayLabel })
        compose.waitUntilAtLeastOneExists(hasText("已刪除草稿，以後都略過陳怡君"), 5_000)
        assertTrue(presenter.ui.value.notice?.undo?.clientMutationId?.startsWith("draft-delete:") == true)

        click(hasText("復原") and hasClickAction())
        awaitIdle { account.vault.draftRow(draft.draftId) != null && account.vault.callSkips.rules().isEmpty() }
        assertTrue(account.vault.transcriptLines(draft.recordingId).isNotEmpty())
        assertNotNull(account.vault.callSkips.identity(draft.recordingId))
    }

    @Test
    fun `已存聯絡人與無法核實的通話草稿不顯示以後都略過勾選`() {
        val app = launchApp()
        app.signIn(workspace)
        val account = app.currentAccount()
        val saved = runBlocking { app.seedCall("saved_ui") }
        account.vault.createContact(ContactDraft(name = "陳怡君", brandIds = listOf("brand_1"), phone = "0912345678"))
        val pbx = runBlocking { app.seedCall("pbx_ui", source = HandoffSource.CLOUD_PBX, name = null) }
        present(app)
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-swipe:${saved.draftId}"), 10_000)

        compose.longPressCard("draft-swipe:${saved.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        compose.onAllNodes(hasTestTag("always-skip")).assertCountEquals(0)
        compose.onAllNodes(hasText("以後都略過這個對象")).assertCountEquals(0)
        click(hasTestTag("draft-delete-confirm"))
        awaitIdle { account.vault.draftRow(saved.draftId) == null }
        assertTrue(account.vault.callSkips.rules().isEmpty())
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-swipe:${pbx.draftId}"), 10_000)

        compose.longPressCard("draft-swipe:${pbx.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        compose.onAllNodes(hasTestTag("always-skip")).assertCountEquals(0)
        compose.onAllNodes(hasText("以後都略過這個對象")).assertCountEquals(0)
        click(hasTestTag("draft-delete-cancel"))
        assertNotNull(account.vault.draftRow(pbx.draftId))
        assertNull(account.vault.callSkips.rules().firstOrNull())
    }

    @Test
    fun `兩張草稿_對第二張開面板後重排_只刪原本那張`() {
        val app = launchApp()
        app.signIn(workspace)
        val account = app.currentAccount()
        val older = runBlocking { app.seedManual("older", startedAtMs = clock.nowMs() - 200_000) }
        val newer = runBlocking { app.seedManual("newer", startedAtMs = clock.nowMs() - 100_000) }
        val presenter = present(app)
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-swipe:${older.draftId}"), 10_000)
        awaitIdle { presenter.ui.value.home.drafts.map { it.draftId }.take(2) == listOf(newer.draftId, older.draftId) }

        compose.longPressCard("draft-swipe:${older.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-delete-confirm"), 5_000)
        assertEquals(older.draftId, presenter.ui.value.deletePrompt?.draftId)

        val session = requireNotNull(account.vault.session(older.recordingId))
        account.vault.saveSession(session.copy(started_at = clock.nowMs() - 50_000))
        awaitIdle { presenter.ui.value.home.drafts.map { it.draftId }.take(2) == listOf(older.draftId, newer.draftId) }
        assertEquals(older.draftId, presenter.ui.value.deletePrompt?.draftId)

        click(hasTestTag("draft-delete-confirm"))
        awaitIdle { account.vault.draftRow(older.draftId) == null }
        assertNull(account.vault.draftRow(older.draftId))
        assertNotNull(account.vault.draftRow(newer.draftId))
        assertTrue(account.vault.isDraftDeleted(older.draftId))
        assertTrue(!account.vault.isDraftDeleted(newer.draftId))
    }

    @Test
    fun `開啟面板後目標消失_確認時提示打不開且不刪另一張`() {
        val app = launchApp()
        app.signIn(workspace)
        val account = app.currentAccount()
        val target = runBlocking { app.seedManual("gone", startedAtMs = clock.nowMs() - 200_000) }
        val other = runBlocking { app.seedManual("stay", startedAtMs = clock.nowMs() - 100_000) }
        val presenter = present(app)
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-swipe:${target.draftId}"), 10_000)

        compose.longPressCard("draft-swipe:${target.draftId}")
        compose.clickCardMenuItem("刪除")
        compose.waitUntilAtLeastOneExists(hasTestTag("draft-delete-confirm"), 5_000)
        account.vault.deleteDraftAndTranscript(target.draftId, target.recordingId)
        awaitIdle { account.vault.draftRow(target.draftId) == null }

        click(hasTestTag("draft-delete-confirm"))
        awaitIdle { presenter.ui.value.notice?.message == "這份草稿暫時打不開" }
        assertEquals("這份草稿暫時打不開", presenter.ui.value.notice?.message)
        assertNull(account.vault.draftRow(target.draftId))
        assertNotNull(account.vault.draftRow(other.draftId))
        assertTrue(!account.vault.isDraftDeleted(other.draftId))
    }
}
