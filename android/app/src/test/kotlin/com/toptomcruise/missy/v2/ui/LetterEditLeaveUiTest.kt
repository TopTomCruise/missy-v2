package com.toptomcruise.missy.v2.ui

import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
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
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/** 一封 Email 一封 LINE，走真的資料層與真的畫面（票 #356）。 */
@OptIn(ExperimentalTestApi::class)
abstract class LetterEditFixture {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    protected val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected val network = FakeNetwork()

    protected lateinit var vault: Vault
    protected lateinit var api: FakeCloudApi
    protected lateinit var repository: MissyRepository
    protected lateinit var presenter: T1Presenter

    private val workspace = "ws_edit_leave"
    private val draftId = "draft_edit_leave"
    protected val emailId = "letter_email"
    protected val lineId = "letter_line"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        build()
        seed()
        compose.setContent { MissyTheme { T1App(presenter, onOpenSettings = {}) } }
        presenter.openDraftById(draftId, DraftTab.Mail)
        compose.waitUntilAtLeastOneExists(hasTestTag("letter-open:SUBJECT:$emailId"), 10_000)
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    /** 兩封信上每一個改得到的欄位，現在存的是什麼。 */
    protected fun stored(): Map<String, String> {
        val email = vault.letter(emailId)!!
        val line = vault.letter(lineId)!!
        return mapOf(
            "email.subject" to email.subject,
            "email.to" to email.toList.joinToString { it.email },
            "email.body" to email.paragraphsList.joinToString("\n") { it.text },
            "line.body" to line.paragraphsList.joinToString("\n") { it.text },
        )
    }

    protected fun flushAll() {
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineActions() }
        compose.waitForIdle()
    }

    protected fun showMode(label: String) {
        // 走語意動作：捲動後分段控制可能停在固定頂欄底下，座標點擊會點到頂欄。
        compose.onAllNodes(hasText(label) and hasClickAction() and isTab)[0].performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    protected fun showTab(tab: DraftTab) {
        compose.onAllNodesWithTag("draft-tab:${tab.name}")[0].performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        await {
            val mail = compose.onAllNodesWithTag("letter-card:$emailId").fetchSemanticsNodes() +
                compose.onAllNodesWithTag("letter-card:$lineId").fetchSemanticsNodes()
            mail.isEmpty() == (tab != DraftTab.Mail)
        }
    }

    protected fun toBackgroundAndBack() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    protected fun open(tag: String) {
        tap(tag)
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 10_000)
        compose.waitForIdle()
    }

    protected fun tap(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.onAllNodesWithTag(tag)[0].performScrollTo().performClick()
        compose.waitForIdle()
    }

    protected fun openRecipients() {
        val add = "letter-add-recipient:$emailId"
        if (compose.onAllNodesWithTag(add).fetchSemanticsNodes().isNotEmpty()) {
            tap(add)
            compose.onAllNodes(hasText("直接輸入") and hasClickAction())[0].performClick()
            compose.waitForIdle()
        } else {
            tap("letter-open:TO:$emailId")
        }
    }

    protected fun input() = compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true)[0]

    protected fun typed(): String =
        input().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)!!.text

    protected fun type(value: String) {
        input().performTextReplacement(value)
        compose.waitForIdle()
    }

    protected fun assertNoEditor() {
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).assertCountEquals(0)
    }

    protected fun clipboard(): String =
        context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    protected fun hasText(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace(' ', ' ').replace("⁠", "").contains(needle)
            }
        }

    protected fun await(timeoutMs: Long = 10_000, what: () -> String = { "" }, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件 ${what()}", predicate())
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
        fun letter(id: String, channel: LetterChannel, body: String) = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setLetterId(id)
            .setChannel(channel)
            .setRevision(1)
            .addParagraphs(letterParagraph { text = body })
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
            .addLetters(
                letter(emailId, LetterChannel.LETTER_CHANNEL_EMAIL, "原本的內文")
                    .setSubject("原本的主旨")
                    .addTo(Recipient.newBuilder().setName("王小明").setEmail("ming@example.com")),
            )
            .addLetters(letter(lineId, LetterChannel.LETTER_CHANNEL_LINE, "原本的LINE"))
            .build()
        vault.saveDraft(draft)
        api.draft = draft
    }

    private fun build() {
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("letter-edit-leave-")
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

    protected class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun set(value: Boolean) { state.value = value }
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
}

enum class EditTarget(val field: String, val value: String, val original: String) {
    EmailSubject("email.subject", "新的主旨", "原本的主旨"),
    EmailBody("email.body", "新的內文", "原本的內文"),
    EmailTo("email.to", "other@example.com", "王小明"),
    LineBody("line.body", "新的LINE", "原本的LINE"),
}

enum class LeaveWay { Done, SummaryTab, OtherChannel, SystemBack, OtherField, Background, CopyThenTab }

/** 改哪一欄 × 怎麼離開 × 有沒有改字：每次只有正在編輯的那一欄會變，沒改字什麼都不送。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterEditLeaveUiTest(
    private val target: EditTarget,
    private val way: LeaveWay,
    private val changed: Boolean,
) : LetterEditFixture() {

    @Test
    fun 只有正在編輯的那一欄會變() = try {
        run()
    } catch (e: Throwable) {
        throw AssertionError("[$target $way 改字=$changed] ${e.message}", e)
    }

    private fun run() {
        val before = stored()
        openTarget()
        if (changed) type(target.value)

        leave()
        flushAll()
        if (changed) await(what = { "沒送出任何修改" }) { api.sentMutations.isNotEmpty() }
        flushAll()

        val expected = if (changed) before + (target.field to target.value) else before
        if (changed) await(what = { "要 $expected 實際 ${stored()}" }) { stored() == expected }
        assertEquals(expected, stored())
        assertEquals(api.sentMutations.map { it.route }.toString(), if (changed) 1 else 0, api.sentMutations.size)
    }

    private fun openTarget() {
        when (target) {
            EditTarget.EmailSubject -> open("letter-open:SUBJECT:$emailId")
            EditTarget.EmailBody -> open("letter-open:BODY:$emailId")
            EditTarget.EmailTo -> {
                openRecipients()
                compose.waitForIdle()
            }
            EditTarget.LineBody -> {
                showMode("LINE")
                open("letter-open:BODY:$lineId")
            }
        }
    }

    private fun leave() {
        val line = target == EditTarget.LineBody
        when (way) {
            LeaveWay.Done -> {
                val action = when (target) {
                    EditTarget.EmailSubject -> "SUBJECT:$emailId"
                    EditTarget.EmailBody -> "BODY:$emailId"
                    EditTarget.EmailTo -> "TO:$emailId"
                    EditTarget.LineBody -> "BODY:$lineId"
                }
                tap("letter-action:$action")
            }
            LeaveWay.SummaryTab -> showTab(DraftTab.Summary)
            LeaveWay.OtherChannel -> {
                showMode(if (line) "Email" else "LINE")
                assertNoEditor()
            }
            LeaveWay.SystemBack -> {
                compose.activityRule.scenario.onActivity { (it as ComponentActivity).onBackPressedDispatcher.onBackPressed() }
                await { compose.onAllNodesWithTag("letter-card:$emailId").fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithTag("letter-card:$lineId").fetchSemanticsNodes().isEmpty() }
            }
            // LINE 只有一欄：換到 Email 開主旨，等於「點了另一欄」。
            LeaveWay.OtherField -> {
                if (line) showMode("Email")
                when (target) {
                    EditTarget.EmailSubject -> tap("letter-open:BODY:$emailId")
                    else -> tap("letter-open:SUBJECT:$emailId")
                }
            }
            LeaveWay.Background -> toBackgroundAndBack()
            LeaveWay.CopyThenTab -> {
                if (line) {
                    tap("letter-copy:$lineId")
                } else {
                    tap("letter-more:$emailId")
                    compose.onAllNodes(hasText("複製全文") and hasClickAction())[0].performClick()
                    compose.waitForIdle()
                }
                // 「複製全文」只有主旨和內文，收件人那一格看得到整封被複製就好。
                val shown = when {
                    target == EditTarget.EmailTo -> "原本的內文"
                    changed -> target.value
                    else -> target.original
                }
                assertTrue("複製到的要是畫面上的字：${clipboard()}", clipboard().contains(shown))
                // 複製不收編輯框；接著切分頁才算離開。
                showTab(DraftTab.Summary)
            }
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}_{1}_改字{2}")
        fun cases(): List<Array<Any>> = EditTarget.entries.flatMap { target ->
            LeaveWay.entries.flatMap { way -> listOf(arrayOf<Any>(target, way, true), arrayOf<Any>(target, way, false)) }
        }
    }
}

/** 票上的實例與「資料層這一刻不收」的幾種情況。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterEditCrossTalkUiTest : LetterEditFixture() {

    @Test
    fun Email留著復原過的本機稿_改LINE切分頁_Email不動() {
        open("letter-open:BODY:$emailId")
        type("改了又收回的內文")
        tap("letter-action:BODY:$emailId")
        compose.onAllNodes(hasText("復原") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        assertEquals("改了又收回的內文", repository.letterDraftText(emailId, LetterField.LETTER_FIELD_BODY))
        flushAll()
        assertTrue("復原掉的不送：${api.sentMutations.map { it.route }}", api.sentMutations.isEmpty())

        showMode("LINE")
        open("letter-open:BODY:$lineId")
        type("我改的LINE")
        showTab(DraftTab.Summary)
        flushAll()
        await { api.sentMutations.isNotEmpty() }
        flushAll()

        await(what = { stored().toString() }) { stored()["line.body"] == "我改的LINE" }
        assertEquals("原本的內文", stored()["email.body"])
        assertEquals(1, api.sentMutations.size)
    }

    @Test
    fun 四秒內改完主旨又改內文就切分頁_畫面先顯示新內文_上一筆送完自動補上() {
        open("letter-open:SUBJECT:$emailId")
        type("新的主旨")
        open("letter-open:BODY:$emailId")
        type("新的內文")
        showTab(DraftTab.Summary)
        showTab(DraftTab.Mail)

        assertNoEditor()
        assertEquals("新的內文", shownBody())
        flushAll()
        await { stored()["email.subject"] == "新的主旨" }
        flushAll()
        await(what = { stored().toString() }) { stored()["email.body"] == "新的內文" }
        assertEquals("原本的LINE", stored()["line.body"])
    }

    @Test
    fun 排著的那一版又改過_只送最後那一版() {
        open("letter-open:SUBJECT:$emailId")
        type("新的主旨")
        open("letter-open:BODY:$emailId")
        type("第一版")
        showTab(DraftTab.Summary)
        showTab(DraftTab.Mail)
        open("letter-open:BODY:$emailId")
        type("第二版")
        flushAll()
        await { stored()["email.subject"] == "新的主旨" }
        flushAll()
        assertEquals("打到一半不自己送", "原本的內文", stored()["email.body"])
        assertEquals(1, api.sentMutations.size)
        assertEquals("第二版", typed())
        showTab(DraftTab.Summary)
        flushAll()
        await(what = { stored().toString() }) { stored()["email.body"] == "第二版" }
        assertEquals(2, api.sentMutations.size)
    }

    @Test
    fun 排著的改字_斷網不送_有網路再接著送() {
        open("letter-open:SUBJECT:$emailId")
        type("新的主旨")
        open("letter-open:BODY:$emailId")
        type("新的內文")
        showTab(DraftTab.Summary)
        // 第一筆送出的當下斷網：排著的那一筆不能開始。
        network.set(false)
        flushAll()
        await { stored()["email.subject"] == "新的主旨" }
        flushAll()
        assertEquals(1, api.sentMutations.size)
        network.set(true)
        flushAll()
        flushAll()
        await(what = { stored().toString() }) { stored()["email.body"] == "新的內文" }
        assertEquals(2, api.sentMutations.size)
    }

    private fun shownBody(): String = presenter.ui.value.draft!!.letters.first { it.id == emailId }
        .paragraphs.joinToString("\n") { it.text }

    @Test
    fun 斷網時切分頁再回來_打的字還在編輯框裡() {
        open("letter-open:BODY:$emailId")
        network.set(false)
        compose.waitForIdle()
        type("斷網打的字")
        showTab(DraftTab.Summary)
        showTab(DraftTab.Mail)

        assertEquals("斷網打的字", typed())
        flushAll()
        assertTrue(api.sentMutations.isEmpty())
        assertEquals("原本的內文", stored()["email.body"])
    }

    @Test
    fun 開系統檔案選取器不先送字_附件加得進去_回來接著打() {
        open("letter-open:BODY:$emailId")
        type("打到一半")
        tap("letter-action:ATTACHMENT_ADD:$emailId")
        toBackgroundAndBack()
        assertTrue("選檔中不送字", repository.letterDraftText(emailId, LetterField.LETTER_FIELD_BODY) == "打到一半")
        compose.activityRule.scenario.onActivity { activity ->
            val shadow = shadowOf(activity as Activity)
            val request = shadow.nextStartedActivityForResult
            shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(Uri.parse("content://files/quote.pdf")))
        }
        compose.waitForIdle()
        flushAll()
        await { api.sentMutations.isNotEmpty() }

        assertEquals("打到一半", typed())
        await { vault.letter(emailId)!!.attachmentsCount == 1 }
        assertEquals("原本的內文", stored()["email.body"])
    }
}
