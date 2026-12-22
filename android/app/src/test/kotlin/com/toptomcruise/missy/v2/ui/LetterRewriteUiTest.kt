package com.toptomcruise.missy.v2.ui

import android.app.Application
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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertCountEquals
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionDecision
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.net.ApiException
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
import com.toptomcruise.missy.v2.letterParagraph
import kotlinx.coroutines.CompletableDeferred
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
 * 票 #343／#168：「請 Missy 改」從按下按鈕到看見結果、決定、復原。走真的資料層。
 * 「改寫中」與「有沒有新建議」只能由真的請求與存下的建議推出來。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LetterRewriteUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var cloud: RewriteCloud
    private lateinit var editor: DraftEditor
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private var generation by mutableIntStateOf(0)
    private val shownPresenter = mutableStateOf<T1Presenter?>(null)

    private val workspace = "ws_rewrite"
    private val draftId = "draft_rewrite"
    private val letterId = "letter_rewrite_ui"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        cloud = RewriteCloud(api)
        rebuild()
        shownPresenter.value = presenter
        compose.setContent {
            MissyTheme { key(generation) { shownPresenter.value?.let { T1App(it, onOpenSettings = {}) } } }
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
    fun 改寫中_寫改寫中且兩顆按鈕不能按() {
        seed()
        openMail()
        cloud.gate = CompletableDeferred()
        tap(SHORT)
        await { cloud.asks.isNotEmpty() }
        assertTrue("畫面要寫改寫中", shows("正在照「短一點」改寫"))
        compose.onAllNodesWithTag(SHORT)[0].assertIsNotEnabled()
        compose.onAllNodesWithTag(FORMAL)[0].assertIsNotEnabled()

        // 離開再進來，請求還在路上：照樣寫改寫中。
        leaveAndReturn()
        assertTrue("回來後仍在改寫中", shows("正在照「短一點」改寫"))
        compose.onAllNodesWithTag(SHORT)[0].assertIsNotEnabled()
        cloud.gate?.complete(Unit)
        await { shows("第 1 版改寫") }
    }

    @Test
    fun 改好了_顯示改好的內容可採用或保留_兩顆按鈕恢復() {
        seed()
        openMail()
        tap(FORMAL)
        await { shows("第 1 版改寫") }
        assertEquals("雲端只認這個代碼", listOf("more_formal"), cloud.asks)
        assertTrue(shows("Missy 照「語氣正式一點」改寫"))
        assertTrue("不能還寫改寫中", !shows("正在照"))
        compose.onAllNodesWithTag(accept(1))[0].assertIsEnabled()
        compose.onAllNodesWithTag(keep(1))[0].assertIsEnabled()
        compose.onAllNodesWithTag(SHORT)[0].assertIsEnabled()
        compose.onAllNodesWithTag(FORMAL)[0].assertIsEnabled()
    }

    @Test
    fun 失敗斷網逾時_回到可以按_看得到沒成功_原文不變() {
        seed()
        openMail()
        val failures = listOf(
            ApiException.network(java.io.IOException("offline")),
            ApiException.timeout(java.io.IOException("slow")),
            ApiException("bad_gateway", 502, "上游失敗"),
        )
        failures.forEachIndexed { index, failure ->
            cloud.failure = failure
            tap(SHORT)
            await { cloud.asks.size == index + 1 && presenter.ui.value.notice != null }
            await { shows("改寫沒有成功，原文沒有動") }
            assertTrue("不能還寫改寫中", !shows("正在照"))
            compose.onAllNodesWithTag(SHORT)[0].assertIsEnabled()
            assertEquals(listOf("您好：", "原本的內文"), vault.letter(letterId)!!.paragraphsList.map { it.text })
            presenter.clearNotice()
            compose.waitForIdle()
        }
    }

    @Test
    fun 還沒決定就離開或App重開_改好的內容還在仍可決定() {
        seed()
        openMail()
        tap(SHORT)
        await { shows("第 1 版改寫") }
        leaveAndReturn()
        assertTrue(shows("第 1 版改寫"))
        compose.onAllNodesWithTag(accept(1))[0].assertIsEnabled()

        rebuild()
        shownPresenter.value = presenter
        generation++
        openMail()
        await { shows("第 1 版改寫") }
        compose.onAllNodesWithTag(keep(1))[0].assertIsEnabled()
    }

    @Test
    fun 採用_四秒內可以復原() {
        seed()
        openMail()
        tap(SHORT)
        await { shows("第 1 版改寫") }
        tap(accept(1))
        await { vault.letter(letterId) != null && presenter.ui.value.draft!!.letters.single().paragraphs[1].text == "第 1 版改寫" }
        assertTrue("決定後建議收掉", compose.onAllNodesWithTag(accept(1)).fetchSemanticsNodes().isEmpty())
        undo()
        await { presenter.ui.value.draft!!.letters.single().paragraphs[1].text == "原本的內文" }
        await { compose.onAllNodesWithTag(accept(1)).fetchSemanticsNodes().isNotEmpty() }
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineDecisions() }
        assertTrue("復原後什麼都不送", api.sentMutations.isEmpty())
    }

    @Test
    fun 保留原文_四秒內可以復原() {
        seed()
        openMail()
        tap(SHORT)
        await { shows("第 1 版改寫") }
        tap(keep(1))
        await { compose.onAllNodesWithTag(keep(1)).fetchSemanticsNodes().isEmpty() }
        assertTrue(shows("保留你的原文"))
        undo()
        await { compose.onAllNodesWithTag(keep(1)).fetchSemanticsNodes().isNotEmpty() }
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineDecisions() }
        assertTrue("復原後什麼都不送", api.sentMutations.isEmpty())
    }

    @Test
    fun 再改一次_只看到新的那一版_決定後舊版不會再冒出來() {
        seed()
        openMail()
        tap(SHORT)
        await { shows("第 1 版改寫") }
        tap(FORMAL)
        await { shows("第 2 版改寫") }
        assertTrue("舊版退場", !shows("第 1 版改寫"))
        tap(keep(2))
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineDecisions() }
        leaveAndReturn()
        assertTrue("舊版不能再冒出來", !shows("第 1 版改寫") && !shows("第 2 版改寫"))
    }

    @Test
    fun 改稿中改好了_只出提示條_打的字不動_點了才看差異() {
        seed()
        openMail()
        cloud.gate = CompletableDeferred()
        tap(SHORT)
        await { cloud.asks.isNotEmpty() }
        openBody()
        bodyInput().performTextReplacement("我自己正在打的字")
        compose.waitForIdle()
        cloud.gate?.complete(Unit)
        await { shows("有新建議") }
        assertTrue("還沒點之前不攤開", !shows("第 1 版改寫"))
        val typed = bodyInput().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        assertEquals("我自己正在打的字", typed)
        compose.onAllNodes(hasText("有新建議") and hasClickAction())[0].performScrollTo().performClick()
        await { shows("第 1 版改寫") }
        assertEquals("我自己正在打的字", bodyInput().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    @Test
    fun 開著內文沒改字就採用_編輯框收起來_不會用舊字蓋回去() {
        seed()
        openMail()
        tap(SHORT)
        await { shows("第 1 版改寫") }
        openBody()
        tap(accept(1))
        await { presenter.ui.value.draft!!.letters.single().paragraphs[1].text == "第 1 版改寫" }
        compose.onAllNodesWithTag(INPUT_BODY).assertCountEquals(0)
    }

    @Test
    fun 只有一段的信也改得到_採用後內文換掉() {
        seed(listOf("只有這一段。"))
        openMail()
        tap(SHORT)
        await { shows("第 1 版改寫") }
        assertTrue("要拿整段原文去改", shows("只有這一段。"))
        tap(accept(1))
        // 還在 4 秒窗內：按下的當下畫面就要換成新句子。
        await { presenter.ui.value.draft!!.letters.single().paragraphs.map { it.text } == listOf("第 1 版改寫") }
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineDecisions() }
        await { vault.letter(letterId)!!.paragraphsList.map { it.text } == listOf("第 1 版改寫") }
    }

    // ---------------------------------------------------------------- 操作

    private fun tap(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.onAllNodesWithTag(tag)[0].performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun undo() {
        compose.onAllNodes(hasText("復原") and hasClickAction())[0].performClick()
        compose.waitForIdle()
    }

    private fun leaveAndReturn() {
        presenter.backHome()
        compose.waitForIdle()
        openMail()
    }

    private fun openMail() {
        presenter.openDraftById(draftId, DraftTab.Mail)
        compose.waitUntilAtLeastOneExists(hasTestTag(SHORT), 10_000)
        compose.waitForIdle()
    }

    private fun openBody() {
        compose.onAllNodesWithTag(OPEN_BODY)[0].performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag(INPUT_BODY), 10_000)
        compose.waitForIdle()
    }

    private fun bodyInput() = compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true)[0]

    private fun shows(needle: String): Boolean =
        compose.onAllNodes(hasText(needle), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun hasText(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace(' ', ' ').replace("⁠", "").contains(needle)
            }
        }

    private fun await(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(50))
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    // ---------------------------------------------------------------- 測試資料

    private fun seed(paragraphs: List<String> = listOf("您好：", "原本的內文")) {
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
            .addAllParagraphs(paragraphs.map { value -> letterParagraph { text = value } })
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
        editor = DraftEditor(vault, cloud, clock, schedule = {})
        val auth = AuthRepository(cloud, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("letter-rewrite-")
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = cloud,
                uploader = SegmentUploader(cloud) { emptyList() },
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

    /**
     * 改寫照雲端 `readLetterField`：第 0 段＝整封內文，其餘拿那一段（沒有那一段就是空字串）；
     * 「怎麼改」只認 shorter／more_formal。
     */
    private class RewriteCloud(private val base: FakeCloudApi) : CloudApi by base {
        var gate: CompletableDeferred<Unit>? = null
        var failure: ApiException? = null
        val asks = mutableListOf<String>()
        private val made = mutableListOf<Suggestion>()

        /** 照雲端 `applySuggestionToLetter`：採用時把建議寫進那封信，補拉才拿得到同一份內容。 */
        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            val receipt = base.sendMutation(mutation)
            val suggestion = made.singleOrNull { it.suggestionId == mutation.entityId } ?: return receipt
            val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (decision.kind != SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) return receipt
            val draft = base.draft!!
            val at = draft.lettersList.indexOfFirst { it.letterId == suggestion.letterId }
            val letter = draft.getLetters(at).toBuilder()
            if (suggestion.paragraphIndex == 0) {
                letter.clearParagraphs().addParagraphs(letterParagraph { text = suggestion.proposedText })
            } else {
                letter.setParagraphs(suggestion.paragraphIndex, letterParagraph { text = suggestion.proposedText })
            }
            base.draft = draft.toBuilder().setLetters(at, letter).build()
            return receipt
        }

        override suspend fun rewrite(
            letterId: String,
            field: String,
            paragraphIndex: Int,
            ask: RewriteAsk,
            askName: String,
            clientMutationId: String,
        ): Suggestion {
            asks += askName
            gate?.await()
            failure?.let { throw it }
            val letter = base.draft!!.lettersList.single { it.letterId == letterId }
            val original = if (paragraphIndex > 0) {
                letter.paragraphsList.getOrNull(paragraphIndex)?.text.orEmpty()
            } else {
                letter.paragraphsList.joinToString("\n\n") { it.text }
            }
            val number = made.size + 1
            return Suggestion.newBuilder()
                .setWorkspaceId(letter.workspaceId)
                .setSuggestionId("sugg_$number")
                .setLetterId(letterId)
                .setBaseRevision(letter.revision)
                .setField(LetterField.LETTER_FIELD_BODY)
                .setParagraphIndex(paragraphIndex)
                .setOriginalText(original)
                .setProposedText("第 $number 版改寫")
                .setState(SuggestionState.SUGGESTION_STATE_PENDING)
                .setAsk(
                    when (askName) {
                        "shorter" -> RewriteAsk.REWRITE_ASK_SHORTER
                        "more_formal" -> RewriteAsk.REWRITE_ASK_MORE_FORMAL
                        else -> RewriteAsk.REWRITE_ASK_UNSPECIFIED
                    },
                )
                .build()
                .also { made += it }
        }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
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
        const val SHORT = "letter-rewrite:letter_rewrite_ui:short"
        const val FORMAL = "letter-rewrite:letter_rewrite_ui:formal"
        const val OPEN_BODY = "letter-open:BODY:letter_rewrite_ui"
        const val INPUT_BODY = "letter-body-input:letter_rewrite_ui"

        fun accept(n: Int) = "suggestion-action:ACCEPT:sugg_$n"
        fun keep(n: Int) = "suggestion-action:KEEP_ORIGINAL:sugg_$n"
    }
}
