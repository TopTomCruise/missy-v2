package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.contact.ContactStore
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.ocr.CardImageLoader
import com.toptomcruise.missy.v2.ocr.CardOcrErrorCode
import com.toptomcruise.missy.v2.ocr.CardOcrException
import com.toptomcruise.missy.v2.ocr.CardOcrField
import com.toptomcruise.missy.v2.ocr.CardOcrFields
import com.toptomcruise.missy.v2.ocr.CardOcrFiles
import com.toptomcruise.missy.v2.ocr.CardOcrResult
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.letterParagraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #230：聯絡人畫面從真的 Vault 走到個案頁、品牌頁、信稿。
 * 雲端只接 FakeCloudApi；聯絡人本身只寫本機。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ContactUiJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>(StandardTestDispatcher())

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var injectedStore: ContactStore? = null

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private val shownPresenter = mutableStateOf<T1Presenter?>(null)
    private var generation by mutableIntStateOf(0)
    private val effectProbe = mutableStateOf<((Thread) -> Unit)?>(null)

    private val workspace = "ws_test"
    private val brandId = "brand_qinghe"
    private val brandLife = "brand_qinghe_life"
    private val brandHong = "brand_hongyu"
    private val dealId = "deal_wudian"
    private val letterId = "letter_email"
    private val draftId = "draft_contacts"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        rebuild()
        compose.setContent {
            MissyTheme {
                key(generation) {
                    shownPresenter.value?.let { T1App(it) }
                }
                effectProbe.value?.let { report ->
                    LaunchedEffect(report) {
                        withContext(Dispatchers.IO) { Thread.sleep(50) }
                        report(Thread.currentThread())
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 測試環境（票 #349）

    /**
     * 正式 App 的畫面效果跑在主執行緒，等完背景工作一定回主執行緒。
     * 測試預設的排程器不會：名片預覽解完圖就停在背景執行緒寫畫面狀態，和主執行緒撞在一起偶爾紅。
     */
    @Test
    fun 畫面效果等完背景工作要回到主執行緒() {
        val resumedOn = java.util.concurrent.atomic.AtomicReference<Thread>()
        compose.runOnUiThread { effectProbe.value = { resumedOn.set(it) } }
        awaitPresenter { resumedOn.get() != null }
        assertEquals(Looper.getMainLooper().thread, resumedOn.get())
    }

    // ---------------------------------------------------------------- 0. 沒有品牌（票 #264）

    @Test
    fun emptyBrandHomeOpensUsableBrandPageAndCreatesBrandFromContact() {
        compose.waitForIdle()
        awaitPresenter { presenter.ui.value.home.loaded }
        assertTrue("首頁仍要有錄音入口", textExists("現在錄一場"))
        compose.onNode(hasText("現在錄一場") and hasClickAction()).assertExists()

        clickTag("nav-brands")
        awaitPresenter { presenter.ui.value.screen == T1Screen.BrandList }
        awaitTag("brand-empty")
        assertTrue("要說明還沒有品牌", textExists("還沒有品牌"))
        assertFalse("空狀態不畫載入骨架", textExists("正在讀取品牌"))
        assertFalse("不能只跳一句就留在首頁", textExists("還沒有商機可以看"))
        assertTrue("空狀態只放一顆新增品牌", compose.onAllNodesWithTag("brand-add").fetchSemanticsNodes().isEmpty())

        clickTag("brand-empty-add")
        typeBrandName("山霧設計")
        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.screen == T1Screen.Brand }
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("陳怡君")
        field(1).performTextReplacement("0922-111-222")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        awaitText("山霧設計")
        awaitText("陳怡君")
        val created = api.brands.values.single { it.displayName == "山霧設計" }
        assertEquals("儲存後回到剛建立的品牌頁", created.brandId, presenter.ui.value.brandPage?.brandId)
        assertEquals("聯絡人屬於剛建立的品牌", setOf(created.brandId), vault.allContacts().single().brandIds.toSet())
    }

    @Test
    fun legacyUnassignedDraftWithoutBrandOpensUsableBrandEmptyState() {
        vault.saveDraft(
            dealLabelDraft(
                draftId = "draft_legacy_unassigned",
                dealId = "",
                dealShortName = "",
                status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                brandId = "",
                brandDisplayName = "",
            ),
        )
        awaitPresenter { presenter.ui.value.home.loaded && presenter.ui.value.home.drafts.any { it.draftId == "draft_legacy_unassigned" } }

        clickTag("nav-brands")
        awaitPresenter { presenter.ui.value.screen == T1Screen.BrandList }
        awaitTag("brand-empty")
        awaitTag("brand-empty-add")
        assertFalse("舊草稿沒品牌不能只剩一句提示", textExists("還沒有商機可以看"))
        clickTag("nav-next")
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        assertTrue("回首頁後舊草稿還在", presenter.ui.value.home.drafts.any { it.draftId == "draft_legacy_unassigned" })
    }

    // ---------------------------------------------------------------- 1. 案子頁與品牌頁同一份

    @Test
    fun 個案頁與品牌頁顯示同一份聯絡人_遮罩電話且編輯一處另一處立刻更新() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        val chen = saved(
            vault.createContact(
                ContactDraft(
                    name = "陳怡君",
                    brandIds = listOf(brandId),
                    phone = "0922-111-222",
                    email = "chen@qinghe.example",
                    title = "行銷主任",
                    company = "晴禾選品股份有限公司",
                ),
            ),
        )

        presenter.openBrand(brandId)
        awaitText("陳怡君")
        awaitTag("contact-card:${chen.id}")
        awaitText("0922-***-222")
        awaitTag("contact-add")
        assertFalse("品牌頁不能露出電話全碼", textExists("0922-111-222"))

        openDeal()
        awaitTag("contact-add")
        awaitTag("contact-card:${chen.id}")
        assertFalse("商機頁不能露出電話全碼", textExists("0922-111-222"))

        clickTag("contact-card:${chen.id}")
        awaitText("編輯聯絡人")
        assertTrue("電話全碼只在編輯頁顯示", textExists("0922-111-222"))
        editCardField(chen.id, ContactField.NAME, "王小明")
        awaitPresenter { vault.contact(chen.id)!!.name == "王小明" }
        awaitText("王小明")
        assertEquals("真的 Vault 已更新", "王小明", vault.contact(chen.id)!!.name)
        assertEquals("只有一位，不新增第二筆", 1, vault.allContacts().size)

        presenter.openBrand(brandId)
        awaitText("王小明")
        awaitTag("contact-card:${chen.id}")
        assertFalse("品牌頁立刻看到更新，舊名字不再出現", textExists("陳怡君"))
        assertFalse("品牌頁不露電話全碼", textExists("0922-111-222"))
    }

    @Test
    fun 一人多品牌_兩個品牌頁都看到同一筆聯絡人與遮罩電話() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        val lin = saved(
            vault.createContact(
                ContactDraft(
                    name = "林彥廷",
                    brandIds = listOf(brandId, brandLife),
                    phone = "0912-345-678",
                    email = "lin@qinghe.example",
                    title = "採購經理",
                ),
            ),
        )
        presenter.openBrand(brandId)
        awaitTag("contact-card:${lin.id}")
        awaitText("0912-***-678")
        assertTrue(textExists("晴禾生活"))
        assertFalse(textExists("0912-345-678"))

        presenter.openBrand(brandLife)
        awaitTag("contact-card:${lin.id}")
        awaitText("lin@qinghe.example")
        assertEquals("兩頁是同一筆 contact id", listOf(lin.id), vault.contactsForBrand(brandLife).map { it.id })
        assertFalse(textExists("0912-345-678"))
        assertEquals(1, vault.allContacts().size)
    }

    // ---------------------------------------------------------------- 2. 新增表單

    @Test
    fun 加聯絡人先四欄與更多欄位_有掃描名片次要按鈕() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        awaitText("新增聯絡人")
        assertFalse("拍照收在掃描名片裡", textExists("拍照"))
        assertFalse("選照片收在掃描名片裡", textExists("選照片"))
        assertTrue("票 #192 入口是掃描名片次要按鈕", textExists("掃描名片"))
        awaitTag("contact-scan-card")
        assertEquals("先只顯示四欄", 4, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        assertTrue(textExists("姓名"))
        assertTrue(textExists("手機"))
        assertTrue(textExists("LINE 名稱"))
        assertTrue(textExists("Email"))
        assertFalse("更多欄位收起來", textExists("公司電話"))
        assertTrue("預設屬於目前品牌", textExists("晴禾選品"))

        clickTag("contact-more")
        awaitText("收起欄位")
        assertEquals("展開後九欄", 9, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        assertTrue(textExists("公司"))
        assertTrue(textExists("職稱"))
        assertTrue(textExists("公司電話"))
        assertTrue(textExists("分機"))
        assertTrue(textExists("統編"))

        // 加其他已知品牌：用共用的選品牌面板，可篩選、可多選。
        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:brand_qinghe_life")
        field(9).performTextReplacement("生活")
        awaitTag("brand-pick-brand:brand_qinghe_life")
        assertTrue("篩選後不相符的品牌收起", compose.onAllNodesWithTag("brand-pick-brand:$brandId").fetchSemanticsNodes().isEmpty())
        clickTag("brand-pick-brand:brand_qinghe_life")
        awaitPresenter { presenter.ui.value.contactEditor!!.selectedBrandIds.contains(brandLife) }
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertTrue(textExists("晴禾生活"))
    }

    @Test
    fun 只有一個已知品牌時仍可打開選品牌面板選其他品牌或建立新品牌() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        awaitTag("contact-brands-open")
        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:$brandId")

        // 只有一個已知品牌也不只能選它：共用面板的最後一列可以打新品牌，先只記在畫面。
        val search = compose.onAllNodes(hasSetTextAction())[4]
        search.performTextReplacement("新光茶飲")
        compose.waitForIdle()
        awaitTag("brand-picker-add")
        clickTag("brand-picker-add")
        awaitTag("brand-picker-confirm")
        clickTag("brand-picker-confirm")
        compose.waitForIdle()
        awaitText("新光茶飲")
        assertTrue("面板收起，新品牌只記在畫面", compose.onAllNodesWithTag("brand-picker-search").fetchSemanticsNodes().isEmpty())
        assertTrue("還沒有按儲存，不能建立任何品牌", api.brandCreateCalls.isEmpty())
        assertTrue("雲端沒有任何新品牌", api.brands.values.none { it.displayName == "新光茶飲" })

        // 按取消／放棄離開：什麼都不建立。
        clickTag("contact-cancel")
        awaitTag("contact-leave-discard")
        clickTag("contact-leave-discard")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertTrue("取消後也沒有建立品牌", api.brandCreateCalls.isEmpty())
        assertTrue(api.brands.values.none { it.displayName == "新光茶飲" })
        assertTrue("取消後沒有存聯絡人", vault.allContacts().isEmpty())
    }

    @Test
    fun 缺姓名缺品牌缺聯絡方式時儲存不能按且看得出缺什麼() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        awaitTag("contact-missing-name")
        awaitTag("contact-missing-method")
        assertTrue(textExists("請填姓名"))
        assertTrue(textExists("手機、LINE 名稱或 Email 至少填一項"))

        // 取消唯一的品牌 → 看得出缺品牌。
        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:$brandId")
        clickTag("brand-pick-brand:$brandId")
        awaitPresenter { presenter.ui.value.contactEditor!!.selectedBrandIds.isEmpty() }
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        awaitTag("contact-missing-brand")
        assertTrue(textExists("請至少選一個品牌"))
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()

        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:brand_qinghe_life")
        clickTag("brand-pick-brand:brand_qinghe_life")
        awaitPresenter { presenter.ui.value.contactEditor!!.selectedBrandIds == listOf(brandLife) }
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        field(0).performTextReplacement("林彥廷")
        field(1).performTextReplacement("0912-345-678")
        compose.waitForIdle()
        compose.onAllNodesWithTag("contact-save")[0].assertIsEnabled()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val saved = vault.allContacts().single()
        assertEquals("林彥廷", saved.name)
        assertEquals(listOf(brandLife), saved.brandIds)
        assertEquals("0912-345-678", saved.phone)
    }

    // ---------------------------------------------------------------- 3. 重複與編輯保留品牌

    @Test
    fun 手機或Email重複顯示既有那位_不合併不覆蓋_改掉才可儲存_主要動作看既有() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val chen = saved(
            vault.createContact(
                ContactDraft(
                    name = "陳怡君",
                    brandIds = listOf(brandId),
                    phone = "0922-111-222",
                    email = "chen@qinghe.example",
                    title = "行銷主任",
                    company = "晴禾選品股份有限公司",
                ),
            ),
        )
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("另一個人")
        field(1).performTextReplacement("0922-111-222")
        field(2).performTextReplacement("另一人的 LINE")
        field(3).performTextReplacement("another@example.com")
        awaitTag("contact-existing-panel")
        assertTrue(textExists("這個手機已有聯絡人"))
        assertTrue(textExists("陳怡君"))
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        clickTag("contact-existing-view")
        awaitTag("contact-existing-sheet")
        val sheetTexts = collectTexts(compose.onAllNodesWithTag("contact-existing-sheet")[0].fetchSemanticsNode())
        assertTrue("既有資料面板電話遮罩", sheetTexts.any { normalize(it).contains("0922-***-222") })
        assertFalse("既有資料面板不露全碼", sheetTexts.any { it.contains("0922-111-222") })
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()

        // Email 重複也要擋，改掉任何一個重複欄位才解鎖。
        field(1).performTextReplacement("0987-654-321")
        field(3).performTextReplacement("chen@qinghe.example")
        compose.waitForIdle()
        assertTrue(textExists("這個 Email 已有聯絡人"))
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        field(3).performTextReplacement("another@example.com")
        compose.waitForIdle()
        awaitPresenter { presenter.ui.value.contactEditor!!.existing == null }
        compose.onAllNodesWithTag("contact-save")[0].assertIsEnabled()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(2, vault.allContacts().size)
        assertEquals("原聯絡人不被覆蓋", chen, vault.contact(chen.id))
        assertEquals("原聯絡人不被合併", "0987-654-321", vault.allContacts().first { it.name == "另一個人" }.phone)
    }

    @Test
    fun 公司電話相同不擋新增() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        saved(vault.createContact(ContactDraft(name = "手機本人", brandIds = listOf(brandId), phone = "0912-345-678")))
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("公司電話本人")
        clickTag("contact-more")
        // more 展開後欄位順序：姓名0 手機1 LINE2 Email3 公司4 職稱5 公司電話6 分機7 統編8
        field(6).performTextReplacement("0912-345-678")
        field(3).performTextReplacement("company@example.com")
        compose.waitForIdle()
        assertTrue("公司電話相同不算重複", compose.onAllNodesWithTag("contact-existing-panel").fetchSemanticsNodes().isEmpty())
        compose.onAllNodesWithTag("contact-save")[0].assertIsEnabled()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(2, vault.allContacts().size)
    }

    @Test
    fun 編輯保留目前查不到名稱的原有品牌() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        val contact = saved(
            vault.createContact(
                ContactDraft(name = "林彥廷", brandIds = listOf(brandId, "brand_vanished"), phone = "0912-345-678"),
            ),
        )
        openDeal()
        awaitTag("contact-card:${contact.id}")
        clickTag("contact-card:${contact.id}")
        awaitText("編輯聯絡人")
        editCardField(contact.id, ContactField.NAME, "林彥廷改")
        awaitPresenter { vault.contact(contact.id)!!.name == "林彥廷改" }
        val updated = vault.contact(contact.id)!!
        assertEquals("林彥廷改", updated.name)
        assertTrue("查不到名稱的原有品牌要保留", "brand_vanished" in updated.brandIds)
        assertTrue("目前品牌也要保留", brandId in updated.brandIds)
    }

    // ---------------------------------------------------------------- 4. 刪除 4 秒復原

    @Test
    fun 品牌底下沒有案子時_品牌頁照樣能加聯絡人_刪掉最後一位也還在() {
        vault.replaceBrandCache(
            listOf(com.toptomcruise.missy.v2.Brand.newBuilder().setBrandId("brand_new").setDisplayName("新光茶飲").build()),
        )
        val only = saved(vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf("brand_new"), phone = "0912-345-678")))

        presenter.openBrand("brand_new")
        awaitPresenter { presenter.ui.value.brandPage?.brandId == "brand_new" }
        assertTrue("這個品牌沒有商機", presenter.ui.value.brandPage!!.deals.isEmpty())
        awaitTag("contact-add")

        clickTag("contact-card:${only.id}")
        awaitText("編輯聯絡人")
        clickTag("contact-delete")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        awaitPresenter { presenter.ui.value.brandPage?.contacts?.isEmpty() == true }

        clickTag("contact-add")
        awaitTag("contact-editor")
    }

    @Test
    fun 刪除後可復原回到原本一位_內容與品牌一樣() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        val original = saved(
            vault.createContact(
                ContactDraft(
                    name = "林彥廷",
                    brandIds = listOf(brandId, brandLife),
                    phone = "0912-345-678",
                    companyPhone = "02-2712-3456",
                    phoneExtension = "208",
                    lineName = "彥廷 Lin",
                    email = "lin@qinghe.example",
                    company = "晴禾選品股份有限公司",
                    title = "採購經理",
                    taxId = "24567891",
                ),
            ),
        )
        openDeal()
        awaitTag("contact-card:${original.id}")
        clickTag("contact-card:${original.id}")
        awaitText("編輯聯絡人")
        clickTag("contact-delete")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(null, vault.contact(original.id))
        awaitText("已刪除聯絡人 林彥廷")
        val undo = presenter.ui.value.notice?.undo?.clientMutationId
        assertNotNull("刪除要有復原", undo)
        presenter.undo(undo!!)
        awaitPresenter { vault.contact(original.id) != null }
        compose.waitForIdle()
        awaitTag("contact-card:${original.id}")
        assertEquals("復原內容與品牌都一樣（同一筆）", original, vault.contact(original.id))
    }

    @Test
    fun 刪除超過四秒不能再復原() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val contact = saved(vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandId), phone = "0912-345-678")))
        openDeal()
        awaitTag("contact-card:${contact.id}")
        clickTag("contact-card:${contact.id}")
        awaitText("編輯聯絡人")
        clickTag("contact-delete")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val undo = presenter.ui.value.notice?.undo?.clientMutationId
        assertNotNull(undo)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(4_500))
        compose.waitForIdle()
        presenter.undo(undo!!)
        compose.waitForIdle()
        assertNull("超過 4 秒不能復原", vault.contact(contact.id))
    }

    // ---------------------------------------------------------------- 5. 未存變更離開

    @Test
    fun 未存變更離開先問_返回鍵與換頁都攔_繼續編輯保留內容_放棄不寫入() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("打到一半")

        clickTag("contact-cancel")
        awaitTag("contact-leave-continue")
        assertTrue(textExists("離開編輯？"))
        // 實心鈕是「繼續編輯」
        assertTrue(textExists("繼續編輯"))
        clickTag("contact-leave-continue")
        compose.waitForIdle()
        assertTrue("繼續編輯後表單還在", compose.onAllNodesWithTag("contact-editor").fetchSemanticsNodes().isNotEmpty())
        assertEquals("打到一半", editableTexts().first())

        // 系統返回手勢 / 返回鍵
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        awaitTag("contact-leave-discard")
        clickTag("contact-leave-discard")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertTrue("放棄不寫入", vault.allContacts().isEmpty())
        assertNull("放棄清掉本機草稿", vault.setting("contact_editor_draft"))

        // 換頁（例如打開另一個品牌）也要先問，不能直接離開。
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("又被攔住")
        presenter.openBrand(brandLife)
        compose.waitForIdle()
        assertTrue("換頁被攔下，編輯頁還在", compose.onAllNodesWithTag("contact-editor").fetchSemanticsNodes().isNotEmpty())
        awaitTag("contact-leave-continue")
        clickTag("contact-leave-continue")
        compose.waitForIdle()
        assertEquals("又被攔住", editableTexts().first())
    }

    // ---------------------------------------------------------------- 6. 儲存失敗與連按

    @Test
    fun 儲存失敗內容都還在可重試_連按兩次只存一位() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val store = FaultyStore { repository }
        injectedStore = store
        presenter = createPresenter(store)
        shownPresenter.value = presenter
        generation++
        compose.waitForIdle()
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("王小明")
        field(1).performTextReplacement("0912-777-888")
        field(3).performTextReplacement("secret@example.com")
        store.failNextCreate = true
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        assertTrue(textExists("沒有儲存，內容都還在。"))
        assertEquals("失敗沒有寫入", 0, vault.allContacts().size)
        assertTrue("打的字還在", editableTexts().contains("王小明"))
        assertTrue(editableTexts().contains("0912-777-888"))
        assertTrue(editableTexts().contains("secret@example.com"))
        val failedTexts = compose.onAllNodesWithTag("contact-save-failed").fetchSemanticsNodes().flatMap(::collectTexts)
        assertFalse("失敗訊息不帶個資", failedTexts.any { it.contains("secret@example.com") || it.contains("0912-777-888") || it.contains("王小明") })

        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(1, vault.allContacts().size)

        // 連按兩次只存一位
        presenter.openAddContact(brandId)
        compose.waitForIdle()
        presenter.changeContactField(ContactField.NAME, "連按")
        presenter.changeContactField(ContactField.PHONE, "0988-111-222")
        presenter.saveContact()
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("連按兩次只多一位", 2, vault.allContacts().size)
    }

    // ---------------------------------------------------------------- 7. 被系統關掉或轉向

    @Test
    fun 打到一半App被關掉再開_打的字與品牌都還在() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("打到一半")
        field(1).performTextReplacement("0912-222-333")
        clickTag("contact-more")
        awaitPresenter { presenter.ui.value.contactEditor?.moreExpanded == true }
        // 欄位展開後公司是第 5 個（index 4）
        field(4).performTextReplacement("晴禾選品股份有限公司")
        awaitPresenter { vault.setting("contact_editor_draft") != null }

        // 模擬 App 被系統關掉／轉向：整個 presenter 與 repository 重建，只留同一份 Vault。
        rebuild()
        compose.waitForIdle()
        awaitPresenter { presenter.ui.value.contactEditor != null }
        assertEquals(T1Screen.Deal, presenter.ui.value.screen)
        awaitText("打到一半")
        assertTrue(editableTexts().contains("晴禾選品股份有限公司"))
        assertTrue(textExists("收起欄位"))
    }

    // ---------------------------------------------------------------- 8. 換帳號或登出

    @Test
    fun 編輯中登出或換帳號_草稿不寫進另一帳號也不跳提示() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("甲的草稿")
        awaitPresenter { vault.setting("contact_editor_draft") != null }

        presenter.bind(null)
        compose.waitForIdle()
        assertNull("登出後編輯頁收起", presenter.ui.value.contactEditor)
        assertNull("登出不跳提示", presenter.ui.value.notice)
        assertFalse(presenter.ui.value.contactEditor?.leaveConfirm == true)

        val vaultB = Vault(testDatabase(), clock, { taipei })
        val apiB = FakeCloudApi()
        val repoB = buildRepository(vaultB, apiB, "ws_other")
        presenter.bind(repoB)
        compose.waitForIdle()
        assertNull("換到乙帳號不承接甲的編輯頁", presenter.ui.value.contactEditor)
        assertNull("換帳號不跳提示", presenter.ui.value.notice)
        assertTrue("甲打的字不寫進乙", vaultB.allContacts().isEmpty())
        assertNull("乙沒有甲的草稿", vaultB.setting("contact_editor_draft"))
        assertTrue("甲自己也還沒被儲存", vault.allContacts().isEmpty())
    }

    // ---------------------------------------------------------------- 9. 離線與隱私

    @Test
    fun 信稿補Email時別的手機已填過Email_先看到雲端現在的Email再決定() {
        awaitPresenter { api.contactListCalls >= 1 }
        Thread.sleep(50)
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val cloud = com.toptomcruise.missy.v2.Contact.newBuilder()
            .setWorkspaceId(workspace)
            .setContactId("contact_lin")
            .addBrandIds(brandId)
            .setName("林彥廷")
            .setRevision(1)
            .setState(com.toptomcruise.missy.v2.ContactState.CONTACT_STATE_ACTIVE)
            .build()
        api.contacts["contact_lin"] = cloud
        val lin = saved(
            vault.createContact(
                ContactDraft(name = "林彥廷", brandIds = listOf(brandId), phone = "0912-345-678", cloudContactId = "contact_lin", cloudRevision = 1),
            ),
        )
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("林彥廷").setEmail("").build())
        openMail()
        pickContactForRow(0, lin.id)
        awaitTag("contact-store-email")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("typed.here@qinghe.example")
        compose.waitForIdle()

        // 另一支手機先替同一位補了不同的 Email。
        api.editContactElsewhere("contact_lin") { setEmail("other.phone@qinghe.example") }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitTag("contact-mail-update-failed")

        assertEquals("雲端還沒被蓋掉", "other.phone@qinghe.example", api.contacts.getValue("contact_lin").email)
        assertTrue("剛打的字還在", editableTexts().any { it == "typed.here@qinghe.example" })
        assertTrue("要看得到雲端現在的 Email 才能決定蓋不蓋", textExists("other.phone@qinghe.example"))
    }

    @Test
    fun 斷網新增修改刪除都留著可重試_連網後才寫手機且電話不上雲() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        ShadowLog.clear()
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("離線王")
        field(1).performTextReplacement("0912-333-444")
        field(3).performTextReplacement("offline@example.com")
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        assertTrue(textExists("沒有網路，連上後再試"))
        assertTrue("打的字還在", editableTexts().contains("離線王"))
        assertTrue("表單還在", presenter.ui.value.contactEditor != null)
        assertTrue("斷網不寫本機", vault.allContacts().isEmpty())
        assertTrue("斷網不送雲端", api.contactCreateCalls.isEmpty())

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val created = vault.allContacts().single()
        assertEquals("離線王", created.name)
        assertEquals("contact_fake_1", created.cloudContactId)
        val sent = ProtoJson.write(api.contactCreateCalls.single().request)
        assertTrue("新增雲端只送姓名 Email 品牌職稱", sent.contains("offline@example.com"))
        assertFalse("電話不上雲", sent.contains("0912-333-444"))

        // 票 #292：已上雲的聯絡人，修改與刪除也要等雲端；斷網不動手機。
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        awaitTag("contact-card:${created.id}")
        clickTag("contact-card:${created.id}")
        awaitText("編輯聯絡人")
        editCardField(created.id, ContactField.NAME, "離線王改")
        awaitTag("contact-error:${created.id}:NAME")
        assertTrue(textExists("沒有網路，連上後再試"))
        assertTrue("打的字還在", editableTexts().contains("離線王改"))
        assertEquals("斷網不改手機", "離線王", vault.contact(created.id)!!.name)
        clickTag("contact-delete")
        awaitText("沒有刪除")
        assertEquals("斷網不刪手機", "離線王", vault.contact(created.id)!!.name)
        assertTrue("斷網不送雲端", api.contactUpdateCalls.isEmpty() && api.contactDeleteCalls.isEmpty())

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("contact-field-done:${created.id}:NAME")
        awaitPresenter { vault.contact(created.id)!!.name == "離線王改" }
        assertFalse("修改請求不帶電話", ProtoJson.write(api.contactUpdateCalls.single()).contains("0912-333-444"))
        clickTag("contact-delete")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushContactDeletes() }
        assertNull(vault.contact(created.id))
        assertEquals(1, api.contactDeleteCalls.size)
        assertTrue("不上傳", api.uploads.isEmpty())
        assertTrue("不建草稿", api.draftCalls.isEmpty())
        val logs = ShadowLog.getLogs().map { it.msg.orEmpty() + " " + it.throwable?.toString().orEmpty() }
        for (secret in listOf("離線王", "0912-333-444", "offline@example.com")) {
            assertTrue("日誌不能出現聯絡人個資 $secret", logs.none { it.contains(secret) })
        }
    }

    // ---------------------------------------------------------------- 10. 信稿收件人

    @Test
    fun 信稿可從品牌聯絡人選收件人_只列本品牌_直接打字也保留() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        saved(vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandId), phone = "0912-345-678")))
        val chen = saved(
            vault.createContact(
                ContactDraft(name = "陳怡君", brandIds = listOf(brandId), phone = "0922-111-222", email = "chen@qinghe.example", title = "行銷主任"),
            ),
        )
        saved(vault.createContact(ContactDraft(name = "別品牌的人", brandIds = listOf(brandLife), email = "other@example.com")))
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("林彥廷").setEmail("lin@example.com").build())
        openMail()

        assertFalse("原本有 Email 不顯示沒有 Email", textExists("沒有 Email"))
        assertTrue("收件人下方沒有常駐的從聯絡人選", compose.onAllNodesWithTag("letter-open:CONTACT:$letterId").fetchSemanticsNodes().isEmpty())
        assertTrue("收件人下方沒有常駐的直接打字", compose.onAllNodesWithTag("letter-open:DIRECT_TYPING:$letterId").fetchSemanticsNodes().isEmpty())
        clickTag("letter-add-recipient:$letterId")
        awaitTag("recipient-row:${chen.id}")
        assertTrue(textExists("陳怡君"))
        assertFalse("選單只列這個品牌", textExists("別品牌的人"))
        clickTag("recipient-row:${chen.id}")
        awaitPresenter { currentRecipients().any { it.email == "chen@qinghe.example" } }
        compose.waitForIdle()
        awaitText("陳怡君 <chen@qinghe.example>")
        assertFalse("有 Email 後沒有 Email chip", textExists("沒有 Email"))
        assertTrue("原本的收件人還在", currentRecipients().any { it.email == "lin@example.com" })

        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        val sent = api.sentMutations.last()
        assertTrue("收件人寫進信稿", sent.bodyJson.contains("chen@qinghe.example"))
        assertFalse("請求只帶收件人姓名 Email，不帶電話", sent.bodyJson.contains("0922-111-222"))

        // 直接打字仍保留：從收件欄重選 → 直接打字。
        clickTag("letter-open:TO:$letterId")
        awaitTag("recipient-direct")
        clickTag("recipient-direct")
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("direct@example.com")
        clickTag("letter-action:TO:$letterId")
        awaitPresenter { currentRecipients().any { it.email == "direct@example.com" } }
    }

    @Test
    fun 選沒有Email聯絡人當場存回_離線失敗時聯絡人已存好信稿可重試() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val lin = saved(
            vault.createContact(
                ContactDraft(name = "林彥廷", brandIds = listOf(brandId, brandLife), phone = "0912-345-678", title = "採購經理"),
            ),
        )
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("林彥廷").setEmail("").build())
        openMail()
        awaitText("沒有 Email")
        assertTrue("收件人下方沒有常駐的從聯絡人選", compose.onAllNodesWithTag("letter-open:CONTACT:$letterId").fetchSemanticsNodes().isEmpty())
        assertTrue("收件人下方沒有常駐的直接打字", compose.onAllNodesWithTag("letter-open:DIRECT_TYPING:$letterId").fetchSemanticsNodes().isEmpty())
        pickContactForRow(0, lin.id)
        awaitTag("contact-store-email")
        val field = compose.onAllNodes(hasSetTextAction())[0]
        field.performTextReplacement("abc")
        compose.waitForIdle()
        compose.onAllNodesWithTag("letter-open:STORE_BACK:$letterId")[0].assertIsNotEnabled()
        field.performTextReplacement("lin@qinghe.example")
        compose.waitForIdle()
        compose.onAllNodesWithTag("letter-open:STORE_BACK:$letterId")[0].assertIsEnabled()

        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitText("聯絡人已存好，信稿沒有更新，可以再試一次")
        awaitTag("contact-mail-update-failed")
        val savedContact = vault.contact(lin.id)!!
        assertEquals("Email 已存回聯絡人", "lin@qinghe.example", savedContact.email)
        assertEquals("其他欄位不動", "0912-345-678", savedContact.phone)
        assertEquals("品牌不動", listOf(brandId, brandLife), savedContact.brandIds)
        assertTrue("離線時信稿沒送出", api.sentMutations.isEmpty())

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitPresenter { presenter.ui.value.mailContacts?.updateFailed == null }
        compose.waitForIdle()
        awaitText("林彥廷 <lin@qinghe.example>")
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        assertTrue("重試後信稿收件人是林彥廷 Email", api.sentMutations.last().bodyJson.contains("lin@qinghe.example"))
        assertEquals("仍只有一位聯絡人", 1, vault.allContacts().size)
    }

    @Test
    fun 從聯絡人選到沒有Email的那位_當場存回並成為收件人_內容不進日誌() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val lin = saved(
            vault.createContact(
                ContactDraft(name = "林彥廷", brandIds = listOf(brandId), phone = "0912-345-678", title = "採購經理"),
            ),
        )
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("林經理").setEmail("lin@example.com").build())
        openMail()
        ShadowLog.clear()
        assertTrue("收件人下方沒有常駐的從聯絡人選", compose.onAllNodesWithTag("letter-open:CONTACT:$letterId").fetchSemanticsNodes().isEmpty())
        assertTrue("收件人下方沒有常駐的直接打字", compose.onAllNodesWithTag("letter-open:DIRECT_TYPING:$letterId").fetchSemanticsNodes().isEmpty())

        pickContact(lin.id)
        awaitPresenter {
            presenter.ui.value.mailContacts?.recipientContactId == lin.id &&
                presenter.ui.value.mailContacts?.recipientNoEmail == true
        }
        compose.waitForIdle()
        awaitTag("contact-store-email")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("lin@qinghe.example")
        compose.waitForIdle()
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitPresenter {
            presenter.ui.value.mailContacts?.updateFailed == null &&
                currentRecipients().any { it.email == "lin@qinghe.example" }
        }
        compose.waitForIdle()
        awaitText("林彥廷 <lin@qinghe.example>")
        assertEquals("Email 存回原本那位聯絡人", "lin@qinghe.example", vault.contact(lin.id)!!.email)

        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        val sent = api.sentMutations.last()
        assertTrue("信稿送出姓名與 Email", sent.bodyJson.contains("林彥廷") && sent.bodyJson.contains("lin@qinghe.example"))
        assertFalse("信稿請求不帶電話", sent.bodyJson.contains("0912-345-678"))
        val logs = ShadowLog.getLogs().map { it.msg.orEmpty() + " " + it.throwable?.toString().orEmpty() }
        for (secret in listOf("林彥廷", "0912-345-678", "lin@qinghe.example")) {
            assertTrue("聯絡人內容不進日誌 $secret", logs.none { it.contains(secret) })
        }
    }

    @Test
    fun 草稿還沒確認品牌_收件人選單不猜品牌只留直接打字() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "陳怡君", brandIds = listOf(brandId), email = "chen@qinghe.example")))
        seedDraft(confirmed = false, recipient = Recipient.newBuilder().setName("林經理").setEmail("lin@example.com").build())
        openMail()
        assertTrue("未確認品牌不顯示從聯絡人選", compose.onAllNodesWithTag("letter-open:CONTACT:$letterId").fetchSemanticsNodes().isEmpty())
        assertTrue("沒有收件人選單", presenter.ui.value.mailContacts == null)
        clickTag("letter-open:TO:$letterId")
        compose.waitForIdle()
        assertTrue("未確認品牌點收件人列不會開選收件人面板", compose.onAllNodesWithTag("recipient-direct").fetchSemanticsNodes().isEmpty())
        assertTrue("直接打字仍可編輯收件人", compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty())
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("free@example.com")
        clickTag("letter-action:TO:$letterId")
        awaitPresenter { presenter.ui.value.draft?.letters?.firstOrNull { it.id == letterId }?.to?.firstOrNull()?.email == "free@example.com" }
    }

    // ---------------------------------------------------------------- 10b. 收件人退修（綁定聯絡人、相加不覆蓋）

    @Test
    fun 補沒有Email收件人的Email只改那一位_其他收件人不動() {
        // probeWrongTarget
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val jia = saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        val yi = saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-000-111")))
        seedDraft(
            confirmed = true,
            recipients = listOf(
                Recipient.newBuilder().setName("甲").setEmail("a@example.com").build(),
                Recipient.newBuilder().setName("乙").setEmail("").build(),
            ),
        )
        openMail()
        awaitText("沒有 Email")
        pickContactForRow(1, yi.id)
        awaitTag("contact-store-email")
        setStoreBackEmail("b@example.com")
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitPresenter { vault.contact(yi.id)?.email == "b@example.com" && presenter.ui.value.mailContacts?.updateFailed == null }
        compose.waitForIdle()

        assertEquals("甲不能被改", "a@example.com", vault.contact(jia.id)!!.email)
        assertEquals("乙存好 Email", "b@example.com", vault.contact(yi.id)!!.email)
        val recipients = currentRecipients()
        assertEquals(listOf("a@example.com", "b@example.com"), recipients.map { it.email.lowercase() })
        assertEquals("乙用新 Email 加進名單", "乙", recipients.last().name)
        assertTrue("待送不含甲被換掉的 b", recipients.none { it.name == "甲" && it.email == "b@example.com" })
    }

    @Test
    fun 待補Email改選別人後丟掉_不會寫進原收件人() {
        // probeRetryAfterChooseOther
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val jia = saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), phone = "0911-111-111")))
        saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-222-222")))
        val bing = saved(vault.createContact(ContactDraft(name = "丙", brandIds = listOf(brandId), email = "c@example.com")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("").build()))
        openMail()
        awaitText("沒有 Email")

        pickContact(jia.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "甲" }
        // 改選乙填 b，還沒存就離線改選有 Email 的丙。
        val yi = vault.allContacts().first { it.name == "乙" }
        pickContact(yi.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "乙" }
        setStoreBackEmail("b@example.com")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        pickContact(bing.id)
        awaitPresenter { presenter.ui.value.mailContacts?.updateFailed?.contains("信稿沒有更新") == true }

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        presenter.storeBackContactEmail(letterId)
        compose.waitForIdle()
        assertNull("打字內容不能跑到甲", vault.contact(jia.id)?.email)
        assertNull("乙沒有被偷存", vault.contact(yi.id)?.email)
        assertTrue("丙離線失敗沒進名單", currentRecipients().none { it.email == "c@example.com" })
    }

    @Test
    fun 離線存回後重試保留原收件人並加上這一位() {
        // probeKeepOtherOnRetry
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        val yi = saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-000-111")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("a@example.com").build()))
        openMail()
        pickContact(yi.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "乙" }
        setStoreBackEmail("b@example.com")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitText("聯絡人已存好，信稿沒有更新，可以再試一次")
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitPresenter { presenter.ui.value.mailContacts?.updateFailed == null && currentRecipients().any { it.email == "b@example.com" } }
        val emails = currentRecipients().map { it.email.lowercase() }
        assertEquals(listOf("a@example.com", "b@example.com"), emails)
    }

    @Test
    fun 選已在名單的聯絡人不重複也不覆蓋其他人() {
        // probePickAlreadyPresent
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        val yi = saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), email = "b@example.com")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("a@example.com").build()))
        openMail()
        pickContact(yi.id)
        awaitPresenter { currentRecipients().any { it.email == "b@example.com" } }
        assertEquals(listOf("a@example.com", "b@example.com"), currentRecipients().map { it.email.lowercase() })
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineLetterActions() }
        compose.waitForIdle()
        // 再選一次同一個乙：名單已有 b，不再加也不動其他人。
        pickContact(yi.id)
        compose.waitForIdle()
        assertEquals(listOf("a@example.com", "b@example.com"), currentRecipients().map { it.email.lowercase() })
    }

    @Test
    fun 補的Email已在名單時不再加第二次() {
        // probeDuplicateInList
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val jia = saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), phone = "0911-111-111")))
        seedDraft(
            confirmed = true,
            recipients = listOf(
                Recipient.newBuilder().setName("甲").setEmail("").build(),
                Recipient.newBuilder().setName("外部").setEmail("a@example.com").build(),
            ),
        )
        openMail()
        awaitText("沒有 Email")
        pickContactForRow(0, jia.id)
        awaitTag("contact-store-email")
        setStoreBackEmail("a@example.com")
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitPresenter { vault.contact(jia.id)?.email == "a@example.com" && presenter.ui.value.mailContacts?.updateFailed == null }
        compose.waitForIdle()
        val emails = currentRecipients().map { ContactMatcher.normalizeEmail(it.email) }
        assertEquals("a@example.com 只出現一次", 1, emails.count { it == "a@example.com" })
        assertTrue("其他收件人還在", currentRecipients().any { it.name == "外部" && it.email == "a@example.com" })
        assertTrue("原本的甲還在", currentRecipients().any { it.name == "甲" })
        assertNull("待補 Email 不再留著", presenter.ui.value.mailContacts?.pendingRecipientName)
    }

    @Test
    fun 存好聯絡人後重試只重送信稿_不再寫聯絡人() {
        // probeRetryIsOnlyMail
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val yi = saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-222-222")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("a@example.com").build()))
        val store = FaultyStore { repository }
        injectedStore = store
        presenter = createPresenter(store)
        shownPresenter.value = presenter
        generation++
        compose.waitForIdle()
        openMail()
        pickContact(yi.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "乙" }
        setStoreBackEmail("b@example.com")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitText("聯絡人已存好，信稿沒有更新，可以再試一次")
        assertEquals("b@example.com", vault.contact(yi.id)!!.email)

        store.failNextUpdate = true
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitPresenter { presenter.ui.value.mailContacts?.updateFailed == null && currentRecipients().any { it.email == "b@example.com" } }
        assertTrue("重試不能再呼叫 updateContact", store.failNextUpdate)
        assertEquals("b@example.com", vault.contact(yi.id)!!.email)
        assertEquals(listOf("a@example.com", "b@example.com"), currentRecipients().map { it.email.lowercase() })
    }

    @Test
    fun 信稿忙碌時存回失敗不亂說沒有網路() {
        // probeBusy
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val bing = saved(vault.createContact(ContactDraft(name = "丙", brandIds = listOf(brandId), email = "c@example.com")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("a@example.com").build()))
        openMail()
        val busyId = presenter.editLetter(letterId, LetterField.LETTER_FIELD_SUBJECT, "忙碌中", emptyList(), 0)
        assertNotNull("先讓同一封信有進行中的動作", busyId)
        pickContact(bing.id)
        awaitPresenter { presenter.ui.value.mailContacts?.updateFailed?.contains("信稿沒有更新") == true }
        val notice = presenter.ui.value.notice?.message.orEmpty()
        assertFalse("不能亂說沒有網路：$notice", notice.contains("沒有網路"))
        assertFalse("畫面也不能說沒有網路", textExists("沒有網路"))
        assertTrue("失敗時沒有加入", currentRecipients().none { it.email == "c@example.com" })
    }

    @Test
    fun Email格式不對不存聯絡人也不改信稿並顯示原因() {
        // probeInvalidDomain
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val yi = saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-222-222")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("a@example.com").build()))
        openMail()
        pickContact(yi.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "乙" }
        setStoreBackEmail("lin@bad")
        awaitText("Email 格式不對")
        compose.onAllNodesWithTag("letter-open:STORE_BACK:$letterId")[0].assertIsNotEnabled()
        presenter.storeBackContactEmail(letterId)
        compose.waitForIdle()
        assertNull("不合格不存聯絡人", vault.contact(yi.id)?.email)
        assertEquals("不改信稿", listOf("a@example.com"), currentRecipients().map { it.email })
        awaitText("Email 格式不對")
    }

    @Test
    fun 本機存聯絡人失敗照實說沒有存好聯絡人() {
        // probeInvalidReason
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val yi = saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-222-222")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("a@example.com").build()))
        val store = FaultyStore { repository }
        injectedStore = store
        presenter = createPresenter(store)
        shownPresenter.value = presenter
        generation++
        compose.waitForIdle()
        openMail()
        pickContact(yi.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "乙" }
        setStoreBackEmail("b@example.com")
        store.failNextUpdate = true
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitText("沒有存好聯絡人")
        assertNull("失敗時聯絡人沒有被寫入", vault.contact(yi.id)?.email)
        assertEquals("失敗時不改信稿", listOf("a@example.com"), currentRecipients().map { it.email })
        assertTrue("輸入內容還在", editableTexts().contains("b@example.com"))
    }

    @Test
    fun 離開信稿或關面板後待補Email清空且面板關著() {
        // probeLeave
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        val yi = saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-222-222")))
        seedDraft(confirmed = true, recipients = listOf(Recipient.newBuilder().setName("甲").setEmail("a@example.com").build()))
        openMail()

        pickContact(yi.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "乙" }
        setStoreBackEmail("private@")
        assertTrue("打字有進輸入框", editableTexts().contains("private@"))
        presenter.openMailRecipientPicker(letterId)
        awaitTag("recipient-direct")
        presenter.dismissMailRecipientPicker()
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == null }
        compose.waitForIdle()
        assertTrue("關面板後輸入框消失", compose.onAllNodesWithTag("contact-store-email").fetchSemanticsNodes().isEmpty())
        assertEquals("", presenter.ui.value.mailContacts?.emailDraft.orEmpty())
        assertTrue("關面板後面板關著", presenter.ui.value.mailContacts?.pickerOpen == false)

        pickContact(yi.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "乙" }
        setStoreBackEmail("private@")
        presenter.backHome()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        openMail()
        compose.waitForIdle()
        val after = presenter.ui.value.mailContacts
        assertEquals("回來輸入框是空的", "", after?.emailDraft.orEmpty())
        assertNull("待補 Email 丟掉", after?.pendingRecipientName)
        assertFalse("不再顯示沒有 Email", after?.recipientNoEmail == true)
        assertTrue("回來面板關著", after?.pickerOpen == false)
        assertTrue("回來沒有輸入框", compose.onAllNodesWithTag("contact-store-email").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun 任意既有收件人名單加任一位後原本每個人都在且沒有重複Email() {
        val rng = java.util.Random(230_2026L)
        repeat(300) {
            val size = rng.nextInt(6)
            val unique = mutableSetOf<String>()
            val existing = mutableListOf<Recipient>()
            while (existing.size < size) {
                val email = "user${rng.nextInt(20)}@${if (rng.nextBoolean()) "example.com" else "qinghe.example"}"
                if (!unique.add(email.lowercase())) continue
                existing += Recipient.newBuilder().setName("C${existing.size}").setEmail(email).build()
            }
            val nextEmail = if (existing.isNotEmpty() && rng.nextBoolean()) {
                val chosen = existing[rng.nextInt(existing.size)].email
                if (rng.nextBoolean()) chosen.uppercase() else chosen
            } else {
                "new${rng.nextInt(50)}@example.com"
            }
            val before = existing.toList()
            val after = addMailRecipient(existing, "新聯絡人", nextEmail)
            for (person in before) assertTrue("原本的人還在: $person", after.contains(person))
            val normalized = after.map { ContactMatcher.normalizeEmail(it.email) }
            assertEquals("沒有重複 Email: $after", normalized.size, normalized.toSet().size)
            assertTrue("新 Email 有加到或在原本名單", normalized.contains(ContactMatcher.normalizeEmail(nextEmail)))
        }
    }

    // ---------------------------------------------------------------- 10c. 第二輪退修（只靠哪一列或聯絡人編號）

    @Test
    fun 同名兩位小林從加收件人選有Email的那位只加在尾端不動空白列() {
        // probePickTailSameName
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "小林", brandIds = listOf(brandId), phone = "0911-111-111")))
        val linB = saved(vault.createContact(ContactDraft(name = "小林", brandIds = listOf(brandId), email = "b@example.com")))
        seedDraft(
            confirmed = true,
            recipients = listOf(
                Recipient.newBuilder().setName("小林").setEmail("").build(),
                Recipient.newBuilder().setName("甲").setEmail("a@example.com").build(),
            ),
        )
        openMail()
        clickTag("letter-add-recipient:$letterId")
        awaitTag("recipient-row:${linB.id}")
        clickTag("recipient-row:${linB.id}")
        awaitPresenter { currentRecipients().size == 3 && currentRecipients().last().email == "b@example.com" }
        val rows = currentRecipients().map { it.name to it.email.lowercase() }
        assertEquals(listOf("小林" to "", "甲" to "a@example.com", "小林" to "b@example.com"), rows)
    }

    @Test
    fun 信稿列出每位收件人且打開時不自動進入待補Email() {
        // probeVisibleRecipients
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), phone = "0911-222-222")))
        seedDraft(
            confirmed = true,
            recipients = listOf(
                Recipient.newBuilder().setName("甲").setEmail("a@example.com").build(),
                Recipient.newBuilder().setName("乙").setEmail("").build(),
            ),
        )
        openMail()
        awaitText("甲 <a@example.com>")
        assertTrue("乙也看得到", textExists("乙"))
        assertNull("開信稿不自動進入待補", presenter.ui.value.mailContacts?.pendingRecipientName)
        assertTrue("開信稿沒有自動 Email 輸入框", compose.onAllNodesWithTag("contact-store-email").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun 網域連續點的Email格式不對不存聯絡人也不改信稿() {
        // probeInvalidDomainOriginal
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val lin = saved(vault.createContact(ContactDraft(name = "小林", brandIds = listOf(brandId), phone = "0911-111-111")))
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("小林").setEmail("").build())
        openMail()
        clickTag("letter-open:TO:$letterId")
        awaitTag("recipient-row:${lin.id}")
        clickTag("recipient-row:${lin.id}")
        awaitTag("contact-store-email")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("a@example..com")
        compose.waitForIdle()
        awaitText("Email 格式不對")
        presenter.storeBackContactEmail(letterId)
        compose.waitForIdle()
        assertNull("格式錯不能存進聯絡人", vault.contact(lin.id)?.email)
        assertEquals("格式錯不改信稿", listOf(""), currentRecipients().map { it.email })
        awaitText("Email 格式不對")
    }

    @Test
    fun 聯絡人表單也擋網域連續點的Email格式不對() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("甲")
        field(3).performTextReplacement("a@example..com")
        compose.waitForIdle()
        awaitText("Email 格式不對")
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        assertTrue("格式錯不能存聯絡人", vault.allContacts().isEmpty())
    }

    @Test
    fun 混合有Email空白與同名名單加任一位後原列都在順序不變且無重複Email() {
        val rng = java.util.Random(230_2027L)
        val names = listOf("小林", "甲", "乙", "丙", "")
        repeat(300) {
            val size = rng.nextInt(6)
            val usedEmails = mutableSetOf<String>()
            val existing = mutableListOf<Recipient>()
            while (existing.size < size) {
                val name = names[rng.nextInt(names.size)]
                val blank = rng.nextInt(4) == 0
                val email = if (blank) {
                    ""
                } else {
                    val candidate = "p${rng.nextInt(12)}@example.com"
                    if (!usedEmails.add(candidate.lowercase())) continue
                    candidate
                }
                existing += Recipient.newBuilder().setName(name).setEmail(email).build()
            }
            val nextName = names[rng.nextInt(names.size)]
            val nextEmail = when (rng.nextInt(4)) {
                0 -> if (existing.any { it.email.isNotBlank() }) existing.first { it.email.isNotBlank() }.email.uppercase() else "new@example.com"
                1 -> ""
                else -> "new${rng.nextInt(6)}@example.com"
            }
            val before = existing.toList()
            val after = addMailRecipient(existing, nextName, nextEmail)
            assertTrue("原列都在且順序不變: $before -> $after", after.size >= before.size)
            for (i in before.indices) assertEquals("第 $i 列不能被改/換", before[i], after[i])
            val nonblank = after.mapNotNull { ContactMatcher.normalizeEmail(it.email) }
            assertEquals("沒有重複 Email: $after", nonblank.distinct().size, nonblank.size)
            val wanted = ContactMatcher.normalizeEmail(nextEmail)
            assertTrue("新 Email 在名單或有重複已存在", wanted == null || nonblank.contains(wanted))
        }
    }

    // ---------------------------------------------------------------- 10d. 第三輪退修（待補尾端列、名單變動丟掉待補）

    @Test
    fun 點待補尾端列會打開選收件人面板() {
        // probePendingTailClick
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        val bing = saved(vault.createContact(ContactDraft(name = "丙", brandIds = listOf(brandId), phone = "0911-333-333")))
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("甲").setEmail("a@example.com").build())
        openMail()
        pickContact(bing.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "丙" }
        assertEquals("待補列加在甲後面", 2, presenter.ui.value.mailContacts?.recipients?.size)
        clickRecipientRow(1)
        awaitTag("recipient-direct")
        assertTrue("點待補列要開面板", presenter.ui.value.mailContacts?.pickerOpen == true)
        assertEquals("面板鎖定待補那一列", 1, presenter.ui.value.mailContacts?.pickerRowIndex)
    }

    @Test
    fun 待補Email時名單被復原改動_存回丟掉待補不寫入並顯示有變動() {
        // probeAddAfterUndo
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), email = "b@example.com")))
        val bing = saved(vault.createContact(ContactDraft(name = "丙", brandIds = listOf(brandId), phone = "0911-333-333")))
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("甲").setEmail("a@example.com").build())
        openMail()

        val changeId = presenter.editLetter(
            letterId,
            LetterField.LETTER_FIELD_TO,
            "",
            listOf(
                Recipient.newBuilder().setName("甲").setEmail("a@example.com").build(),
                Recipient.newBuilder().setName("乙").setEmail("b@example.com").build(),
            ),
            0,
        )
        assertNotNull("先建立可復原的收件人變動", changeId)
        awaitPresenter { currentRecipients().size == 2 }
        pickContact(bing.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "丙" }
        setStoreBackEmail("c@example.com")

        assertTrue("復原收件人變動", repository.undo(changeId!!))
        awaitPresenter { currentRecipients().size == 1 && currentRecipients().single().email == "a@example.com" }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitText("收件人有變動，請再選一次")
        compose.waitForIdle()
        assertNull("名單變動後不能存聯絡人", vault.contact(bing.id)?.email)
        assertEquals("收件人維持復原後名單", listOf("a@example.com"), currentRecipients().map { it.email.lowercase() })
        assertTrue("丙沒被寫進去", currentRecipients().none { it.name == "丙" })
        assertTrue("待補輸入框已收起", compose.onAllNodesWithTag("contact-store-email").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun 待補Email時背景刷新帶回不同名單_存回丟掉待補顯示有變動() {
        // probeAddDuringRefresh
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), email = "b@example.com")))
        val bing = saved(vault.createContact(ContactDraft(name = "丙", brandIds = listOf(brandId), phone = "0911-333-333")))
        seedDraft(confirmed = true, recipient = Recipient.newBuilder().setName("甲").setEmail("a@example.com").build())
        openMail()
        pickContact(bing.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "丙" }
        setStoreBackEmail("c@example.com")

        api.draft = updatedDraft(
            listOf(
                Recipient.newBuilder().setName("甲").setEmail("a@example.com").build(),
                Recipient.newBuilder().setName("乙").setEmail("b@example.com").build(),
            ),
        )
        runBlocking { repository.refreshDraft(draftId) }
        awaitPresenter { currentRecipients().size == 2 && currentRecipients().any { it.email == "b@example.com" } }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitText("收件人有變動，請再選一次")
        compose.waitForIdle()
        assertNull("名單變動後不能存聯絡人", vault.contact(bing.id)?.email)
        assertEquals(
            listOf("a@example.com", "b@example.com"),
            currentRecipients().map { it.email.lowercase() },
        )
        assertTrue("丙沒被寫進去", currentRecipients().none { it.name == "丙" })
        assertTrue("待補輸入框已收起", compose.onAllNodesWithTag("contact-store-email").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun 待補Email時那一列被刷新換掉_存回丟掉待補不蓋掉新列() {
        // probeRowReplacedDuringRefresh
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        saved(vault.createContact(ContactDraft(name = "甲", brandIds = listOf(brandId), email = "a@example.com")))
        saved(vault.createContact(ContactDraft(name = "乙", brandIds = listOf(brandId), email = "b@example.com")))
        val bing = saved(vault.createContact(ContactDraft(name = "丙", brandIds = listOf(brandId), phone = "0911-333-333")))
        seedDraft(
            confirmed = true,
            recipients = listOf(
                Recipient.newBuilder().setName("甲").setEmail("a@example.com").build(),
                Recipient.newBuilder().setName("乙").setEmail("").build(),
            ),
        )
        openMail()
        pickContactForRow(1, bing.id)
        awaitPresenter { presenter.ui.value.mailContacts?.pendingRecipientName == "丙" }
        setStoreBackEmail("c@example.com")

        api.draft = updatedDraft(
            listOf(
                Recipient.newBuilder().setName("甲").setEmail("a@example.com").build(),
                Recipient.newBuilder().setName("乙").setEmail("b@example.com").build(),
            ),
        )
        runBlocking { repository.refreshDraft(draftId) }
        awaitPresenter { currentRecipients().size == 2 && currentRecipients()[1].email == "b@example.com" }
        clickTag("letter-open:STORE_BACK:$letterId")
        awaitText("收件人有變動，請再選一次")
        compose.waitForIdle()
        assertNull("丙不能被寫進聯絡人", vault.contact(bing.id)?.email)
        assertEquals(
            listOf("甲" to "a@example.com", "乙" to "b@example.com"),
            currentRecipients().map { it.name to it.email.lowercase() },
        )
        assertTrue("待補輸入框已收起", compose.onAllNodesWithTag("contact-store-email").fetchSemanticsNodes().isEmpty())
    }

    // ---------------------------------------------------------------- 11. 外部換頁與登出清草稿（退修）

    @Test
    fun 提醒點擊有未存變更先問_繼續編輯底頁不變_放棄才換到待辦() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDueDraft("todo_due")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("打到一半")

        presenter.openTodoById("todo_due")
        awaitPresenter { presenter.ui.value.contactEditor?.leaveConfirm == true }
        assertEquals("問之前底頁不變", T1Screen.Deal, presenter.ui.value.screen)
        clickTag("contact-leave-continue")
        compose.waitForIdle()
        assertEquals("繼續編輯留在原頁", T1Screen.Deal, presenter.ui.value.screen)
        assertFalse(presenter.ui.value.contactEditor!!.leaveConfirm)
        assertTrue("繼續編輯表單還在", compose.onAllNodesWithTag("contact-editor").fetchSemanticsNodes().isNotEmpty())
        assertEquals("打到一半", editableTexts().first())
        assertNull("繼續編輯不跳提示", presenter.ui.value.notice)

        presenter.openTodoById("todo_due")
        awaitPresenter { presenter.ui.value.contactEditor?.leaveConfirm == true }
        clickTag("contact-leave-discard")
        awaitPresenter {
            presenter.ui.value.screen == T1Screen.Due && presenter.ui.value.contactEditor == null
        }
        awaitText("整理 POS 欄位對照表")
        assertNull("放棄離開不跳提示", presenter.ui.value.notice)

        // 沒有未存變更：直接關掉表單再換頁。
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        presenter.openTodoById("todo_due")
        awaitPresenter {
            presenter.ui.value.screen == T1Screen.Due && presenter.ui.value.contactEditor == null
        }
        compose.waitForIdle()
    }

    @Test
    fun 錄音自動結束有未存變更先問_繼續編輯底頁不變_沒有變更直接進處理中() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("打到一半")

        publishLiveRecording("rec_auto_1")
        awaitPresenter { presenter.ui.value.recording != null }
        RecordingRuntime.end("rec_auto_1")
        awaitPresenter { presenter.ui.value.contactEditor?.leaveConfirm == true }
        assertEquals("問之前底頁還在商機頁", T1Screen.Deal, presenter.ui.value.screen)
        clickTag("contact-leave-continue")
        compose.waitForIdle()
        assertEquals("繼續編輯不換頁", T1Screen.Deal, presenter.ui.value.screen)
        assertTrue("表單還在", compose.onAllNodesWithTag("contact-editor").fetchSemanticsNodes().isNotEmpty())
        assertEquals("打到一半", editableTexts().first())

        publishLiveRecording("rec_auto_2")
        awaitPresenter { presenter.ui.value.recording != null }
        RecordingRuntime.end("rec_auto_2")
        awaitPresenter { presenter.ui.value.contactEditor?.leaveConfirm == true }
        clickTag("contact-leave-discard")
        awaitPresenter {
            presenter.ui.value.screen == T1Screen.Processing && presenter.ui.value.contactEditor == null
        }

        // 沒有未存變更：直接關表單進處理中。
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        publishLiveRecording("rec_auto_3")
        awaitPresenter { presenter.ui.value.recording != null }
        RecordingRuntime.end("rec_auto_3")
        awaitPresenter {
            presenter.ui.value.screen == T1Screen.Processing && presenter.ui.value.contactEditor == null
        }
        compose.waitForIdle()
    }

    @Test
    fun 失效提醒回首頁有未存變更先問_繼續編輯底頁不變_沒有變更直接回首頁() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("打到一半")

        presenter.openTodoById("todo_missing")
        awaitPresenter { presenter.ui.value.contactEditor?.leaveConfirm == true }
        assertEquals("問之前底頁不變", T1Screen.Deal, presenter.ui.value.screen)
        clickTag("contact-leave-continue")
        compose.waitForIdle()
        assertEquals("繼續編輯留在原頁", T1Screen.Deal, presenter.ui.value.screen)
        assertEquals("打到一半", editableTexts().first())

        presenter.openTodoById("todo_missing")
        awaitPresenter { presenter.ui.value.contactEditor?.leaveConfirm == true }
        clickTag("contact-leave-discard")
        awaitPresenter {
            presenter.ui.value.screen == T1Screen.Home && presenter.ui.value.contactEditor == null
        }
        awaitText("這件待辦暫時打不開")

        // 沒有未存變更：直接關表單回首頁。
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        presenter.openTodoById("todo_missing")
        awaitPresenter {
            presenter.ui.value.screen == T1Screen.Home && presenter.ui.value.contactEditor == null
        }
        compose.waitForIdle()
    }

    @Test
    fun 登出清掉原帳號表單草稿_換回也不重開() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("甲的草稿")
        awaitPresenter { vault.setting("contact_editor_draft") != null }
        val repoA = repository

        presenter.bind(null)
        compose.waitForIdle()
        assertNull("登出要清掉原帳號草稿", vault.setting("contact_editor_draft"))
        assertNull("登出收起表單", presenter.ui.value.contactEditor)
        assertNull("登出不跳提示", presenter.ui.value.notice)

        presenter.bind(repoA)
        compose.waitForIdle()
        assertTrue("換回原帳號不重開舊草稿", presenter.ui.value.contactEditor == null)
        assertNull(presenter.ui.value.notice)
    }

    @Test
    fun 換帳號清掉原帳號表單草稿_換回也不重開() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("甲的草稿")
        awaitPresenter { vault.setting("contact_editor_draft") != null }
        val repoA = repository

        val vaultB = Vault(testDatabase(), clock, { taipei })
        val apiB = FakeCloudApi()
        val repoB = buildRepository(vaultB, apiB, "ws_other")
        presenter.bind(repoB)
        compose.waitForIdle()
        assertNull("換帳號要清掉原帳號草稿", vault.setting("contact_editor_draft"))
        assertNull("換帳號收起表單", presenter.ui.value.contactEditor)
        assertNull("換帳號不跳提示", presenter.ui.value.notice)
        assertNull(vaultB.setting("contact_editor_draft"))

        presenter.bind(repoA)
        compose.waitForIdle()
        assertTrue("換回甲不重開舊草稿", presenter.ui.value.contactEditor == null)
    }


    // ---------------------------------------------------------------- 票 #192 掃描名片

    private fun cardResult(
        name: String? = "林彥廷",
        company: String? = "晴禾選品股份有限公司",
        title: String? = "採購經理",
        mobile: String? = "0912-345-678",
        phone: String? = "02-2712-3456",
        extension: String? = "208",
        lineName: String? = "彥廷 Lin",
        email: String? = "lin@qinghe.example",
        taxId: String? = "24567891",
    ) = CardOcrResult(
        lines = emptyList(),
        fields = CardOcrFields(
            name = name?.let { CardOcrField(it, 0.9f) },
            company = company?.let { CardOcrField(it, 0.9f) },
            title = title?.let { CardOcrField(it, 0.9f) },
            phone = phone?.let { CardOcrField(it, 0.9f) },
            mobile = mobile?.let { CardOcrField(it, 0.9f) },
            extension = extension?.let { CardOcrField(it, 0.9f) },
            lineName = lineName?.let { CardOcrField(it, 0.9f) },
            email = email?.let { CardOcrField(it, 0.9f) },
            taxId = taxId?.let { CardOcrField(it, 0.9f) },
        ),
        elapsedMs = 12,
        engineLoadMs = 0,
    )

    private fun writeCardPhoto(name: String = "fictional-card.png", bytes: ByteArray? = null): File {
        val dir = File(context.cacheDir, "card-test-fixtures").apply { mkdirs() }
        val file = File(dir, name)
        if (bytes != null) {
            file.writeBytes(bytes)
        } else {
            val bitmap = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
            bitmap.recycle()
        }
        return file
    }

    private fun fixturePngBytes(name: String): ByteArray {
        val dir = File(context.cacheDir, "card-test-fixtures").apply { mkdirs() }
        return File(dir, name).also { file ->
            val bitmap = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
            bitmap.recycle()
        }.readBytes()
    }

    private fun ocrCacheFiles(): List<File> = File(context.cacheDir, "ocr-card").listFiles().orEmpty().filter { it.isFile }
    private fun ocrNames(): String = ocrCacheFiles().joinToString(",") { it.name }

    private fun openAddAndScanSheet() {
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        clickTag("contact-scan-card")
        awaitTag("card-scan-source")
    }

    private fun awaitScan(phase: CardScanPhase) {
        awaitPresenter { presenter.ui.value.contactEditor?.scan?.phase == phase }
        compose.waitForIdle()
    }

    @Test
    fun 掃描名片_選照片預填九欄_改一欄前不寫入_儲存後品牌頁看到() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        assertTrue(textExists("拍照"))
        assertTrue(textExists("選照片"))
        assertTrue(textExists("自己輸入"))
        presenter.cardRecognizer = { _, _ -> cardResult() }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        awaitText("核對名片")
        awaitTag("card-scan-preview")
        assertEquals("核對名片顯示全部九欄", 9, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        val values = editableTexts()
        assertTrue(values.containsAll(listOf(
            "林彥廷", "0912-345-678", "彥廷 Lin", "lin@qinghe.example",
            "晴禾選品股份有限公司", "採購經理", "02-2712-3456", "208", "24567891",
        )))
        assertFalse("沒按儲存前不寫入任何聯絡人", vault.allContacts().any())
        assertNull("候選值不寫進本機草稿", vault.setting("contact_editor_draft"))
        assertFalse("畫面不暗示統編查過或驗證過", listOf("查詢", "驗證", "已查").any { textExists(it) })

        field(5).performTextReplacement("採購部經理")
        compose.waitForIdle()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val saved = vault.allContacts().single()
        assertEquals("林彥廷", saved.name)
        assertEquals("採購部經理", saved.title)
        assertEquals("晴禾選品股份有限公司", saved.company)
        assertEquals("24567891", saved.taxId)
        assertEquals("彥廷 Lin", saved.lineName)
        assertEquals("0912-345-678", saved.phone)
        assertEquals("02-2712-3456", saved.companyPhone)
        assertEquals("208", saved.phoneExtension)
        assertEquals("lin@qinghe.example", saved.email)
        assertEquals(listOf(brandId), saved.brandIds)
        assertEquals("名片來源記為 CARD", com.toptomcruise.missy.v2.data.contact.ContactOrigin.CARD, saved.origin)
        assertTrue("存檔後刪掉暫存照片：${ocrNames()}", ocrCacheFiles().isEmpty())

        presenter.openBrand(brandId)
        awaitText("林彥廷")
        awaitTag("contact-card:${saved.id}")
        awaitText("0912-***-678")
        assertFalse("品牌頁不露電話全碼", textExists("0912-345-678"))
        assertTrue("整條路不送雲端", api.sentMutations.isEmpty() && api.uploads.isEmpty())
    }

    @Test
    fun 辨識中顯示進度可取消不卡住_取消後刪暫存照回編輯頁() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        val gate = CompletableDeferred<CardOcrResult>()
        var started = false
        var cancelled = false
        presenter.cardRecognizer = { _, _ ->
            started = true
            try {
                gate.await()
            } finally {
                cancelled = true
            }
        }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.RECOGNIZING)
        awaitTag("card-scan-recognizing")
        assertTrue(textExists("辨識名片中"))
        assertTrue(textExists("只在手機上"))
        val progress = compose.onNodeWithTag("card-scan-progress").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        assertNotNull("辨識中要有進度", progress)
        assertTrue("進度要在 0 與 1 之間", progress!!.current > 0f && progress.current < 1f)
        assertTrue(textExists("取消"))
        assertTrue(textExists("改成自己輸入"))

        // 「辨識中」比辨識器真的開始早一步；沒開始就取消的話，下面的 cancelled 永遠等不到。
        awaitPresenter { started }
        clickTag("card-scan-cancel")
        awaitPresenter { presenter.ui.value.contactEditor?.scan == null }
        awaitPresenter { cancelled }
        compose.waitForIdle()
        assertTrue("取消後回到聯絡人編輯", textExists("新增聯絡人"))
        assertTrue("取消辨識刪暫存照：${ocrNames()}", ocrCacheFiles().isEmpty())
        assertTrue("取消不寫任何聯絡人", vault.allContacts().isEmpty())
    }

    @Test
    fun 辨識失敗按再試一次_暫存照片還在且可重新解碼辨識() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        var attempts = 0
        presenter.cardRecognizer = { _, uri ->
            attempts++
            CardImageLoader.decode(context, uri).recycle()
            if (attempts == 1) {
                throw CardOcrException(CardOcrErrorCode.INFERENCE_FAILED, "暫時失敗")
            }
            cardResult()
        }
        val photo = writeCardPhoto("retry-card.png")
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.FAILED)
        assertTrue("失敗等待重試時暫存照要還在", ocrCacheFiles().isNotEmpty())

        clickTag("card-scan-retry")
        awaitPresenter {
            val phase = presenter.ui.value.contactEditor?.scan?.phase
            phase == CardScanPhase.REVIEW || phase == CardScanPhase.UNREADABLE || phase == CardScanPhase.FAILED
        }
        assertEquals(
            "按再試一次後暫存照不能被刪掉，應成功解碼並進入核對名片",
            CardScanPhase.REVIEW,
            presenter.ui.value.contactEditor?.scan?.phase,
        )
        assertEquals(2, attempts)
        assertTrue(editableTexts().contains("林彥廷"))
    }

    @Test
    fun 選照片讀取中尚未落盤時_畫面不能顯示寫死的假名片資料() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        val pngBytes = fixturePngBytes("slow-picker-card.png")
        val releaseRead = java.util.concurrent.CountDownLatch(1)
        val slowStream = object : java.io.ByteArrayInputStream(pngBytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                releaseRead.await(5, java.util.concurrent.TimeUnit.SECONDS)
                return super.read(b, off, len)
            }
        }
        val contentUri = Uri.parse("content://com.toptomcruise.missy.v2.test/picker/card.png")
        org.robolectric.Shadows.shadowOf(context.contentResolver).registerInputStream(contentUri, slowStream)
        presenter.cardRecognizer = { _, _ -> cardResult(name = "真客戶王", company = "真客戶公司", mobile = "0988-000-111", email = "real@client.example") }
        try {
            presenter.finishCardPhotoPick(contentUri)
            awaitScan(CardScanPhase.RECOGNIZING)
            assertFalse("讀取照片時畫面不能顯示假名片「林彥廷」", textExists("林彥廷"))
            assertFalse("讀取照片時畫面不能顯示假公司「晴禾選品股份有限公司」", textExists("晴禾選品股份有限公司"))
            assertFalse("讀取照片時畫面不能顯示假手機「0912-345-678」", textExists("0912-345-678"))
        } finally {
            releaseRead.countDown()
        }
    }

    @Test
    fun 辨識失敗照實說_可再試一次也可自己輸入() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> throw CardOcrException(CardOcrErrorCode.INFERENCE_FAILED, "失敗") }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.FAILED)
        awaitTag("card-scan-state")
        assertTrue(textExists("辨識沒有成功"))
        assertTrue(textExists("再試一次"))
        assertTrue(textExists("自己輸入"))

        presenter.cardRecognizer = { _, _ -> cardResult() }
        clickTag("card-scan-retry")
        awaitScan(CardScanPhase.REVIEW)
        awaitText("核對名片")
        assertTrue(editableTexts().contains("林彥廷"))
    }

    @Test
    fun 辨識失敗可改成自己輸入_照樣手動存() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> throw CardOcrException(CardOcrErrorCode.MODEL_UNAVAILABLE, "模型") }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.FAILED)
        clickTag("card-scan-manual")
        awaitPresenter { presenter.ui.value.contactEditor?.scan == null }
        compose.waitForIdle()
        assertTrue("手動表單還在", textExists("新增聯絡人"))
        assertTrue("改手動刪暫存照：${ocrNames()}", ocrCacheFiles().isEmpty())
        field(0).performTextReplacement("手動王")
        field(1).performTextReplacement("0912-111-222")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("手動王", vault.allContacts().single().name)
    }

    @Test
    fun 完全沒認出欄位_留空顯示未辨識提示_可手動填寫儲存() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> cardResult(null, null, null, null, null, null, null, null, null) }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        awaitTag("card-scan-no-fields")
        assertTrue(textExists("沒有認出欄位，可以自己填"))
        assertTrue("空欄提示未辨識", textExists("未辨識"))
        assertTrue("九欄都是空的，不猜值", editableTexts().all { it.isEmpty() })
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        field(0).performTextReplacement("林彥廷")
        field(1).performTextReplacement("0912-345-678")
        compose.waitForIdle()
        compose.onAllNodesWithTag("contact-save")[0].assertIsEnabled()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val saved = vault.allContacts().single()
        assertEquals("林彥廷", saved.name)
        assertNull("沒認出的 Email 不被猜到", saved.email)
        assertNull("沒認出的 LINE 不被猜到", saved.lineName)
    }

    @Test
    fun 相機權限被拒_說清楚原因_可到設定或改選照片或自己輸入() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        var settingsOpened = false
        presenter.openCardCameraSettings = { settingsOpened = true }
        presenter.requestCardCamera = { presenter.finishCardCameraPermission(false) }
        clickTag("card-scan-camera")
        awaitScan(CardScanPhase.PERMISSION_DENIED)
        awaitText("沒有相機權限")
        assertTrue(textExists("到設定開啟"))
        assertTrue(textExists("選照片"))
        assertTrue(textExists("自己輸入"))
        clickTag("card-scan-settings")
        assertTrue("到設定開啟有真的動作", settingsOpened)

        var pickerOpened = false
        val photo = writeCardPhoto()
        presenter.cardRecognizer = { _, _ -> cardResult() }
        presenter.requestCardPhotoPicker = {
            pickerOpened = true
            presenter.finishCardPhotoPick(Uri.fromFile(photo))
        }
        clickTag("card-scan-photo")
        assertTrue("選照片有真的開系統選取", pickerOpened)
        awaitScan(CardScanPhase.REVIEW)
        awaitText("核對名片")
    }

    @Test
    fun 相機權限被拒_不改選照片也能改成自己輸入() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.requestCardCamera = { presenter.finishCardCameraPermission(false) }
        clickTag("card-scan-camera")
        awaitScan(CardScanPhase.PERMISSION_DENIED)
        clickTag("card-scan-manual")
        awaitPresenter { presenter.ui.value.contactEditor?.scan == null }
        compose.waitForIdle()
        field(0).performTextReplacement("手動陳")
        field(1).performTextReplacement("0912-222-333")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("手動陳", vault.allContacts().single().name)
    }

    @Test
    fun 照片壞掉或不是圖片_不閃退說讀不到_可重選或自己輸入() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, uri -> CardImageLoader.decode(context, uri); cardResult() }
        val broken = writeCardPhoto("not-image.jpg", "這不是圖片".toByteArray())
        presenter.finishCardPhotoPick(Uri.fromFile(broken))
        awaitScan(CardScanPhase.UNREADABLE)
        awaitText("這張照片讀不到")
        assertTrue(textExists("重選照片"))
        assertTrue(textExists("自己輸入"))
        assertTrue("讀不到的照片立刻刪掉：${ocrNames()}", ocrCacheFiles().isEmpty())

        val good = writeCardPhoto("good-card.png")
        presenter.requestCardPhotoPicker = { presenter.finishCardPhotoPick(Uri.fromFile(good)) }
        clickTag("card-scan-photo")
        awaitScan(CardScanPhase.REVIEW)
        awaitText("核對名片")
    }

    @Test
    fun 照片讀不到改成自己輸入_可手動存() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, uri -> CardImageLoader.decode(context, uri); cardResult() }
        val broken = writeCardPhoto("broken.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00, 0x12))
        presenter.finishCardPhotoPick(Uri.fromFile(broken))
        awaitScan(CardScanPhase.UNREADABLE)
        clickTag("card-scan-manual")
        awaitPresenter { presenter.ui.value.contactEditor?.scan == null }
        compose.waitForIdle()
        field(0).performTextReplacement("手動李")
        field(1).performTextReplacement("0912-333-444")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("手動李", vault.allContacts().single().name)
    }

    @Test
    fun 未存變更離開先問_離開核對提示照片會刪_繼續保留_放棄刪照不寫入() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> cardResult() }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        field(5).performTextReplacement("採購部經理")
        compose.waitForIdle()

        clickTag("contact-cancel")
        awaitTag("contact-leave-discard")
        assertTrue(textExists("離開核對？"))
        assertTrue(textExists("還沒儲存的內容會清空，名片照片也會刪除。"))
        clickTag("contact-leave-continue")
        compose.waitForIdle()
        assertEquals("繼續編輯保留改過的字", "採購部經理", editableTexts()[5])
        assertTrue("繼續編輯不刪照片", ocrCacheFiles().isNotEmpty())

        presenter.openBrand(brandLife)
        awaitPresenter { presenter.ui.value.contactEditor?.leaveConfirm == true }
        clickTag("contact-leave-continue")
        compose.waitForIdle()
        assertTrue("換頁被攔下，還在核對", textExists("核對名片"))

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        awaitTag("contact-leave-discard")
        clickTag("contact-leave-discard")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        compose.waitForIdle()
        assertTrue("放棄不寫入任何聯絡人", vault.allContacts().isEmpty())
        assertNull("放棄清掉本機草稿", vault.setting("contact_editor_draft"))
        assertTrue("放棄刪掉暫存照片：${ocrNames()}", ocrCacheFiles().isEmpty())
    }

    @Test
    fun 掃描到既有Email_顯示既有那位不合併_改掉Email才可儲存_改回再停用() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val chen = saved(vault.createContact(ContactDraft(
            name = "陳怡君", brandIds = listOf(brandId), phone = "0922-111-222",
            email = "chen@qinghe.example", title = "行銷主任", company = "晴禾選品股份有限公司",
        )))
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> cardResult(name = "陳怡君", company = "晴禾選品股份有限公司", title = "行銷主任", mobile = "0999-000-111", phone = null, extension = null, lineName = null, email = "chen@qinghe.example", taxId = null) }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        awaitTag("contact-existing-panel")
        assertTrue(textExists("這個 Email 已有聯絡人"))
        assertTrue(textExists("看既有聯絡人"))
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        clickTag("contact-existing-view")
        awaitTag("contact-existing-sheet")
        val sheetTexts = collectTexts(compose.onAllNodesWithTag("contact-existing-sheet")[0].fetchSemanticsNode())
        assertTrue("既有聯絡人電話遮罩", sheetTexts.any { normalize(it).contains("0922-***-222") })
        assertFalse("不露電話全碼", sheetTexts.any { it.contains("0922-111-222") })
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()

        field(3).performTextReplacement("chen.new@qinghe.example")
        compose.waitForIdle()
        awaitPresenter { presenter.ui.value.contactEditor?.existing == null }
        compose.onAllNodesWithTag("contact-save")[0].assertIsEnabled()
        field(3).performTextReplacement("chen@qinghe.example")
        compose.waitForIdle()
        awaitTag("contact-existing-panel")
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        assertEquals("既有聯絡人完全沒被改", chen, vault.contact(chen.id))
        assertEquals("沒有多建一筆", 1, vault.allContacts().size)
    }

    @Test
    fun 掃描到既有手機_顯示既有那位不合併_改掉手機可存成另一位() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val chen = saved(vault.createContact(ContactDraft(
            name = "陳怡君", brandIds = listOf(brandId), phone = "0922-111-222",
            email = "chen@qinghe.example", title = "行銷主任",
        )))
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> cardResult(name = "新的林", mobile = "0922-111-222", phone = null, extension = null, lineName = null, email = "new.lin@qinghe.example", taxId = null) }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        awaitTag("contact-existing-panel")
        assertTrue(textExists("這個手機已有聯絡人"))
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()
        field(1).performTextReplacement("0988-777-666")
        compose.waitForIdle()
        awaitPresenter { presenter.ui.value.contactEditor?.existing == null }
        compose.onAllNodesWithTag("contact-save")[0].assertIsEnabled()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("原聯絡人沒被合併或覆蓋", chen, vault.contact(chen.id))
        assertEquals(2, vault.allContacts().size)
        assertEquals("0988-777-666", vault.allContacts().first { it.name == "新的林" }.phone)
    }

    @Test
    fun 公司名稱與統編可編可存_不驗證不查詢() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> cardResult() }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        assertFalse(textExists("查詢"))
        assertFalse(textExists("驗證"))
        assertFalse(textExists("已查"))
        // 公司 index 4、統編 index 8
        field(4).performTextReplacement("晴禾生活股份有限公司")
        field(8).performTextReplacement("12345678")
        compose.waitForIdle()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val saved = vault.allContacts().single()
        assertEquals("晴禾生活股份有限公司", saved.company)
        assertEquals("12345678", saved.taxId)
        assertTrue("不呼叫雲端查統編", api.sentMutations.isEmpty() && api.uploads.isEmpty())
    }

    @Test
    fun 掃描名片日誌不記辨識內容姓名號碼() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        ShadowLog.clear()
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> cardResult(name = "虛構林", email = "secret.card@qinghe.example", mobile = "0999-888-777", lineName = "秘密 LINE", taxId = "87654321") }
        val photo = writeCardPhoto()
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val logs = ShadowLog.getLogs().map { it.msg.orEmpty() + " " + it.throwable?.toString().orEmpty() }
        for (secret in listOf("虛構林", "secret.card@qinghe.example", "0999-888-777", "秘密 LINE", "87654321", "晴禾選品股份有限公司")) {
            assertTrue("日誌不能出現辨識內容 $secret", logs.none { it.contains(secret) })
        }
    }

    @Test
    fun 拍照成功進辨識預填_取消拍照回來源且刪暫存照() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        presenter.cardRecognizer = { _, _ -> cardResult() }
        val photo = CardOcrFiles.createTempCardFile(context)
        photo.writeBytes(fixturePngBytes("camera-card.png"))
        assertNotNull(
            "FileProvider 有註冊，系統相機才拿得到暫存照 URI",
            context.packageManager.resolveContentProvider(context.packageName + CardOcrFiles.AUTHORITY_SUFFIX, 0),
        )
        presenter.requestCardCamera = { presenter.finishCardCameraCapture(true, photo.absolutePath) }
        clickTag("card-scan-camera")
        awaitScan(CardScanPhase.REVIEW)
        awaitText("核對名片")
        assertTrue(editableTexts().contains("林彥廷"))
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(1, vault.allContacts().size)
        assertTrue("存檔後刪掉相機暫存照", ocrCacheFiles().isEmpty())

        // 取消拍照（系統相機回 false）→ 回來源面板，暫存檔刪掉。
        openAddAndScanSheet()
        val cancelled = CardOcrFiles.createTempCardFile(context)
        cancelled.writeBytes(byteArrayOf(1, 2, 3))
        presenter.requestCardCamera = { presenter.finishCardCameraCapture(false, cancelled.absolutePath) }
        clickTag("card-scan-camera")
        awaitScan(CardScanPhase.SOURCE)
        awaitTag("card-scan-source")
        assertTrue("取消拍照刪暫存照", ocrCacheFiles().isEmpty())
    }

    @Test
    fun 修改聯絡人也能掃描名片_儲存更新同一筆() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val old = saved(vault.createContact(ContactDraft(
            name = "舊名字", brandIds = listOf(brandId), phone = "0900-000-001",
            title = "舊職稱", company = "舊公司", taxId = "11111111",
        )))
        openDeal()
        awaitTag("contact-card:${old.id}")
        clickTag("contact-card:${old.id}")
        awaitText("編輯聯絡人")
        clickTag("contact-scan-card")
        awaitTag("card-scan-source")
        presenter.cardRecognizer = { _, _ -> cardResult() }
        val photo = writeCardPhoto("edit-scan.png")
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.REVIEW)
        awaitText("核對名片")
        field(5).performTextReplacement("新職稱")
        compose.waitForIdle()
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val updated = vault.contact(old.id)!!
        assertEquals("同一筆更新，不多建", 1, vault.allContacts().size)
        assertEquals("林彥廷", updated.name)
        assertEquals("新職稱", updated.title)
        assertEquals("晴禾選品股份有限公司", updated.company)
        assertEquals("24567891", updated.taxId)
        assertTrue("存檔後刪掉暫存照", ocrCacheFiles().isEmpty())
    }

    @Test
    fun 辨識中登出換帳號_取消不寫入新帳號也不跳提示() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openAddAndScanSheet()
        val gate = CompletableDeferred<CardOcrResult>()
        presenter.cardRecognizer = { _, _ -> gate.await() }
        val photo = writeCardPhoto("logout-scan.png")
        presenter.finishCardPhotoPick(Uri.fromFile(photo))
        awaitScan(CardScanPhase.RECOGNIZING)
        presenter.bind(null)
        compose.waitForIdle()
        assertNull("登出收起編輯", presenter.ui.value.contactEditor)
        assertNull("登出不跳提示", presenter.ui.value.notice)
        assertTrue("登出清掉掃描暫存照", ocrCacheFiles().isEmpty())
        val vaultB = Vault(testDatabase(), clock, { taipei })
        val apiB = FakeCloudApi()
        val repoB = buildRepository(vaultB, apiB, "ws_other")
        presenter.bind(repoB)
        compose.waitForIdle()
        assertNull("換帳號不承接掃描", presenter.ui.value.contactEditor)
        assertTrue("甲的名片不寫進乙", vaultB.allContacts().isEmpty())
        assertNull("乙沒有甲的草稿", vaultB.setting("contact_editor_draft"))
        assertTrue("甲也沒被寫入", vault.allContacts().isEmpty())
    }

    @Test
    fun 暫存照片只在App快取_下次啟動清孤兒() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val stale = File(File(context.cacheDir, "ocr-card").apply { mkdirs() }, "stale-orphan.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(stale.canonicalPath.startsWith(File(context.cacheDir, "ocr-card").canonicalPath))
        rebuild()
        compose.waitForIdle()
        awaitPresenter { presenter.ui.value.home.loaded }
        assertFalse("重開後清掉上次留下的孤兒照片", stale.exists())
    }

    // ---------------------------------------------------------------- 票 #246 聯絡人直接建立新品牌

    private fun pickNewBrandThroughSheet(name: String) {
        clickTag("contact-brands-open")
        awaitTag("brand-picker-search")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("brand-picker-search"))).performTextReplacement(name)
        compose.waitForIdle()
        clickTag("brand-picker-add")
        awaitTag("brand-picker-confirm")
        clickTag("brand-picker-confirm")
        awaitPresenter { presenter.ui.value.contactEditor?.pendingNewBrands?.any { it.name == name } == true }
        compose.waitForIdle()
    }

    @Test
    fun 聯絡人頁打新品牌儲存才建立_再從品牌頁看到沒有會議的新品牌也算出選品牌面板() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("林彥廷")
        field(1).performTextReplacement("0912-345-678")
        pickNewBrandThroughSheet("新光茶飲")
        assertTrue("選完新品牌還沒按儲存：不能先建品牌", api.brandCreateCalls.isEmpty())
        assertTrue("也不能先存聯絡人", vault.allContacts().isEmpty())
        assertTrue("畫面上看得到暫存的新品牌", textExists("新光茶飲"))

        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("按儲存才建立一次品牌", 1, api.brandCreateCalls.size)
        val created = api.brands.values.single { it.displayName == "新光茶飲" }
        val saved = vault.allContacts().single()
        assertEquals("林彥廷", saved.name)
        assertEquals("聯絡人同時屬於原本品牌與新品牌", setOf(brandId, created.brandId), saved.brandIds.toSet())
        assertTrue("新品牌沒有任何會議或商機", vault.allDeals().none { it.brandId == created.brandId } && vault.allDrafts().isEmpty())

        // 品牌分頁先是清單，沒有會議的新品牌也列在裡面。
        pressBrandTab()
        openFromList(created.brandId)
        awaitText("新光茶飲")
        awaitText("林彥廷")
        assertTrue("新品牌底下沒有商機", presenter.ui.value.brandPage!!.deals.isEmpty())

        // 選品牌面板：再開一次新增聯絡人，共用面板從快取列得出這個新品牌。
        presenter.openBrand(brandId)
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:${created.brandId}")
        assertTrue(textExists("新光茶飲"))
    }

    @Test
    fun 選了新品牌按取消或離開_什麼都不建立也不寫聯絡人() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("林彥廷")
        field(1).performTextReplacement("0912-345-678")
        pickNewBrandThroughSheet("新光茶飲")
        clickTag("contact-cancel")
        awaitTag("contact-leave-discard")
        clickTag("contact-leave-discard")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertTrue("取消後沒有建立品牌", api.brandCreateCalls.isEmpty())
        assertTrue(api.brands.values.none { it.displayName == "新光茶飲" })
        assertTrue("取消後沒有存聯絡人", vault.allContacts().isEmpty())
        assertNull(vault.setting("contact_editor_draft"))

        // 離開（系統返回）：一樣先問，放棄也不建立。
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("第二個")
        field(1).performTextReplacement("0912-345-999")
        pickNewBrandThroughSheet("第二個新品牌")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        awaitTag("contact-leave-discard")
        clickTag("contact-leave-discard")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertTrue("離開後沒有建立任何品牌", api.brandCreateCalls.isEmpty())
        assertTrue(api.brands.values.none { it.displayName == "第二個新品牌" })
        assertTrue(vault.allContacts().isEmpty())
    }

    @Test
    fun 品牌建好但聯絡人存失敗_畫面與內容都在再按儲存沿用同一個request_id不多建品牌() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val store = FaultyStore { repository }
        injectedStore = store
        presenter = createPresenter(store)
        shownPresenter.value = presenter
        generation++
        compose.waitForIdle()
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("王小明")
        field(1).performTextReplacement("0912-777-888")
        field(3).performTextReplacement("secret246@example.com")
        pickNewBrandThroughSheet("新光茶飲")

        store.failNextCreate = true
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        assertTrue("畫面留著", compose.onAllNodesWithTag("contact-editor").fetchSemanticsNodes().isNotEmpty())
        assertTrue(textExists("沒有儲存，內容都還在。"))
        assertTrue("打的字都在", editableTexts().containsAll(listOf("王小明", "0912-777-888", "secret246@example.com")))
        assertTrue("暫存的新品牌也還在畫面上", textExists("新光茶飲"))
        assertEquals("品牌已建立一次", 1, api.brandCreateCalls.size)
        val firstRequestId = api.brandCreateCalls.single().requestId
        val created = api.brands.values.single { it.displayName == "新光茶飲" }
        assertTrue("聯絡人還沒存進去", vault.allContacts().isEmpty())
        assertNotNull("失敗時表單內容與 request_id 要留在本機草稿", vault.setting("contact_editor_draft"))

        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("再按一次用同一個 request_id", listOf(firstRequestId, firstRequestId), api.brandCreateCalls.map { it.requestId })
        assertEquals("同名品牌只建一個", 1, api.brands.values.count { it.displayName == "新光茶飲" })
        val saved = vault.allContacts().single()
        assertEquals("王小明", saved.name)
        assertEquals(setOf(brandId, created.brandId), saved.brandIds.toSet())
    }

    @Test
    fun 品牌建好但聯絡人存失敗改按取消_品牌留著清單看得到之後也能用() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        val store = FaultyStore { repository }
        injectedStore = store
        presenter = createPresenter(store)
        shownPresenter.value = presenter
        generation++
        compose.waitForIdle()
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("取消不存")
        field(1).performTextReplacement("0912-777-999")
        pickNewBrandThroughSheet("新光茶飲")
        store.failNextCreate = true
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        val created = api.brands.values.single { it.displayName == "新光茶飲" }

        clickTag("contact-cancel")
        awaitTag("contact-leave-discard")
        clickTag("contact-leave-discard")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertTrue("取消後不存聯絡人", vault.allContacts().isEmpty())
        assertNull("取消後不留表單草稿", vault.setting("contact_editor_draft"))
        assertEquals("不另外呼叫清理端點", listOf("新光茶飲"), api.brandCreateCalls.map { it.displayName })
        assertTrue("建好的品牌留在雲端", api.brands.containsKey(created.brandId))
        assertTrue(
            "建好的品牌留在本機品牌清單快取",
            repository.knownBrands().any { it.id == created.brandId && it.name == "新光茶飲" },
        )

        // 品牌頁看得到它也看得到之後的選品牌面板：沒有會議或案子也照列。
        pressBrandTab()
        openFromList(created.brandId)
        awaitText("新光茶飲")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:${created.brandId}")
        clickTag("brand-pick-brand:${created.brandId}")
        awaitPresenter { presenter.ui.value.contactEditor!!.selectedBrandIds.contains(created.brandId) }
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        field(0).performTextReplacement("之後用新品牌")
        field(1).performTextReplacement("0912-777-000")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("之後選既有品牌存不再建品牌", listOf("新光茶飲"), api.brandCreateCalls.map { it.displayName })
        assertEquals(setOf(brandId, created.brandId), vault.allContacts().single().brandIds.toSet())
    }

    @Test
    fun 選了新品牌還沒存App被關掉再開_內容與同一個request_id都還在() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("重開後要保留")
        field(1).performTextReplacement("0912-777-111")
        pickNewBrandThroughSheet("新光茶飲")
        awaitPresenter { vault.setting("contact_editor_draft") != null }
        val requestId = presenter.ui.value.contactEditor!!.pendingNewBrands.single().requestId

        // 模擬 App 被系統關掉：只留同一份 Vault，新的 presenter 從草稿接回來。
        rebuild()
        compose.waitForIdle()
        awaitPresenter { presenter.ui.value.contactEditor != null }
        awaitText("重開後要保留")
        assertTrue("暫存的新品牌還在", textExists("新光茶飲"))
        assertEquals("重開沿用同一個 request_id", requestId, presenter.ui.value.contactEditor!!.pendingNewBrands.single().requestId)

        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(listOf(requestId), api.brandCreateCalls.map { it.requestId })
        assertEquals(1, api.brands.values.count { it.displayName == "新光茶飲" })
        assertEquals("重開後只存一次聯絡人", 1, vault.allContacts().size)
    }

    @Test
    fun 建立品牌回應在網路途中遺失_重送同一個request_id拿回同一個品牌後存好聯絡人() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("陳怡君")
        field(1).performTextReplacement("0922-111-555")
        pickNewBrandThroughSheet("山霧設計")
        api.dropNextCreateBrandResponse = true
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        assertTrue("網路失敗照實說", textExists("沒有網路，連上後再試"))
        assertTrue(editableTexts().contains("陳怡君"))
        assertTrue(textExists("山霧設計"))
        assertTrue("聯絡人還沒存", vault.allContacts().isEmpty())
        val requestId = api.brandCreateCalls.single().requestId
        assertTrue("雲端其實已建立品牌", api.brands.values.any { it.displayName == "山霧設計" })

        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(listOf(requestId, requestId), api.brandCreateCalls.map { it.requestId })
        assertEquals("雲端仍只有一個新品牌", 1, api.brands.values.count { it.displayName == "山霧設計" })
        assertEquals(1, vault.allContacts().size)
    }

    @Test
    fun 連按儲存或網路慢_只建立一個品牌只存一次聯絡人() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("連按")
        field(1).performTextReplacement("0988-111-222")
        pickNewBrandThroughSheet("新光茶飲")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        api.createBrandGate = gate
        presenter.saveContact()
        presenter.saveContact()
        gate.complete(Unit)
        awaitPresenter { presenter.ui.value.contactEditor == null }
        compose.waitForIdle()
        assertEquals("只建立一個品牌", listOf("新光茶飲"), api.brandCreateCalls.map { it.displayName })
        assertEquals(1, api.brands.values.count { it.displayName == "新光茶飲" })
        assertEquals("只存一次聯絡人", 1, vault.allContacts().size)
    }

    @Test
    fun 沒網路新增都不能存照實說且內容保留_連線後既有與新品牌都存好() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("離線新品牌")
        field(1).performTextReplacement("0912-333-555")
        pickNewBrandThroughSheet("新光茶飲")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        assertTrue("要說沒有網路，連上後再試", textExists("沒有網路，連上後再試"))
        assertTrue("畫面留著", compose.onAllNodesWithTag("contact-editor").fetchSemanticsNodes().isNotEmpty())
        assertTrue("打的字都在", editableTexts().containsAll(listOf("離線新品牌", "0912-333-555")))
        assertTrue("新品牌暫存還在", textExists("新光茶飲"))
        assertTrue("不送雲端建品牌", api.brandCreateCalls.isEmpty())
        assertTrue("不存聯絡人", vault.allContacts().isEmpty())

        // 放棄這次新品牌，改選既有品牌：新增有姓名或 Email 仍要連網，離線一樣留表單。
        clickTag("contact-cancel")
        awaitTag("contact-leave-discard")
        clickTag("contact-leave-discard")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("離線既有品牌")
        field(1).performTextReplacement("0912-333-666")
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        assertTrue(textExists("沒有網路，連上後再試"))
        assertTrue("既有品牌離線也不寫本機", vault.allContacts().isEmpty())
        assertTrue("既有品牌離線不送雲端", api.contactCreateCalls.isEmpty())
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val onlineSaved = vault.allContacts().single()
        assertEquals("離線既有品牌", onlineSaved.name)
        assertEquals(listOf(brandId), onlineSaved.brandIds)
        assertTrue("既有品牌沒有建新品牌", api.brandCreateCalls.isEmpty())

        // 連回來再存新品牌：先建品牌再建聯絡人，兩個都上雲。
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("連線後新品牌")
        field(1).performTextReplacement("0912-333-777")
        pickNewBrandThroughSheet("新光茶飲")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(listOf("新光茶飲"), api.brandCreateCalls.map { it.displayName })
        assertEquals(2, vault.allContacts().size)
    }

    @Test
    fun 雲端回錯誤照實說且內容保留_修正後同一個request_id重試成功() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("雲端錯誤")
        field(1).performTextReplacement("0912-444-555")
        pickNewBrandThroughSheet("新光茶飲")
        api.createBrandFailure = com.toptomcruise.missy.v2.data.net.ApiException("bad_request", 400, "品牌名稱不可用")
        clickTag("contact-save")
        awaitTag("contact-save-failed")
        assertTrue("照實說雲端原因", textExists("品牌名稱不可用"))
        assertTrue("畫面與內容保留", editableTexts().containsAll(listOf("雲端錯誤", "0912-444-555")))
        assertTrue(textExists("新光茶飲"))
        assertTrue("沒有建立半個品牌", api.brands.values.none { it.displayName == "新光茶飲" })
        assertTrue(vault.allContacts().isEmpty())
        val requestId = api.brandCreateCalls.single().requestId

        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(listOf(requestId, requestId), api.brandCreateCalls.map { it.requestId })
        assertEquals(1, api.brands.values.count { it.displayName == "新光茶飲" })
        assertEquals(1, vault.allContacts().size)
    }

    @Test
    fun 同名不擋_聯絡人選跟既有品牌相同的新名字會建立另一個品牌() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("同名新客戶")
        field(1).performTextReplacement("0912-555-666")
        clickTag("contact-brands-open")
        awaitTag("brand-picker-search")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("brand-picker-search"))).performTextReplacement("晴禾選品")
        compose.waitForIdle()
        clickTag("brand-picker-add")
        awaitTag("brand-picker-confirm")
        assertTrue("同名先列出既有品牌", textExists("已有同名"))
        assertTrue("可堅持新增", textExists("還是新增"))
        clickTag("brand-picker-confirm")
        awaitPresenter { presenter.ui.value.contactEditor?.pendingNewBrands?.any { it.name == "晴禾選品" } == true }
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val created = api.brands.values.single { it.displayName == "晴禾選品" && it.brandId != brandId }
        assertNotEquals("同名不合併", brandId, created.brandId)
        assertTrue("聯絡人屬於新建立的那一個同名品牌", created.brandId in vault.allContacts().single().brandIds)
    }

    @Test
    fun 新品牌重開App在快取裡_換手機登入從雲端清單補回來也在品牌頁與面板() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("跨手機")
        field(1).performTextReplacement("0912-666-777")
        pickNewBrandThroughSheet("新光茶飲")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val created = api.brands.values.single { it.displayName == "新光茶飲" }
        val serverBrands = api.brands.toMap()

        // 重開 App：同一個 Vault，先用離線（沒有雲端回應）確認本機快取還在。
        val oldApi = api
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        rebuild()
        compose.waitForIdle()
        pressBrandTab()
        openFromList(created.brandId)
        awaitText("新光茶飲")
        assertTrue("重開後打過的聯絡人也在", textExists("跨手機"))

        // 換手機登入：全新的 Vault，沒有本機快取；登入補拉 GET /v1/brands 後還在。
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        val vaultB = Vault(testDatabase(), clock, { taipei })
        val apiB = FakeCloudApi()
        apiB.brands.putAll(serverBrands)
        val repoB = buildRepository(vaultB, apiB, "ws_other")
        presenter.bind(repoB)
        awaitPresenter { repoB.knownBrands().any { it.id == created.brandId && it.name == "新光茶飲" } }
        presenter.openBrands()
        openFromList(created.brandId)
        awaitText("新光茶飲")
        presenter.openAddContact(created.brandId)
        compose.waitForIdle()
        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:${created.brandId}")
    }

    @Test
    fun 兩個帳號互相看不到對方的品牌_選新品牌後登出或換帳號暫存清掉() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("甲的聯絡人")
        field(1).performTextReplacement("0912-888-999")
        pickNewBrandThroughSheet("甲的品牌")
        awaitPresenter { vault.setting("contact_editor_draft") != null }
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val brandA = api.brands.values.single { it.displayName == "甲的品牌" }

        // 選了新品牌但還沒存就登出：表單暫存清掉，不建立任何東西。
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("乙帳號不該看到")
        field(1).performTextReplacement("0912-888-111")
        pickNewBrandThroughSheet("甲的第二個品牌")
        val callsBeforeLogout = api.brandCreateCalls.size
        val vaultB = Vault(testDatabase(), clock, { taipei })
        seedDealIn(vaultB, dealId, brandId, "晴禾選品", "五店擴點")
        val apiB = FakeCloudApi()
        val repoB = buildRepository(vaultB, apiB, "ws_other")
        presenter.bind(null)
        compose.waitForIdle()
        assertNull("登出收起編輯頁", presenter.ui.value.contactEditor)
        assertNull("登出清掉原帳號表單暫存", vault.setting("contact_editor_draft"))
        assertEquals("登出前還沒建立任何品牌", callsBeforeLogout, api.brandCreateCalls.size)

        presenter.bind(repoB)
        compose.waitForIdle()
        awaitPresenter { repoB.knownBrands().isNotEmpty() || presenter.ui.value.sync.online }
        compose.waitForIdle()
        assertTrue("乙帳號看不到甲的品牌", repoB.knownBrands().none { it.name == "甲的品牌" || it.name == "甲的第二個品牌" })
        assertNull("乙沒有甲的表單暫存", vaultB.setting("contact_editor_draft"))
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        assertEquals(
            "乙開啟編輯頁時只認自己的品牌",
            setOf("晴禾選品"),
            presenter.ui.value.contactEditor!!.knownBrands.map { it.name }.toSet(),
        )
        clickTag("contact-brands-open")
        awaitTag("brand-pick-brand:brand_qinghe")
        assertEquals("apiB 沒有甲的品牌", true, apiB.brands.isEmpty())
        assertEquals(
            "乙的選品牌面板資料只有自己的品牌",
            setOf("晴禾選品"),
            presenter.ui.value.contactEditor!!.knownBrands.map { it.name }.toSet(),
        )
    }

    @Test
    fun 建立品牌的名稱不進日誌() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        ShadowLog.clear()
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        field(0).performTextReplacement("日誌檢查")
        field(1).performTextReplacement("0912-123-456")
        pickNewBrandThroughSheet("秘密品牌名稱XYZ")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val logs = ShadowLog.getLogs().map { it.msg.orEmpty() + " " + it.throwable?.toString().orEmpty() }
        assertTrue("品牌名稱不進日誌", logs.none { it.contains("秘密品牌名稱XYZ") })
    }

    // ---------------------------------------------------------------- 票 #366 品牌分頁先列出所有品牌

    private fun seedBrandAt(id: String, name: String, updatedMs: Long) {
        api.seedBrand(id, name)
        api.brands[id] = api.brands.getValue(id).toBuilder().setUpdatedAt(timestampFromEpochMillis(updatedMs)).build()
        vault.upsertBrandCache(api.brands.getValue(id))
    }

    @Test
    fun 按品牌先看到清單_最近有更新的在前_點一列進品牌頁_返回回清單() {
        rebuild(readsDeals = true)
        compose.waitForIdle()
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_pos", brandId, "晴禾選品", "POS 更換")
        seedBrandAt(brandId, "晴禾選品", 1)
        seedBrandAt(brandLife, "晴禾生活", 3_000)
        seedBrandAt(brandHong, "泓宇餐飲", 5_000)

        pressBrandTab()
        awaitBrandList()
        awaitTag("brand-row:$brandHong")
        assertEquals(listOf(brandHong, brandLife, brandId), listedBrands(brandId, brandLife, brandHong))
        assertTrue("2 個商機，還沒聯絡過" in rowTexts("brand-row:$brandId"))
        awaitPresenter { "還沒有商機，還沒聯絡過" in rowTexts("brand-row:$brandHong") }

        openFromList(brandId)
        awaitText("五店擴點")
        assertTrue("品牌頁沒有換品牌", gone("brand-switch"))
        compose.onNodeWithContentDescription("返回").performClick()
        awaitBrandList()

        openFromList(brandHong)
        pressSystemBack()
        awaitBrandList()
        pressSystemBack()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }

        // 看過哪一家不影響下一次：按「品牌」一律先到清單。
        pressBrandTab()
        awaitBrandList()
    }

    @Test
    fun 剛歸案的會議有新事實_那個品牌排到清單最前面() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedBrandAt(brandId, "晴禾選品", 1_000)
        seedBrandAt(brandHong, "泓宇餐飲", 5_000)
        val fact = dealFact("fact_new", brandId, "五店年底前全部上線").toBuilder()
            .setCreatedAt(timestampFromEpochMillis(9_000))
            .build()
        vault.saveDraft(
            dealLabelDraft(
                draftId = draftId,
                dealId = dealId,
                dealShortName = "五店擴點",
                status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                factList = listOf(fact),
                brandId = brandId,
                brandDisplayName = "晴禾選品",
            ),
        )

        pressBrandTab()
        awaitTag("brand-row:$brandHong")
        assertEquals(listOf(brandId, brandHong), listedBrands(brandId, brandHong))
    }

    @Test
    fun 剛開完的會議歸到既有商機_沒有新事實_那個品牌也排到最前面() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedBrandAt(brandId, "晴禾選品", 1_000)
        seedBrandAt(brandHong, "泓宇餐飲", 5_000)
        val started = clock.nowMs() - 60_000
        vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = "rec_$draftId", workspace_id = workspace, device_id = "device_test", meeting_id = "",
                brand_id = brandId, started_at = started, ended_at = clock.nowMs(), duration_ms = 60_000,
                segment_count = 1, consent_version = 3, audio_expires_at = started + 604_800_000,
                transcript_expires_at = started + 2_592_000_000, interrupted_at = null,
            ),
        )
        vault.saveDraft(
            dealLabelDraft(
                draftId = draftId,
                dealId = dealId,
                dealShortName = "五店擴點",
                status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                brandId = brandId,
                brandDisplayName = "晴禾選品",
            ),
        )

        pressBrandTab()
        awaitTag("brand-row:$brandHong")
        assertEquals(listOf(brandId, brandHong), listedBrands(brandId, brandHong))
    }

    @Test
    fun 只有一個品牌也先到清單() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")

        pressBrandTab()
        awaitBrandList()
        awaitTag("brand-row:$brandId")
        assertTrue("1 個商機，還沒聯絡過" in rowTexts("brand-row:$brandId"))
    }

    @Test
    fun 從草稿打開品牌直接進品牌頁_返回回草稿() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedBrand(brandId, "晴禾選品")
        vault.saveDraft(
            dealLabelDraft(
                draftId = draftId,
                dealId = dealId,
                dealShortName = "五店擴點",
                status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                brandId = brandId,
                brandDisplayName = "晴禾選品",
            ),
        )
        presenter.openDraftById(draftId, DraftTab.Summary)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft }

        clickTag("deal-open-brand")
        awaitBrandPage(brandId)
        compose.onNodeWithContentDescription("返回").performClick()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft }

        // 分頁本身仍然先到清單。
        pressBrandTab()
        awaitBrandList()
    }

    @Test
    fun 送出中可以關掉面板_晚到的成功不跳頁_晚到的失敗用快訊說() {
        seedBrand(brandId, "晴禾選品")
        val first = CompletableDeferred<Unit>()
        api.createBrandGate = first
        pressBrandTab()
        clickTag("brand-add")
        typeBrandName("山霧設計")
        clickTag("brand-name-submit")
        compose.onNodeWithContentDescription("關閉").performClick()
        awaitPresenter { presenter.ui.value.brandNamePanel == null }
        first.complete(Unit)
        awaitText("山霧設計")
        assertEquals(T1Screen.BrandList, presenter.ui.value.screen)

        val second = CompletableDeferred<Unit>()
        api.createBrandGate = second
        api.createBrandFailure = ApiException("unsupported_action", 400, "雲端拒絕")
        clickTag("brand-add")
        typeBrandName("泓宇餐飲")
        clickTag("brand-name-submit")
        compose.onNodeWithContentDescription("關閉").performClick()
        awaitPresenter { presenter.ui.value.brandNamePanel == null }
        second.complete(Unit)
        awaitPresenter { presenter.ui.value.notice?.message == "「泓宇餐飲」沒有建立成功" }
    }

    @Test
    fun 清單搜尋只留符合的_進去再回來字還在() {
        seedBrand(brandId, "晴禾選品")
        seedBrand(brandHong, "泓宇餐飲")
        pressBrandTab()
        awaitTag("brand-row:$brandHong")

        inputIn("brand-search").performTextReplacement("泓")
        compose.waitForIdle()
        assertTrue(gone("brand-row:$brandId"))
        openFromList(brandHong)
        pressSystemBack()
        awaitTag("brand-row:$brandHong")
        assertTrue("回到清單搜尋字還在", gone("brand-row:$brandId"))

        inputIn("brand-search").performTextReplacement("沒有這家")
        compose.waitForIdle()
        awaitText("找不到「沒有這家」")
        assertTrue(gone("brand-row:$brandHong"))
        inputIn("brand-search").performTextReplacement("")
        awaitTag("brand-row:$brandId")
    }

    @Test
    fun 新增品牌只填名稱_按建立才建_建好直接進品牌頁() {
        seedBrand(brandId, "晴禾選品")
        pressBrandTab()
        clickTag("brand-add")
        awaitTag("brand-name-input")
        compose.onNodeWithTag("brand-name-submit").assertIsNotEnabled()
        typeBrandName("山霧設計")
        assertTrue("還沒按建立不建", api.brandCreateCalls.isEmpty())

        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "山霧設計" }
        val created = api.brands.values.single { it.displayName == "山霧設計" }
        assertEquals(created.brandId, presenter.ui.value.brandPage?.brandId)
        assertTrue("面板關上", gone("brand-name-input"))
        pressSystemBack()
        awaitBrandList()
        awaitTag("brand-row:${created.brandId}")
    }

    @Test
    fun 新增同名先列出來_可以直接打開那一家_按建立才另建() {
        seedBrand(brandId, "晴禾選品")
        pressBrandTab()
        clickTag("brand-add")
        typeBrandName(" 晴禾選品 ")
        awaitTag("brand-name-same:$brandId")
        assertTrue(api.brandCreateCalls.isEmpty())

        clickTag("brand-name-same:$brandId")
        awaitBrandPage(brandId)
        assertTrue(api.brandCreateCalls.isEmpty())

        pressSystemBack()
        clickTag("brand-add")
        typeBrandName("晴禾選品")
        awaitTag("brand-name-same:$brandId")
        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.brandPage?.brandId?.startsWith("brand_created_") == true }
        assertEquals(2, api.brands.values.count { it.displayName == "晴禾選品" })
    }

    @Test
    fun 建立回應遺失_字還在_再按沿用同一個_不多建() {
        api.dropNextCreateBrandResponse = true
        pressBrandTab()
        clickTag("brand-empty-add")
        typeBrandName("山霧設計")
        clickTag("brand-name-submit")
        awaitTag("brand-name-error")
        assertEquals(T1Screen.BrandList, presenter.ui.value.screen)
        assertTrue("打的字還在", "山霧設計" in editableTexts())

        // 關掉面板重開、打同一個名字再按，仍是同一筆建立。
        compose.onNodeWithContentDescription("關閉").performClick()
        awaitPresenter { presenter.ui.value.brandNamePanel == null }
        clickTag("brand-empty-add")
        typeBrandName("山霧設計")
        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "山霧設計" }
        assertEquals(1, api.brandCreateCalls.map { it.requestId }.distinct().size)
        assertEquals(1, api.brands.values.count { it.displayName == "山霧設計" })
    }

    @Test
    fun 建立中連按只送一次_換帳號後晚到的結果不動新帳號的畫面() {
        api.createBrandGate = CompletableDeferred()
        pressBrandTab()
        clickTag("brand-empty-add")
        typeBrandName("山霧設計")
        clickTag("brand-name-submit")
        compose.onNodeWithTag("brand-name-submit").assertIsNotEnabled()
        presenter.submitBrandName("山霧設計")
        compose.waitForIdle()
        assertEquals(1, api.brandCreateCalls.size)

        val vaultB = Vault(testDatabase(), clock, { taipei })
        presenter.bind(buildRepository(vaultB, FakeCloudApi(), "ws_other"))
        compose.waitForIdle()
        assertEquals(null, presenter.ui.value.brandNamePanel)
        val screenAfterSwitch = presenter.ui.value.screen
        api.createBrandGate?.complete(Unit)
        compose.waitForIdle()
        assertEquals(screenAfterSwitch, presenter.ui.value.screen)
        assertEquals(null, presenter.ui.value.brandPage?.brandId?.takeIf { it.startsWith("brand_created_") })
        assertTrue("不寫到別的帳號", vaultB.brandCache().isEmpty())
    }

    @Test
    fun 沒網路_清單照看_新增和改名看得到離線提示不能送() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedBrand(brandId, "晴禾選品")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }

        pressBrandTab()
        awaitTag("brand-row:$brandId")
        assertTrue("1 個商機，還沒聯絡過" in rowTexts("brand-row:$brandId"))
        clickTag("brand-add")
        awaitTag("brand-name-offline")
        typeBrandName("山霧設計")
        compose.onNodeWithTag("brand-name-submit").assertIsNotEnabled()
        compose.onNodeWithContentDescription("關閉").performClick()
        awaitPresenter { presenter.ui.value.brandNamePanel == null }

        openFromList(brandId)
        clickTag("brand-title")
        awaitTag("brand-name-offline")
        typeBrandName("晴禾生活館")
        compose.onNodeWithTag("brand-name-submit").assertIsNotEnabled()
        assertTrue(api.brandCreateCalls.isEmpty())
        assertTrue(api.brandRenameCalls.isEmpty())

        // 連上後同一個面板、同一串字就能送。
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        compose.waitForIdle()
        compose.onNodeWithTag("brand-name-submit").assertIsEnabled()
        assertTrue("晴禾生活館" in editableTexts())
    }

    /** 換到一個什麼都還沒讀過的帳號。 */
    private fun bindFreshAccount(configure: FakeCloudApi.() -> Unit = {}): Vault {
        val target = Vault(testDatabase(), clock, { taipei })
        presenter.bind(buildRepository(target, FakeCloudApi().apply(configure), "ws_other"))
        compose.waitForIdle()
        return target
    }

    @Test
    fun 清單還沒讀到不寫還沒有品牌() {
        val gate = CompletableDeferred<Unit>()
        bindFreshAccount { listBrandsGate = gate }
        pressBrandTab()
        awaitBrandList()
        awaitText("正在讀取品牌…")
        assertFalse(textExists("還沒有品牌"))
        assertTrue(gone("brand-empty"))

        gate.complete(Unit)
        awaitTag("brand-empty")
    }

    @Test
    fun 沒網路又沒讀過清單_不寫還沒有品牌() {
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        bindFreshAccount()

        pressBrandTab()
        awaitText("品牌清單讀不到，連上網路後再看。")
        assertFalse(textExists("還沒有品牌"))
        assertTrue(gone("brand-empty"))

        // 連上網路後清單自己補讀。
        network.setOnline(true)
        awaitTag("brand-empty")
    }

    @Test
    fun 商機還沒讀到不寫還沒有商機() {
        rebuild(readsDeals = true)
        compose.waitForIdle()
        seedBrand(brandHong, "泓宇餐飲")
        api.workspaceDealsGate = CompletableDeferred()
        pressBrandTab()
        awaitTag("brand-row:$brandHong")
        assertTrue(rowTexts("brand-row:$brandHong").none { "還沒有商機" in it || "還沒聯絡過" in it })

        api.workspaceDealsGate?.complete(Unit)
        awaitPresenter { "還沒有商機，還沒聯絡過" in rowTexts("brand-row:$brandHong") }
    }

    @Test
    fun 未命名品牌在清單寫點進去取名() {
        rebuild(readsDeals = true)
        compose.waitForIdle()
        seedDeal(dealId, brandId, "未命名品牌", "五店擴點")
        seedBrand(brandId, "未命名品牌")
        seedBrand(brandHong, "未命名品牌")

        pressBrandTab()
        awaitTag("brand-row:$brandHong")
        assertTrue("1 個商機，還沒聯絡過，點進去取名" in rowTexts("brand-row:$brandId"))
        awaitPresenter { "還沒有商機，還沒聯絡過，點進去取名" in rowTexts("brand-row:$brandHong") }
    }

    private fun openRename(id: String) {
        pressBrandTab()
        openFromList(id)
        clickTag("brand-title")
        awaitTag("brand-name-input")
    }

    @Test
    fun 點品牌名稱改名_品牌頁和清單都是新名字() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedBrand(brandId, "晴禾選品")
        openRename(brandId)
        assertTrue("先帶原本的名字", "晴禾選品" in editableTexts())

        typeBrandName("晴禾生活館")
        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "晴禾生活館" }
        awaitPresenter { presenter.ui.value.brandNamePanel == null }
        assertEquals("晴禾生活館", api.brands.getValue(brandId).displayName)
        assertEquals(1L, api.brandRenameCalls.single().baseRevision)
        assertEquals(listOf("晴禾生活館"), vault.allDeals().map { it.brandDisplayName })

        pressSystemBack()
        awaitTag("brand-row:$brandId")
        assertTrue("晴禾生活館" in rowTexts("brand-row:$brandId"))
    }

    @Test
    fun 改成和別家同名_先列出來_讓使用者決定() {
        seedBrand(brandId, "晴禾選品")
        seedBrand(brandHong, "泓宇餐飲")
        openRename(brandHong)
        assertTrue("自己現在的名字不算同名", gone("brand-name-same:$brandHong"))

        typeBrandName("晴禾選品")
        awaitTag("brand-name-same:$brandId")
        awaitText("還是用這個名稱")
        assertTrue(api.brandRenameCalls.isEmpty())

        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "晴禾選品" }
        assertEquals("晴禾選品", api.brands.getValue(brandHong).displayName)
        assertEquals("別家不動", "晴禾選品", api.brands.getValue(brandId).displayName)
    }

    @Test
    fun 改名時別處已改過_顯示最新名稱_再按一次才改() {
        seedBrand(brandId, "晴禾選品")
        openRename(brandId)
        api.brands[brandId] = api.brands.getValue(brandId).toBuilder().setDisplayName("晴禾新名").setRevision(2).build()

        typeBrandName("我要的名字")
        clickTag("brand-name-submit")
        awaitTag("brand-name-conflict")
        awaitText("這個品牌剛在別處改成「晴禾新名」。")
        assertTrue("打的字還在", "我要的名字" in editableTexts())
        assertEquals("晴禾新名", api.brands.getValue(brandId).displayName)
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "晴禾新名" }

        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "我要的名字" }
        assertEquals(listOf(1L, 2L), api.brandRenameCalls.map { it.baseRevision })
        assertEquals(2, api.brandRenameCalls.map { it.clientMutationId }.distinct().size)
    }

    @Test
    fun 改名回應遺失_字還在_再按沿用同一個改名編號() {
        seedBrand(brandId, "晴禾選品")
        openRename(brandId)
        api.dropNextRenameBrandResponse = true

        typeBrandName("晴禾生活館")
        clickTag("brand-name-submit")
        awaitTag("brand-name-error")
        assertTrue("晴禾生活館" in editableTexts())

        clickTag("brand-name-submit")
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "晴禾生活館" }
        assertEquals(1, api.brandRenameCalls.map { it.clientMutationId }.distinct().size)
        assertEquals(2L, api.brands.getValue(brandId).revision)
    }

    // ---------------------------------------------------------------- 駕駛

    private fun seedDueDraft(todoId: String) {
        val draft = dealLabelDraft(
            draftId = "draft_due",
            dealId = dealId,
            dealShortName = "五店擴點",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            todoList = listOf(dealTodo(todoId, "draft_due", "整理 POS 欄位對照表")),
            brandId = brandId,
            brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draft)
    }

    private fun publishLiveRecording(recordingId: String) {
        RecordingRuntime.begin(recordingId)
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = recordingId,
                workspaceId = workspace,
                startedAtMs = clock.nowMs(),
                elapsedMs = 1_000,
                segmentsSaved = 0,
                silencedSinceMs = null,
                levels = emptyList(),
                autoStopAtMs = clock.nowMs() + 600_000,
            ),
        )
    }

    private fun createPresenter(store: ContactStore?): T1Presenter =
        T1Presenter(repository, auth, context, scope, clock = clock, zone = taipei, contactStore = store)

    /** [readsDeals] 接上正式 App 也有的案子協調者，清單才讀得到「全部商機」。 */
    private fun rebuild(store: ContactStore? = null, readsDeals: Boolean = false) {
        val dir = TestDatabaseDirs.newDir("contacts-230-")
        cleanup += { dir.deleteRecursively() }
        api = FakeCloudApi()
        editor = DraftEditor(vault, api, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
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
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            cloudApi = api,
            deals = if (readsDeals) dealReader(vault, api) else null,
        )
        presenter = createPresenter(store ?: injectedStore)
        shownPresenter.value = presenter
        generation++
    }

    private fun dealReader(target: Vault, source: FakeCloudApi) =
        DealCoordinator(target, source, clock, { taipei }, scheduleFlush = {})

    private fun buildRepository(
        targetVault: Vault,
        targetApi: FakeCloudApi,
        ws: String,
        readsDeals: Boolean = false,
    ): MissyRepository {
        val dir = TestDatabaseDirs.newDir("contacts-230-other-")
        cleanup += { dir.deleteRecursively() }
        val targetEditor = DraftEditor(targetVault, targetApi, clock, schedule = {})
        val targetAuth = AuthRepository(targetApi, FakeSession(ws), { _, _ -> "id-token" }, "client-id")
        return MissyRepository(
            vault = targetVault,
            editor = targetEditor,
            processor = ProcessingCoordinator(
                vault = targetVault,
                api = targetApi,
                uploader = SegmentUploader(targetApi) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = ws,
            deviceId = { "dev_test" },
            auth = targetAuth,
            recovery = RecordingRecovery(dir, targetVault),
            scope = scope,
            zone = { taipei },
            cloudApi = targetApi,
            deals = if (readsDeals) dealReader(targetVault, targetApi) else null,
        )
    }

    private fun seedBrand(id: String, name: String) {
        vault.upsertBrandCache(api.seedBrand(id, name))
    }

    private fun pressBrandTab() {
        if (presenter.ui.value.screen != T1Screen.Home) presenter.backHome()
        compose.waitForIdle()
        clickTag("nav-brands")
    }

    /** 在品牌清單點那一列。 */
    private fun openFromList(id: String) {
        clickTag("brand-row:$id")
        awaitBrandPage(id)
    }

    private fun awaitBrandList() {
        awaitPresenter { presenter.ui.value.screen == T1Screen.BrandList }
        compose.waitForIdle()
    }

    private fun typeBrandName(name: String) {
        awaitTag("brand-name-input")
        inputIn("brand-name-input").performTextReplacement(name)
        compose.waitForIdle()
    }

    private fun inputIn(tag: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))

    private fun gone(tag: String): Boolean = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()

    private fun pressSystemBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    /** 清單上由上到下的品牌編號。 */
    private fun listedBrands(vararg ids: String): List<String> = ids
        .map { it to compose.onNodeWithTag("brand-row:$it").fetchSemanticsNode().boundsInRoot.top }
        .sortedBy { it.second }
        .map { it.first }

    private fun awaitBrandPage(id: String) {
        awaitPresenter { presenter.ui.value.screen == T1Screen.Brand && presenter.ui.value.brandPage?.brandId == id }
    }

    private fun rowTexts(tag: String): List<String> =
        collectTexts(compose.onAllNodesWithTag(tag)[0].fetchSemanticsNode()).map(::normalize)

    private fun seedDeal(id: String, brand: String, brandName: String, shortName: String) =
        seedDealIn(vault, id, brand, brandName, shortName)

    private fun seedDealIn(target: Vault, id: String, brand: String, brandName: String, shortName: String) {
        val deal = Deal.newBuilder()
            .setWorkspaceId(workspace)
            .setDealId(id)
            .setBrandId(brand)
            .setBrandDisplayName(brandName)
            .setShortName(shortName)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        target.saveDeal(deal)
    }

    private fun updatedDraft(recipients: List<Recipient>) = api.draft!!.toBuilder().apply {
        setRevision(revision + 1)
        val template = lettersList.first { it.letterId == letterId }
        clearLetters()
        addLetters(template.toBuilder().clearTo().addAllTo(recipients).build())
    }.build()

    private fun seedDraft(confirmed: Boolean, recipient: Recipient) = seedDraft(confirmed, listOf(recipient))

    private fun seedDraft(confirmed: Boolean, recipients: List<Recipient>) {
        val base = dealLabelDraft(
            draftId = draftId,
            dealId = if (confirmed) dealId else "",
            dealShortName = if (confirmed) "五店擴點" else "",
            status = if (confirmed) DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED else DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            brandId = if (confirmed) brandId else "",
            brandDisplayName = if (confirmed) "晴禾選品" else "",
        )
        val letter = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setLetterId(letterId)
            .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
            .setRevision(1)
            .setSubject("五店導入後續安排")
            .addParagraphs(letterParagraph { text = "林經理，您好：" })
            .addAllTo(recipients)
            .build()
        val draft = base.toBuilder().clearLetters().addLetters(letter).build()
        vault.saveDraft(draft)
        api.draft = draft
    }

    private fun currentRecipients(): List<Recipient> =
        presenter.ui.value.draft?.letters?.firstOrNull { it.id == letterId }?.to.orEmpty()

    private fun pickContact(contactId: String) {
        clickTag("letter-add-recipient:$letterId")
        awaitTag("recipient-row:$contactId")
        clickTag("recipient-row:$contactId")
        compose.waitForIdle()
    }

    private fun clickRecipientRow(index: Int) {
        compose.waitUntilAtLeastOneExists(hasTestTag("letter-open:TO:$letterId"), 10_000)
        val node = compose.onAllNodesWithTag("letter-open:TO:$letterId")[index]
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    private fun pickContactForRow(rowIndex: Int, contactId: String) {
        clickRecipientRow(rowIndex)
        awaitTag("recipient-row:$contactId")
        clickTag("recipient-row:$contactId")
        compose.waitForIdle()
    }

    private fun setStoreBackEmail(text: String) {
        awaitTag("contact-store-email")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun openDeal() {
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        presenter.openDeal(this.dealId)
        awaitPresenter { presenter.ui.value.dealPage != null }
        compose.waitForDealLoaded()
    }

    private fun openMail() {
        presenter.openDraftById(draftId, DraftTab.Mail)
        awaitTag("letter-card:$letterId")
    }

    private fun saved(result: ContactWriteResult): Contact {
        assertTrue("預期成功：$result", result is ContactWriteResult.Saved)
        return (result as ContactWriteResult.Saved).contact
    }

    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]

    /** 聯絡人頁：點那一欄的字、改掉、按「完成」。 */
    private fun editCardField(contactId: String, field: ContactField, value: String) {
        clickTag("contact-value:$contactId:${field.name}")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("contact-input:$contactId:${field.name}")))
            .performTextReplacement(value)
        compose.waitForIdle()
        clickTag("contact-field-done:$contactId:${field.name}")
    }

    private fun editableTexts(): List<String> = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().mapNotNull {
        it.config.getOrNull(SemanticsProperties.EditableText)?.text
    }

    private fun collectTexts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> = buildList {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        node.config.getOrNull(SemanticsProperties.EditableText)?.let { add(it.text) }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(it) }
        node.children.forEach { addAll(collectTexts(it)) }
    }

    private fun clickTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        val node = compose.onAllNodesWithTag(tag)[0]
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    private fun awaitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
    }

    private fun awaitText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
        compose.waitForIdle()
    }

    private fun textExists(text: String): Boolean =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun hasText(needle: String): SemanticsMatcher = SemanticsMatcher("文字包含 $needle") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
        values.any { normalize(it).contains(normalize(needle)) }
    }

    private fun normalize(raw: String): String = raw.replace("\u2060", "").replace('\u00A0', ' ')

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private class FaultyStore(private val real: () -> ContactStore) : ContactStore {
        var failNextCreate = false
        var failNextUpdate = false
        override fun allContacts(): List<Contact> = real().allContacts()
        override fun contactsForBrand(brandId: String): List<Contact> = real().contactsForBrand(brandId)
        override fun contact(contactId: String): Contact? = real().contact(contactId)
        override fun createContact(draft: ContactDraft): ContactWriteResult {
            if (failNextCreate) {
                failNextCreate = false
                throw IllegalStateException("simulated local write failure")
            }
            return real().createContact(draft)
        }
        override fun updateContact(contactId: String, draft: ContactDraft): ContactWriteResult {
            if (failNextUpdate) {
                failNextUpdate = false
                throw IllegalStateException("simulated local write failure")
            }
            return real().updateContact(contactId, draft)
        }
        override fun deleteContact(contactId: String): Boolean = real().deleteContact(contactId)
        override fun restoreContact(contact: Contact): ContactWriteResult = real().restoreContact(contact)
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) { state.value = value }
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) { current = session }
        override fun clear() { current = null }
    }
}
