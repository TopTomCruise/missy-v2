package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import com.toptomcruise.missy.v2.ChatProfileShow
import com.toptomcruise.missy.v2.ChatProfileUpdate
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileAudioResult
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.UserProfileField
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ProfileFakeCloud
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.profile.PcmSource
import com.toptomcruise.missy.v2.data.profile.ProfileRecorder
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import java.time.Duration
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

private val COMPANY = UserProfileField.USER_PROFILE_FIELD_COMPANY
private val SELLS = UserProfileField.USER_PROFILE_FIELD_SELLS
private val TARGET = UserProfileField.USER_PROFILE_FIELD_TARGET

/**
 * 票 #495：用說的、打的、錄的讓 Missy 記住使用者。走真的資料層與 T1Presenter；
 * 雲端用照規則的替身 [ProfileFakeCloud]，麥克風換成固定的一段聲音。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatProfileJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val api = ProfileFakeCloud()
    private val network = FakeNetwork()
    private val dir = TestDatabaseDirs.newDir("chat-profile-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val originalSource = ProfileRecorder.sourceFactory
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: MutableState<T1Presenter>

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        ProfileRecorder.sourceFactory = { OneSecondTone() }
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSession(), { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault)
    }

    @After
    fun tearDown() {
        if (::presenter.isInitialized) compose.runOnUiThread { presenter.value.cancelProfileRecording() }
        ProfileRecorder.sourceFactory = originalSource
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
        recordings().forEach { it.delete() }
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 用打的

    @Test
    fun 說一句就記住_卡片列出記得的_復原回到原狀() {
        modelSays(update(COMPANY to "鼎廚餐飲設備", SELLS to "商用廚房設備"))
        show()
        openChat()

        say("我在鼎廚餐飲設備，賣商用廚房設備")
        settle { count("記住了：公司、賣什麼") > 0 }

        assertEquals("鼎廚餐飲設備", api.profile.company)
        assertEquals("商用廚房設備", api.profile.sells)
        assertEquals(1, api.writes.size)
        assertSays("Missy 記得你什麼")
        assertSays("鼎廚餐飲設備")

        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("已復原") > 0 }

        assertEquals(UserProfile.getDefaultInstance(), api.profile)
        assertEquals(0, count("鼎廚餐飲設備", cardsOnly = true))
    }

    @Test
    fun 手機跟雲端說自己看得懂自我介紹() {
        var seen: ChatTurnRequest? = null
        api.base.base.chatModel = { seen = it; ChatTurnResponse.newBuilder().setReply("好。").build() }
        show()
        openChat()

        say("嗨")
        settle { count("好。") > 0 }

        assertTrue(seen!!.acceptsProfile)
    }

    @Test
    fun 問你記得我什麼_照存的四欄列出_不寫任何東西() {
        api.profile = UserProfile.newBuilder().setCompany("鼎廚").setSells("商用廚房設備").setTarget("連鎖餐飲").setOther("跑中部").build()
        modelSays(shows())
        show()
        openChat()

        say("你記得我什麼")
        settle { count("Missy 記得你什麼") > 0 }

        listOf("公司", "鼎廚", "賣什麼", "商用廚房設備", "最適合的客戶", "連鎖餐飲", "其他", "跑中部").forEach(::assertSays)
        assertTrue(api.writes.isEmpty())
        assertEquals(0, compose.onAllNodes(hasTag("chat-undo:")).fetchSemanticsNodes().size)
    }

    @Test
    fun 問兩次有兩張卡_改內容和用說的只留在最新那張() {
        modelSays(shows())
        show()
        openChat()
        say("你記得我什麼")
        settle { count("Missy 記得你什麼") == 1 }
        say("再講一次")
        settle { count("Missy 記得你什麼") == 2 }

        assertEquals(1, compose.onAllNodes(hasTag("profile-edit:")).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasTag("profile-record:")).fetchSemanticsNodes().size)
    }

    @Test
    fun 別處改過_整批沒改_卡片寫清楚想改成什麼() {
        modelSays(update(COMPANY to "鼎廚"))
        api.profile = UserProfile.newBuilder().setCompany("別台改的公司").build()
        show()
        openChat()

        say("我在鼎廚")
        settle { count("剛在別處改過") > 0 }

        assertEquals("別台改的公司", api.profile.company)
        assertSays("想改公司：鼎廚")
        assertEquals(0, compose.onAllNodes(hasTag("chat-undo:")).fetchSemanticsNodes().size)
    }

    @Test
    fun 回應掉了_再試一次_只生效一次() {
        modelSays(update(COMPANY to "鼎廚"))
        api.loseReplyOnce = true
        show()
        openChat()

        say("我在鼎廚")
        settle { count("沒記成") > 0 }
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("記住了：公司") > 0 }

        assertEquals("鼎廚", api.profile.company)
        assertEquals(2, api.writes.size)
        assertEquals(api.writes[0].clientMutationId, api.writes[1].clientMutationId)
    }

    @Test
    fun 復原前後面改過_不蓋掉() {
        modelSays(update(COMPANY to "鼎廚"))
        show()
        openChat()
        say("我在鼎廚")
        settle { count("記住了：公司") > 0 }

        api.profile = api.profile.toBuilder().setCompany("後來改的").build()
        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("沒有復原") > 0 }

        assertEquals("後來改的", api.profile.company)
    }

    // ---------------------------------------------------------------- 直接改字

    @Test
    fun 同音字直接在卡上改_儲存後可以復原() {
        api.profile = UserProfile.newBuilder().setCompany("頂廚").setSells("廚房設備").build()
        modelSays(shows())
        show()
        openChat()
        say("你記得我什麼")
        settle { count("頂廚") > 0 }

        compose.onNode(hasTag("profile-edit:")).performScrollTo().performClick()
        settle { exists("profile-input:0") }
        compose.onNodeWithTag("profile-save").assertIsNotEnabled()
        field(0).performTextReplacement("鼎廚")
        compose.onNodeWithTag("profile-save").performClick()
        settle { !exists("profile-input:0") && count("記住了：公司") > 0 }

        assertEquals("鼎廚", api.profile.company)
        assertEquals("廚房設備", api.profile.sells)
        assertEquals(listOf(COMPANY), api.writes.single().changesList.map { it.field })
        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("已復原") > 0 }
        assertEquals("頂廚", api.profile.company)
    }

    @Test
    fun 有沒存的字_關面板要先問() {
        modelSays(shows())
        show()
        openChat()
        say("你記得我什麼")
        settle { exists("chat-panel") && count("還沒有記下任何事。") > 0 }
        compose.onNode(hasTag("profile-edit:")).performScrollTo().performClick()
        settle { exists("profile-input:0") }

        field(0).performTextReplacement("鼎廚")
        compose.onNode(SemanticsMatcher("關閉") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("關閉") == true }).performClick()
        settle { count("要放棄變更嗎？") > 0 }
        compose.runOnUiThread { }
        compose.onNode(text("繼續編輯")).performClick()
        settle { count("要放棄變更嗎？") == 0 }

        assertTrue(exists("profile-input:0"))
        assertTrue(api.writes.isEmpty())
    }

    @Test
    fun 存的時候別處改過_先講一聲_看過再按一次就改成這次填的() {
        api.profile = UserProfile.newBuilder().setCompany("頂廚").build()
        modelSays(shows())
        show()
        openChat()
        say("你記得我什麼")
        settle { count("頂廚") > 0 }
        compose.onNode(hasTag("profile-edit:")).performScrollTo().performClick()
        settle { exists("profile-input:0") }
        api.profile = UserProfile.newBuilder().setCompany("別台改的").build()

        field(0).performTextReplacement("鼎廚")
        compose.onNodeWithTag("profile-save").performClick()
        settle { count("剛在別處改過") > 0 }
        assertEquals("別台改的", api.profile.company)
        assertSays("別台改的")

        compose.onNodeWithTag("profile-save").performClick()
        settle { !exists("profile-input:0") }
        assertEquals("鼎廚", api.profile.company)
    }

    @Test
    fun 超過兩千字_說清楚_不能存() {
        modelSays(shows())
        show()
        openChat()
        say("你記得我什麼")
        settle { count("還沒有記下任何事。") > 0 }
        compose.onNode(hasTag("profile-edit:")).performScrollTo().performClick()
        settle { exists("profile-input:0") }

        field(3).performScrollTo().performTextReplacement("字".repeat(2001))
        compose.waitForIdle()

        assertSays("合計最多 2,000 字，現在 2,001 字")
        compose.onNodeWithTag("profile-save").assertIsNotEnabled()
        field(3).performTextReplacement("字".repeat(2000))
        compose.onNodeWithTag("profile-save").assertIsEnabled()
    }

    // ---------------------------------------------------------------- 用說的

    @Test
    fun 用說的_聽到就記住_錄音刪掉() {
        api.hear = { heard(COMPANY to "鼎廚", TARGET to "連鎖餐飲") }
        record()

        settle { count("記住了：公司、最適合的客戶") > 0 }

        assertEquals("鼎廚", api.profile.company)
        assertEquals("連鎖餐飲", api.profile.target)
        assertEquals("送出的是 WAV", "RIFF", String(api.audio.single(), 0, 4, Charsets.US_ASCII))
        assertTrue("錄音該刪掉了：${recordings()}", recordings().isEmpty())
    }

    @Test
    fun 有一段聽不清楚_記下清楚的_另外問他() {
        api.hear = { heard(SELLS to "廚房設備").toBuilder().setQuestion("公司名稱我沒聽清楚，是哪一家？").build() }
        record()

        settle { count("公司名稱我沒聽清楚") > 0 }

        assertEquals("廚房設備", api.profile.sells)
    }

    @Test
    fun 送不出去_錄音留在手機_再送一次才刪() {
        var fail = true
        api.hear = {
            if (fail) throw ApiException("upstream_unavailable", 502, "現在聽不了，錄音還在手機上，可以再送一次。")
            heard(COMPANY to "鼎廚")
        }
        record()

        settle { count("現在聽不了") > 0 }
        assertEquals(1, recordings().size)
        assertTrue(api.writes.isEmpty())

        fail = false
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("記住了：公司") > 0 }
        assertEquals("鼎廚", api.profile.company)
        assertTrue(recordings().isEmpty())
    }

    @Test
    fun 沒聽到說話_什麼都不記_錄音可以刪() {
        api.hear = { UserProfileAudioResult.newBuilder().setHeard(false).build() }
        record()

        settle { count("沒聽到說話") > 0 }
        assertTrue(api.writes.isEmpty())
        assertEquals(1, recordings().size)

        compose.onNode(hasTag("profile-discard:")).performScrollTo().performClick()
        settle { count("沒聽到說話") == 0 }
        assertTrue(recordings().isEmpty())
    }

    @Test
    fun 按叉叉_這段不要_什麼都不送() {
        startRecording()

        compose.onNodeWithTag("profile-record-cancel").performClick()
        settle { !exists("profile-recording") }

        assertTrue(api.audio.isEmpty())
        assertTrue(recordings().isEmpty())
    }

    @Test
    fun 錄到一半離開App_停止收音_不自動送() {
        startRecording()

        compose.runOnUiThread { presenter.value.setForeground(false) }
        compose.runOnUiThread { presenter.value.setForeground(true) }
        settle { count("錄音中斷了") > 0 }

        assertTrue(!exists("profile-recording"))
        assertTrue(api.audio.isEmpty())
        assertEquals(1, recordings().size)
        assertSays("再送一次")
    }

    @Test
    fun 沒有麥克風權限_先要權限_給了才開始() {
        shadowOf(context).denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        var asked = 0
        show()
        presenter.value.requestMicrophone = { asked++ }
        openProfileCard()

        compose.onNode(hasTag("profile-record:")).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
        assertTrue(!exists("profile-recording"))

        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        compose.runOnUiThread { presenter.value.finishMicrophonePermission(true) }
        settle { exists("profile-recording") }
    }

    // ---------------------------------------------------------------- 小工具

    private fun change(pair: Pair<UserProfileField, String>): UserProfileChange =
        UserProfileChange.newBuilder().setField(pair.first).setValue(pair.second).build()

    /** 雲端聽懂「要改這幾欄」：原值是空的。 */
    private fun update(vararg fields: Pair<UserProfileField, String>): () -> ChatAction = {
        ChatAction.newBuilder().setAction("profile.update")
            .setProfileUpdate(ChatProfileUpdate.newBuilder().addAllChanges(fields.map(::change)))
            .build()
    }

    private fun shows(): () -> ChatAction = {
        ChatAction.newBuilder().setAction("profile.show").setProfileShow(ChatProfileShow.newBuilder().setProfile(api.profile)).build()
    }

    private fun modelSays(action: () -> ChatAction) {
        api.base.base.chatModel = { ChatTurnResponse.newBuilder().addActions(action()).build() }
    }

    private fun heard(vararg fields: Pair<UserProfileField, String>): UserProfileAudioResult =
        UserProfileAudioResult.newBuilder().setHeard(true).addAllChanges(fields.map(::change)).build()

    private fun openProfileCard() {
        modelSays(shows())
        openChat()
        say("你記得我什麼")
        settle { count("Missy 記得你什麼") > 0 }
    }

    private fun startRecording() {
        show()
        openProfileCard()
        compose.onNode(hasTag("profile-record:")).performScrollTo().performClick()
        settle { exists("profile-recording") && (ui().missy?.chat?.profileRecorder?.elapsedMs ?: 0) > 0 }
    }

    private fun record() {
        startRecording()
        compose.onNodeWithTag("profile-record-stop").performClick()
        compose.waitForIdle()
    }

    private fun recordings(): List<File> = File(context.filesDir, "profile-audio").walkTopDown().filter { it.isFile }.toList()

    private fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            MissyTheme { androidx.compose.runtime.key(presenter.value) { T1App(presenter.value) } }
        }
        compose.waitForIdle()
    }

    private fun ui() = presenter.value.ui.value

    private fun settle(predicate: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                // 收音畫面靠定時更新，替身時鐘要往前推。
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
                compose.waitForIdle()
                predicate()
            }
        }
        compose.waitForIdle()
        assertTrue("沒等到：chat=${ui().missy?.chat} notice=${ui().notice?.message}", predicate())
    }

    private fun openChat() {
        compose.runOnUiThread { presenter.value.openMissy() }
        settle { exists("chat-panel") }
    }

    private fun say(text: String) {
        compose.onNodeWithTag("chat-input").performTextInput(text)
        compose.onNodeWithTag("chat-send").performClick()
        compose.waitForIdle()
    }

    /** 「改內容」面板上第幾個欄位（標籤在外框上，打字要找裡面那一格）。 */
    private fun field(index: Int) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("profile-input:$index")))

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun hasTag(prefix: String) = SemanticsMatcher("testTag 開頭 $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private fun text(label: String) = SemanticsMatcher("文字 $label") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "") == label }
    }

    /** 畫面上看得到幾處這段字；排版用的不斷行字元不算。[cardsOnly]＝不算他自己打的那句。 */
    private fun count(text: String, cardsOnly: Boolean = false): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val mine = cardsOnly && node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("chat-profile-value:") != true
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            !mine && shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun assertSays(text: String) = assertTrue("畫面沒有：$text", count(text) > 0)

    private fun buildRepository(target: Vault) = MissyRepository(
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
        workspaceId = WORKSPACE,
        deviceId = { "dev_test" },
        auth = auth,
        recovery = RecordingRecovery(dir, target),
        scope = repositoryScope,
        zone = { java.time.ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { Long.MAX_VALUE / 4 },
        cloudApi = api,
        deals = DealCoordinator(vault = target, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope, clock = clock)
    }

    /** 一秒的聲音，之後安靜（讀到 0 個樣本）。 */
    private class OneSecondTone : PcmSource {
        private var left = 16_000

        override fun read(buffer: ShortArray): Int {
            val count = minOf(left, buffer.size)
            repeat(count) { buffer[it] = if (it % 40 < 20) 6_000 else -6_000 }
            left -= count
            return count
        }

        override fun release() = Unit
    }

    private class FakeSession : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", WORKSPACE)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
    }

    private companion object {
        const val WORKSPACE = "ws_test"
    }
}
