package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.letterAttachment
import com.toptomcruise.missy.v2.letterParagraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #110 的畫面：沒網路時仍可打字、完成變灰、打的字留在本機；
 * 連回來才能送，送出前都還在本機；App 重開後打的字還在。
 * 走真的資料層（Vault／MissyRepository／T1Presenter）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LetterOnlineUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private lateinit var auth: AuthRepository

    private var generation by mutableIntStateOf(0)
    private val shownPresenter = mutableStateOf<T1Presenter?>(null)

    private val workspace = "ws_letter_ui"
    private val draftId = "draft_letter_ui"
    private val letterId = "letter_ui"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        rebuild()
        shownPresenter.value = presenter
        compose.setContent {
            MissyTheme {
                // 換 presenter（模擬 App 被殺再開）時整個畫面重來，DraftSession 不能留著。
                key(generation) {
                    shownPresenter.value?.let { T1App(it, onOpenSettings = {}) }
                }
            }
        }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun 沒網路時打字的內容留在本機完成變灰連回來才送得出去() {
        seed()
        openMail()
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }

        openBody()
        compose.awaitDisabled(ACTION_BODY)
        // 還是可以打字；按下完成不會送、也不會消失。
        bodyInput().performTextReplacement("斷網打到一半的內文")
        compose.waitForIdle()
        awaitPresenter { repository.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY) == "斷網打到一半的內文" }
        compose.onAllNodesWithTag(ACTION_BODY)[0].assertIsNotEnabled()
        assertTrue("沒網路不送任何東西", api.sentMutations.isEmpty())

        // 連回來：完成恢復可按，按下去才排送出。
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        compose.awaitEnabled(ACTION_BODY)
        compose.onAllNodesWithTag(ACTION_BODY)[0].performScrollTo().performClick()
        awaitPresenter { editor.onlineLetterAction(letterId) != null }
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        assertEquals(
            "斷網打到一半的內文",
            api.draft!!.lettersList.single().paragraphsList.single().text,
        )
        awaitPresenter { repository.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY) == null }
    }

    /** 票 #575：剛歸完品牌，雲端還在把名字換成聯絡人的寫法；手機自己再抓，抓不到照舊顯示原字。 */
    @Test
    fun 雲端換好名字後信稿頁自己更新中間抓失敗也照舊可改() {
        seed()
        openMail()
        serverBody("宜君您好，", namesPending = true)
        runBlocking { repository.refreshDraft(draftId) }
        compose.waitUntilAtLeastOneExists(hasText("宜君您好"), 10_000)
        // App 中途被關掉，下次開稿靠這個記號再抓。
        assertTrue(editor.needsRefresh(draftId))

        serverBody("怡君您好，", namesPending = false)
        api.getDraftFailure = true
        val fetched = api.getDraftCalls
        awaitPresenter { api.getDraftCalls > fetched }
        openBody()
        assertEquals("宜君您好，", bodyInput().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        compose.onAllNodesWithTag(ACTION_BODY)[0].performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag(OPEN_BODY), 10_000)

        api.getDraftFailure = false
        compose.waitUntilAtLeastOneExists(hasText("怡君您好"), 30_000)
        awaitPresenter { !editor.needsRefresh(draftId) }
    }

    @Test
    fun 登出後不再替這個帳號補抓換名() {
        seed()
        serverBody("宜君您好，", namesPending = true)
        runBlocking { repository.refreshDraft(draftId) }
        auth.signOut()
        val fetched = api.getDraftCalls
        // 第一次補抓排在 2 秒後。
        Thread.sleep(3_000)
        assertEquals(fetched, api.getDraftCalls)
    }

    /** 票 #575 第 4 點：內文框得像欄位，看得出可以點進去改；不另加按鈕。 */
    @Test
    fun 信稿與LINE內文有欄位外框() {
        seed()
        val line = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setLetterId(LINE_ID)
            .setChannel(LetterChannel.LETTER_CHANNEL_LINE)
            .setRevision(1)
            .addParagraphs(letterParagraph { text = "週五寄報價給您。" })
            .build()
        val draft = api.draft!!.toBuilder().addLetters(line).build()
        vault.saveDraft(draft)
        api.draft = draft
        openMail()

        assertFramed(letterId)
        compose.onNode(hasText("LINE") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("letter-open:BODY:$LINE_ID"), 10_000)
        assertFramed(LINE_ID)
    }

    private fun assertFramed(id: String) {
        val node = compose.onNodeWithTag("letter-frame:$id").performScrollTo()
        compose.waitForIdle()
        val box = node.fetchSemanticsNode().boundsInWindow
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        // 框的左緣中點就是 border.ui。
        assertEquals(MissyColors.borderUi.toArgb(), bitmap.getPixel(box.left.toInt(), box.center.y.toInt()))
    }

    private fun serverBody(body: String, namesPending: Boolean) {
        val current = api.draft!!
        val letter = current.lettersList.first().toBuilder().setParagraphs(0, letterParagraph { text = body })
        api.draft = current.toBuilder().setLetters(0, letter).setNamesPending(namesPending).build()
    }

    @Test
    fun App被殺再開打的字還在完成還是灰的() {
        seed()
        openMail()
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        openBody()
        bodyInput().performTextReplacement("打到一半就被關掉")
        compose.waitForIdle()
        awaitPresenter { repository.letterDraftText(letterId, LetterField.LETTER_FIELD_BODY) == "打到一半就被關掉" }

        // App 被殺：同一個資料庫、全新的資料入口與 presenter，畫面整個重建。
        reopen()
        openMail()
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        openBody()
        compose.waitForIdle()
        val text = bodyInput()
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        assertEquals("重開後打的字要還在", "打到一半就被關掉", text)
        compose.awaitDisabled(ACTION_BODY)
        assertTrue("沒網路不送任何東西", api.sentMutations.isEmpty())
    }

    @Test
    fun 斷網時信稿的再送一次是灰的() {
        seed()
        openMail()
        // 先做一筆被拒的信稿動作：雲端回版本衝突，補拉後停在「沒有送出」。
        api.conflictEveryThing = true
        openBody()
        bodyInput().performTextReplacement("會被拒絕的內文")
        compose.waitForIdle()
        compose.onAllNodesWithTag(ACTION_BODY)[0].performScrollTo().performClick()
        awaitPresenter { editor.onlineLetterAction(letterId) != null }
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        api.conflictEveryThing = false
        awaitPresenter { presenter.ui.value.draft?.letterSync?.get(letterId)?.state == MutationSyncStateUi.REJECTED }
        compose.waitUntilAtLeastOneExists(hasText("再送一次") and hasClickAction(), 10_000)

        // 有網路：亮著。
        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0]
            .performScrollTo()
            .assertIsEnabled()

        // 斷網：同一個入口變灰（亮著 ⇔ 資料層現在收得下）。
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        awaitPresenter { !repository.canRetryRejected(presenter.ui.value.draft!!.letterSync.getValue(letterId).clientMutationId!!) }
        compose.awaitScreen(hasText("再送一次") and hasClickAction() and isNotEnabled())
        compose.onAllNodes(hasText("再送一次") and hasClickAction())[0].assertIsNotEnabled()
    }

    @Test
    fun 同一次選多個附件都要送出不能只收第一個() {
        seed()
        openMail()
        // 選擇器一次選 a.pdf 和 b.pdf：兩個都要算數，不能第二個被拒就消失。
        presenter.addAttachment(letterId, "att_a", "a.pdf", 20L)
        presenter.addAttachment(letterId, "att_b", "b.pdf", 30L)
        compose.waitForIdle()
        val names = presenter.ui.value.draft!!.letters.single().attachments.map { it.name }
        assertTrue("選了 a.pdf + b.pdf，畫面只有 $names", names.containsAll(listOf("a.pdf", "b.pdf")))
        awaitPresenter {
            presenter.ui.value.draft!!.letters.single().attachments.count { it.name in setOf("a.pdf", "b.pdf") } == 2
        }
        // 還在等復原的這一小段時間，上傳附件仍是亮的：再選檔案會併進同一批（亮著 ⇔ 會收下）。
        compose.awaitEnabled(ACTION_ADD)

        // 兩份都送出去：雲端收下兩筆、本機也留兩份。
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        val sent = api.sentMutations.count { it.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.LETTER_ATTACHMENT }
        assertEquals("同一次選的每個檔案都要送出", 2, sent)
        awaitPresenter {
            val stored = api.draft!!.lettersList.single().attachmentsList.map { it.fileName }
            stored.containsAll(listOf("a.pdf", "b.pdf"))
        }
        assertTrue("畫面上兩份都在", presenter.ui.value.draft!!.letters.single().attachments.map { it.name }.containsAll(listOf("a.pdf", "b.pdf")))
    }

    @Test
    fun 三個附件中途被拒時畫面要列出還沒送成的檔名() {
        seed()
        openMail()
        listOf("a", "b", "c").forEach { presenter.addAttachment(letterId, "att_$it", "$it.pdf", 20L) }
        compose.waitForIdle()
        // 第二個檔案被明確拒絕（額度用完）：第一個已收下，第三個還沒送。
        api.reviewRejectAt = 2
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        awaitPresenter {
            presenter.ui.value.draft?.letterSync?.get(letterId)?.state == MutationSyncStateUi.REJECTED
        }
        compose.waitForIdle()

        val texts = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.joinToString { it.text }
        val visible = texts.replace("⁠", "")
        assertTrue(
            "只寫「沒有送出」看不出哪個檔案沒成功：$visible",
            visible.contains("還沒送成：b.pdf、c.pdf"),
        )
    }

    @Test
    fun 信稿被拒後重開打的字還在() {
        seed()
        openMail()
        api.conflictEveryThing = true
        openBody()
        bodyInput().performTextReplacement("keep me")
        compose.waitForIdle()
        compose.onAllNodesWithTag(ACTION_BODY)[0].performScrollTo().performClick()
        awaitPresenter { editor.onlineLetterAction(letterId) != null }
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        api.conflictEveryThing = false
        awaitPresenter { presenter.ui.value.draft?.letterSync?.get(letterId)?.state == MutationSyncStateUi.REJECTED }

        // 被拒之後重開（記憶體裡的動作消失）：打的字要還在，不能只剩雲端原文。
        reopen()
        openMail()
        openBody()
        val text = bodyInput().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        assertEquals("keep me", text)
    }

    // ---------------------------------------------------------------- 測試資料

    private fun openMail() {
        presenter.openDraftById(draftId, DraftTab.Mail)
        compose.waitUntilAtLeastOneExists(hasTestTag(OPEN_BODY), 10_000)
        compose.waitForIdle()
    }

    /** 內文輸入框（T1Input 的 tag 在外框，可以打字的是裡面那個 BasicTextField）。 */
    private fun bodyInput() = compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true)[0]

    private fun openBody() {
        compose.onAllNodesWithTag(OPEN_BODY)[0].performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag(INPUT_BODY), 10_000)
        compose.waitForIdle()
    }

    /** 模擬 App 被殺再開：同一個資料庫，全新的編輯器、資料入口與 presenter。 */
    private fun reopen() {
        rebuild()
        shownPresenter.value = presenter
        generation++
        compose.waitForIdle()
    }

    private fun seed() {
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = workspace,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = now - 60_000,
                ended_at = now,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = now + 7L * 86_400_000,
                transcript_expires_at = now + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        val letter = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setLetterId(letterId)
            .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
            .setSubject("原本的主旨")
            .setRevision(1)
            .addParagraphs(letterParagraph { text = "原本的內文" })
            .addAttachments(
                letterAttachment {
                    attachmentId = "att_ui"
                    fileName = "舊檔.pdf"
                    sizeBytes = 10
                    state = AttachmentState.ATTACHMENT_STATE_PRESENT
                },
            )
            .build()
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
            .addLetters(letter)
            .build()
        vault.saveDraft(draft)
        api.draft = draft
    }

    private fun rebuild() {
        editor = DraftEditor(vault, api, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("letter-ui-")
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
        )
        presenter = T1Presenter(repository, auth, context, scope)
        dir.deleteRecursively()
    }

    private fun hasText(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace(' ', ' ').replace("⁠", "").contains(needle)
            }
        }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }

    private companion object {
        const val LINE_ID = "letter_ui_line"
        const val OPEN_BODY = "letter-open:BODY:letter_ui"
        const val ACTION_BODY = "letter-action:BODY:letter_ui"
        const val ACTION_ADD = "letter-action:ATTACHMENT_ADD:letter_ui"
        const val INPUT_BODY = "letter-body-input:letter_ui"
    }
}
