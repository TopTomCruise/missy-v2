package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportDeal
import com.toptomcruise.missy.v2.BrandImportEntry
import com.toptomcruise.missy.v2.BrandImportRequest
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.data.DealFakeCloud
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #443：名單裡的案子、階段、往來與待辦，從預覽到商機頁。模型由假雲端代答，
 * 日期換算、電話代號、寫到哪個商機、寫入與復原都是正式路徑。一個測試對票上一列。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class BrandImportDealsJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>(StandardTestDispatcher())

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-25T02:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val online = MutableStateFlow(true)
    private val network = object : NetworkMonitor {
        override val online: Flow<Boolean> = this@BrandImportDealsJourneyTest.online
        override fun isOnlineNow(): Boolean = this@BrandImportDealsJourneyTest.online.value
    }
    private val cleanup = mutableListOf<() -> Unit>()

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var presenter: T1Presenter
    private val overflow = mutableListOf<String>()

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = DealFakeCloud()
        val dir = TestDatabaseDirs.newDir("import-443-")
        cleanup += { dir.deleteRecursively() }
        val auth = AuthRepository(
            api,
            object : SessionAccess {
                private var current: SessionPair? = SessionPair("tok", "ws_test")
                override fun session(): SessionPair? = current
                override fun deviceId(): String = "dev_test"
                override fun save(session: SessionPair) { current = session }
                override fun clear() { current = null }
            },
            { _, _ -> "id-token" },
            "client-id",
        )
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
            connectivity = network,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            deals = DealCoordinator(vault, api, clock, zone = { taipei }),
            cloudApi = api,
        )
        presenter = T1Presenter(repository, auth, context, scope, clock = clock, zone = taipei)
        compose.setContent {
            CompositionLocalProvider(LocalTextOverflowProbe provides overflow) { MissyTheme { T1App(presenter) } }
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

    // ── 假模型 ──────────────────────────────────────────────────────────────

    private fun note(text: String, date: String = "") = BrandImportEntry.newBuilder().setRow(1).setText(text).setDate(date)

    private fun deal(
        name: String = "",
        stage: DealStage = DealStage.DEAL_STAGE_UNSPECIFIED,
        notes: List<BrandImportEntry.Builder> = emptyList(),
        todos: List<BrandImportEntry.Builder> = emptyList(),
    ): BrandImportDeal.Builder {
        val out = BrandImportDeal.newBuilder().setName(name).setStage(stage)
        notes.forEach { out.addNotes(it) }
        todos.forEach { out.addTodos(it) }
        return out
    }

    /** 整份貼上的字是第 1 列；模型回一家、幾個案子。 */
    private fun model(vararg deals: BrandImportDeal.Builder): (BrandImportRequest) -> BrandImportResponse = {
        val company = BrandImportCompany.newBuilder().setName("山霧美業").addRows(1)
        deals.forEach { company.addDeals(it) }
        BrandImportResponse.newBuilder().addCompanies(company).build()
    }

    private val pasted = "山霧美業，禮盒案 議價；11/28 拜訪過；12/3 寄了報價；寄樣品 2027/1/5"

    private val gift = deal(
        "禮盒案",
        DealStage.DEAL_STAGE_NEGOTIATION,
        notes = listOf(note("11/28 拜訪過", "11/28"), note("12/3 寄了報價", "12/3")),
        todos = listOf(note("寄樣品", "2027/1/5")),
    )

    private fun brandId() = api.base.brands.keys.single()

    private fun todoTexts() = api.todos.values.filter { it.revision == 1L }.map { it.text to it.due.dueDate }

    private fun seedMist() = api.base.seedBrand("brand_mist", "山霧美業")

    private fun add() {
        click("import-apply")
        // 底下的按鈕要做完才出現。
        awaitTag("import-done")
    }

    private fun openDealPage(dealId: String) {
        click("import-done")
        awaitGone("import-screen")
        compose.runOnUiThread { presenter.openBrand(api.deals.getValue(dealId).brandId) }
        click("deal-open-card:$dealId")
        awaitTag("deal-timeline")
    }

    // ── 要的結果 ──────────────────────────────────────────────────────────

    @Test
    fun 案子階段往來待辦都寫進去_預覽看得到幾筆與哪一階_時間軸標匯入() {
        paste(pasted, model(gift))
        awaitText("2 筆往來，1 件待辦")
        awaitText("議價")
        assertTrue("看過之前什麼都不能寫", api.deals.isEmpty() && api.notes.isEmpty() && api.todos.isEmpty())

        add()

        val deal = api.deals.values.single()
        assertEquals(Triple("禮盒案", brandId(), DealStage.DEAL_STAGE_NEGOTIATION), Triple(deal.shortName, deal.brandId, deal.stage))
        assertEquals(
            listOf("11/28 拜訪過" to "2026-11-28", "12/3 寄了報價" to "2026-12-03"),
            api.notes.values.map { it.text to it.occurredOn },
        )
        assertEquals(listOf("寄樣品" to "2027-01-05"), todoTexts())

        openDealPage(deal.dealId)
        awaitText("匯入")
        awaitText("12/3 寄了報價")
        awaitText("11/28 拜訪過")
        awaitText("寄樣品")
    }

    @Test
    fun 點開看得到原文_改內容和日期_拿掉的不帶() {
        paste(pasted, model(gift))
        click("import-row:0")
        awaitText(pasted)
        type("import-edit-note-date:0:0", "12/1")
        type("import-edit-note-text:0:0", "拜訪陳老闆")
        click("import-edit-note-drop:0:1")
        click("import-edit-todo-drop:0:0")
        click("import-edit-save")

        add()

        assertEquals(listOf("拜訪陳老闆" to "2026-12-01"), api.notes.values.map { it.text to it.occurredOn })
        assertEquals(emptyList<Pair<String, String>>(), todoTexts())
    }

    @Test
    fun 預覽裡改案名與階段_照改的開() {
        paste(pasted, model(gift))
        click("import-row:0")
        type("import-edit-deal:0", "中秋禮盒")
        click("import-edit-stage:0")
        click("import-edit-stage:0:WON")
        click("import-edit-save")
        awaitText("成交")

        add()

        assertEquals(listOf("中秋禮盒" to DealStage.DEAL_STAGE_WON), api.deals.values.map { it.shortName to it.stage })
    }

    @Test
    fun 整個商機不帶_只加品牌() {
        paste(pasted, model(gift))
        click("import-row:0")
        click("import-edit-deal-drop:0")
        click("import-edit-save")

        add()

        assertEquals(1, api.base.brands.size)
        assertTrue(api.deals.isEmpty() && api.notes.isEmpty() && api.todos.isEmpty())
    }

    @Test
    fun 看不懂的日期不能儲存() {
        paste(pasted, model(gift))
        click("import-row:0")
        type("import-edit-note-date:0:0", "上週")
        awaitText("看不懂這個日期")
        compose.onNodeWithTag("import-edit-save").assertIsNotEnabled()
    }

    @Test
    fun 預覽裡把待辦期限改成沒寫年份的1月5日_取最近的明年() {
        paste(pasted, model(gift))
        click("import-row:0")
        type("import-edit-todo-date:0:0", "1/5")
        click("import-edit-save")
        compose.onAllNodes(hasTestTag("import-overdue")).assertCountEquals(0)

        add()

        assertEquals(listOf("寄樣品" to "2027-01-05"), todoTexts())
    }

    // ── 狀況 ──────────────────────────────────────────────────────────────

    @Test
    fun 只有品牌沒有案子_不開商機() {
        paste("山霧美業，陳老闆", model())
        add()
        assertEquals(1, api.base.brands.size)
        assertTrue(api.deals.isEmpty())
    }

    @Test
    fun 一家寫了兩個案子_開兩個商機_沒寫階段的是潛在() {
        paste("山霧美業，禮盒案 議價；官網改版 聊過需求", model(
            deal("禮盒案", DealStage.DEAL_STAGE_NEGOTIATION),
            deal("官網改版", notes = listOf(note("聊過需求"))),
        ))
        awaitText("2 個商機")
        add()
        assertEquals(
            listOf("禮盒案" to DealStage.DEAL_STAGE_NEGOTIATION, "官網改版" to DealStage.DEAL_STAGE_PROSPECT),
            api.deals.values.map { it.shortName to it.stage },
        )
    }

    @Test
    fun 算不出日期就留空_時間軸寫日期不明() {
        paste("山霧美業，上週聊過需求", model(deal(notes = listOf(note("上週聊過需求", "上週")))))
        add()
        val deal = api.deals.values.single()
        assertEquals("未命名商機" to "", deal.shortName to api.notes.values.single().occurredOn)

        openDealPage(deal.dealId)
        awaitText("日期不明")
        awaitText("上週聊過需求")
    }

    @Test
    fun 過期的待辦先問_沒回答不能加入_不留就不帶() {
        val text = "山霧美業，回電 12/20；寄樣品 2027/1/5"
        paste(text, model(deal(todos = listOf(note("回電", "12/20"), note("寄樣品", "2027/1/5")))))
        awaitText("1 件待辦日期過了，要留嗎")
        awaitText("山霧美業：回電")
        compose.onNodeWithTag("import-apply").assertIsNotEnabled()

        click("import-overdue-drop")
        add()

        assertEquals(listOf("寄樣品" to "2027-01-05"), todoTexts())
    }

    @Test
    fun 過期的待辦選都留著就照帶() {
        paste("山霧美業，回電 12/20", model(deal(todos = listOf(note("回電", "12/20")))))
        click("import-overdue-keep")
        add()
        assertEquals(listOf("回電" to "2026-12-20"), todoTexts())
    }

    @Test
    fun 整批復原_這次開的商機往來待辦一起收回() {
        paste(pasted, model(gift))
        add()
        click("import-undo")
        awaitText("已復原")
        assertTrue(api.deals.isEmpty() && api.notes.isEmpty() && todoTexts().isEmpty() && api.base.brands.isEmpty())
    }

    @Test
    fun 復原時使用者後來改過的留著_並說明() {
        paste(pasted, model(gift))
        add()
        runBlocking { api.editDealNote(api.notes.keys.first(), """{"text":"我改過了","occurredOn":"2026-11-28"}""") }

        click("import-undo")

        awaitText("「山霧美業」後來改過，留著")
        assertEquals(listOf("我改過了"), api.notes.values.map { it.text })
        assertEquals(1, api.deals.size)
    }

    @Test
    fun 已經有商機_階段不動只補往來_寫出補到哪一個_同樣的不重複() {
        val brand = seedMist()
        api.seedDeal("deal_old", brand.brandId, "禮盒案", DealStage.DEAL_STAGE_PROPOSAL)
        runBlocking { api.createDealNote("deal_old", """{"mutation":{"clientMutationId":"mine"},"text":"11/28 拜訪過","occurredOn":"2026-11-28"}""") }
        paste(pasted, model(gift))
        click("import-existing")
        awaitText("1 筆往來，1 件待辦，補到「禮盒案」")

        add()

        assertEquals(listOf("deal_old" to DealStage.DEAL_STAGE_PROPOSAL), api.deals.values.map { it.dealId to it.stage })
        assertEquals(listOf("11/28 拜訪過", "12/3 寄了報價"), api.notes.values.map { it.text })
        awaitText("補了 1 家")
    }

    @Test
    fun 兩個舊商機又沒寫案名_不挑不帶_挑了才寫() {
        val brand = seedMist()
        api.seedDeal("deal_a", brand.brandId, "禮盒案")
        api.seedDeal("deal_b", brand.brandId, "官網改版")
        paste("山霧美業，12/3 通過電話", model(deal(notes = listOf(note("12/3 通過電話", "12/3")))))
        awaitText("有內容還沒選商機")
        click("import-row:0")
        click("import-edit-pick:0:deal_b")
        click("import-edit-save")
        awaitText("補到「官網改版」")

        add()

        assertEquals(listOf("deal_b"), api.notes.values.map { it.dealId })
        assertEquals(2, api.deals.size)
    }

    @Test
    fun 往來與待辦裡的電話不離開手機() {
        val text = "山霧美業，12/3 打 0912-345-678 聊過；回電 02-2712-3456"
        paste(text) { request ->
            val cell = request.getRows(0).cellsList.joinToString("")
            val talk = Regex("12/3 打 〔[^〕]+〕 聊過").find(cell)!!.value
            val call = Regex("回電 〔[^〕]+〕").find(cell)!!.value
            model(deal(notes = listOf(note(talk, "12/3")), todos = listOf(note(call))))(request)
        }
        add()

        val sent = api.base.importRequests.joinToString { it.toString() } +
            api.notes.values.joinToString { it.text } + api.todos.values.joinToString { it.text } +
            api.deals.values.joinToString { it.shortName }
        for (core in listOf("345-678", "345678", "2712", "3456")) assertFalse("送出了號碼 $core：$sent", core in sent)
        assertEquals(1, api.notes.size)
        assertEquals(1, api.todos.size)
    }

    // ── 截圖（build/reports/brand-import/，不進版控） ─────────────────────

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
    fun 百分百字級_預覽與時間軸不截字() = captureDeals(100)

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class, fontScale = 1.3f)
    fun 一三零字級_預覽與時間軸不截字() = captureDeals(130)

    private fun captureDeals(percent: Int) {
        val out = File("build/reports/brand-import").apply { mkdirs() }
        paste("山霧美業，禮盒案 議價；11/28 拜訪過；12/3 寄了報價 80 萬，嫌貴；上週聊過包裝；回電 12/20；寄樣品 2027/1/5", model(
            deal(
                "禮盒案",
                DealStage.DEAL_STAGE_NEGOTIATION,
                notes = listOf(note("11/28 拜訪過", "11/28"), note("12/3 寄了報價 80 萬，嫌貴", "12/3"), note("上週聊過包裝", "上週")),
                todos = listOf(note("回電", "12/20"), note("寄樣品", "2027/1/5")),
            ),
        ))
        awaitTag("import-overdue")
        capture(out, "7-deals-preview-$percent")
        click("import-row:0")
        awaitTag("import-edit-note-text:0:0")
        compose.onNodeWithTag("import-edit-note-text:0:0").performScrollTo()
        capture(out, "8-deals-edit-$percent")
        click("import-edit-save")
        click("import-overdue-keep")
        add()
        openDealPage(api.deals.keys.single())
        compose.onNodeWithTag("note-add").performScrollTo()
        capture(out, "9-deals-timeline-$percent")
        assertEquals("@$percent% 有字被截掉", emptyList<String>(), overflow.distinct())
    }

    /** 底部面板是另一個視窗：有面板時存「頁面＋面板」。 */
    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val sheet = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            sheet?.draw(canvas)
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ── 操作 ──────────────────────────────────────────────────────────────

    private fun openNewBrand() {
        if (presenter.ui.value.screen != T1Screen.BrandList) click("nav-brands")
        await { presenter.ui.value.screen == T1Screen.BrandList && presenter.ui.value.brandList?.ready == true }
        compose.waitForIdle()
        click(if (compose.onAllNodesWithTag("brand-add").fetchSemanticsNodes().isEmpty()) "brand-empty-add" else "brand-add")
        awaitTag("brand-name-input")
    }

    private fun paste(text: String, answer: (BrandImportRequest) -> BrandImportResponse) {
        api.base.importAnswer = answer
        openNewBrand()
        type("brand-name-input", text)
        click("brand-name-submit")
        awaitTag("import-screen")
        awaitGone("import-working")
    }

    private fun type(tag: String, text: String) {
        awaitTag(tag)
        val node = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))
        runCatching { node.performScrollTo() }
        node.performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        awaitTag(tag)
        val node = compose.onAllNodesWithTag(tag)[0]
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    private fun awaitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
    }

    private fun awaitGone(tag: String) = await { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }

    private fun awaitText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
        compose.waitForIdle()
    }

    private fun hasText(needle: String) = SemanticsMatcher("文字包含 $needle") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
        values.any { it.replace("\u2060", "").replace('\u00A0', ' ').contains(needle) }
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }
}
