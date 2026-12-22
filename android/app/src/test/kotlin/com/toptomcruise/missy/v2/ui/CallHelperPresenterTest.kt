package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Handoff_receipt
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import com.toptomcruise.missy.v2.data.handoff.LastHandoffReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperGateway
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperProblem
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReport
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperState
import com.toptomcruise.missy.v2.data.handoff.RecorderSource
import com.toptomcruise.missy.v2.data.handoff.RecorderSourceKind
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 票 #183 的行為邊界：T1Presenter 對外的 ui/actions，助手查詢用替身，
 * 上次交接走真的本機 Vault 金庫；每個情境都從使用者看得到的狀態與副作用斷言。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CallHelperPresenterTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(at(2026, 12, 19, 14, 38))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private lateinit var gateway: FakeGateway

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        gateway = FakeGateway()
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
    fun `尚未取得回覆時是正在確認，不顯示 0 段或可用`() {
        val rig = rig("ws_a")
        val presenter = presenter(rig)

        val view = presenter.ui.value.callHelper

        assertEquals(CallHelperKind.CHECKING, view.kind)
        assertEquals("正在確認", view.pendingLabel)
        assertEquals("正在確認", view.lastLabel)
        assertEquals(4, view.sources.size)
        assertTrue(view.sources.all { it.value == "正在確認" })
        assertFalse(view.toString().contains("0\u00A0段"))
        assertFalse(view.toString().contains("可用"))
        assertEquals("正在確認", view.summaryLabel)
    }

    @Test
    fun `重新確認先回到正在確認，晚到的舊回應不覆蓋新結果也不補送`() {
        val rig = rig("ws_a")
        val first = CompletableDeferred<RecorderHelperReading>()
        val second = CompletableDeferred<RecorderHelperReading>()
        gateway.enqueue(first, second)
        val presenter = presenter(rig)

        presenter.recheckCallHelper()
        assertEquals(CallHelperKind.CHECKING, presenter.ui.value.callHelper.kind)
        presenter.recheckCallHelper()
        assertEquals(CallHelperKind.CHECKING, presenter.ui.value.callHelper.kind)

        second.complete(readyReport())
        await { presenter.ui.value.callHelper.kind == CallHelperKind.READY }
        assertEquals("0 段", normalized(presenter.ui.value.callHelper.pendingLabel))

        first.complete(RecorderHelperReading.NotInstalled)
        idle()
        assertEquals(CallHelperKind.READY, presenter.ui.value.callHelper.kind)
        assertEquals(2, gateway.lookups.get())
        assertTrue(shadowOf(context).broadcastIntents.none { it.action == HandoffProtocol.ACTION_RESEND })
    }

    @Test
    fun `回到前景重查保留已確認畫面，新結果回來才更新`() {
        val rig = rig("ws_a")
        gateway.enqueue(CompletableDeferred(readyReport()))
        val presenter = presenter(rig)
        presenter.refreshCallHelper()
        await { presenter.ui.value.callHelper.kind == CallHelperKind.READY }
        val settled = presenter.ui.value.callHelper

        val pending = CompletableDeferred<RecorderHelperReading>()
        gateway.enqueue(pending)
        presenter.refreshCallHelper()

        assertEquals(CallHelperKind.READY, presenter.ui.value.callHelper.kind)
        assertEquals(settled.lastLabel, presenter.ui.value.callHelper.lastLabel)
        assertEquals(settled.pendingLabel, presenter.ui.value.callHelper.pendingLabel)

        pending.complete(RecorderHelperReading.Untrusted)
        await { presenter.ui.value.callHelper.kind == CallHelperKind.UNAVAILABLE_UNTRUSTED }
        assertEquals("無法確認助手來源，請確認安裝的是 V2 版錄音助手。", presenter.ui.value.callHelper.body)
        assertTrue(shadowOf(context).broadcastIntents.none { it.action == HandoffProtocol.ACTION_RESEND })
    }

    @Test
    fun `下載助手與更新助手各開可關閉的說明面板，不開外部 App`() {
        val rig = rig("ws_a")
        gateway.enqueue(CompletableDeferred(RecorderHelperReading.NotInstalled))
        val presenter = presenter(rig)
        presenter.refreshCallHelper()
        await { presenter.ui.value.callHelper.kind == CallHelperKind.NOT_INSTALLED }
        presenter.openCallHelperPage()
        assertEquals(T1Screen.CallRecording, presenter.ui.value.screen)

        presenter.openCallHelperDownloadNotice()
        assertEquals(CallHelperSheetKind.DOWNLOAD_NOTICE, presenter.ui.value.callHelperSheet)
        assertEquals(CallHelperKind.NOT_INSTALLED, presenter.ui.value.callHelper.kind)
        assertEquals(0, gateway.openCalls)
        presenter.dismissCallHelperSheet()
        assertNull(presenter.ui.value.callHelperSheet)
        assertEquals(0, gateway.openCalls)

        gateway.enqueue(CompletableDeferred(RecorderHelperReading.UpdateRequired))
        presenter.recheckCallHelper()
        await { presenter.ui.value.callHelper.kind == CallHelperKind.UPDATE_REQUIRED }
        presenter.openCallHelperUpdateNotice()
        assertEquals(CallHelperSheetKind.UPDATE_NOTICE, presenter.ui.value.callHelperSheet)
        assertEquals(CallHelperKind.UPDATE_REQUIRED, presenter.ui.value.callHelper.kind)
        assertEquals(0, gateway.openCalls)
        presenter.dismissCallHelperSheet()
        assertNull(presenter.ui.value.callHelperSheet)
        assertEquals(0, gateway.openCalls)
    }

    @Test
    fun `需配對、不可用回報與可用可以開助手，簽章不符與讀不到不行`() {
        val rig = rig("ws_a")
        val presenter = presenter(rig)

        val openable = listOf(
            RecorderHelperReading.Report(
                RecorderHelperReport(
                    RecorderHelperState.SETUP_INCOMPLETE, null, 0, null, sources(),
                ),
            ),
            RecorderHelperReading.Report(
                RecorderHelperReport(
                    RecorderHelperState.UNAVAILABLE,
                    RecorderHelperProblem.PAIRING_LOST,
                    1,
                    at(2026, 12, 19, 13, 50),
                    sources(RecorderSourceKind.PHONE),
                ),
            ),
            readyReport(),
        )
        openable.forEach { reading ->
            gateway.enqueue(CompletableDeferred(reading))
            presenter.recheckCallHelper()
            await { presenter.ui.value.callHelper.kind != CallHelperKind.CHECKING }
            val before = gateway.openCalls
            presenter.openCallHelperApp()
            await { gateway.openCalls == before + 1 }
        }

        listOf(RecorderHelperReading.Untrusted, RecorderHelperReading.Unreadable).forEach { reading ->
            gateway.enqueue(CompletableDeferred(reading))
            presenter.recheckCallHelper()
            await { presenter.ui.value.callHelper.kind != CallHelperKind.CHECKING }
            val before = gateway.openCalls
            presenter.openCallHelperApp()
            idle()
            assertEquals("這個狀態只能重查，不可開助手", before, gateway.openCalls)
        }
    }

    @Test
    fun `開助手失敗時如實提示並重新確認`() {
        val rig = rig("ws_a")
        gateway.openResult = false
        gateway.enqueue(CompletableDeferred(readyReport()), CompletableDeferred(RecorderHelperReading.Untrusted))
        val presenter = presenter(rig)
        presenter.refreshCallHelper()
        await { presenter.ui.value.callHelper.kind == CallHelperKind.READY }
        presenter.openCallHelperPage()

        presenter.openCallHelperApp()

        await { presenter.ui.value.callHelper.kind == CallHelperKind.UNAVAILABLE_UNTRUSTED }
        assertEquals("無法開啟助手，請重新確認。", presenter.ui.value.notice?.message)
    }

    @Test
    fun `上次交接只讀本帳號最近一次 STORED 收據，拒絕收據不算`() {
        val rig = rig("ws_a")
        rig.vault.saveHandoffReceipt(receipt("h1", at(2026, 12, 19, 13, 40), "STORED", "rec_1", null))
        rig.vault.saveHandoffReceipt(receipt("h2", at(2026, 12, 19, 13, 55), "STORED", "rec_2", null))
        rig.vault.saveHandoffReceipt(receipt("h3", at(2026, 12, 19, 14, 10), "REJECTED", null, "BAD_AUDIO"))
        gateway.enqueue(CompletableDeferred(readyReport()))
        val presenter = presenter(rig)

        presenter.refreshCallHelper()

        await { presenter.ui.value.callHelper.kind == CallHelperKind.READY }
        assertEquals("今天 13:55", presenter.ui.value.callHelper.lastLabel)
    }

    @Test
    fun `查詢成功但沒有本帳號收據才寫還沒有交接`() {
        val rig = rig("ws_a")
        gateway.enqueue(CompletableDeferred(readyReport()))
        val presenter = presenter(rig)

        presenter.refreshCallHelper()

        await { presenter.ui.value.callHelper.kind == CallHelperKind.READY }
        assertEquals("還沒有交接", presenter.ui.value.callHelper.lastLabel)
    }

    @Test
    fun `換帳號立即清舊畫面並隔離晚到的回應與上個帳號的上次交接`() {
        val rigA = rig("ws_a")
        rigA.vault.saveHandoffReceipt(receipt("h_a", at(2026, 12, 19, 13, 40), "STORED", "rec_a", null))
        val rigB = rig("ws_b")
        val oldResponse = CompletableDeferred<RecorderHelperReading>()
        gateway.enqueue(
            CompletableDeferred(readyReport()),
            oldResponse,
            CompletableDeferred(RecorderHelperReading.NotInstalled),
        )
        val presenter = presenter(rigA)
        presenter.refreshCallHelper()
        await { presenter.ui.value.callHelper.kind == CallHelperKind.READY }
        assertEquals("今天 13:40", presenter.ui.value.callHelper.lastLabel)
        presenter.openCallHelperPage()
        assertEquals(T1Screen.CallRecording, presenter.ui.value.screen)

        presenter.refreshCallHelper()
        assertEquals(CallHelperKind.READY, presenter.ui.value.callHelper.kind)

        presenter.bind(rigB.repository)

        await { presenter.ui.value.callHelper.kind == CallHelperKind.NOT_INSTALLED }
        assertEquals(T1Screen.Home, presenter.ui.value.screen)
        assertNull(presenter.ui.value.callHelperSheet)
        assertEquals("還沒有交接", presenter.ui.value.callHelper.lastLabel)
        assertEquals("未安裝", presenter.ui.value.callHelper.summaryLabel)

        oldResponse.complete(readyReport())
        idle()
        assertEquals(CallHelperKind.NOT_INSTALLED, presenter.ui.value.callHelper.kind)
        assertEquals("還沒有交接", presenter.ui.value.callHelper.lastLabel)
        assertEquals(3, gateway.lookups.get())
    }

    @Test
    fun `前景重查換了狀態時，開著的說明面板一起收起`() {
        val rig = rig("ws_a")
        gateway.enqueue(CompletableDeferred(RecorderHelperReading.NotInstalled), CompletableDeferred(readyReport()))
        val presenter = presenter(rig)
        presenter.refreshCallHelper()
        await { presenter.ui.value.callHelper.kind == CallHelperKind.NOT_INSTALLED }
        presenter.openCallHelperPage()
        presenter.openCallHelperDownloadNotice()
        assertEquals(CallHelperSheetKind.DOWNLOAD_NOTICE, presenter.ui.value.callHelperSheet)

        presenter.refreshCallHelper()

        await { presenter.ui.value.callHelper.kind == CallHelperKind.READY }
        assertNull(presenter.ui.value.callHelperSheet)
    }

    @Test
    fun `切回設定頁保留已確認狀態並收起面板`() {
        val rig = rig("ws_a")
        gateway.enqueue(CompletableDeferred(RecorderHelperReading.UpdateRequired))
        val presenter = presenter(rig)
        presenter.refreshCallHelper()
        await { presenter.ui.value.callHelper.kind == CallHelperKind.UPDATE_REQUIRED }
        presenter.openSettings()
        presenter.openCallHelperPage()
        presenter.openCallHelperUpdateNotice()
        assertEquals(CallHelperSheetKind.UPDATE_NOTICE, presenter.ui.value.callHelperSheet)

        presenter.closeCallHelperPage()

        assertEquals(T1Screen.Settings, presenter.ui.value.screen)
        assertNull(presenter.ui.value.callHelperSheet)
        assertEquals("要更新", presenter.ui.value.callHelper.summaryLabel)
    }

    // ------------------------------------------------------------ helpers

    private class Rig(val vault: Vault, val auth: AuthRepository, val repository: MissyRepository)

    private fun rig(workspace: String): Rig {
        val vault = Vault(testDatabase(), clock, { taipei })
        val api = FakeCloudApi()
        val auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("call-helper-")
        cleanup += { dir.deleteRecursively() }
        val repository = MissyRepository(
            vault = vault,
            editor = DraftEditor(vault, api, clock, schedule = {}),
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
            connectivity = object : NetworkMonitor {
                override val online: Flow<Boolean> = MutableStateFlow(true)
                override fun isOnlineNow(): Boolean = true
            },
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            gmailApi = api,
        )
        return Rig(vault, auth, repository)
    }

    private fun presenter(rig: Rig): T1Presenter = T1Presenter(
        repository = rig.repository,
        auth = rig.auth,
        context = context,
        scope = scope,
        clock = clock,
        callHelperGateway = gateway,
        zone = taipei,
    )

    private class FakeGateway : RecorderHelperGateway {
        private val queue = ArrayDeque<CompletableDeferred<RecorderHelperReading>>()
        val lookups = java.util.concurrent.atomic.AtomicInteger()
        var openResult = true
        var openCalls = 0

        @Synchronized
        fun enqueue(vararg items: CompletableDeferred<RecorderHelperReading>) {
            items.forEach { queue.addLast(it) }
        }

        override suspend fun lookup(): RecorderHelperReading {
            val deferred = synchronized(this) {
                queue.removeFirstOrNull() ?: error("unexpected lookup without queued result")
            }
            lookups.incrementAndGet()
            return deferred.await()
        }

        override suspend fun openHelper(): Boolean {
            openCalls++
            return openResult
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

        override fun markExpired() = Unit
        override fun expired(): Boolean = false
    }

    private fun readyReport() = RecorderHelperReading.Report(
        RecorderHelperReport(
            RecorderHelperState.READY,
            null,
            0,
            null,
            sources(RecorderSourceKind.PHONE, RecorderSourceKind.LINE_CALL),
        ),
    )

    private fun sources(vararg enabled: RecorderSourceKind): List<RecorderSource> =
        RecorderSourceKind.entries.map { kind -> RecorderSource(kind, kind in enabled) }

    private fun receipt(
        id: String,
        receivedAt: Long,
        status: String,
        recordingId: String?,
        reason: String?,
    ) = Handoff_receipt(id, receivedAt, status, recordingId, reason)

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(taipei).toInstant().toEpochMilli()

    private fun idle() {
        val main = shadowOf(Looper.getMainLooper())
        repeat(10) {
            main.idle()
            Thread.sleep(5)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail("condition not reached before timeout")
    }

    private fun normalized(text: String): String = text.replace('\u00A0', ' ').replace("\u2060", "")
}
