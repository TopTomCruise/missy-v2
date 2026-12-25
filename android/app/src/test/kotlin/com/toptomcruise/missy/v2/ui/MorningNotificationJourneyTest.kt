package com.toptomcruise.missy.v2.ui

import android.Manifest
import android.app.Notification
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.Summary
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.MorningBriefItem
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 票 #432：7:30 鬧鐘叫醒 → 向雲端拿早報 → 一則通知 → 點了回首頁「今天先追」。
 * 真的 AppContainer、帳號那一組、通知列與 MainActivity；只換雲端、session、資料庫驅動與時鐘。
 */
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = LeaveTestApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MorningNotificationJourneyTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val taipei = ZoneId.of("Asia/Taipei")
    override val appClock get() = clock
    override val appZone: ZoneId get() = taipei
    private var activity: ActivityController<MainActivity>? = null

    @Before
    fun grantNotices() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun closeActivity() {
        RecordingRuntime.reset()
        activity?.pause()?.stop()?.destroy()
    }

    @Test
    fun 七點半拿到早報只響一則_在別頁點通知回到首頁的今天先追() {
        val app = startApp(at(6, 0))
        val account = app.currentAccount()
        seedBrief(account)
        launch()
        onScreen { openBrands() }
        waitTag("missy-screen:BrandList")

        clock.now = at(7, 30)
        alarm(account)

        val notification = morning().single()
        assertEquals("今天先追 2\u00A0家", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("山霧美業：6 天沒有新往來", notification.extras.getString(Notification.EXTRA_TEXT))

        requireNotNull(activity).newIntent(shadowOf(notification.contentIntent).savedIntent)
        waitTag("missy-screen:Home")
        waitTag("brief-card:item_a")
        waitTag("brief-card:item_b")
    }

    @Test
    fun 錄音中點早上那一則_留在錄音頁() {
        val app = startApp(at(6, 0))
        val account = app.currentAccount()
        seedBrief(account)
        launch()
        clock.now = at(7, 30)
        alarm(account)
        val notification = morning().single()

        RecordingRuntime.begin("rec_live")
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = "rec_live",
                workspaceId = "ws_jia",
                startedAtMs = clock.now,
                elapsedMs = 1_000,
                segmentsSaved = 0,
                silencedSinceMs = null,
                levels = emptyList(),
                autoStopAtMs = clock.now + 3_600_000,
            ),
        )
        compose.waitUntil(10_000) { screen() == T1Screen.Recording }

        requireNotNull(activity).newIntent(shadowOf(notification.contentIntent).savedIntent)
        compose.waitForIdle()

        assertEquals(T1Screen.Recording, screen())
    }

    @Test
    fun 沒開通知權限不響_首頁照樣看得到() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val app = startApp(at(6, 0))
        val account = app.currentAccount()
        seedBrief(account)

        clock.now = at(7, 30)
        alarm(account)
        assertEquals(emptyList<Notification>(), morning())

        launch()
        waitTag("brief-card:item_a")
    }

    @Test
    fun 重開與換帳號都不再響一次_也不響到別人的() {
        val app = startApp(at(6, 0))
        seedBrief(app.currentAccount())
        clock.now = at(7, 30)
        alarm(app.currentAccount())
        assertEquals(1, morning().size)
        notificationManager.cancelAll()

        // 重開手機：同一個帳號、同一天。
        val restarted = launchApp()
        restarted.awaitAccount("ws_jia")
        clock.now = at(8, 0)
        alarm(restarted.currentAccount())
        assertEquals(emptyList<Notification>(), morning())

        restarted.signIn("ws_yi")
        alarm(restarted.currentAccount())
        assertEquals("乙不會收到甲的", emptyList<Notification>(), morning())

        restarted.signIn("ws_jia")
        alarm(restarted.currentAccount())
        assertEquals(emptyList<Notification>(), morning())
    }

    @Test
    fun 七點半之後才登入_當天不為早報補響() {
        val app = startApp(at(10, 0))
        val account = app.currentAccount()
        seedBrief(account)
        alarm(account)

        assertEquals(emptyList<Notification>(), morning())
        assertTrue("明天 07:30 再叫醒", alarms().any { it.triggerAtTime == at(7, 30, "2025-12-19") })
    }

    @Test
    fun 首頁停在下面的草稿時點早上那一則_看得到今天先追() {
        val account = homeScrolledToLastDraft()
        compose.onNodeWithTag("brief-card:item_a").assertIsNotDisplayed()

        tapMorningNotice(account)

        compose.onNodeWithTag("brief-card:item_a").assertIsDisplayed()
    }

    @Test
    fun 昨晚從首頁下面點開草稿就放著_早上點通知看得到今天先追() {
        val account = homeScrolledToLastDraft()
        compose.onNodeWithTag(lastDraft()).performClick()
        waitTag("missy-screen:Draft")

        tapMorningNotice(account)

        compose.onNodeWithTag("brief-card:item_a").assertIsDisplayed()
    }

    @Test
    fun 對話面板開著時點早上那一則_面板收起看得到今天先追() {
        val account = startApp(at(6, 0)).currentAccount()
        seedBrief(account)
        launch()
        waitTag("brief-card:item_a")
        onScreen { openMissy() }
        assertTrue("面板先開著", presenter().ui.value.missy != null)

        tapMorningNotice(account)

        compose.waitForIdle()
        assertNull(presenter().ui.value.missy)
    }

    private fun homeScrolledToLastDraft(): AccountData {
        val account = startApp(at(6, 0)).currentAccount()
        seedBrief(account)
        for (index in 1..6) {
            val draft = Draft.newBuilder().setWorkspaceId("ws_jia").setDraftId("draft_$index").setRecordingId("rec_$index").setRevision(1)
                .setState(DraftState.DRAFT_STATE_READY)
                .setSummary(Summary.newBuilder().setConclusion("想先試兩家門市。"))
                .build()
            runBlocking { retryBusy { account.vault.saveDraft(draft) } }
        }
        launch()
        waitTag("brief-card:item_a")
        waitTag("draft-card:draft_1")
        compose.onNodeWithTag("brief-card:item_a").assertIsDisplayed()
        compose.onNodeWithTag(lastDraft()).performScrollTo()
        return account
    }

    private fun lastDraft(): String =
        (1..6).map { "draft-card:draft_$it" }.maxBy { compose.onNodeWithTag(it).fetchSemanticsNode().positionInRoot.y }

    private fun tapMorningNotice(account: AccountData) {
        clock.now = at(7, 30)
        alarm(account)
        requireNotNull(activity).newIntent(shadowOf(morning().single().contentIntent).savedIntent)
        waitTag("missy-screen:Home")
    }

    @Test
    fun 程序被系統關掉_隔天七點半才被鬧鐘叫醒也會響() {
        val app = startApp(at(20, 0, "2025-12-17"))
        seedBrief(app.currentAccount())
        alarm(app.currentAccount())
        clock.now = at(7, 30)
        val restarted = launchApp()
        restarted.awaitAccount("ws_jia")
        alarm(restarted.currentAccount())
        assertEquals("今天先追 2\u00A0家", morning().single().extras.getString(Notification.EXTRA_TITLE))
    }

    // ---------------------------------------------------------------- 場景

    private fun startApp(now: Long): AppContainer {
        clock.now = now
        val app = launchApp()
        (context as LeaveTestApp).container = app
        app.signIn("ws_jia")
        return app
    }

    private fun seedBrief(account: AccountData) {
        val cloud = cloud("ws_jia").reference.fallback
        cloud.brief = MorningBrief.newBuilder()
            .setWorkspaceId("ws_jia")
            .setDay("2025-12-18")
            .addItems(item("a", "山霧美業", "6 天沒有新往來", "打給林經理"))
            .addItems(item("b", "小島餐飲", "沒有下一步", "約老闆談價格"))
            .build()
        for (id in listOf("a", "b")) {
            val deal = Deal.newBuilder().setWorkspaceId("ws_jia").setDealId("deal_$id").setBrandId("brand_$id").setShortName("案").setRevision(1).build()
            runBlocking { retryBusy { account.vault.saveDeal(deal) } }
        }
    }

    private fun item(id: String, brand: String, reason: String, next: String): MorningBriefItem = MorningBriefItem.newBuilder()
        .setItemId("item_$id")
        .setDealId("deal_$id")
        .setBrandId("brand_$id")
        .setBrandName(brand)
        .setDealName("案")
        .setReason(reason)
        .setNextStep(next)
        .build()

    /** 鬧鐘接收器做的那一件事。 */
    private fun alarm(account: AccountData) = runBlocking {
        retryBusy { account.reschedule() }
        account.awaitReminder()
    }

    private fun morning(): List<Notification> = posted().filter { it.channelId == "due_reminder" }

    private fun at(hour: Int, minute: Int, date: String = "2025-12-18"): Long =
        ZonedDateTime.of(LocalDate.parse(date), LocalTime.of(hour, minute), taipei).toInstant().toEpochMilli()

    private fun launch() {
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
    }

    private fun presenter(): T1Presenter = MainActivity::class.java.getDeclaredField("presenter")
        .apply { isAccessible = true }
        .get(requireNotNull(activity).get()) as T1Presenter

    private fun screen(): T1Screen {
        shadowOf(Looper.getMainLooper()).idle()
        return presenter().ui.value.screen
    }

    private fun onScreen(block: T1Presenter.() -> Unit) {
        presenter().block()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
    }
}
