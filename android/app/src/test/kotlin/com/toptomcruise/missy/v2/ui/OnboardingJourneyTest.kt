package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatBrandCreate
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatTodoAdd
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CompanyInfoDraft
import com.toptomcruise.missy.v2.UserProfileAudioResult
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.UserProfileField
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.OnboardingFakeCloud
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.onboarding.OnboardingStore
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
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
 * 票 #498：第一次打開 → 填一頁 → 首頁示範 → 第一個真客戶。走真的資料層、T1Presenter 和畫面；
 * 雲端用 [OnboardingFakeCloud]，麥克風換成固定的一段聲音。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class OnboardingJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val api = OnboardingFakeCloud()
    private val network = FakeNetwork()
    private val dirs = mutableListOf(TestDatabaseDirs.newDir("onboarding-"))
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val originalSource = ProfileRecorder.sourceFactory
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var presenter: T1Presenter
    private lateinit var onboarding: OnboardingController
    private val repository = mutableStateOf<MissyRepository?>(null)
    private val host = mutableStateOf<Pair<T1Presenter, OnboardingController>?>(null)

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        ProfileRecorder.sourceFactory = { OneSecondTone() }
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSession(), { _, _ -> "id-token" }, "client-id")
    }

    @After
    fun tearDown() {
        if (::onboarding.isInitialized) compose.runOnUiThread { onboarding.bind(null) }
        ProfileRecorder.sourceFactory = originalSource
        scope.cancel()
        dirs.forEach { it.deleteRecursively() }
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 誰會被帶進問卷

    @Test
    fun 全新帳號第一次打開是問卷() {
        open()
        settle { exists("onboarding-questionnaire") }
    }

    @Test
    fun 手機上已經有客戶_直接進首頁_不問雲端() {
        api.core.brands["brand_real"] = brand("晴禾選品")
        vault.replaceBrandCache(listOf(brand("晴禾選品")))
        open()
        settle { exists("missy-screen:Home") }
        assertEquals(0, api.firstRunCalls)
        assertEquals(0, count("示範"))
        assertTrue(!exists("onboarding-summary"))
    }

    @Test
    fun 雲端說帳號已經有資料_直接進首頁() {
        api.hasData = true
        open()
        settle { exists("missy-screen:Home") }
        assertTrue(!exists("onboarding-questionnaire"))
    }

    @Test
    fun 打不開時說明白_再試一次就進問卷() {
        api.firstRunDown = true
        open()
        settle { count("打不開。檢查網路後再試一次。") > 0 }
        api.firstRunDown = false
        click("onboarding-retry")
        settle { exists("onboarding-questionnaire") }
    }

    @Test
    fun 雲端還沒有這個端點_照平常進首頁_不擋人() {
        api.firstRunMissing = true
        open()
        settle { exists("missy-screen:Home") }
        assertTrue(!exists("onboarding-questionnaire"))
        assertNull(OnboardingStore(vault).read())
    }

    // ---------------------------------------------------------------- 填一頁、看示範

    @Test
    fun 填完按好了_首頁照填的內容示範_記住的寫回雲端_假資料不進資料庫() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        assertSays("青嵐智造")
        assertSays("Missy 記住：你在霽雲算力，賣 GPU 伺服器租賃，最適合你們的客戶是做 AI 模型的新創。")
        assertEquals("霽雲算力", api.demoRequests.single().company)
        settle { api.profiles.profile.sells == "GPU 伺服器租賃" }
        assertNoFakeData()
    }

    @Test
    fun 示範走完四步_點中間的Missy記真客戶_假資料全部消失() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        shot("home-demo-1")
        assertSays("示範 1/4")
        click("onboarding-add-todo")
        settle { exists("onboarding-todo-added") }
        shot("home-demo-2")
        assertSays("示範 2/4")
        click("nav-brands")
        settle { exists("onboarding-demo-brand") }
        shot("brands-demo-3")
        assertSays("示範 3/4")
        click("onboarding-demo-brand")
        settle { exists("onboarding-demo-deal") }
        shot("deal-demo-4")
        assertSays("示範 4/4")
        assertSays("交期多久")
        click("nav-missy")
        settle { exists("onboarding-capture") }
        assertGone()
        assertNoFakeData()
    }

    @Test
    fun 結束示範_回到空的首頁_提示點中間的Missy() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        click("onboarding-end-demo")
        settle { exists("onboarding-empty-hint") }
        shot("home-empty")
        assertSays("Missy 記住")
        assertEquals(0, count("今天還沒有草稿。"))
        assertGone()
        assertNoFakeData()
    }

    @Test
    fun 示範到一半App被關_重開還在_按繼續接著看() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        click("onboarding-add-todo")
        settle { exists("onboarding-todo-added") }
        reopen()
        settle { count("你回來了。示範還停在第 2 步，要繼續嗎？") > 0 }
        click("onboarding-resume")
        settle { count("你回來了") == 0 }
        assertSays("青嵐智造")
        assertEquals(1, api.demoRequests.size)
    }

    @Test
    fun 什麼都沒填_用通用示範_不叫模型也不寫雲端() {
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-done")
        settle { exists("onboarding-demo-card") }
        assertSays("晨光商行")
        assertSays("還沒填公司資料，點一下可以補。")
        assertTrue(api.demoRequests.isEmpty())
        assertTrue(api.profiles.writes.isEmpty())
    }

    @Test
    fun 生成失敗_可以再試() {
        api.demoDown = true
        open()
        fill()
        settle { exists("onboarding-demo-failed") }
        api.demoDown = false
        click("onboarding-demo-retry")
        settle { exists("onboarding-demo-card") }
        assertSays("青嵐智造")
    }

    @Test
    fun 生成失敗_可以先不用示範() {
        api.demoDown = true
        open()
        fill()
        settle { exists("onboarding-demo-failed") }
        click("onboarding-demo-skip")
        settle { exists("onboarding-empty-hint") }
        assertGone()
    }

    @Test
    fun 生成很慢_先用通用示範_晚回來的不蓋掉() {
        val gate = CompletableDeferred<Unit>()
        api.demoGate = gate
        open()
        fill()
        settle { exists("onboarding-demo-pending") }
        settle { exists("onboarding-demo-generic") }
        click("onboarding-demo-generic")
        settle { exists("onboarding-demo-card") }
        compose.runOnUiThread { gate.complete(Unit) }
        idle()
        assertSays("晨光商行")
        assertEquals(0, count("青嵐智造"))
    }

    @Test
    fun 示範中真的客戶同步進來_假的讓位_真的還在() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        api.core.brands["brand_real"] = brand("晴禾選品")
        compose.runOnUiThread { vault.upsertBrandCache(brand("晴禾選品")) }
        settle { exists("missy-screen:Home") }
        assertGone()
        assertEquals(listOf("晴禾選品"), vault.brandCache().map { it.displayName })
    }

    @Test
    fun 換帳號看不到上一個帳號的示範() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        api.hasData = true
        val otherVault = testVault(clock)
        val other = repositoryFor(otherVault, "ws_other")
        compose.runOnUiThread {
            presenter.bind(other)
            repository.value = other
        }
        settle { exists("missy-screen:Home") }
        assertEquals(0, count("青嵐智造"))
        assertEquals(0, count("霽雲算力"))
        assertNull(OnboardingStore(otherVault).read()?.demo)
    }

    // ---------------------------------------------------------------- 用說的

    @Test
    fun 一次講完三題_直接進首頁示範() {
        api.profiles.hear = { heard(COMPANY to "霽雲算力", SELLS to "GPU 伺服器租賃", TARGET to "AI 新創") }
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-record-all")
        settle { exists("profile-recording") }
        assertSays("可以說：公司、賣什麼、哪種客戶最適合你們。")
        idle()
        click("profile-record-stop")
        settle { exists("onboarding-demo-card") }
        assertSays("Missy 記住：你在霽雲算力，賣 GPU 伺服器租賃，最適合你們的客戶是 AI 新創。")
        settle { api.profiles.profile.company == "霽雲算力" }
    }

    @Test
    fun 只聽懂一部分_留在問卷_聽到的填好() {
        api.profiles.hear = { heard(COMPANY to "霽雲算力") }
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-record-all")
        settle { exists("profile-recording") }
        idle()
        click("profile-record-stop")
        settle { exists("onboarding-partly") }
        assertSays("聽到公司，其他還沒聽清楚。可以補上，或直接按「好了，開始」。")
        assertSays("霽雲算力")
    }

    @Test
    fun 按單一題的麥克風_只問那一題_填進那一欄() {
        api.profiles.hear = { heard(SELLS to "GPU 伺服器租賃") }
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-mic:sells")
        settle { exists("profile-recording") }
        assertSays("可以說：你在賣什麼。")
        idle()
        click("profile-record-stop")
        settle { !exists("profile-recording") && count("GPU 伺服器租賃") > 0 }
        assertEquals(listOf("sells"), api.heardFields)
        assertTrue(exists("onboarding-questionnaire"))
    }

    @Test
    fun 聽不成_錄音留著可以再送() {
        var down = true
        api.profiles.hear = { if (down) throw java.io.IOException("連不上") else heard(COMPANY to "霽雲算力") }
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-mic:company")
        settle { exists("profile-recording") }
        idle()
        click("profile-record-stop")
        settle { exists("onboarding-audio-error") }
        down = false
        compose.onNode(text("再送一次")).performScrollTo().performClick()
        settle { !exists("onboarding-audio-error") && count("霽雲算力") > 0 }
    }

    // ---------------------------------------------------------------- 網址與檔案

    @Test
    fun 讀網址_記成公司資料_讀好照實說() {
        api.core.chatModel = { saveInfo() }
        open()
        settle { exists("onboarding-questionnaire") }
        type("onboarding-url", "https://example.com/about")
        click("onboarding-read-url")
        settle { exists("onboarding-url-status:DONE") }
        assertEquals(1, api.info.store.size)
    }

    @Test
    fun 官網讀不到_照實說() {
        api.core.chatModel = { ChatTurnResponse.newBuilder().setReply("這個網頁打不開。").build() }
        open()
        settle { exists("onboarding-questionnaire") }
        type("onboarding-url", "https://example.com/about")
        click("onboarding-read-url")
        settle { exists("onboarding-url-status:FAILED") }
        assertSays("官網讀不到。可以改傳檔案，或稍後再試。")
    }

    @Test
    fun 傳超過上限的檔案_照實說_可以重選() {
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-file")
        settle { exists("chat-picker") }
        compose.runOnUiThread {
            presenter.chatFilePlatform.take("型錄.pdf", 60L * 1024 * 1024, { "x".byteInputStream() })
        }
        settle { count("這個檔案超過 50 MB") > 0 }
        assertSays("重選檔案")
        assertSays("改貼網址")
    }

    // ---------------------------------------------------------------- 第一個真客戶

    @Test
    fun 第一個真客戶_首頁出現剛剛記的和可以幫你做_收掉能復原() {
        api.core.chatModel = {
            ChatTurnResponse.newBuilder()
                .addActions(ChatAction.newBuilder().setAction("brand.create").setBrandCreate(ChatBrandCreate.newBuilder().setDisplayName("青杉智能")))
                .build()
        }
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        click("nav-missy")
        settle { exists("onboarding-capture") }
        assertEquals("示意稿給 Tom 看的註記不上畫面", 0, count("實際由模型判斷"))
        click("onboarding-example:0")
        type("onboarding-capture-input", "我在追青杉智能", replace = true)
        click("onboarding-capture-send")
        settle { exists("chat-panel") && vault.brandCache().isNotEmpty() }
        compose.runOnUiThread { presenter.closeMissy() }
        settle { exists("onboarding-recent") }
        assertSays("剛剛記的")
        assertSays("Missy 可以幫你做")
        assertSays("幫我寫給青杉智能的信稿")
        shot("home-real")
        click("onboarding-features-dismiss")
        settle { !exists("onboarding-features") }
        compose.onNode(text("復原")).performClick()
        settle { exists("onboarding-features") }
    }

    @Test
    fun 首頁那一行_英文或數字開頭的內容前面空一格() {
        open()
        settle { exists("onboarding-questionnaire") }
        type("onboarding-input:company", "AWS 顧問")
        type("onboarding-input:sells", "3D 列印")
        type("onboarding-input:target", "5 人以下的工作室")
        click("onboarding-done")
        settle { count("Missy 記住：你在 AWS 顧問，賣 3D 列印，最適合你們的客戶是 5 人以下的工作室。") > 0 }
    }

    @Test
    fun 首頁那一行點開就能改() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        settle { api.profiles.profile.company == "霽雲算力" }
        click("onboarding-summary")
        settle { exists("profile-save") }
        shot("home-edit")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("profile-input:0"))).performTextReplacement("霽雲科技")
        compose.onNode(hasTestTag("profile-save")).performScrollTo().performClick()
        settle { api.profiles.profile.company == "霽雲科技" && count("你在霽雲科技") > 0 }
    }

    // ---------------------------------------------------------------- 麥克風、斷網、讀檔

    @Test
    fun 還沒給麥克風_先說明為什麼_不給就照實說() {
        shadowOf(context).denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-record-all")
        settle { exists("onboarding-mic-allow") }
        assertSays("要用麥克風")
        assertEquals(0, count("先不要"))
        closeSheet()
        settle { !exists("onboarding-mic-allow") }
        click("onboarding-record-all")
        settle { exists("onboarding-mic-allow") }
        compose.runOnUiThread { onboarding.micAnswered(false) }
        settle { count("麥克風沒開") > 0 }
        assertTrue(!exists("profile-recording"))
        assertSays("去系統設定")
        compose.onAllNodes(text("打字")).assertCountEquals(0)
        closeSheet()
        settle { count("麥克風沒開") == 0 }
    }

    @Test
    fun 沒網路時錄音按不下去_打字還是能開始() {
        api.hasData = false
        open()
        settle { exists("onboarding-questionnaire") }
        network.set(false)
        settle { count("沒有網路") > 0 }
        compose.onNode(hasTestTag("onboarding-record-all")).assertIsNotEnabled()
        click("onboarding-done")
        settle { exists("onboarding-demo-card") }
    }

    @Test
    fun 選好檔案_直接記成公司資料() {
        api.core.chatModel = { saveInfo() }
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-file")
        settle { exists("chat-picker") }
        compose.runOnUiThread {
            val png = png()
            presenter.chatFilePlatform.take("型錄.jpg", png.size.toLong(), { java.io.ByteArrayInputStream(png) })
        }
        settle { exists("onboarding-file-status:DONE") }
        assertEquals(1, api.info.store.size)
    }

    @Test
    fun 客戶有提醒但通知沒開_先開面板_按開啟通知才要權限() {
        var asked = 0
        api.core.chatModel = {
            ChatTurnResponse.newBuilder()
                .addActions(ChatAction.newBuilder().setAction("brand.create").setBrandCreate(ChatBrandCreate.newBuilder().setDisplayName("青杉智能")))
                .addActions(
                    ChatAction.newBuilder().setAction("todo.add")
                        .setTodoAdd(ChatTodoAdd.newBuilder().setText("寄規格表").setBrandActionIndex(0).setDueDate("2025-12-19")),
                )
                .build()
        }
        open()
        presenter.requestNotifications = { asked++ }
        fill()
        settle { exists("onboarding-demo-card") }
        click("nav-missy")
        settle { exists("onboarding-capture") }
        type("onboarding-capture-input", "我在追青杉智能，明天寄規格表")
        click("onboarding-capture-send")
        settle { exists("chat-panel") && vault.allTodos().isNotEmpty() }
        compose.runOnUiThread { presenter.closeMissy() }
        settle { exists("onboarding-notification-off") }
        click("onboarding-notification-open")
        settle { exists("onboarding-notification-allow") }
        assertSays("開啟通知")
        assertEquals(0, asked)
        shot("notif-permission")
        assertEquals(0, count("先不要"))
        closeSheet()
        settle { !exists("onboarding-notification-allow") }
        assertEquals(0, asked)
        click("onboarding-notification-open")
        settle { exists("onboarding-notification-allow") }
        click("onboarding-notification-allow")
        settle { !exists("onboarding-notification-allow") }
        assertEquals(1, asked)
        click("onboarding-recent")
        settle { presenter.ui.value.screen == T1Screen.Deal }
        settle { count("青杉智能") > 0 && count("寄規格表") > 0 }
        idle()
        shot("deal-real")
        compose.runOnUiThread { presenter.openBrands() }
        settle { count("青杉智能") > 0 && presenter.ui.value.screen == T1Screen.BrandList }
        shot("brands-real")
    }

    @Test
    fun 示範中去設定再回來_問要不要繼續() {
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        assertEquals(0, count("你回來了"))
        compose.runOnUiThread { presenter.openSettings() }
        settle { !exists("onboarding-demo-card") }
        compose.runOnUiThread { presenter.closeSettings() }
        settle { count("你回來了。示範還停在第 1 步") > 0 }
        shot("demo-resume")
    }

    @Test
    fun 沒說是哪一家_就問那一句_不先建客戶() {
        api.core.chatModel = { ChatTurnResponse.newBuilder().setReply("是哪一家？").build() }
        open()
        fill()
        settle { exists("onboarding-demo-card") }
        click("nav-missy")
        settle { exists("onboarding-capture") }
        type("onboarding-capture-input", "今天有個客人問報價")
        click("onboarding-capture-send")
        settle { exists("chat-panel") && count("是哪一家？") > 0 }
        assertTrue(vault.brandCache().isEmpty())
        shot("capture-ask")
    }

    @Test
    fun 第一個客戶按用說的_走聊天的收音() {
        // 真機由 MainActivity 接上：問麥克風權限後開始收音。
        open()
        presenter.chatFilePlatform.microphone = { presenter.chatFilePlatform.recordVoice() }
        fill()
        settle { exists("onboarding-demo-card") }
        click("nav-missy")
        settle { exists("onboarding-capture") }
        click("onboarding-capture-record")
        settle { !exists("onboarding-capture") && exists("chat-panel") && presenter.chatFilePlatform.view(repository.value!!).voice != null }
        shot("capture-recording")
    }

    @Test
    fun 從示範後的首頁開設定() {
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-done")
        settle { exists("onboarding-demo-card") }
        click("onboarding-end-demo")
        settle { exists("onboarding-empty-hint") }
        compose.runOnUiThread { presenter.openSettings() }
        settle { presenter.ui.value.screen == T1Screen.Settings }
        shot("settings")
    }

    // ---------------------------------------------------------------- 審查 PR #615 第一輪

    @Test
    fun Missy還在忙時送第一個客戶_原句留著() {
        busyOnCapture()
        val said = "我在追青杉智能，下週要約他們看測試機"
        type("onboarding-capture-input", said)
        click("onboarding-capture-send")
        settle { count("Missy 還在忙上一件") > 0 }
        assertTrue(exists("onboarding-capture"))
        assertSays(said)
    }

    @Test
    fun Missy還在忙時不開始收音() {
        busyOnCapture()
        compose.onNode(text("按一下，用說的")).performClick()
        settle { count("Missy 還在忙上一件") > 0 }
        assertTrue(exists("onboarding-capture"))
    }

    @Test
    fun 讀到一半改網址_照實說_畫面仍是送出的那一個() {
        api.core.chatGate = CompletableDeferred()
        open()
        settle { exists("onboarding-questionnaire") }
        type("onboarding-url", "https://example.com")
        click("onboarding-read-url")
        settle { exists("onboarding-url-status:READING") }
        type("onboarding-url", "https://example.org", replace = true)
        click("onboarding-read-url")
        idle()
        assertSays("上一個網址還在讀")
        compose.onNode(text("example.com")).assertExists()
    }

    @Test
    fun 公司改過來又改回去_每次都寫進雲端() {
        open()
        fill()
        settle { exists("onboarding-demo-card") && api.profiles.profile.company == "霽雲算力" }
        for (name in listOf("霽雲科技", "霽雲算力", "霽雲科技")) {
            click("onboarding-summary")
            settle { exists("profile-save") }
            compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("profile-input:0"))).performTextReplacement(name)
            compose.onNode(hasTestTag("profile-save")).performScrollTo().performClick()
            settle { !exists("profile-save") }
            assertEquals(name, api.profiles.profile.company)
        }
    }

    @Test
    fun 聽懂中按收起_答案照樣填回來() {
        api.profiles.hear = { heard(COMPANY to "霽雲算力") }
        val gate = CompletableDeferred<Unit>()
        api.hearGate = gate
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-mic:company")
        settle { exists("profile-recording") }
        idle()
        click("profile-record-stop")
        settle { count("正在聽懂") > 0 }
        click("profile-record-cancel")
        settle { !exists("profile-recording") }
        assertSays("還在聽剛剛那段")
        click("onboarding-done")
        assertTrue("還沒聽完不能把它丟掉", exists("onboarding-questionnaire"))
        compose.runOnUiThread { gate.complete(Unit) }
        settle { count("霽雲算力") > 0 && count("還在聽剛剛那段") == 0 }
    }

    @Test
    fun 錄音中離開App_放掉麥克風_錄音留著() {
        val released = java.util.concurrent.atomic.AtomicBoolean()
        ProfileRecorder.sourceFactory = {
            object : PcmSource by OneSecondTone() {
                override fun release() = released.set(true)
            }
        }
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-record-all")
        settle { exists("profile-recording") }
        idle()
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue("離開後仍持有麥克風", released.get())
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        settle { exists("onboarding-audio-error") }
    }

    @Test
    fun 空首頁按中間的Missy_到記第一個客戶那一頁() {
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-done")
        settle { exists("onboarding-demo-card") }
        click("onboarding-end-demo")
        settle { exists("onboarding-empty-hint") }
        click("nav-missy")
        settle { exists("onboarding-capture") }
    }

    @Test
    fun 鍵盤開著_第一個客戶的輸入列在鍵盤上面() {
        newSession(repositoryFor(vault, WORKSPACE))
        compose.setContent {
            MissyTheme {
                T1InsetsFrame(dark = false, imeBottom = androidx.compose.ui.unit.Dp(300f)) { CaptureScreen(true, onboarding) }
            }
        }
        type("onboarding-capture-input", "明天回電給青杉智能")
        val limit = compose.activity.window.decorView.height - 300 * compose.activity.resources.displayMetrics.density
        for (tag in listOf("onboarding-capture-input", "onboarding-capture-send")) {
            val bottom = compose.onNode(hasTestTag(tag)).fetchSemanticsNode().boundsInWindow.bottom
            assertTrue("$tag 底部 $bottom 超過鍵盤頂端 $limit", bottom <= limit)
        }
    }

    /** 官網還在背景讀，人已經走到記第一個客戶那一頁。 */
    private fun busyOnCapture() {
        api.core.chatGate = CompletableDeferred()
        open()
        settle { exists("onboarding-questionnaire") }
        type("onboarding-url", "https://example.com")
        click("onboarding-read-url")
        settle { exists("onboarding-url-status:READING") }
        click("onboarding-done")
        settle { exists("onboarding-demo-card") }
        click("nav-missy")
        settle { exists("onboarding-capture") }
    }

    // ---------------------------------------------------------------- 審查 PR #615 第二輪

    @Test
    fun 收起後接著打下一題_回覆到了不清掉() {
        val gate = hearingCompanyInBackground()
        type("onboarding-input:sells", "冷凍設備")
        assertSays("冷凍設備")
        compose.runOnUiThread { gate.complete(Unit) }
        settle { count("霽雲算力") > 0 }
        assertSays("冷凍設備")
    }

    @Test
    fun 收起後自己改了正在聽的那一欄_以他打的為準() {
        val gate = hearingCompanyInBackground()
        type("onboarding-input:company", "霽雲科技")
        compose.runOnUiThread { gate.complete(Unit) }
        settle { count("還在聽剛剛那段") == 0 }
        assertSays("霽雲科技")
        assertEquals(0, count("霽雲算力"))
    }

    @Test
    fun 一次講完收起後又打了字_聽完不自動跳走() {
        api.profiles.hear = { heard(COMPANY to "霽雲算力", SELLS to "GPU 伺服器租賃", TARGET to "做 AI 模型的新創") }
        val gate = CompletableDeferred<Unit>()
        api.hearGate = gate
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-record-all")
        settle { exists("profile-recording") }
        idle()
        click("profile-record-stop")
        settle { count("正在聽懂") > 0 }
        click("profile-record-cancel")
        settle { !exists("profile-recording") }
        type("onboarding-input:sells", "冷凍設備")
        compose.runOnUiThread { gate.complete(Unit) }
        settle { count("做 AI 模型的新創") > 0 }
        idle()
        assertTrue(exists("onboarding-questionnaire"))
        assertSays("冷凍設備")
        assertSays("霽雲算力")
    }

    /** 「公司」用說的，按說完了就收起處理畫面，回覆還沒到。 */
    private fun hearingCompanyInBackground(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        api.hearGate = gate
        api.profiles.hear = { heard(COMPANY to "霽雲算力") }
        open()
        settle { exists("onboarding-questionnaire") }
        click("onboarding-mic:company")
        settle { exists("profile-recording") }
        idle()
        click("profile-record-stop")
        settle { count("正在聽懂") > 0 }
        click("profile-record-cancel")
        settle { !exists("profile-recording") }
        return gate
    }

    // ---------------------------------------------------------------- 工具

    /** 面板右上角的 ✕。 */
    private fun closeSheet() {
        compose.onNode(androidx.compose.ui.test.hasContentDescription("關閉")).performClick()
        compose.waitForIdle()
    }

    private fun open() {
        newSession(repositoryFor(vault, WORKSPACE))
        compose.setContent {
            MissyTheme {
                host.value?.let { (shown, controller) ->
                    androidx.compose.runtime.key(shown) {
                        OnboardingHost(controller, shown, repository.value) { T1App(shown) }
                    }
                }
            }
        }
        idle()
    }

    /** 同一份資料庫，畫面邏輯整組重建＝App 被關掉再打開。 */
    private fun reopen() {
        compose.runOnUiThread {
            onboarding.bind(null)
            newSession(repositoryFor(vault, WORKSPACE))
        }
        idle()
    }

    private fun newSession(next: MissyRepository) {
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        presenter = T1Presenter(next, auth, context, scope, clock = clock)
        onboarding = OnboardingController(scope, presenter, clock)
        repository.value = next
        host.value = presenter to onboarding
    }

    private fun repositoryFor(target: Vault, workspace: String): MissyRepository {
        val dir = TestDatabaseDirs.newDir("onboarding-rec-").also { dirs += it }
        return MissyRepository(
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
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            zone = { java.time.ZoneId.of("Asia/Taipei") },
            storageAvailableBytes = { Long.MAX_VALUE / 4 },
            cloudApi = api,
            deals = DealCoordinator(vault = target, api = api, clock = clock),
        )
    }

    private fun fill() {
        settle { exists("onboarding-questionnaire") }
        type("onboarding-input:company", "霽雲算力")
        type("onboarding-input:sells", "GPU 伺服器租賃")
        type("onboarding-input:target", "做 AI 模型的新創")
        click("onboarding-done")
    }

    private fun type(tag: String, value: String, replace: Boolean = false) {
        val node = compose.onNode(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))))
        if (!exists("onboarding-capture")) node.performScrollTo()
        if (replace) node.performTextReplacement(value) else node.performTextInput(value)
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        val node = compose.onNode(hasTestTag(tag))
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    private fun idle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            compose.waitForIdle()
        }
    }

    private fun settle(predicate: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
                compose.waitForIdle()
                predicate()
            }
        }
        compose.waitForIdle()
        assertTrue("沒等到：view=${onboarding.view.value} screen=${presenter.ui.value.screen}", predicate())
    }

    /** 假資料不能出現在任何正式資料表：品牌、商機、待辦、草稿、聯絡人。 */
    private fun assertNoFakeData() {
        assertTrue(!OnboardingStore(vault).hasRealWork())
        assertTrue(vault.brandCache().isEmpty())
        assertTrue(vault.allTodos().isEmpty())
        assertTrue(vault.allDeals().isEmpty())
    }

    /** 結束後畫面和存檔裡都沒有示範客戶。 */
    private fun assertGone() {
        assertEquals(0, count("青嵐智造"))
        assertEquals(0, count("晨光商行"))
        assertNull(OnboardingStore(vault).read()?.demo)
    }

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(600, 400, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** 首頁上的狀態要在真的 App 上拍。 */
    private fun shot(name: String) = compose.capture(java.io.File("build/reports/onboarding-498/real-$name.png"))

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun text(label: String) = SemanticsMatcher("文字 $label") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "") == label }
    }

    private fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun assertSays(text: String) = assertTrue("畫面沒有：$text", count(text) > 0)

    private fun brand(name: String): Brand = Brand.newBuilder().setBrandId("brand_real").setDisplayName(name).setRevision(1).build()

    private fun heard(vararg fields: Pair<UserProfileField, String>): UserProfileAudioResult = UserProfileAudioResult.newBuilder()
        .setHeard(true)
        .addAllChanges(fields.map { UserProfileChange.newBuilder().setField(it.first).setValue(it.second).build() })
        .build()

    private fun saveInfo(): ChatTurnResponse = ChatTurnResponse.newBuilder()
        .addActions(
            ChatAction.newBuilder().setAction("companyInfo.save").setCompanyInfoSave(
                ChatCompanyInfoSave.newBuilder().addItems(CompanyInfoDraft.newBuilder().setCategory("產品").setContent("H100 測試機可以按週租")),
            ),
        )
        .build()

    /** 一秒的聲音，之後安靜。 */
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
        fun set(online: Boolean) {
            state.value = online
        }
    }

    private companion object {
        const val WORKSPACE = "ws_test"
    }
}
