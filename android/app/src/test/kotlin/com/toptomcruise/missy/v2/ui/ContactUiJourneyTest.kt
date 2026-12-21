package com.toptomcruise.missy.v2.ui

import android.app.Application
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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.letterParagraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    val compose = createAndroidComposeRule<T1TestHostActivity>()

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

    private val workspace = "ws_test"
    private val brandId = "brand_qinghe"
    private val brandLife = "brand_qinghe_life"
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
        assertTrue("品牌頁沒有新增聯絡人入口", compose.onAllNodesWithTag("contact-add").fetchSemanticsNodes().isEmpty())
        assertFalse("品牌頁不能露出電話全碼", textExists("0922-111-222"))

        openDeal()
        awaitTag("contact-add")
        awaitTag("contact-card:${chen.id}")
        assertFalse("個案頁不能露出電話全碼", textExists("0922-111-222"))

        clickTag("contact-card:${chen.id}")
        awaitText("編輯聯絡人")
        assertTrue("電話全碼只在編輯頁顯示", textExists("0922-111-222"))
        field(0).performTextReplacement("王小明")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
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
    fun 加聯絡人直接開手動新增頁_先四欄與更多欄位_沒有掃描照片入口() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        seedDeal("deal_anniv", brandLife, "晴禾生活", "週年活動")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        awaitText("新增聯絡人")
        assertFalse("不出現拍照", textExists("拍照"))
        assertFalse("不出現選照片", textExists("選照片"))
        assertFalse("不出現掃描名片", textExists("掃描名片"))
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

        // 加其他已知品牌：清單只列這支手機已知的，可篩選。
        clickTag("contact-brands-open")
        awaitTag("contact-brand-row:brand_qinghe_life")
        field(9).performTextReplacement("生活")
        awaitTag("contact-brand-row:brand_qinghe_life")
        assertTrue("篩選後不相符的品牌收起", compose.onAllNodesWithTag("contact-brand-row:$brandId").fetchSemanticsNodes().isEmpty())
        clickTag("contact-brand-row:brand_qinghe_life")
        awaitPresenter { presenter.ui.value.contactEditor!!.selectedBrandIds.contains(brandLife) }
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertTrue(textExists("晴禾生活"))
    }

    @Test
    fun 只有一個已知品牌時不顯示加其他品牌() {
        seedDeal(dealId, brandId, "晴禾選品", "五店擴點")
        openDeal()
        awaitTag("contact-add")
        clickTag("contact-add")
        awaitTag("contact-editor")
        assertTrue("只有一個品牌時不顯示加其他品牌", compose.onAllNodesWithTag("contact-brands-open").fetchSemanticsNodes().isEmpty())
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
        awaitTag("contact-brand-row:$brandId")
        clickTag("contact-brand-row:$brandId")
        awaitPresenter { presenter.ui.value.contactEditor!!.selectedBrandIds.isEmpty() }
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        awaitTag("contact-missing-brand")
        assertTrue(textExists("請至少選一個品牌"))
        compose.onAllNodesWithTag("contact-save")[0].assertIsNotEnabled()

        clickTag("contact-brands-open")
        awaitTag("contact-brand-row:brand_qinghe_life")
        clickTag("contact-brand-row:brand_qinghe_life")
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
        field(0).performTextReplacement("林彥廷改")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val updated = vault.contact(contact.id)!!
        assertEquals("林彥廷改", updated.name)
        assertTrue("查不到名稱的原有品牌要保留", "brand_vanished" in updated.brandIds)
        assertTrue("目前品牌也要保留", brandId in updated.brandIds)
    }

    // ---------------------------------------------------------------- 4. 刪除 4 秒復原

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

        // 換頁（例如換品牌）也要先問，不能直接離開。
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
    fun 斷網也能新增修改刪除_雲端不收到聯絡人內容() {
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
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val created = vault.allContacts().single()
        assertEquals("離線王", created.name)

        // 修改
        awaitTag("contact-card:${created.id}")
        clickTag("contact-card:${created.id}")
        awaitText("編輯聯絡人")
        field(0).performTextReplacement("離線王改")
        clickTag("contact-save")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("離線王改", vault.contact(created.id)!!.name)

        // 刪除
        awaitTag("contact-card:${created.id}")
        clickTag("contact-card:${created.id}")
        awaitText("編輯聯絡人")
        clickTag("contact-delete")
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertNull("離線也能刪除", vault.contact(created.id))
        assertTrue("聯絡人操作不送雲端", api.sentMutations.isEmpty())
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
        assertEquals("問之前底頁還在個案頁", T1Screen.Deal, presenter.ui.value.screen)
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

    private fun rebuild(store: ContactStore? = null) {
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
        )
        presenter = createPresenter(store ?: injectedStore)
        shownPresenter.value = presenter
        generation++
    }

    private fun buildRepository(targetVault: Vault, targetApi: FakeCloudApi, ws: String): MissyRepository {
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
        )
    }

    private fun seedDeal(id: String, brand: String, brandName: String, shortName: String) {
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
        vault.saveDeal(deal)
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
        compose.waitForIdle()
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
