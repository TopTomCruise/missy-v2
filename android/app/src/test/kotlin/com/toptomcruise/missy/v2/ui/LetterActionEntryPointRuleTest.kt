package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.editLetterField
import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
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
 * 票 #110 的通則：畫面上每一個信稿入口都被同一條「可按 ⇔ 資料層會收下」列舉到。
 *
 * 入口都掛 `letter-action:<KIND>:<letterId>[:<attachmentId>]`：改字欄位的「完成」、
 * 上傳附件、移除附件（LINE 卡片的「完成」也是同一個前綴）。這條測試不手寫入口清單：
 * 把畫面上所有這個前綴的節點列舉出來，逐一對照資料層那一個答案 [MissyRepository.letterActions]：
 *
 *   節點可按 ⇔ `letterActionAvailability.allows(kind, attachmentId)`
 *
 * 資料層那一側「亮著 ⇔ start 會收下」由 `LetterOnlineActionTest` 的同一份檢查守；合起來就是
 * 「入口可按 ⇔ 資料層會收下」。新增入口忘記接 availability 時，這裡會紅。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LetterActionEntryPointRuleTest {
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

    private val workspace = "ws_letter_rule"
    private val draftId = "draft_letter_rule"
    private val letterId = "letter_email_rule"
    private val lineId = "letter_line_rule"
    private val attachmentId = "att_rule"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        rebuild()
        compose.setContent { MissyTheme { T1App(presenter, onOpenSettings = {}) } }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun `草稿信稿的每一個入口_可按與資料層同一個答案`() {
        for (online in listOf(true, false)) {
            network.setOnline(online)
            seed()
            // 還沒開編輯：上傳附件與既有的移除附件的入口就在畫面上。
            assertEntries("線上=$online（未開編輯）")
            for (open in listOf(OPEN_TO, OPEN_SUBJECT)) {
                openField(open)
                assertEntries("線上=$online（$open）")
            }
            // LINE 卡片的「完成」也是同一個答案（還沒切去 LINE 前，內文這一欄還沒開）。
            presenter.setMailMode(MailMode.Line)
            compose.waitForIdle()
            openField(OPEN_LINE_BODY)
            assertEntries("線上=$online（LINE）")
            presenter.setMailMode(MailMode.Email)
            compose.waitForIdle()
            assertEntries("線上=$online（$OPEN_BODY）")
        }
    }

    @Test
    fun `有動作在路上或被拒時_每個入口都跟資料層同一個答案`() {
        network.setOnline(true)
        seed()
        openMail()
        // 等復原中的一筆：這封信先不再排第二個動作。
        val waiting = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        awaitPresenter { !repository.letterActions(letterId).editable }
        for (open in listOf(OPEN_TO, OPEN_SUBJECT, OPEN_BODY)) {
            openField(open)
            assertEntries("等復原（$open）")
        }
        assertTrue(repository.undo(waiting))
        awaitPresenter { repository.letterActions(letterId).editable }

        // 被拒停住：回到雲端內容，只留重試與放棄，入口全部變灰。
        api.conflictEveryThing = true
        val rejected = requireNotNull(repository.letterActionOnline(letterId, LetterActionKind.SUBJECT, text = "新的主旨"))
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        awaitPresenter { !repository.letterActions(letterId).editable }
        openField(OPEN_SUBJECT)
        assertEntries("被拒（$OPEN_SUBJECT）")

        // 放棄之後回到雲端內容，入口就跟著有同一個答案（這一欄還開著，不必再點一次）。
        assertTrue(repository.discardRejected(rejected))
        awaitPresenter { repository.letterActions(letterId).editable }
        assertEntries("放棄後（$OPEN_SUBJECT）")
    }

    @Test
    fun `升級前留在佇列的舊列還在等_新入口先不亮`() {
        network.setOnline(true)
        seed()
        openMail()
        // 升級前就是這樣把意圖寫進佇列；舊列照原順序送完之前，新的路不插隊。
        requireNotNull(editor.editLetterField(letterId, LetterField.LETTER_FIELD_SUBJECT, "舊列主旨"))
        awaitPresenter { !repository.letterActions(letterId).editable }
        for (open in listOf(OPEN_SUBJECT, OPEN_BODY)) {
            openField(open)
            assertEntries("舊列等待中（$open）")
        }
    }

    // ---------------------------------------------------------------- 斷言

    /** 列舉畫面上所有 `letter-action:` 入口，逐一對照資料層的可用性。 */
    private fun assertEntries(label: String) {
        // 先等畫面真的換成資料層那一版：兩邊讀到同一個答案才斷言，不會抓到補拉進行中的舊值。
        awaitConsistent(label)
        assertEveryCardClickableIsTagged(label)
        val letter = requireNotNull(presenter.ui.value.draft?.letters?.firstOrNull { it.id == letterId }) { "$label：畫面上要有這封信" }
        val line = requireNotNull(presenter.ui.value.draft?.letters?.firstOrNull { it.id == lineId }) { "$label：畫面上要有 LINE 那一封" }
        assertEquals("$label：信稿顯示的可用性要跟資料層同一個答案", repository.letterActions(letterId), letter.actions)
        assertEquals("$label：LINE 顯示的可用性要跟資料層同一個答案", repository.letterActions(lineId), line.actions)

        val entries = compose.onAllNodes(tagPrefix("letter-action:")).fetchSemanticsNodes()
        assertTrue("$label：至少要列舉到一個入口", entries.isNotEmpty())
        for (node in entries) {
            val tag = node.config[SemanticsProperties.TestTag]
            val parts = tag.split(":")
            val kind = requireNotNull(LetterActionKind.entries.firstOrNull { it.name == parts.getOrNull(1) }) {
                "入口標記要看得出動作種類：$tag"
            }
            val id = parts.getOrNull(2).orEmpty()
            val attachment = parts.getOrNull(3).orEmpty()
            val expected = (if (id == lineId) line.actions else letter.actions).allows(kind, attachment)
            val enabled = !node.config.contains(SemanticsProperties.Disabled)
            assertEquals("$label：$tag 可按=$enabled 但資料層 allows=$expected", expected, enabled)
        }
    }

    /**
     * 卡片裡每一顆可點的節點都要標記自己是哪一種入口（票 #110 退修建議）：
     * 只查 `letter-action:` 的話，加一顆沒標記、永遠可按的按鈕照樣全綠。
     * 可點的節點往上找第一個 `letter-*` 標記，必須是下面這幾種；找不到就紅。
     */
    private fun assertEveryCardClickableIsTagged(label: String) {
        val allowed = listOf(
            "letter-open:", "letter-action:", "letter-more:", "letter-sync-", "letter-body-input:", "letter-rewrite:", "letter-copy:",
        )
        for (cardId in listOf(letterId, lineId)) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            // 另一封信的卡片可能根本沒出現在畫面上（Email／LINE 切換），這一輪就不算它。
            if (compose.onAllNodes(tagPrefix("letter-card:$cardId")).fetchSemanticsNodes().isEmpty()) continue
            val clickables = compose.onAllNodes(
                hasAnyAncestor(hasTestTag("letter-card:$cardId")) and hasClickAction(),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            assertTrue("$label：卡片 $cardId 要列舉到可點節點", clickables.isNotEmpty())
            val all = clickables.joinToString(" | ") { n ->
                "${n.config.getOrNull(SemanticsProperties.TestTag)}@${n.boundsInRoot.left.toInt()},${n.boundsInRoot.top.toInt()}" +
                    "${n.config.getOrNull(SemanticsProperties.Role)?.toString()?.let { " role=$it" }.orEmpty()}" +
                    "${n.config.getOrNull(SemanticsProperties.ContentDescription)?.let { " cd=$it" }.orEmpty()}" +
                    " keys=${n.config.joinToString { it.key.name }}"
            }
            for (node in clickables) {
                // 文字輸入框不是按鈕入口（打字的內容另外由本機稿與可用性守）。
                if (node.config.contains(androidx.compose.ui.semantics.SemanticsActions.SetText)) continue
                val tag = node.entryTagOrNull()
                assertTrue(
                    "$label：卡片 $cardId 裡的可點節點沒標記成入口（$tag，" +
                        "文字=${node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }}，" +
                        "祖先=${node.ancestorTags()}，id=${node.id}，範圍=${node.boundsInRoot}，全部=$all）",
                    tag != null && allowed.any { tag.startsWith(it) },
                )
            }
        }
    }

    private fun SemanticsNode.ancestorTags(): List<String> {
        val tags = mutableListOf<String>()
        var current: SemanticsNode? = parent
        while (current != null) {
            current.config.getOrNull(SemanticsProperties.TestTag)?.let { tags += it }
            current = current.parent
        }
        return tags
    }

    /** 往上找第一個 `letter-` 入口標記；文字輸入框的標記在外框，按鈕則在自己身上。 */
    private fun SemanticsNode.entryTagOrNull(): String? {
        var current: SemanticsNode? = this
        while (current != null) {
            val tag = current.config.getOrNull(SemanticsProperties.TestTag)
            if (tag != null && tag.startsWith("letter-")) return tag
            current = current.parent
        }
        return null
    }

    /**
     * 畫面的可用性與資料層同一個答案才往下走；補拉在背景跑時兩邊會差一輪，
     * 這一條等它收斂，不是放寬斷言（最後仍要求逐字相等）。
     */
    private fun awaitConsistent(label: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val shown = presenter.ui.value.draft
            val data = repository.letterActions(letterId)
            val dataLine = repository.letterActions(lineId)
            if (shown != null) {
                val ui = shown.letters.firstOrNull { it.id == letterId }?.actions
                val uiLine = shown.letters.firstOrNull { it.id == lineId }?.actions
                if (ui == data && uiLine == dataLine) return
            }
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("$label：畫面與資料層的可用性一直不同步")
            }
            Thread.sleep(10)
        }
    }

    private fun tagPrefix(prefix: String): SemanticsMatcher =
        SemanticsMatcher("testTag 前綴 $prefix") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }

    // ---------------------------------------------------------------- 測試資料

    private fun openMail() {
        presenter.openDraftById(draftId, DraftTab.Mail)
        compose.waitUntilAtLeastOneExists(hasTestTag(OPEN_BODY), 10_000)
        compose.waitForIdle()
    }

    /** 打開某一欄的編輯；入口可能有多個（每個段落都能點進內文），取第一個。 */
    private fun openField(tag: String) {
        try {
            compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        } catch (failure: Throwable) {
            val tags = compose.onAllNodes(tagPrefix("letter-")).fetchSemanticsNodes()
                .map { it.config.getOrNull(SemanticsProperties.TestTag) }
            throw AssertionError("找不到 $tag；現在畫面：$tags", failure)
        }
        compose.onAllNodes(hasTestTag(tag))[0].performScrollTo().performClick()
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
        val email = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setLetterId(letterId)
            .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
            .setSubject("原本的主旨")
            .setRevision(1)
            .addParagraphs(letterParagraph { text = "原本的內文" })
            .addAttachments(
                letterAttachment {
                    this.attachmentId = this@LetterActionEntryPointRuleTest.attachmentId
                    fileName = "舊檔.pdf"
                    sizeBytes = 10
                    state = AttachmentState.ATTACHMENT_STATE_PRESENT
                },
            )
            .build()
        val line = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setLetterId(lineId)
            .setChannel(LetterChannel.LETTER_CHANNEL_LINE)
            .setRevision(1)
            .addParagraphs(letterParagraph { text = "LINE 版本的訊息" })
            .build()
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
            .addLetters(email)
            .addLetters(line)
            .build()
        vault.saveDraft(draft)
        api.draft = draft
        // 從首頁重開：每一輪拿到的是新的 DraftSession，不會留著上一輪開到一半的欄位。
        presenter.backHome()
        compose.waitForIdle()
        presenter.openDraftById(draftId, DraftTab.Mail)
        compose.waitUntilAtLeastOneExists(hasTestTag(OPEN_BODY), 10_000)
        compose.waitForIdle()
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
        val auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("letter-rule-")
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
        const val OPEN_TO = "letter-open:TO:letter_email_rule"
        const val OPEN_SUBJECT = "letter-open:SUBJECT:letter_email_rule"
        const val OPEN_BODY = "letter-open:BODY:letter_email_rule"
        const val OPEN_LINE_BODY = "letter-open:BODY:letter_line_rule"
    }
}
