package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.noOrphan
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #245：草稿頁共用選品牌面板——搜尋、建立新品牌、同名、離線、錯誤、復原與帳號切換，全部走真的 Vault＋
 * Presenter＋Compose，雲端只用 [DealFakeCloud]。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class BrandPickerUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private lateinit var auth: AuthRepository

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
    }

    // ---------------------------------------------------------------- 搜尋與新增列

    @Test
    fun 搜尋即時篩選既有品牌_新增列跟著打的字與空白新增品牌聚焦搜尋框() {
        launch()
        openPicker()
        assertTrue(
            "一開始列兩個品牌",
            row("deal-pick-row:deal_wudian") && row("deal-action:PICK:deal_shanwu_old"),
        )

        input("brand-picker-search", "晴禾")
        settle()
        assertTrue("打的字即時篩選：晴禾選品的案子留著", row("deal-pick-row:deal_wudian"))
        assertTrue("沒對到的品牌不列", !row("deal-action:PICK:deal_shanwu_old"))
        assertTrue("最後一列是＋新增打的字", textExists("＋ 新增『晴禾』"))

        input("brand-picker-search", "")
        compose.waitForIdle()
        assertTrue("全部品牌回來", row("deal-pick-row:deal_wudian") && row("deal-action:PICK:deal_shanwu_old"))
        assertTrue("沒打字時是＋新增品牌", textExists("＋ 新增品牌"))

        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        field("brand-picker-search").assertIsFocused()
    }

    @Test
    fun 名稱不合格_空白超過40字與換行都不能送並在新增列下方說原因() {
        launch()
        openPicker()
        listOf(
            "   " to "品牌名稱不可空白",
            "一".repeat(41) to "品牌名稱最多 40 字",
            "山霧\n設計" to "品牌名稱不可含換行或其他控制字元",
        ).forEach { (raw, reason) ->
            input("brand-picker-search", raw)
            settle()
            assertTrue("$reason 要看得到：${visibleTexts()}", textExists(reason))
            assertTrue("原因在新增列下方", row("brand-picker-add-error"))
            assertTrue("不能送新增列", disabled("brand-picker-add"))
            assertEquals("打的字還在搜尋框", raw, editableText("brand-picker-search"))
            assertTrue("不合格一個請求都不能送：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        }
        assertTrue("面板還留著", row("brand-picker-search"))
    }

    // ---------------------------------------------------------------- 同名

    @Test
    fun 同名品牌列最上面標已有同名_點它可以選既有品牌() {
        launch(seedMaybeSameName = true)
        openPicker()
        input("brand-picker-search", "晴禾")
        settle()
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()

        assertTrue("同名品牌列出來", row("brand-picker-same-name:brand_qinghe_life"))
        assertTrue("標已有同名", textExists("已有同名"))
        assertTrue("可以堅持新增的按鈕", textExists("還是新增"))
        val sameTop = boundsTop("brand-picker-same-name:brand_qinghe_life")
        val otherTop = boundsTop("deal-pick-group:brand_qinghe")
        assertTrue("同名品牌要先列在最上面（same=$sameTop other=$otherTop）", sameTop < otherTop)

        compose.onNodeWithTag("brand-picker-same-name:brand_qinghe_life").performClick()
        settle()
        assertTrue("選完既有品牌面板收起", !row("brand-picker-search"))
        awaitCondition { presenter.ui.value.draft?.deal?.brandId == "brand_qinghe_life" }
        val notice = presenter.ui.value.notice?.message.orEmpty()
        assertTrue("要說已歸到哪個品牌（notice=$notice）", notice.contains("晴禾"))
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        assertEquals("brand_qinghe_life", vault.draft("draft_s3").brandId)
        assertEquals("", vault.draft("draft_s3").dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, vault.draft("draft_s3").assignmentStatus)
    }

    @Test
    fun 同名品牌仍可以堅持新增_雲端建第二個同名品牌() {
        launch(seedMaybeSameName = true)
        openPicker()
        input("brand-picker-search", "晴禾")
        settle()
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()
        assertTrue("確定後面板關閉", !row("brand-picker-search"))
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()

        assertEquals("同名不合併，新品牌照建", 2, api.brands.values.count { it.displayName == "晴禾" })
        val local = vault.draft("draft_s3")
        assertEquals("晴禾", local.brandDisplayName)
        assertNotEquals("brand_qinghe_life", local.brandId)
        assertNotEquals("brand_shanwu", local.brandId)
    }

    // ---------------------------------------------------------------- 離線與錯誤

    @Test
    fun 沒網路_面板留著保留打的字說沒有網路連上後再試且不自動送() {
        launch()
        network.setOnline(false)
        awaitCondition { presenter.ui.value.sync.online == false }
        openPicker()
        input("brand-picker-search", "新光茶飲")
        settle()
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        assertTrue("確認前先看得到新品牌名稱", textExists("新光茶飲"))
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()

        assertTrue("面板要留著", row("brand-picker-search"))
        assertTrue("要說沒有網路，連上後再試：${visibleTexts()}", textExists("沒有網路，連上後再試"))
        assertEquals("打的字要保留", "新光茶飲", editableText("brand-picker-search"))
        assertTrue("不送雲端", api.brandAssignCalls.isEmpty())
        assertTrue("不排隊", vault.legacyWrites().isEmpty())
        assertNull("沒有在路上的新品牌", deals.crossBrandAction("draft_s3"))

        network.setOnline(true)
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        assertTrue("連回來也不自動送：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        assertTrue(api.brands.values.none { it.displayName == "新光茶飲" })
        assertEquals("brand_shanwu", vault.draft("draft_s3").brandId)
    }

    @Test
    fun 雲端回錯誤_照實說保留打的字且重開面板先填回去() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()
        assertTrue("確定後面板關閉", !row("brand-picker-search"))
        assertTrue("當下有 4 秒復原", presenter.ui.value.notice?.undo != null)

        api.brandAssignFailures += ApiException("bad_request", 400, "品牌名稱不可用")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        awaitCondition { presenter.ui.value.draft?.deal?.newBrandName == "新光茶飲" }
        val deal = presenter.ui.value.draft?.deal
        assertTrue("照實說雲端原因（error=${deal?.crossBrandError}）", deal?.crossBrandError?.contains("品牌名稱不可用") == true)
        awaitCondition { presenter.ui.value.notice?.message?.contains("品牌名稱不可用") == true }
        assertTrue("雲端沒有建立品牌", api.brands.values.none { it.displayName == "新光茶飲" })

        compose.onNodeWithTag("deal-pick").performClick()
        awaitTag("brand-picker-search")
        settle()
        assertEquals("重開面板先填回打的字", "新光茶飲", editableText("brand-picker-search"))
        assertTrue("面板也照實說原因", textExists("品牌名稱不可用"))
    }

    @Test
    fun 新建品牌重試成功_不再給必失敗的復原鈕() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()

        api.dropNextBrandAssignmentResponse = true
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        awaitCondition { row("deal-cross-retry") }

        compose.onNodeWithTag("deal-cross-retry").performClick()
        awaitCondition {
            vault.draft("draft_s3").brandDisplayName == "新光茶飲" &&
                presenter.ui.value.notice?.message?.contains("新光茶飲") == true
        }
        settle()
        val notice = presenter.ui.value.notice
        assertTrue("重試成功要說已歸到新品牌（notice=${notice?.message}）", notice?.message?.contains("新光茶飲") == true)
        assertNull("新品牌已在雲端建立，重試成功不能再亮必失敗的復原鈕", notice?.undo)
    }

    // ---------------------------------------------------------------- 4 秒復原、中途關閉

    @Test
    fun 新建品牌失敗後改選既有案子_舊錯誤不再卡在卡片上() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()

        api.brandAssignFailures += ApiException("bad_request", 400, "品牌名稱不可用")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        awaitCondition { presenter.ui.value.draft?.deal?.crossBrandError?.contains("品牌名稱不可用") == true }
        assertTrue("前提：失敗時卡片有錯誤", row("deal-cross-error"))

        // 重開面板改選既有的〈晴禾選品・五店擴點〉。
        compose.onNodeWithTag("deal-pick").performClick()
        awaitTag("brand-picker-search")
        input("brand-picker-search", "晴禾")
        compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
        settle()
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        awaitCondition { vault.draft("draft_s3").dealId == "deal_wudian" }

        val deal = presenter.ui.value.draft?.deal
        assertNull("改選成功後舊的新品牌錯誤不能留著（error=${deal?.crossBrandError}）", deal?.crossBrandError)
        assertTrue("舊的新品牌名字也要清掉（name=${deal?.newBrandName}）", deal?.newBrandName.isNullOrEmpty())
        assertTrue("卡片上不再有舊錯誤", !row("deal-cross-error"))
    }

    @Test
    fun 新建品牌衝突後卡片不掛無鈕錯誤() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()

        // 另一台先改了草稿，這一台的新品牌請求撞版本。
        api.advanceBrandExternally("draft_s3", "brand_qinghe", "晴禾選品", "deal_wudian", "五店擴點", revision = 2)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        awaitCondition { vault.draft("draft_s3").revision == 2L }

        val deal = presenter.ui.value.draft?.deal
        assertTrue("衝突後沒有可重試的動作", !row("deal-cross-retry"))
        assertNull("衝突後卡片不能留著無按鈕可消的錯誤（error=${deal?.crossBrandError}）", deal?.crossBrandError)
        assertTrue("卡片上不掛無鈕錯誤", !row("deal-cross-error"))
        assertEquals("打的字保留給重開面板", "新光茶飲", deal?.newBrandName)
    }

    @Test
    fun 四秒內按復原_草稿回到原本品牌且雲端沒建品牌() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()
        assertTrue("有 4 秒復原", presenter.ui.value.notice?.undo != null)

        compose.onNodeWithText(noOrphan("復原")).performClick()
        settle()
        awaitCondition { presenter.ui.value.draft?.deal?.brandId == "brand_shanwu" }
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()

        assertTrue("雲端什麼都沒收到：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        assertTrue("雲端不能留下空的新品牌", api.brands.values.none { it.displayName == "新光茶飲" })
        assertEquals("brand_shanwu", vault.draft("draft_s3").brandId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, vault.draft("draft_s3").assignmentStatus)
        assertEquals("這一張又回得到選品牌", true, row("deal-pick"))
    }

    @Test
    fun 中途關面板或離開草稿_不建立任何東西也不留空品牌() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-back").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-dismiss").performClick()
        settle()
        assertTrue("面板關了", !row("brand-picker-search"))

        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        presenter.backHome()
        settle()
        assertTrue("離開草稿面板也收起", !row("brand-picker-search"))

        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        assertTrue("沒有送出任何請求：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        assertTrue("沒有留下空品牌", api.brands.values.none { it.displayName == "新光茶飲" })
        assertEquals("brand_shanwu", vault.draft("draft_s3").brandId)
    }

    // ---------------------------------------------------------------- 換帳號、登出

    @Test
    fun 換帳號與登出_面板關閉且打的字清掉() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        assertTrue("打的字在面板上", textExists("新光茶飲"))

        // 換到另一個帳號：舊面板關閉、舊字不帶過去，打開新帳號的草稿也看不到舊字。
        val other = buildBackend("ws_other", "draft_other", "brand_other", "山霧設計")
        presenter.bind(other.repository)
        settle()
        assertTrue("換帳號面板關閉", !row("brand-picker-search"))
        assertTrue("舊帳號打的字不再顯示：${visibleTexts()}", !textExists("新光茶飲"))

        presenter.openDraftById("draft_other", DraftTab.Summary)
        awaitCondition { presenter.ui.value.draft?.draftId == "draft_other" }
        openPicker()
        assertEquals("新帳號面板是空的", "", editableText("brand-picker-search"))
        assertTrue("沒有舊字", !textExists("新光茶飲"))

        input("brand-picker-search", "另一家")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        presenter.bind(null)
        settle()
        assertTrue("登出面板關閉", !row("brand-picker-search"))
        assertTrue("登出打的字清掉：${visibleTexts()}", !textExists("另一家"))
        val before = api.brandAssignCalls.size
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("舊帳號不會被送出", before, api.brandAssignCalls.size)
    }

    // ---------------------------------------------------------------- 重試成功的快訊（票 #115）

    @Test
    fun 跨品牌重試成功的快訊寫這一筆真正搬去的品牌與案子() {
        launch()
        openPicker()
        input("brand-picker-search", "晴禾")
        compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
        settle()
        api.brandAssignFailures += ApiException("internal", 500, "boom")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        val id = deals.crossBrandAction("draft_s3")!!.clientMutationId
        presenter.clearNotice()

        presenter.retryCrossBrand(id)

        awaitCondition { presenter.ui.value.notice?.message?.startsWith("已歸到") == true }
        assertEquals("已歸到〈晴禾選品・五店擴點〉", presenter.ui.value.notice?.message)
    }

    @Test
    fun 同品牌歸案重試成功的快訊寫這一筆真正搬去的案子() {
        launch()
        openPicker()
        compose.onNodeWithTag("deal-action:PICK:deal_shanwu_old").performClick()
        settle()
        api.assignUnavailable = true
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        settle()
        val id = deals.onlineAssignment("draft_s3")!!.clientMutationId
        api.assignUnavailable = false
        presenter.clearNotice()

        presenter.retryDealAssignment(id)

        awaitCondition { presenter.ui.value.notice?.message?.startsWith("已歸到") == true }
        assertEquals("已歸到〈山霧設計・山霧舊案〉", presenter.ui.value.notice?.message)
    }

    // ---------------------------------------------------------------- 從打字到新品牌底下有案子

    @Test
    fun 從打字新增歸檔到新品牌底下開新案_一路走完() {
        launch()
        openPicker()
        input("brand-picker-search", "新光茶飲")
        compose.onNodeWithTag("brand-picker-add").performClick()
        settle()
        compose.onNodeWithTag("brand-picker-confirm").performClick()
        settle()
        assertTrue("確定後面板關閉", !row("brand-picker-search"))

        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        awaitCondition {
            val deal = presenter.ui.value.draft?.deal
            deal?.brandDisplayName == "新光茶飲" && deal.brandId.isNotBlank() && deal.brandId != "brand_shanwu"
        }
        val newBrandId = presenter.ui.value.draft!!.deal!!.brandId
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, vault.draft("draft_s3").assignmentStatus)
        assertTrue("待辦跟著到新品牌", vault.todos("draft_s3").any { it.text == "整理 POS 欄位對照表" })
        assertTrue("案情跟著到新品牌", vault.draft("draft_s3").brandFactsList.any { it.text == "預算由總部核准" })
        assertTrue("雲端新品牌底下有這份草稿", api.serverDrafts["draft_s3"]!!.brandId == newBrandId)

        // 沿用現有歸案後的「開新案」流程。
        compose.onNodeWithTag("deal-new").performClick()
        awaitTag("deal-new-input")
        input("deal-new-input", "開店專案")
        settle()
        compose.onNodeWithTag("deal-action:NEW:draft_s3").performClick()
        settle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        settle()
        awaitCondition {
            val deal = presenter.ui.value.draft?.deal
            deal?.status == DealAssignmentStateUi.CONFIRMED && deal.shortName == "開店專案"
        }
        val deal = presenter.ui.value.draft!!.deal!!
        assertEquals(newBrandId, deal.brandId)
        assertEquals("新光茶飲", deal.brandDisplayName)
        assertNotNull(vault.draft("draft_s3").dealId)

        presenter.openBrand(newBrandId)
        awaitText("開店專案")
        assertTrue("品牌頁標題是新品牌", textExists("新光茶飲"))
        assertTrue("品牌頁的新案看得到原待辦", textExists("下一步：整理 POS 欄位對照表"))
        assertTrue("雲端的新案屬於新品牌", api.serverDeals.values.any { it.brandId == newBrandId && it.shortName == "開店專案" })
    }

    @Test
    fun 雲端品牌目錄裡沒有會議的新品牌也出現在選品牌面板() {
        launch()
        val created = runBlocking { repository.createBrand("brand_req_picker_cloud", "新光茶飲") }
        val brand = (created as com.toptomcruise.missy.v2.data.brand.BrandCreateResult.Created).brand
        openPicker()
        awaitCondition { row("brand-pick-brand:${brand.brandId}") }
        assertTrue("沒有會議或案子的雲端品牌也列在選品牌面板：${visibleTexts()}", textExists("新光茶飲"))
        assertTrue("它底下沒有案子，不是從草稿或案子推出來的", row("brand-pick-brand:${brand.brandId}"))
    }

    // ---------------------------------------------------------------- 底座

    private data class Backend(
        val vault: Vault,
        val api: DealFakeCloud,
        val deals: DealCoordinator,
        val repository: MissyRepository,
    )

    private fun buildBackend(workspace: String, draftId: String, brandId: String, brandName: String, seedMaybeSameName: Boolean = false): Backend {
        val v = Vault(testDatabase(), clock, { taipei })
        val a = DealFakeCloud()
        val n = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val d = DealCoordinator(v, a, clock, { taipei }, scheduleFlush = {}, onNotice = { n.tryEmit(it) })
        val e = DraftEditor(v, a, clock, schedule = {})
        val tmp = TestDatabaseDirs.newDir("brand-picker-")
        cleanup += { tmp.deleteRecursively() }
        val repo = MissyRepository(
            vault = v,
            editor = e,
            processor = ProcessingCoordinator(v, a, SegmentUploader(a) { emptyList() }, clock, { taipei.id }),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(tmp, v),
            scope = scope,
            zone = { taipei },
            deals = d,
            dealNoticesFlow = n,
            cloudApi = a,
        )
        seedDeal(v, a, "deal_wudian", "五店擴點", "brand_qinghe", "晴禾選品", 0)
        seedDeal(v, a, "deal_shanwu_old", "山霧舊案", brandId, brandName, 1)
        if (seedMaybeSameName) {
            seedDeal(v, a, "deal_life", "週年活動", "brand_qinghe_life", "晴禾", 2)
        }
        var draft = dealLabelDraft(
            draftId = draftId,
            dealId = "",
            dealShortName = "",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            brandId = brandId,
            brandDisplayName = brandName,
        )
        draft = draft.toBuilder()
            .addTodos(dealTodo("todo_$draftId", draftId, "整理 POS 欄位對照表"))
            .addBrandFacts(dealFact("fact_$draftId", brandId, "預算由總部核准", pendingId = "pending_$draftId"))
            .build()
        v.saveDraft(draft)
        a.seedDraft(draft)
        return Backend(v, a, d, repo)
    }

    private fun launch(seedMaybeSameName: Boolean = false) {
        val tmpAuthApi = FakeCloudApi()
        auth = AuthRepository(
            api = tmpAuthApi,
            session = object : SessionAccess {
                private var s: SessionPair? = SessionPair("tok", "ws_test")
                override fun session() = s
                override fun deviceId() = "dev_test"
                override fun save(session: SessionPair) {
                    s = session
                }
                override fun clear() {
                    s = null
                }
            },
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val first = buildBackend("ws_test", "draft_s3", "brand_shanwu", "山霧設計", seedMaybeSameName)
        vault = first.vault
        api = first.api
        deals = first.deals
        repository = first.repository
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        presenter = T1Presenter(repository, auth, context, scope, clock = clock, zone = taipei)
        compose.setContent { MissyTheme { T1App(presenter) } }
        presenter.openDraftById("draft_s3", DraftTab.Summary)
        awaitCondition { presenter.ui.value.draft?.draftId == "draft_s3" }
        assertTrue(runBlockingRefresh(repository))
        awaitCondition { presenter.ui.value.draft?.deal?.brandGroups?.isNotEmpty() == true }
    }

    private fun seedDeal(v: Vault, a: DealFakeCloud, dealId: String, shortName: String, brandId: String, brandName: String, order: Long) {
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName(shortName)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        v.saveDeal(deal, sortOrder = order)
        a.seedDeal(deal)
    }

    private fun runBlockingRefresh(repo: MissyRepository): Boolean = runBlocking { repo.refreshAllDeals() }

    private fun openPicker() {
        compose.onNodeWithTag("deal-pick").performClick()
        awaitTag("brand-picker-search")
        settle()
    }

    private fun input(tag: String, text: String) {
        field(tag).performTextReplacement(text)
        settle()
    }

    private fun field(tag: String) =
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))

    private fun editableText(tag: String): String =
        field(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun boundsTop(tag: String): Float =
        compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top

    private fun disabled(tag: String): Boolean =
        compose.onAllNodes(SemanticsMatcher("disabled $tag") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) == tag &&
                node.config.getOrNull(SemanticsProperties.Disabled) != null
        }).fetchSemanticsNodes().isNotEmpty()

    private fun visibleTexts(): String = compose.onAllNodes(SemanticsMatcher("all") { true }).fetchSemanticsNodes()
        .joinToString(" | ") { node ->
            (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text) +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString("/")
        }

    private fun textExists(text: String): Boolean {
        val wanted = text.replace("\u2060", "").replace("\u00A0", " ")
        return compose.onAllNodes(SemanticsMatcher("text $text") { node ->
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { texts += it }
            texts.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(wanted) }
        }).fetchSemanticsNodes().isNotEmpty()
    }

    private fun row(tag: String): Boolean =
        compose.onAllNodes(SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag })
            .fetchSemanticsNodes().isNotEmpty()

    private fun awaitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
            10_000,
        )
    }

    private fun awaitText(text: String) {
        awaitCondition { textExists(text) }
    }

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
    }

    private fun awaitCondition(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時", predicate())
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow() = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}
