package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CompanyInfoCitation
import com.toptomcruise.missy.v2.CompanyInfoDraft
import com.toptomcruise.missy.v2.CompanyInfoSource
import com.toptomcruise.missy.v2.CompanyInfoSourceKind
import com.toptomcruise.missy.v2.CompanyInfoState
import com.toptomcruise.missy.v2.data.CompanyInfoFakeCloud
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 公司資料畫面測試共用：真的 Vault、MissyRepository、T1Presenter 與 CloudApi JSON 線路。 */
@OptIn(ExperimentalTestApi::class)
abstract class CompanyInfoUiHarness {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    protected val context: Application = ApplicationProvider.getApplicationContext()
    protected val clock = FixedClock(1_766_000_000_000L)
    protected val api = CompanyInfoFakeCloud()
    protected val network = OnlineMonitor()
    private val dir = TestDatabaseDirs.newDir("chat-company-info-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    protected lateinit var repository: MissyRepository
    protected lateinit var presenter: MutableState<T1Presenter>

    @Before
    fun setUp() {
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSessionStore(), { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault)
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
    }

    protected fun draft(category: String, content: String): CompanyInfoDraft =
        CompanyInfoDraft.newBuilder()
            .setCategory(category)
            .setContent(content)
            .setSource(
                CompanyInfoSource.newBuilder()
                    .setKind(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_PASTE)
                    .setLabel("貼上的文字")
                    .setDate("2026-12-29")
                    .setExcerpt(content),
            )
            .build()

    protected fun activeCount() = api.store.count { it.item.state == CompanyInfoState.COMPANY_INFO_STATE_ACTIVE }

    protected fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            MissyTheme { androidx.compose.runtime.key(presenter.value) { T1App(presenter.value) } }
        }
        compose.waitForIdle()
    }

    protected fun reopen() {
        compose.runOnUiThread {
            repository = buildRepository(vault)
            presenter.value = newPresenter()
        }
        compose.waitForIdle()
    }

    protected fun openChat() {
        compose.runOnUiThread { presenter.value.openMissy() }
        settle { exists("chat-panel") }
    }

    protected fun say(text: String) {
        compose.onNodeWithTag("chat-input").performTextInput(text)
        compose.onNodeWithTag("chat-send").performClick()
        compose.waitForIdle()
    }

    protected fun settle(predicate: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate()
        }
        compose.waitForIdle()
    }

    protected fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    protected fun hasTag(prefix: String) = SemanticsMatcher("testTag 開頭 $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    protected fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    protected fun buildRepository(target: Vault, workspace: String = WORKSPACE) = MissyRepository(
        vault = target,
        editor = DraftEditor(target, api, clock, schedule = {}),
        processor = ProcessingCoordinator(
            vault = target,
            api = api,
            uploader = SegmentUploader(api) { emptyList() },
            clock = clock,
            timezone = { "Asia/Taipei" },
            onDraftReady = {},
        ),
        clock = clock,
        appContext = context,
        connectivity = network,
        workspaceId = workspace,
        deviceId = { "dev_test" },
        auth = auth,
        recovery = RecordingRecovery(dir, target),
        scope = repositoryScope,
        zone = { ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { Long.MAX_VALUE / 4 },
        cloudApi = api,
        deals = DealCoordinator(vault = target, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope, clock = clock)
    }

    protected class OnlineMonitor : NetworkMonitor {
        protected val flow = MutableStateFlow(true)
        override val online: Flow<Boolean> = flow
        override fun isOnlineNow(): Boolean = flow.value
        fun set(value: Boolean) { flow.value = value }
    }

    private class FakeSessionStore : SessionAccess {
        private var current: SessionPair? = SessionPair("tok_test", WORKSPACE)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) { current = session }
        override fun clear() { current = null }
    }

    protected companion object {
        const val WORKSPACE = "ws_ci_journey"
    }
}
