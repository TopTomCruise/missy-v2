package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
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
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportContact
import com.toptomcruise.missy.v2.BrandImportNote
import com.toptomcruise.missy.v2.BrandImportRequest
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.brandimport.TestWorkbook
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

/**
 * 票 #442：從品牌分頁把名單丟進來、看過、加入、復原。模型由假雲端代答（照收到的遮過的列），
 * 讀檔、電話代號、比對與寫入都是正式路徑。一個測試對票上「要的結果／狀況」一列。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class BrandImportUiJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>(StandardTestDispatcher())

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-25T02:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val online = MutableStateFlow(true)
    private val network = object : NetworkMonitor {
        override val online: Flow<Boolean> = this@BrandImportUiJourneyTest.online
        override fun isOnlineNow(): Boolean = this@BrandImportUiJourneyTest.online.value
    }
    private val cleanup = mutableListOf<() -> Unit>()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var presenter: T1Presenter

    /** 下一次「選檔案」拿到的檔。 */
    private var picked: Pair<String, ByteArray>? = null
    private var picks = 0
    private val registry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            val (name, bytes) = requireNotNull(picked)
            val uri = Uri.parse("content://import-test/${picks++}/$name")
            shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
            dispatchResult(requestCode, android.app.Activity.RESULT_OK, android.content.Intent().setData(uri))
        }
    }

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        val dir = TestDatabaseDirs.newDir("import-442-")
        cleanup += { dir.deleteRecursively() }
        val editor = DraftEditor(vault, api, clock, schedule = {})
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
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            cloudApi = api,
        )
        presenter = T1Presenter(repository, auth, context, scope, clock = clock, zone = taipei)
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        compose.setContent {
            MissyTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { T1App(presenter) }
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

    // ── 假模型：照收到的列回答 ──────────────────────────────────────────────

    private data class Found(
        val name: String,
        val person: String = "",
        val title: String = "",
        val email: String = "",
        val note: String = "",
        /** false＝模型不把這一列的號碼當電話。 */
        val takesCodes: Boolean = true,
    )

    /** 每一家認領第一列含有它名字的那一列；那一列的電話代號都給那位聯絡人。 */
    private fun model(vararg found: Found): (BrandImportRequest) -> BrandImportResponse = { request ->
        val used = mutableSetOf<Int>()
        val companies = found.mapNotNull { company ->
            val rows = request.rowsList.filter { row -> row.cellsList.any { company.name in it } }
            if (rows.isEmpty()) return@mapNotNull null
            used += rows.map { it.row }
            val builder = BrandImportCompany.newBuilder().setName(company.name).addAllRows(rows.map { it.row })
            for (row in rows) {
                val codes = row.cellsList.flatMap { cell -> Regex("〔(?:電話|號碼)\\d+〕").findAll(cell).map { it.value } }
                    .filter { company.takesCodes }
                fun has(value: String) = value.isNotEmpty() && row.cellsList.any { value in it }
                if (has(company.person) || codes.isNotEmpty()) {
                    builder.addContacts(
                        BrandImportContact.newBuilder().setRow(row.row)
                            .setName(if (has(company.person)) company.person else "")
                            .setTitle(if (has(company.title)) company.title else "")
                            .setEmail(row.cellsList.flatMap { it.split(' ') }.firstOrNull { '@' in it && company.email.isNotEmpty() && company.email in it }.orEmpty())
                            .addAllPhones(codes),
                    )
                }
                if (has(company.note)) builder.addNotes(BrandImportNote.newBuilder().setRow(row.row).setText(company.note))
            }
            builder.build()
        }
        BrandImportResponse.newBuilder()
            .addAllCompanies(companies)
            .addAllUnclearRows(request.rowsList.map { it.row }.filter { it !in used })
            .build()
    }

    private val pasted = "山霧美業 陳老闆 0912-345-678 11/28 拜訪過\n禾日選物 周店長 0922 333 444\n泓宇餐飲 林經理 lin@example.com 一月開新店"

    private val pastedModel = model(
        Found("山霧美業", "陳老闆", note = "11/28 拜訪過"),
        Found("禾日選物", "周店長"),
        Found("泓宇餐飲", "林經理", email = "lin@example.com", note = "一月開新店"),
    )

    // ── 要的結果 ──────────────────────────────────────────────────────────

    @Test
    fun 只打一個名字照舊直接建立_不整理名單() {
        openNewBrand()
        type("brand-name-input", "山霧設計")
        click("brand-name-submit")
        await { presenter.ui.value.screen == T1Screen.Brand }
        assertEquals(listOf("山霧設計"), api.brandCreateCalls.map { it.displayName })
        assertTrue(api.importRequests.isEmpty())
    }

    @Test
    fun 貼一整串先看過_按了才加入_品牌聯絡人備註都在() {
        paste(pasted, pastedModel)
        awaitText("山霧美業")
        awaitText("陳老闆，有電話")
        awaitText("加入 3 家")
        assertTrue("看過之前什麼都不能寫", api.importedBrandCalls.isEmpty() && api.contactCreateCalls.isEmpty() && vault.allContacts().isEmpty())

        click("import-apply")
        awaitText("加入了 3 家")
        assertEquals(listOf("山霧美業", "禾日選物", "泓宇餐飲"), api.brands.values.map { it.displayName })
        assertEquals("11/28 拜訪過", api.brands.values.first().note)
        assertEquals("0912-345-678", vault.allContacts().single { it.name == "陳老闆" }.phone)
        assertEquals("lin@example.com", vault.allContacts().single { it.name == "林經理" }.email)
        click("import-done")
        awaitGone("import-screen")
        awaitTag("brand-row:${api.brands.keys.first()}")
    }

    @Test
    fun 電話不在任何送出的請求裡_備註和同一格的也一樣() {
        paste(pasted, pastedModel)
        click("import-apply")
        awaitText("加入了 3 家")
        val sent = api.importRequests.joinToString { it.toString() } + api.importedBrandCalls.joinToString { it.note + it.displayName } +
            api.contactCreateCalls.joinToString { it.request.name + it.request.title + it.request.email }
        for (core in listOf("345-678", "345678", "333 444", "333444")) assertFalse("送出了號碼 $core", core in sent)
    }

    @Test
    fun 已經有的只補空欄位_填過的一個字都不動() {
        val brand = api.seedBrand("brand_mist", "山霧美業")
        api.brands[brand.brandId] = brand.toBuilder().setNote("我自己寫的備註").build()
        seedContact("ct_boss", "陳怡君", brand.brandId, title = "老闆娘", phone = "0912-345-678")
        paste(
            "山霧美業 陳怡君 經理 amy@example.com 0912345678 想做禮盒",
            model(Found("山霧美業", "陳怡君", "經理", "amy@example.com", "想做禮盒")),
        )
        awaitText("1 家已經有了")
        awaitText("補 1 家")
        click("import-apply")
        awaitText("補了 1 家")
        val contact = vault.allContacts().single()
        assertEquals("老闆娘", contact.title)
        assertEquals("0912-345-678", contact.phone)
        assertEquals("amy@example.com", contact.email)
        assertEquals("我自己寫的備註", api.brands.getValue(brand.brandId).note)
        assertTrue(api.importedBrandCalls.isEmpty() && api.brandNoteCalls.isEmpty())
    }

    @Test
    fun 預覽裡改名或拿掉_照改的加入() {
        paste(pasted, pastedModel)
        click("import-row:0")
        type("import-edit-name", "山霧美業行銷")
        click("import-edit-save")
        click("import-row:1")
        click("import-edit-exclude")
        awaitText("加入 2 家")
        click("import-apply")
        awaitText("加入了 2 家")
        assertEquals(listOf("山霧美業行銷", "泓宇餐飲"), api.brands.values.map { it.displayName })
    }

    @Test
    fun 整批復原_新加的收掉_補的清回空白() {
        val brand = api.seedBrand("brand_mist", "山霧美業")
        seedContact("ct_boss", "陳怡君", brand.brandId)
        paste(
            "山霧美業 陳怡君 amy@example.com\n禾日選物 周店長 0922333444",
            model(Found("山霧美業", "陳怡君", email = "amy@example.com"), Found("禾日選物", "周店長")),
        )
        click("import-apply")
        awaitText("加入了 1 家，補了 1 家")
        click("import-undo")
        awaitText("已復原")
        assertEquals(listOf("山霧美業"), api.brands.values.map { it.displayName })
        assertEquals(listOf("陳怡君"), vault.allContacts().map { it.name })
        assertEquals(null, vault.allContacts().single().email)
        assertEquals(1, api.contacts.values.count { it.state == ContactState.CONTACT_STATE_ACTIVE })
    }

    @Test
    fun 整批復原時之後改過的留著() {
        paste("禾日選物 周店長 0922333444", model(Found("禾日選物", "周店長")))
        click("import-apply")
        awaitText("加入了 1 家")
        val added = vault.allContacts().single()
        // 之後在別的裝置改過；復原前會先讀回雲端的版本。
        val cloud = api.contacts.getValue(requireNotNull(added.cloudContactId))
        api.contacts[cloud.contactId] = cloud.toBuilder().setTitle("使用者後來填的").setRevision(cloud.revision + 1).build()
        click("import-undo")
        awaitText("「禾日選物」後來改過，留著")
        assertEquals("使用者後來填的", vault.allContacts().single().title)
        assertEquals(1, api.brands.size)
    }

    // ── 狀況 ──────────────────────────────────────────────────────────────

    @Test
    fun 同一份再匯入一次_全部算已經有了_什麼都不多() {
        paste(pasted, pastedModel)
        click("import-apply")
        awaitText("加入了 3 家")
        click("import-done")
        val writes = Triple(api.importedBrandCalls.size, api.contactCreateCalls.size, api.contactUpdateCalls.size)
        paste(pasted, pastedModel)
        awaitText("3 家已經有了")
        awaitText("沒有要加入的")
        assertEquals(writes, Triple(api.importedBrandCalls.size, api.contactCreateCalls.size, api.contactUpdateCalls.size))
        assertEquals(3, vault.allContacts().size)
    }

    @Test
    fun 整理時斷網_什麼都沒加入_可以重試() {
        api.importFailure = ApiException.network(java.io.IOException("斷線"))
        paste(pasted, pastedModel)
        awaitText("沒有網路，連上後再試")
        assertTrue(api.importedBrandCalls.isEmpty() && vault.allContacts().isEmpty())
        click("import-retry")
        awaitText("加入 3 家")
    }

    @Test
    fun 整理到一半離開_什麼都沒加入_回來接著看() {
        val gate = CompletableDeferred<Unit>()
        api.importGate = gate
        paste(pasted, pastedModel)
        awaitTag("import-working")
        click("import-back")
        awaitGone("import-screen")
        gate.complete(Unit)
        compose.waitForIdle()
        assertTrue(api.importedBrandCalls.isEmpty() && vault.allContacts().isEmpty())
        openNewBrand()
        click("import-resume")
        awaitText("加入 3 家")
    }

    @Test
    fun 整理到一半按不匯入_晚到的結果不會把名單存回來() {
        val gate = CompletableDeferred<Unit>()
        api.importGate = gate
        paste(pasted, pastedModel)
        awaitTag("import-working")
        click("import-discard")
        awaitGone("import-screen")
        gate.complete(Unit)
        compose.waitForIdle()
        assertEquals(null, vault.setting("brand_import_session"))
    }

    @Test
    fun 整理中又貼另一份_以新的那份為準() {
        val gate = CompletableDeferred<Unit>()
        api.importGate = gate
        paste(pasted, pastedModel)
        awaitTag("import-working")
        click("import-back")
        api.importGate = null
        paste("雲朵童裝 周小姐\n晴禾選品 林經理", model(Found("雲朵童裝", "周小姐"), Found("晴禾選品", "林經理")))
        awaitText("加入 2 家")
        gate.complete(Unit)
        compose.waitForIdle()
        awaitText("雲朵童裝")
        assertTrue("舊的那份蓋回來了", "山霧美業" !in vault.setting("brand_import_session").orEmpty())
    }

    @Test
    fun 加入途中不能按不匯入_另一份名單也不會蓋掉它() {
        val gate = CompletableDeferred<Unit>()
        paste(pasted, pastedModel)
        awaitText("加入 3 家")
        api.importedBrandGate = gate
        click("import-apply")
        awaitTag("import-working")
        assertTrue(compose.onAllNodesWithTag("import-discard").fetchSemanticsNodes().isEmpty())
        click("import-back")
        openNewBrand()
        type("brand-name-input", "雲朵童裝\n晴禾選品")
        click("brand-name-submit")
        awaitText("上一份名單還在加入")
        gate.complete(Unit)
        compose.waitForIdle()
        assertEquals(listOf("山霧美業", "禾日選物", "泓宇餐飲"), api.brands.values.map { it.displayName })
        assertEquals(1, api.importRequests.size)
    }

    @Test
    fun 復原到一半斷網_只能接著復原_不會又加回來() {
        paste(pasted, pastedModel)
        click("import-apply")
        awaitText("加入了 3 家")
        api.undoBrandFailure = ApiException.network(java.io.IOException("斷線"))
        click("import-undo")
        awaitText("還沒收回完")
        assertTrue("這時再按不能變成重新加入", compose.onAllNodesWithTag("import-retry").fetchSemanticsNodes().isEmpty())
        click("import-undo")
        awaitText("已復原")
        assertTrue(api.brands.isEmpty())
        assertEquals(3, api.importedBrandCalls.size)
    }

    @Test
    fun 加入到一半斷網_看得出哪幾家成功_重試只補沒成功的() {
        paste(pasted, pastedModel)
        awaitText("加入 3 家")
        api.importedBrandLimit = 1
        click("import-apply")
        awaitText("還有 2 家沒加入")
        awaitText("已加入")
        awaitText("還沒加入")
        assertEquals(1, api.brands.size)
        api.importedBrandLimit = Int.MAX_VALUE
        click("import-retry")
        awaitText("加入了 3 家")
        assertEquals(listOf("山霧美業", "禾日選物", "泓宇餐飲"), api.brands.values.map { it.displayName })
        assertEquals(3, vault.allContacts().size)
    }

    @Test
    fun 沒網路不能按加入() {
        paste(pasted, pastedModel)
        awaitText("加入 3 家")
        online.value = false
        await { presenter.ui.value.brandList?.import?.online == false }
        compose.onNodeWithTag("import-apply").assertIsNotEnabled()
    }

    @Test
    fun 讀不了的檔案說清楚怎麼辦_什麼都不送() {
        picked = "舊名單.xls" to byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0, 0, 0, 0)
        openNewBrand()
        click("import-pick-file")
        awaitText("讀不了這個檔案")
        awaitText("另存成 .xlsx 或 CSV")
        assertTrue(api.importRequests.isEmpty())
    }

    @Test
    fun 上次沒做完又選到讀不了的檔_畫面上的按鈕不會動到上次那份() {
        paste(pasted, pastedModel)
        awaitText("加入 3 家")
        click("import-back")
        picked = "舊名單.xls" to byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0, 0, 0, 0)
        openNewBrand()
        click("import-pick-file")
        awaitText("讀不了這個檔案")
        for (tag in listOf("import-retry", "import-discard")) {
            assertTrue("$tag 會動到上次那份", compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
        }
        click("import-back")
        openNewBrand()
        click("import-resume")
        awaitText("加入 3 家")
        assertEquals(1, api.importRequests.size)
    }

    @Test
    fun 電話當信箱沒帶上時_預覽看得到_自己打進去的也一樣() {
        paste(
            "山霧美業 陳老闆 0912345678@example.com\n禾日選物 周店長",
            model(Found("山霧美業", "陳老闆", email = "example.com"), Found("禾日選物", "周店長")),
        )
        awaitText("Email 是電話號碼，沒有帶上")
        click("import-row:1")
        type("import-edit-email:0", "0922333444@example.com")
        click("import-edit-save")
        awaitText("周店長，Email 是電話號碼，沒有帶上")
        click("import-apply")
        awaitText("加入了 2 家")
        assertTrue(vault.allContacts().all { it.email.isNullOrEmpty() })
    }

    private fun heldAndAdd(row: String, name: String) {
        click("import-unclear")
        click("import-unclear-row:$row")
        type("import-unclear-name", name)
        click("import-unclear-add")
    }

    @Test
    fun 備註裡拿掉又沒放進電話欄的號碼_那一家寫出來_不送雲端() {
        paste(
            "山霧美業，陳老闆\n禾日選物，周店長\n泓宇餐飲，林經理\n晴禾選品，王小姐，20261103",
            model(
                Found("山霧美業", "陳老闆"),
                Found("禾日選物", "周店長"),
                Found("泓宇餐飲", "林經理"),
                Found("晴禾選品", "王小姐", note = "〔號碼1〕", takesCodes = false),
            ),
        )
        // 排在第四家也要看得到，不能收在「還有 N 家」裡。
        awaitText("有號碼沒帶上：20261103")
        click("import-apply")
        awaitText("加入了 4 家")
        assertTrue(api.brands.values.none { "20261103" in it.note })
        assertTrue(api.importRequests.none { "20261103" in it.toString() })
    }

    @Test
    fun 一個人放不下的第三支號碼_寫出來() {
        paste("山霧美業，陳老闆，0911-222-333，0922-333-444，0933-444-555", model(Found("山霧美業", "陳老闆")))
        awaitText("有號碼沒帶上：0933-444-555")
    }

    @Test
    fun 自己指定品牌的列_八碼當公司電話() {
        paste("山霧美業 陳老闆\n周小姐 27123456 想要目錄", model(Found("山霧美業", "陳老闆")))
        heldAndAdd("2", "雲朵童裝")
        click("import-apply")
        awaitText("加入了 2 家")
        assertTrue(vault.allContacts().any { it.companyPhone == "27123456" })
    }

    @Test
    fun 自己指定品牌的列_緊湊日期不當電話_寫沒帶上() {
        paste("山霧美業 陳老闆\n周小姐 20261103 來過 統編 12345675", model(Found("山霧美業", "陳老闆")))
        heldAndAdd("2", "雲朵童裝")
        awaitText("有號碼沒帶上：20261103")
        click("import-apply")
        awaitText("加入了 2 家")
        assertTrue(vault.allContacts().none { it.companyPhone == "20261103" || it.companyPhone == "12345675" })
        assertTrue("12345675" in api.brands.values.single { it.displayName == "雲朵童裝" }.note)
    }

    @Test
    fun 預覽裡自己打進備註的號碼_寫沒帶上() {
        paste("山霧美業，陳老闆", model(Found("山霧美業", "陳老闆")))
        click("import-row:0")
        type("import-edit-note", "回電 0955-666-777")
        click("import-edit-save")
        awaitText("有號碼沒帶上：0955-666-777")
    }

    @Test
    fun 多個工作表都讀_分得出來自哪一張() {
        picked = "名單.xlsx" to TestWorkbook.of(
            TestWorkbook.Sheet("展覽名單", listOf(listOf("山霧美業", "陳老闆"))),
            TestWorkbook.Sheet("舊客戶", listOf(listOf("禾日選物", "周店長"))),
        )
        api.importAnswer = model(Found("山霧美業", "陳老闆"), Found("禾日選物", "周店長"))
        openNewBrand()
        click("import-pick-file")
        awaitText("展覽名單")
        awaitText("舊客戶")
    }

    @Test
    fun Big5的CSV照樣讀得懂() {
        picked = "客戶.csv" to "公司,聯絡人\r\n山霧美業,陳老闆\r\n".toByteArray(charset("Big5"))
        api.importAnswer = model(Found("山霧美業", "陳老闆"))
        openNewBrand()
        click("import-pick-file")
        awaitText("山霧美業")
        awaitText("陳老闆")
        assertEquals("公司", api.importRequests.single().getRows(0).getCells(0))
    }

    @Test
    fun 名字像但不確定是不是同一家_放看不懂讓使用者選() {
        val brand = api.seedBrand("brand_tea", "山嵐茶行")
        paste("山嵐茶行股份有限公司，林美華", model(Found("山嵐茶行股份有限公司", "林美華")))
        click("import-unclear")
        click("import-row:0")
        click("import-merge:山嵐茶行")
        awaitText("1 家已經有了")
        click("import-apply")
        awaitText("補了 1 家")
        assertEquals(1, api.brands.size)
        assertEquals(listOf(brand.brandId), vault.allContacts().single().brandIds)
    }

    @Test
    fun 看不懂的列原樣給看_可以自己指定品牌或不加入() {
        paste("山霧美業 陳老闆\n周小姐 0933222111 想要目錄", model(Found("山霧美業", "陳老闆")))
        awaitText("1 列看不懂")
        click("import-unclear")
        click("import-unclear-row:2")
        awaitText("周小姐 0933222111 想要目錄")
        type("import-unclear-name", "雲朵童裝")
        click("import-unclear-add")
        awaitText("加入 2 家")
        click("import-apply")
        awaitText("加入了 2 家")
        assertEquals("周小姐 想要目錄", api.brands.values.single { it.displayName == "雲朵童裝" }.note)
        assertTrue(vault.allContacts().any { it.phone == "0933222111" })
    }

    @Test
    fun 超過三百列說清楚_可以先做前三百列() {
        picked = "大名單.csv" to (1..450).joinToString("\n") { "虛構品牌$it" }.toByteArray()
        openNewBrand()
        click("import-pick-file")
        awaitText("一次最多 300 列")
        awaitText("450 列")
        assertTrue(api.importRequests.isEmpty())
        click("import-over-confirm")
        await { api.importRequests.isNotEmpty() }
        assertEquals(300, api.importRequests.single().rowsCount)
    }

    // ── 操作 ──────────────────────────────────────────────────────────────

    private fun seedContact(id: String, name: String, brandId: String, title: String = "", phone: String? = null) {
        api.contacts[id] = com.toptomcruise.missy.v2.Contact.newBuilder()
            .setContactId(id).setName(name).setTitle(title).addBrandIds(brandId)
            .setState(ContactState.CONTACT_STATE_ACTIVE).setRevision(1).build()
        vault.createContact(ContactDraft(name = name, brandIds = listOf(brandId), title = title.ifEmpty { null }, phone = phone, cloudContactId = id, cloudRevision = 1))
    }

    private fun openNewBrand() {
        if (presenter.ui.value.screen != T1Screen.BrandList) {
            if (presenter.ui.value.screen != T1Screen.Home) presenter.backHome()
            compose.waitForIdle()
            click("nav-brands")
        }
        await { presenter.ui.value.screen == T1Screen.BrandList && presenter.ui.value.brandList?.ready == true }
        compose.waitForIdle()
        click(if (compose.onAllNodesWithTag("brand-add").fetchSemanticsNodes().isEmpty()) "brand-empty-add" else "brand-add")
        awaitTag("brand-name-input")
    }

    private fun paste(text: String, answer: (BrandImportRequest) -> BrandImportResponse) {
        api.importAnswer = answer
        openNewBrand()
        type("brand-name-input", text)
        click("brand-name-submit")
        awaitTag("import-screen")
    }

    private fun type(tag: String, text: String) {
        awaitTag(tag)
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag))).performTextReplacement(text)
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
