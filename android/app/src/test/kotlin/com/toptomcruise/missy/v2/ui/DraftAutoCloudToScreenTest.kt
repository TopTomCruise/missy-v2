package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.TodoAutoState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * 票 #508 的完整串接：用真的 ApiClient 對本機 Worker 新建雲端草稿（假 LLM 固定輸出），
 * 存進 Vault 後由 T1Presenter + Compose 草稿畫面讀出，再從畫面回答分不出商機的待辦，
 * 確認雲端真的寫入。沒有 MISSY_LOCAL_CLOUD_URL 時略過（CI 會起本機雲端）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftAutoCloudToScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val cleanup = mutableListOf<() -> Unit>()
    private var scope: CoroutineScope? = null

    @After
    fun tearDown() {
        scope?.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
    }

    private fun collectTexts(node: SemanticsNode): List<String> = buildList {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        node.config.getOrNull(SemanticsProperties.EditableText)?.let { add(it.text) }
        node.children.forEach { addAll(collectTexts(it)) }
    }

    private fun textsUnder(tag: String): String {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        return collectTexts(node).joinToString("\n").replace("\u2060", "").replace('\u00A0', ' ')
    }

    private fun awaitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
            15_000,
        )
    }

    private fun awaitText(text: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("文字 $text") { node ->
                collectTexts(node).any { it.replace("\u2060", "").replace('\u00A0', ' ').contains(text) }
            },
            15_000,
        )
    }

    @Test
    fun 真雲端草稿到手機畫面_自動歸案與回答分不出商機() {
        val baseUrl = System.getenv("MISSY_LOCAL_CLOUD_URL") ?: System.getProperty("missy.localCloudUrl")
        assumeTrue("需要本機雲端 MISSY_LOCAL_CLOUD_URL", !baseUrl.isNullOrBlank())
        val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
        val workspace = "ws_dev_it_$suffix"
        val device = "device_it_$suffix"
        var token: String? = null
        val api = ApiClient(baseUrl!!, TokenProvider { token }, DeviceIdProvider { device })
        token = runBlocking { api.devSession(workspace) }

        val brand = runBlocking { api.createBrand("req_${suffix}_brand", "晴禾選品") }
        fun createDeal(id: String, name: String) = runBlocking {
            api.createDeal(
                brand.brandId,
                JSONObject()
                    .put(
                        "mutation",
                        JSONObject()
                            .put("workspace_id", workspace)
                            .put("client_mutation_id", id)
                            .put("entity_id", brand.brandId)
                            .put("base_revision", "0"),
                    )
                    .put("brand_id", brand.brandId)
                    .put("short_name", name)
                    .toString(),
            ).deal
        }
        val dealA = createDeal("cm_${suffix}_deal_a", "五店擴點")
        val dealB = createDeal("cm_${suffix}_deal_b", "品牌官網改版")

        val vault = Vault(testDatabase(), clock, { taipei })
        vault.saveDeal(dealA)
        vault.saveDeal(dealB)
        val network = object : NetworkMonitor {
            override val online: Flow<Boolean> = MutableStateFlow(true)
            override fun isOnlineNow(): Boolean = true
        }
        val runScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = runScope
        val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
        var counter = 0
        val deals = DealCoordinator(
            vault = vault,
            api = api,
            clock = clock,
            zone = { taipei },
            scheduleFlush = {},
            ids = ClientIds { "cm_cloud_${suffix}_${counter++}" },
            onNotice = { notices.tryEmit(it) },
        )
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val temp = TestDatabaseDirs.newDir("cloud-screen-")
        cleanup += { temp.deleteRecursively() }
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = CloudSession(workspace),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val repository = MissyRepository(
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
            deviceId = { device },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = runScope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
            cloudApi = api,
        )
        val presenter = T1Presenter(repository, auth, context, runScope, clock = clock, zone = taipei)

        val transcript = listOf(
            transcriptSegment {
                speakerLabel = "講者 1"
                startMs = 0
                endMs = 125_000
                text = "你們的欄位跟我們門市不太一樣"
            },
            transcriptSegment {
                speakerLabel = "講者 1"
                startMs = 258_000
                endMs = 266_000
                text = "總部這邊就能簽"
            },
        )
        // 1. 雲端真的新建一份已指定乙商機的草稿：自動歸案、待辦直接加入。
        val assigned = runBlocking {
            api.createDraft(
                recordingId = "rec_it_${suffix}_assigned",
                brandId = brand.brandId,
                transcript = transcript,
                startedAtMs = 1_765_000_000_000,
                timezone = "Asia/Taipei",
                durationMs = 600_000,
                segmentCount = 2,
                missingRanges = emptyList(),
                dealId = dealB.dealId,
            )
        }
        assertEquals(dealB.dealId, assigned.dealId)
        assertTrue(assigned.autoActionsEnabled)
        assertTrue(assigned.todosList.all { it.state == TodoState.TODO_STATE_ADDED && it.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED && it.dealId == dealB.dealId })
        vault.saveDraft(assigned)

        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
        presenter.openDraftById(assigned.draftId, DraftTab.Summary)
        awaitTag("draft-auto-summary")
        awaitText("Missy 加入的待辦")
        assertTrue(textsUnder("draft-auto-summary").contains("2 件已加入"))
        compose.onNodeWithTag("draft-auto-expand").performClick()
        compose.waitForIdle()
        awaitTag("draft-auto-details")
        assertTrue(textsUnder("draft-auto-details").contains("歸到 品牌官網改版"))

        // 2. 雲端新建一份只認得品牌、沒有整場商機的草稿：待辦留著，直接從畫面選商機。
        val unresolvedDraft = runBlocking {
            api.createDraft(
                recordingId = "rec_it_${suffix}_unresolved",
                brandId = brand.brandId,
                transcript = transcript,
                startedAtMs = 1_765_000_000_000,
                timezone = "Asia/Taipei",
                durationMs = 600_000,
                segmentCount = 2,
                missingRanges = emptyList(),
            )
        }
        assertEquals("", unresolvedDraft.dealId)
        assertTrue(unresolvedDraft.autoActionsEnabled)
        assertTrue(unresolvedDraft.todosList.all { it.state == TodoState.TODO_STATE_SUGGESTED && it.dealId.isBlank() })
        vault.saveDraft(unresolvedDraft)
        presenter.openDraftById(unresolvedDraft.draftId, DraftTab.Summary)
        awaitTag("draft-auto-unresolved:${unresolvedDraft.todosList[0].todoId}")
        awaitText("這幾件是哪個商機？")
        val choiceTag = "draft-auto-unresolved-deal:${unresolvedDraft.todosList[0].todoId}:${dealB.dealId}"
        awaitTag(choiceTag)
        compose.onNodeWithTag(choiceTag).performClick()
        compose.waitForIdle()

        val expectedTodoId = unresolvedDraft.todosList[0].todoId
        val deadline = System.currentTimeMillis() + 15_000
        var cloudDraft = unresolvedDraft
        while (System.currentTimeMillis() < deadline) {
            cloudDraft = runBlocking { api.getDraft(unresolvedDraft.draftId) }
            if (cloudDraft.todosList.first { it.todoId == expectedTodoId }.state == TodoState.TODO_STATE_ADDED) break
            Thread.sleep(100)
        }
        val cloudTodo = cloudDraft.todosList.first { it.todoId == expectedTodoId }
        assertEquals(TodoState.TODO_STATE_ADDED, cloudTodo.state)
        assertEquals(TodoAutoState.TODO_AUTO_STATE_ANSWERED, cloudTodo.autoState)
        assertEquals(dealB.dealId, cloudTodo.dealId)
        assertEquals("品牌官網改版", cloudTodo.dealShortName)
        awaitText("已歸到〈品牌官網改版〉並加入待辦")
    }

    private class CloudSession(private val workspaceId: String) : SessionAccess {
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
