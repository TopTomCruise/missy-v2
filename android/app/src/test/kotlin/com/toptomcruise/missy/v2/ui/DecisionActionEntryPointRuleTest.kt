package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.undo
import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.MeddicFacet
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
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
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.MutationSyncState
import com.toptomcruise.missy.v2.data.state.RetryOutcome
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.facetEvidence
import com.toptomcruise.missy.v2.meddicFramework
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.localSourceRef
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * 票 #109（沿用 #108 退修第 1 條的寫法）：待查回答與建議決定的每一個畫面入口，都跟資料層同一個答案。
 *
 * 待查回答的每個入口都掛前綴 `pending-action:<KIND>:<pendingId>`（確認無誤／這場沒談到／
 * 不用再問／送出打的字），MEDDIC 卡片的右滑與 TalkBack 自訂動作是同一個節點
 * `pending-action-swipe:<pendingId>`。建議決定的兩個入口是 `suggestion-action:<KIND>:<suggestionId>`。
 *
 * 這條測試不手寫入口清單：把畫面上所有前綴節點列舉出來，逐一對照資料層那一個答案
 * （[MissyRepository.pendingActions]／[MissyRepository.suggestionActions]）：
 *
 *   節點可按 ⇔ availability.allows(kind, 打的字)
 *
 * 資料層那一側「亮著 ⇔ start 會收下」由 `DecisionActionRulePropertyTest` 與待辦共用同一個
 * [assertAvailabilityMatchesStart] 守；兩條合起來就是「入口可按 ⇔ 資料層會收下」。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DecisionActionEntryPointRuleTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()

    /** 可切換的送出失敗：離線那一刻的送出、重試都走同一條路。 */
    private var sendFails = false

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var cloud: CloudApi
    private lateinit var editor: DraftEditor
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private val workspace = "ws_rule"
    private val draftId = "draft_rule"
    private val pendingId = "pending_rule"
    private val letterId = "letter_rule"
    private val statement = "王副總說明年三月前要上線"
    private val typed = "王副總核准"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        cloud = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                if (sendFails) throw ApiException.network(java.io.IOException("離線"))
                return api.sendMutation(mutation)
            }
        }
        editor = DraftEditor(vault, cloud, clock, schedule = {}, timezone = { taipei.id })
        LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val auth = AuthRepository(cloud, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("decision-entry-rule-")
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
        compose.setContent { MissyTheme { T1App(presenter, onOpenSettings = {}) } }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ------------------------------------------------------------ 待查回答：卡片上的四個入口

    @Test
    fun `待查回答的每個入口_可按與資料層同一個答案`() {
        for (online in listOf(true, false)) {
            network.setOnline(online)
            seedDraft()
            openFillBox()
            compose.onNode(hasSetTextAction()).performTextReplacement(typed)
            compose.waitForIdle()
            assertPendingEntries("online=$online")
        }
    }

    @Test
    fun `待查回答送出中_每個入口都跟資料層同一個答案`() {
        network.setOnline(true)
        seedDraft()
        openFillBox()
        compose.onNode(hasSetTextAction()).performTextReplacement(typed)
        compose.waitForIdle()
        assertPendingEntries("送出前")

        // 資料層已經收下一筆（4 秒復原窗內）：同一題的每個入口都要一起變灰。
        val id = requireNotNull(repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, typed))
        awaitPresenter { repository.pendingActions(pendingId).text.not() }
        compose.waitForIdle()
        assertPendingEntries("送出中")
        assertTrue(repository.undo(id))
    }

    // ------------------------------------------------------------ 待查回答：MEDDIC 的滑動與 TalkBack

    @Test
    fun `MEDDIC 的右滑與自訂動作_跟資料層同一個答案`() {
        for (online in listOf(true, false)) {
            network.setOnline(online)
            seedDraft()
            presenter.openDraftById(draftId, DraftTab.Meddic)
            compose.waitUntilAtLeastOneExists(hasTestTag("pending-action-swipe:$pendingId"), 10_000)
            compose.waitForIdle()

            val availability = repository.pendingActions(pendingId)
            val node = compose.onNodeWithTag("pending-action-swipe:$pendingId").fetchSemanticsNode()
            val labels = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
            assertEquals(
                "online=$online：右滑入口的「確認無誤」要跟資料層同一個答案（自訂動作=$labels）",
                availability.confirm,
                "確認無誤" in labels,
            )

            // 更多選單是同一個動作的另一個入口：能不能按也要一樣。
            compose.onAllNodes(hasContentDescription("更多動作") and hasClickAction())[0].performScrollTo().performClick()
            compose.waitUntilAtLeastOneExists(confirmText(), 10_000)
            compose.waitForIdle()
            // 卡片右滑底層與選單各有一顆同樣的字：選單是最後畫上去的那一個。
            val row = compose.onAllNodes(confirmText()).fetchSemanticsNodes().last()
            assertEquals(
                "online=$online：更多選單的「確認無誤」要跟資料層同一個答案",
                availability.confirm,
                !row.config.contains(SemanticsProperties.Disabled),
            )
            presenter.openDraftById(draftId, DraftTab.Summary)
            compose.waitForIdle()
        }
    }

    // ------------------------------------------------------------ 再送一次：斷網時不能亮著

    @Test
    fun `再送一次的可按與資料層同一個答案：斷網時按不下去，連回來才亮`() {
        network.setOnline(true)
        seedDraft()
        // 離線那一刻的送出（不是被雲端拒）：列停在「沒有送出」，只留再送一次。
        sendFails = true
        val id = requireNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, typed),
        )
        clock.now += 4000L
        runBlocking { repository.flushOnlineDecisions() }
        assertEquals(MutationSyncState.REJECTED, runBlocking { repository.draft(draftId).first()!!.pendingSync.getValue(pendingId).state })

        for (online in listOf(false, true)) {
            sendFails = !online
            network.setOnline(online)
            awaitPresenter { presenter.ui.value.sync.online == online }
            openFillBox()
            val retry = retryNode()
            val enabled = !retry.config.contains(SemanticsProperties.Disabled)
            assertEquals(
                "online=$online：再送一次可按=$enabled 但資料層 canRetryRejected=${repository.canRetryRejected(id)}",
                repository.canRetryRejected(id),
                enabled,
            )
            val outcome = runBlocking { repository.retryRejected(id) }
            if (enabled) {
                assertTrue("亮著就要收下：$outcome", outcome is RetryOutcome.Retried)
                return
            }
            assertEquals("灰著就要拒收：$outcome", RetryOutcome.Failed, outcome)
        }
    }

    private fun retryNode(): androidx.compose.ui.semantics.SemanticsNode {
        val matcher = SemanticsMatcher("再送一次") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "") == "再送一次" }
        } and hasClickAction()
        compose.waitUntilAtLeastOneExists(matcher, 10_000)
        return compose.onAllNodes(matcher)[0].fetchSemanticsNode()
    }

    // ------------------------------------------------------------ 斷言

    private fun assertPendingEntries(label: String) {
        val pending = presenter.ui.value.draft?.pending?.singleOrNull()
        assertTrue("$label：畫面上要有一張待查卡", pending != null)
        val availability = repository.pendingActions(pendingId)
        assertEquals("$label：畫面顯示的可用性要跟資料層同一個答案", availability, presenter.ui.value.draft!!.pendingActions[pendingId])

        val entries = compose.onAllNodes(tagPrefix(PENDING_PREFIX)).fetchSemanticsNodes()
        assertTrue("$label：至少要列舉到一個入口", entries.isNotEmpty())
        for (node in entries) {
            val tag = node.config[SemanticsProperties.TestTag]
            val kind = pendingKind(tag)
            val enabled = !node.config.contains(SemanticsProperties.Disabled)
            assertEquals(
                "$label：$tag 可按=$enabled 但資料層 allows($kind)=${availability.allows(kind, typed)}",
                availability.allows(kind, typed),
                enabled,
            )
        }
    }

    private fun pendingKind(tag: String): PendingAnswerKind {
        val name = tag.removePrefix(PENDING_PREFIX).substringBefore(':')
        return requireNotNull(
            listOf(
                PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM to "CONFIRM",
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT to "TEXT",
                PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED to "NOT_DISCUSSED",
                PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN to "NEVER_ASK_AGAIN",
            ).firstOrNull { it.second == name }?.first,
        ) { "入口標記要看得出答案種類：$tag" }
    }

    /** 畫面上的「確認無誤」中間夾了 word joiner：用開頭比對，不背那個字元。 */
    private fun confirmText(): SemanticsMatcher =
        SemanticsMatcher("文字開頭是「確認無」") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.startsWith("確認無") }
        }

    private fun tagPrefix(prefix: String): SemanticsMatcher =
        SemanticsMatcher("testTag 前綴 $prefix") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }

    // ------------------------------------------------------------ 測試資料

    private fun openFillBox() {
        presenter.openDraftById(draftId, DraftTab.Summary)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("pending-open:$pendingId")).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasTestTag("pending-fill-input")).fetchSemanticsNodes().isNotEmpty()
        }
        // 同一個測試跑第二次時，卡片還停在輸入框那一段（session 記著）：直接用，不重按。
        if (compose.onAllNodes(hasTestTag("pending-fill-input")).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("pending-open:$pendingId").performScrollTo().performClick()
        }
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 10_000)
        compose.waitForIdle()
    }

    private fun seedDraft() {
        // 上一輪的連網動作只在記憶體：能收回就收回、被拒就放棄，讓下一個情境從乾淨的卡開始。
        editor.onlinePendingAnswerFor(pendingId)?.let {
            if (!repository.undo(it.clientMutationId)) repository.discardRejected(it.clientMutationId)
        }
        presenter.backHome()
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
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(
                summary {
                    conclusion = "客戶有興趣"
                    points.add(
                        summaryPoint {
                            text = statement
                            this.pendingId = this@DecisionActionEntryPointRuleTest.pendingId
                            sourceRef = localSourceRef {
                                deviceId = "dev_test"
                                recordingId = "rec_$draftId"
                                startMs = 1_000
                                endMs = 2_000
                                localDigest = "digest"
                            }
                        },
                    )
                },
            )
            .setFramework(
                meddicFramework {
                    workspaceId = this@DecisionActionEntryPointRuleTest.workspace
                    frameworkId = "meddic"
                    name = "MEDDIC"
                    version = 1
                    facets.add(
                        MeddicFacet.newBuilder()
                            .setKey("M")
                            .setLabel("量化指標")
                            .setOrder(1)
                            .build(),
                    )
                },
            )
            .addPending(
                pendingQuestion {
                    workspaceId = this@DecisionActionEntryPointRuleTest.workspace
                    this.pendingId = this@DecisionActionEntryPointRuleTest.pendingId
                    this.draftId = this@DecisionActionEntryPointRuleTest.draftId
                    reason = "原話只說明年三月前"
                    status = PendingStatus.PENDING_STATUS_OPEN
                    revision = 2
                    questionKey = "launch_deadline"
                    confirmable = true
                },
            )
            .addEvidence(
                facetEvidence {
                    workspaceId = this@DecisionActionEntryPointRuleTest.workspace
                    evidenceId = "ev_m"
                    this.draftId = this@DecisionActionEntryPointRuleTest.draftId
                    facetKey = "M"
                    status = FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE
                    point = statement
                    this.pendingId = this@DecisionActionEntryPointRuleTest.pendingId
                    revision = 1
                },
            )
            .addLetters(
                letter {
                    workspaceId = this@DecisionActionEntryPointRuleTest.workspace
                    this.draftId = this@DecisionActionEntryPointRuleTest.draftId
                    this.letterId = this@DecisionActionEntryPointRuleTest.letterId
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    subject = "原本的主旨"
                    revision = 2
                },
            )
            .build()
        vault.saveDraft(draft)
        api.draft = draft
        presenter.openDraftById(draftId, DraftTab.Summary)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("pending-open:$pendingId")).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasTestTag("pending-fill-input")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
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
        const val PENDING_PREFIX = "pending-action:"
        const val SUGGESTION_PREFIX = "suggestion-action:"
    }
}
