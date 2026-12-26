package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperGateway
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReading
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

/** PR #470 審查重現測試：小 app 簽章不符或讀不到狀態時，設定頁即時通知不可顯示按了沒反應的按鈕。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GmailDoorbellSettingsReproTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-17T01:30:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun 小app簽章不符或讀不到時_設定頁即時通知不可出現按了沒反應的按鈕() {
        val vault = Vault(testDatabase(), clock, { taipei })
        val cloud = FakeCloudApi().apply {
            seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        }
        val session = object : SessionAccess {
            private var current: SessionPair? = SessionPair("tok", "ws_a")
            override fun session(): SessionPair? = current
            override fun deviceId(): String = "dev_test"
            override fun save(session: SessionPair) { current = session }
            override fun clear() { current = null }
            override fun markExpired() = Unit
            override fun expired(): Boolean = false
        }
        val auth = AuthRepository(cloud, session, { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("doorbell-ui-repro-")
        cleanup += { dir.deleteRecursively() }
        val repository = MissyRepository(
            vault = vault,
            editor = DraftEditor(vault, cloud, clock, schedule = {}),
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
            connectivity = object : NetworkMonitor {
                override val online: Flow<Boolean> = MutableStateFlow(true)
                override fun isOnlineNow(): Boolean = true
            },
            workspaceId = "ws_a",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            gmailApi = cloud,
        )

        val lookups = AtomicInteger(0)
        var openCalls = 0
        val readings = ArrayDeque(
            listOf(
                CompletableDeferred<RecorderHelperReading>(RecorderHelperReading.Untrusted),
                CompletableDeferred<RecorderHelperReading>(RecorderHelperReading.Unreadable),
            ),
        )
        val gateway = object : RecorderHelperGateway {
            override suspend fun lookup(): RecorderHelperReading {
                lookups.incrementAndGet()
                return readings.removeFirstOrNull()?.await() ?: RecorderHelperReading.Unreadable
            }

            override suspend fun openHelper(): Boolean {
                openCalls++
                return true
            }
        }

        val presenter = T1Presenter(
            repository = repository,
            auth = auth,
            context = context,
            scope = scope,
            clock = clock,
            callHelperGateway = gateway,
            zone = taipei,
        )

        compose.setContent {
            val ui by presenter.ui.collectAsState()
            MissyTheme {
                SettingsScreen(ui, presenter)
            }
        }

        presenter.openSettings()
        presenter.refreshCallHelper()
        await {
            presenter.ui.value.gmail.state == GmailConnectionStateUi.CONNECTED &&
                presenter.ui.value.callHelper.kind == CallHelperKind.UNAVAILABLE_UNTRUSTED
        }
        compose.waitForIdle()

        // 若畫面上出現按鈕，按下去就必須真的有反應（開啟小 app、重新確認、跳頁或顯示提示）。
        val buttons = compose.onAllNodes(hasTestTag("gmail-doorbell-open-helper")).fetchSemanticsNodes()
        if (buttons.isNotEmpty()) {
            val lookupsBefore = lookups.get()
            val openBefore = openCalls
            val screenBefore = presenter.ui.value.screen
            val noticeBefore = presenter.ui.value.notice
            compose.onNodeWithTag("gmail-doorbell-open-helper").performScrollTo().performClick()
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            val reacted = openCalls > openBefore ||
                lookups.get() > lookupsBefore ||
                presenter.ui.value.screen != screenBefore ||
                presenter.ui.value.notice != noticeBefore
            assertTrue(
                "UNAVAILABLE_UNTRUSTED 狀態下可見的「開啟錄音小 app」按鈕按了完全沒反應",
                reacted,
            )
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("condition not reached before timeout")
    }
}
