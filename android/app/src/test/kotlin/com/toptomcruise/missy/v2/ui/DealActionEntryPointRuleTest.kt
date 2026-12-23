package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.undo
import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealAssignmentRetry
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
 * 票 #111（沿用 #108／#109 的寫法）：歸案卡（確認／改選／開新案）的每一個畫面入口，
 * 都跟資料層同一個答案。
 *
 * 入口標記：按鈕與改選列 `deal-action:<KIND>:<draftId 或案子 id>`、滑動與 TalkBack 自訂動作
 * 共用同一個節點 `deal-action-swipe:<draftId>`、重試圖示 `deal-assignment-retry`。
 *
 * 這條測試不手寫入口清單：把畫面上所有 `deal-action:` 前綴節點列舉出來，逐一對照
 * [MissyRepository.dealActions] 的 [com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability]：
 *
 *   節點可按 ⇔ availability.allows(kind, 打的名字)
 *
 * 資料層那一側「亮著 ⇔ start 會收下」由 `AssignmentOnlineTest.每一個燈號都跟start同一個答案`
 * （共用 `assertAvailabilityMatchesStart`）守；兩條合起來就是「入口可按 ⇔ 資料層會收下」。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealActionEntryPointRuleTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()

    private val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var deals: DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private var idCounter = 0
    private val brandId = "brand_qinghe"
    private val draftId = "draft_rule"
    private val dealA = "deal_wudian"
    private val dealB = "deal_web"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = DealFakeCloud()
        deals = DealCoordinator(
            vault = vault,
            api = api,
            clock = clock,
            zone = { taipei },
            scheduleFlush = { },
            ids = ClientIds { "cm_rule_${++idCounter}" },
            onNotice = { notices.tryEmit(it) },
        )
        editor = DraftEditor(
            vault = vault,
            api = api,
            clock = clock,
            schedule = {},
            timezone = { taipei.id },
            assignmentInFlight = { deals.hasAssignmentInFlight(it) },
            assignmentWaitingRetry = { deals.hasAssignmentWaitingRetry(it) },
        )
        val auth = AuthRepository(api, FakeSession("ws_rule"), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("deal-entry-rule-")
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
            workspaceId = "ws_rule",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
        )
        LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
            onDealReceipt = { mutation, result -> deals.applyReceipt(mutation, result) },
            onDealConflict = { mutation, result -> deals.onConflict(mutation, result) },
            onDealRejected = { mutation, revision -> deals.onRejected(mutation, revision) },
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

    // ------------------------------------------------------------ 按鈕與改選列

    @Test
    fun `歸案卡的每個入口_可按與資料層同一個答案`() {
        for (online in listOf(true, false)) {
            network.setOnline(online)
            seed()
            openDraft()
            assertEveryEntry("online=$online 確認與改選")
            assertPickerRows("online=$online 改選面板")
        }
    }

    @Test
    fun `開新案的建立鈕_打的名字對不對也要跟資料層同一個答案`() {
        network.setOnline(true)
        seed()
        openDraft()
        compose.openNewDealPanel()
        compose.waitUntilAtLeastOneExists(hasSetTextAction(), 10_000)
        for (name in listOf("通路聯名", "晴禾選品二零二七年全台門市導入與會員系統整合第二期")) {
            compose.onNode(hasSetTextAction()).performTextReplacement(name)
            compose.waitForIdle()
            assertEveryEntry("打的名字=$name")
        }
    }

    @Test
    fun `送出中就沒有可以再按一次的入口_資料層也不再收`() {
        network.setOnline(true)
        seed()
        openDraft()
        val id = requireNotNull(repository.confirmDraftDealOnline(draftId))
        compose.waitForIdle()
        // 卡片已經換成「已歸到」：畫面上沒有任何歸案入口可以再按一次。
        val actions = repository.dealActions(draftId)
        assertTrue("送出中三個動作都不收", !actions.confirm && !actions.pick && !actions.create)
        assertTrue(
            "送出中不該還留著可按的入口",
            compose.onAllNodes(tagPrefix(ENTRY_PREFIX)).fetchSemanticsNodes().isEmpty(),
        )
        assertEquals("資料層也不再收第二筆", null, repository.confirmDraftDealOnline(draftId))
        assertTrue("前提：這一輪確實有一筆在路上", deals.onlineAssignment(draftId)?.clientMutationId == id)
        assertTrue(repository.undo(id))
    }

    // ------------------------------------------------------------ 滑動與 TalkBack

    @Test
    fun `滑動與 TalkBack 自訂動作_跟資料層同一個答案`() {
        for (online in listOf(true, false)) {
            network.setOnline(online)
            seed()
            // 滑動入口要在面板收起時才在（展開面板時卡片滑動關掉，避免右滑誤確認）。
            openDraft()
            val own = repository.dealActions(draftId)
            val labels = compose.onNodeWithTag("deal-action-swipe:$draftId")
                .fetchSemanticsNode()
                .config.getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .map { it.label }
            assertEquals(
                "online=$online：右滑確認要跟資料層同一個答案（自訂動作=$labels）",
                own.confirm,
                "確認歸入" in labels,
            )
            // 左滑稍後是本機動作，不連網，永遠都在。
            assertTrue("online=$online：稍後要留著（自訂動作=$labels）", "稍後" in labels)
        }
    }

    // ------------------------------------------------------------ 重試圖示（票 #171）

    @Test
    fun `重試圖示的可按與資料層同一個答案_斷網時按不下去`() {
        network.setOnline(true)
        seed()
        openDraft()
        // 連上網但雲端連不到：送一次失敗，卡片回到原狀只留重試。
        api.offline = true
        val id = requireNotNull(repository.confirmDraftDealOnline(draftId))
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        awaitPresenter { repository.canRetryRejected(id) }
        compose.waitUntilAtLeastOneExists(hasTestTag("deal-assignment-retry"), 10_000)
        // 有重試列的時候也要一起列舉：多出來的重試圖示（`online-retry:` 之類）要在這裡被看到。
        assertEveryEntry("重試列")

        // 斷網：圖示要跟著按不下去（票 #171：只看 retrying 的話這裡會亮著）。
        network.setOnline(false)
        awaitPresenter { !repository.canRetryRejected(id) }
        compose.waitForIdle()
        assertRetryMirrorsData(id, label = "斷網")

        // 連回來才亮，而且亮著就要收下：同一個 id 重試真的送出去。
        api.offline = false
        network.setOnline(true)
        awaitPresenter { repository.canRetryRejected(id) }
        compose.waitForIdle()
        assertRetryMirrorsData(id, label = "連回來")
        assertEquals(DealAssignmentRetry.APPLIED, runBlocking { repository.retryDealAssignmentNow(id) })
        assertEquals(listOf(id, id), api.assignCalls.map { it.clientMutationId })
        assertEquals("雲端只生效一次", 1, api.appliedAssignments.size)
    }

    // ------------------------------------------------------------ 斷言

    private fun assertRetryMirrorsData(clientMutationId: String, label: String) {
        val node = compose.onNodeWithTag("deal-assignment-retry").fetchSemanticsNode()
        val enabled = !node.config.contains(SemanticsProperties.Disabled)
        assertEquals(
            "$label：重試圖示可按=$enabled 但資料層 canRetryRejected=" +
                "${repository.canRetryRejected(clientMutationId)}",
            repository.canRetryRejected(clientMutationId),
            enabled,
        )
    }

    /**
     * 卡片上「每一個可按的東西」都要有標記、而且分得出是哪一種入口。
     *
     * 不是只列 `deal-action:` 前綴：沒標記的按鈕、多出來的 `online-retry:` 圖示都按得到，
     * 卻不在清單裡，規則就守不住（退修第 1 輪「規範與安全」第 1 點）。所以從卡片根節點
     * 往下把所有可按節點（含自訂動作）列舉出來，種類未知就紅。
     */
    private fun assertEveryEntry(label: String) {
        val typed = typedName()
        val availability = repository.dealActions(draftId)
        val card = presenter.ui.value.draft!!.deal!!
        assertEquals("$label：畫面顯示的可用性要跟資料層同一個答案", availability, card.actions)

        val root = compose.onNodeWithTag("deal-action-swipe:$draftId").fetchSemanticsNode()
        val clickable = mutableListOf<SemanticsNode>()
        collectClickable(root, clickable)
        assertTrue("$label：至少要列舉到一個可按的東西", clickable.isNotEmpty())
        var checked = 0
        for (node in clickable) {
            val own = node.config.getOrNull(SemanticsProperties.TestTag)
            val description = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("/") { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString("/")
            // 文字輸入框的內層節點自己沒有標記，算在外層那個本機控制項裡；
            // 其他沒有自己標記的可按元素就是漏標，種類再怎麼看都看不出來。
            if (own == null) {
                assertTrue(
                    "$label：卡片上有沒標記的可按元素（$description，外層標記=${inheritedTag(node)}）",
                    inheritedTag(node) in LOCAL_TAGS,
                )
                continue
            }
            val tag = own
            when {
                tag.startsWith(ENTRY_PREFIX) -> {
                    val kind = entryKind(tag)
                    assertTrue("$label：$tag 的動作種類看不出來", kind != null)
                    checked++
                    val enabled = !node.config.contains(SemanticsProperties.Disabled)
                    assertEquals(
                        "$label：$tag 可按=$enabled 但資料層 allows($kind)=${availability.allows(kind!!, typed)}",
                        availability.allows(kind, typed),
                        enabled,
                    )
                }
                // 卡片標題是讀屏停得到的那一個節點，帶的是同一組滑動動作。
                tag == "deal-action-swipe:$draftId" || tag == "deal-label" -> {
                    checked++
                    val labels = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
                    assertEquals(
                        "$label：滑動與 TalkBack 的確認要跟資料層同一個答案（自訂動作=$labels）",
                        availability.confirm,
                        "確認歸入" in labels,
                    )
                    assertTrue("$label：稍後要留著（自訂動作=$labels）", "稍後" in labels)
                }
                tag == ASSIGNMENT_RETRY || tag == ASSIGNMENT_DISCARD || tag == CROSS_RETRY || tag == CROSS_DISCARD -> {
                    checked++
                    val sync = when (tag) {
                        ASSIGNMENT_RETRY, ASSIGNMENT_DISCARD -> card.assignment
                        else -> card.crossBrand
                    }
                    assertTrue("$label：$tag 出現就要有那一列狀態", sync != null)
                    val enabled = !node.config.contains(SemanticsProperties.Disabled)
                    // 重試跟資料層同一個答案（斷網不亮）；放棄不用連網，只看有沒有在重試。
                    val retry = tag == ASSIGNMENT_RETRY || tag == CROSS_RETRY
                    val expected = !sync!!.retrying && (!retry || sync.retryEnabled)
                    assertEquals("$label：$tag 可按=$enabled 但資料層說 $expected", expected, enabled)
                }
                tag in LOCAL_TAGS -> checked++
                else -> throw AssertionError("$label：卡片上有種類未知的可按元素 $tag（$description）")
            }
        }
        assertTrue("$label：入口標記要看得出動作種類", checked > 0)
    }

    private fun inheritedTag(node: SemanticsNode): String? {
        var current = node.parent
        while (current != null) {
            current.config.getOrNull(SemanticsProperties.TestTag)?.let { return it }
            current = current.parent
        }
        return null
    }

    private fun collectClickable(node: SemanticsNode, into: MutableList<SemanticsNode>) {
        val clickable = node.config.contains(SemanticsActions.OnClick) ||
            !node.config.getOrNull(SemanticsActions.CustomActions).isNullOrEmpty()
        if (clickable) into += node
        node.children.forEach { collectClickable(it, into) }
    }

    private fun entryKind(tag: String): DealAssignKind? {
        val name = tag.removePrefix(ENTRY_PREFIX).substringBefore(':')
        return when (name) {
            "CONFIRM" -> DealAssignKind.CONFIRM
            "PICK" -> DealAssignKind.PICK
            "NEW" -> DealAssignKind.NEW
            else -> null
        }
    }

    /** 卡片裡不歸連網送出管的控制項：本機動作（展開面板）與輸入框。 */
    private val LOCAL_TAGS = setOf(
        "deal-change",
        "deal-new-close",
        "deal-new-input",
        "deal-suggest",
        "deal-open-brand",
        "deal-restore-later",
    )

    private fun typedName(): String =
        presenter.ui.value.draft?.deal?.newDealName.orEmpty()

    private fun tagPrefix(prefix: String): SemanticsMatcher =
        SemanticsMatcher("testTag 前綴 $prefix") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }

    // ------------------------------------------------------------ 測試資料

    private fun openDraft() {
        presenter.openDraftById(draftId, DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasTestTag("deal-card"), 10_000)
        compose.waitForIdle()
    }

    /** 改選面板裡同品牌的案子列也是歸案入口：可按與資料層同一個答案。 */
    private fun assertPickerRows(label: String) {
        compose.onNodeWithTag("deal-change").performClick()
        compose.waitForIdle()
        val rows = compose.onAllNodes(tagPrefix("${ENTRY_PREFIX}PICK:")).fetchSemanticsNodes()
        assertTrue("$label：改選面板要列得出案子", rows.isNotEmpty())
        val allowed = repository.dealActions(draftId).allows(DealAssignKind.PICK, typedName())
        rows.forEach { row ->
            assertEquals("$label：面板案子列可按要跟資料層同一個答案", allowed, !row.config.contains(SemanticsProperties.Disabled))
        }
        compose.onNodeWithTag("brand-picker-dismiss").performClick()
        compose.waitForIdle()
    }

    private fun seed() {
        // 上一輪的連網動作只在記憶體：能收回就收回、被拒就放棄，讓下一個情境從乾淨的卡開始。
        deals.onlineAssignment(draftId)?.let {
            if (!repository.undo(it.clientMutationId)) repository.dismissDealAssignment(it.clientMutationId)
        }
        presenter.backHome()
        val dealAView = Deal.newBuilder()
            .setWorkspaceId("ws_rule")
            .setDealId(dealA)
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        val dealBView = dealAView.toBuilder().setDealId(dealB).setShortName("品牌官網改版").build()
        api.seedDeal(dealAView, listOf(dealFact("fact_a", brandId, "五店：第一階段展店範圍")))
        api.seedDeal(dealBView)
        vault.saveDeal(dealBView)
        val draft = dealLabelDraft(
            draftId = draftId,
            dealId = dealA,
            dealShortName = "五店擴點",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            suggestedShortName = "門市導入",
            brandId = brandId,
            brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draft)
        api.seedDraft(draft)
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

    private class FakeNetwork(online: Boolean = true) : NetworkMonitor {
        private val state = MutableStateFlow(online)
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
        const val ENTRY_PREFIX = "deal-action:"
        /** 兩條連網送出的狀態列：重試與放棄各一顆，標記固定（不能是任意 online-retry）。 */
        const val ASSIGNMENT_RETRY = "deal-assignment-retry"
        const val ASSIGNMENT_DISCARD = "deal-assignment-discard"
        const val CROSS_RETRY = "deal-cross-retry"
        const val CROSS_DISCARD = "deal-cross-discard"
    }
}
