package com.toptomcruise.missy.v2.data.contact

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.ui.ContactField
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId

/**
 * 票 #291 手機端情境：新增連網優先、Pull 合併保留電話、背景 Pull 不蓋編輯，
 * 同名不同 Email、同 Email 誤建回既有卡片、離線純本機修改與換帳號不寫錯邊。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ContactSyncOnlineTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val taipei = ZoneId.of("Asia/Taipei")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val workspace = "ws_test"
    private val brandA = "brand_qinghe"
    private val brandB = "brand_qinghe_life"
    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private var held: Set<String> = emptySet()
    private val cleanup = mutableListOf<() -> Unit>()

    @Before
    fun setUp() {
        vault = testVault(clock, taipei)
        api = FakeCloudApi()
        auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        seedDeal(vault, brandA, "晴禾選品")
        seedDeal(vault, brandB, "晴禾生活")
        repository = newRepository()
    }

    private fun newRepository(): MissyRepository {
        val dir = TestDatabaseDirs.newDir("contact-sync-")
        cleanup += { dir.deleteRecursively() }
        val editor = DraftEditor(vault, api, clock, schedule = {})
        return MissyRepository(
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
            contactHeldByRefresh = { held },
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
    }

    private fun bindPresenter() {
        presenter = T1Presenter(repository, auth, context, scope, clock = clock, zone = taipei)
        awaitPresenter { presenter.ui.value.home != null || presenter.ui.value.contactEditor != null }
        // 綁定會背景跑 refreshBrandCatalog → GET /v1/contacts；等它落地，後面的計數才是「這次操作」的。
        awaitPresenter { api.contactListCalls >= 1 }
        Thread.sleep(50)
    }

    @Test
    fun `新增等雲端回APPLIED才寫本機_斷網表單留著可原地重試`() {
        bindPresenter()
        api.contactCreateGate = CompletableDeferred()
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "林玉芬")
        presenter.changeContactField(ContactField.PHONE, "PHONE_SENTINEL_0912345678")
        presenter.changeContactField(ContactField.EMAIL, "YuFen@Example.com")
        presenter.changeContactField(ContactField.TITLE, " 業務經理 ")
        presenter.saveContact()
        awaitPresenter { api.contactCreateCalls.size == 1 }
        assertTrue("雲端回覆前不能先寫本機", vault.allContacts().isEmpty())
        assertTrue("等待中也留著表單", presenter.ui.value.contactEditor?.saving == true)
        assertEquals("林玉芬", presenter.ui.value.contactEditor?.name)

        api.contactCreateGate?.complete(Unit)
        api.contactCreateGate = null
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val created = vault.allContacts().single()
        assertEquals("林玉芬", created.name)
        assertEquals("yufen@example.com", created.email)
        assertEquals("業務經理", created.title)
        assertEquals("PHONE_SENTINEL_0912345678", created.phone)
        assertEquals("contact_fake_1", created.cloudContactId)
        assertEquals(1L, created.cloudRevision)
        val sent = ProtoJson.write(api.contactCreateCalls.single().request)
        assertTrue(sent.contains("yufen@example.com"))
        assertTrue(sent.contains("業務經理"))
        assertFalse("電話不上雲", sent.contains("PHONE_SENTINEL_0912345678"))

        network.onlineState.value = false
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "斷網王")
        presenter.changeContactField(ContactField.PHONE, "0912-333-444")
        presenter.changeContactField(ContactField.EMAIL, "offline@example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        val failed = presenter.ui.value.contactEditor!!
        assertEquals("沒有網路，連上後再試", failed.saveError)
        assertEquals("斷網王", failed.name)
        assertEquals("0912-333-444", failed.phone)
        assertEquals("offline@example.com", failed.email)
        assertEquals("斷網不寫本機", 1, vault.allContacts().size)
        assertEquals("斷網不送雲端", 1, api.contactCreateCalls.size)
        val pendingId = JSONObject(vault.setting("contact_editor_draft")!!).getString("cloudMutationId")
        assertTrue(pendingId.startsWith("cm_contact_"))

        network.onlineState.value = true
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(2, vault.allContacts().size)
        assertEquals(pendingId, api.contactCreateCalls.last().clientMutationId)
    }

    @Test
    fun `回應遺失後用同一個clientMutationId重送只建一筆`() {
        bindPresenter()
        api.loseNextContactResponse = true
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "重送王")
        presenter.changeContactField(ContactField.EMAIL, "retry@example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        assertEquals("雲端已寫入但手機還沒收到", 1, api.contacts.size)
        assertTrue("回應遺失不寫本機", vault.allContacts().isEmpty())
        val mutationId = JSONObject(vault.setting("contact_editor_draft")!!).getString("cloudMutationId")

        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals(2, api.contactCreateCalls.size)
        assertEquals(mutationId, api.contactCreateCalls[0].clientMutationId)
        assertEquals("重送沿用同一個 id", mutationId, api.contactCreateCalls[1].clientMutationId)
        assertEquals("雲端只有一筆", 1, api.contacts.size)
        assertEquals("本機只有一筆", 1, vault.allContacts().size)
        assertEquals("contact_fake_1", vault.allContacts().single().cloudContactId)
    }

    @Test
    fun `Pull合併保留本機電話等欄位_雲端新聯絡人補進來_純本機不動_缺席者除持留外移除`() {
        api.contacts["contact_a"] = cloudContact("contact_a", "雲端名字", "cloud@example.com", "雲端職稱", 3, listOf(brandA))
        api.contacts["contact_b"] = cloudContact("contact_b", "新手機也看得到", "new@example.com", "經理", 1, listOf(brandB, brandA))
        val matched = saved(
            vault.createContact(
                ContactDraft(
                    name = "舊名字",
                    brandIds = listOf(brandA),
                    phone = "0912-345-678",
                    companyPhone = "02-2345-6789",
                    phoneExtension = "101",
                    lineName = "本機 LINE",
                    email = "old@example.com",
                    company = "本機公司",
                    title = "舊職稱",
                    taxId = "12345678",
                    origin = ContactOrigin.CARD,
                    cloudContactId = "contact_a",
                    cloudRevision = 1,
                ),
            ),
        )
        val removed = saved(
            vault.createContact(
                ContactDraft(name = "另一台已刪", brandIds = listOf(brandA), phone = "0911-000-111", cloudContactId = "contact_gone", cloudRevision = 1),
            ),
        )
        val localOnly = saved(
            vault.createContact(ContactDraft(name = "純本機", brandIds = listOf(brandA), phone = "0911-000-222")),
        )
        held = setOf("contact_gone")
        assertTrue(runBlocking { repository.syncContacts() })

        val afterMatch = vault.contact(matched.id)!!
        assertEquals("雲端名字", afterMatch.name)
        assertEquals("cloud@example.com", afterMatch.email)
        assertEquals("雲端職稱", afterMatch.title)
        assertEquals(3L, afterMatch.cloudRevision)
        assertEquals("0912-345-678", afterMatch.phone)
        assertEquals("02-2345-6789", afterMatch.companyPhone)
        assertEquals("101", afterMatch.phoneExtension)
        assertEquals("本機 LINE", afterMatch.lineName)
        assertEquals("本機公司", afterMatch.company)
        assertEquals("12345678", afterMatch.taxId)
        assertEquals(ContactOrigin.CARD, afterMatch.origin)

        val inserted = vault.allContacts().single { it.cloudContactId == "contact_b" }
        assertEquals("新手機也看得到", inserted.name)
        assertEquals("new@example.com", inserted.email)
        assertEquals(listOf(brandA, brandB), inserted.brandIds)
        assertNull(inserted.phone)
        assertNull(inserted.company)
        assertNull(inserted.lineName)
        assertNotNull("heldByRefresh 的項目先不刪", vault.contact(removed.id))
        assertNotNull("純本機絕不被 Pull 刪除", vault.contact(localOnly.id))

        held = emptySet()
        assertTrue(runBlocking { repository.syncContacts() })
        assertNull("雲端清單已經沒有的已上雲聯絡人要移除", vault.contact(removed.id))
        assertNotNull("純本機仍然不動", vault.contact(localOnly.id))
    }

    @Test
    fun `開App綁定就拉雲端清單_新手機看得到既有聯絡人`() {
        api.contacts["contact_cloud"] = cloudContact("contact_cloud", "換手機也看得到", "otherphone@example.com", "採購經理", 1, listOf(brandA))
        bindPresenter()
        awaitPresenter { vault.allContacts().any { it.cloudContactId == "contact_cloud" } }
        val pulled = vault.allContacts().single()
        assertEquals("換手機也看得到", pulled.name)
        assertEquals("otherphone@example.com", pulled.email)
        assertEquals("採購經理", pulled.title)
        assertEquals(listOf(brandA), pulled.brandIds)
        assertTrue("登入綁定會打 GET /v1/contacts", api.contactListCalls >= 1)
    }

    @Test
    fun `背景Pull回來時正在編輯不覆蓋輸入框_雲端欄位仍更新且電話保留`() {
        api.contacts["contact_a"] = cloudContact("contact_a", "雲端舊名", "old@example.com", "舊職稱", 1, listOf(brandA))
        val local = saved(
            vault.createContact(
                ContactDraft(name = "雲端舊名", brandIds = listOf(brandA), phone = "0912-777-888", email = "old@example.com", cloudContactId = "contact_a", cloudRevision = 1),
            ),
        )
        bindPresenter()
        awaitPresenter { api.contactListCalls >= 1 }
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "我正在打的字")
        presenter.changeContactField(ContactField.EMAIL, "typing@example.com")
        api.contacts["contact_a"] = cloudContact("contact_a", "別台裝置改的", "other@example.com", "新職稱", 2, listOf(brandB))
        assertTrue(runBlocking { repository.syncContacts() })
        awaitPresenter { vault.contact(local.id)?.cloudRevision == 2L }
        val editing = presenter.ui.value.contactEditor!!
        assertEquals("我正在打的字", editing.name)
        assertEquals("typing@example.com", editing.email)
        val stored = vault.contact(local.id)!!
        assertEquals("別台裝置改的", stored.name)
        assertEquals("other@example.com", stored.email)
        assertEquals("新職稱", stored.title)
        assertEquals("0912-777-888", stored.phone)
    }

    @Test
    fun `同名不同Email各自建立_同Email誤建回既有卡片不新增第二筆`() {
        bindPresenter()
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "王小明")
        presenter.changeContactField(ContactField.EMAIL, "one@example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "王小明")
        presenter.changeContactField(ContactField.EMAIL, "two@example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val newOnes = vault.allContacts().filter { it.email == "one@example.com" || it.email == "two@example.com" }
        assertEquals(2, newOnes.size)
        assertEquals(2, newOnes.map { it.cloudContactId }.toSet().size)
        assertEquals(listOf("王小明", "王小明"), newOnes.map { it.name })

        // 另一台手機在這次 Pull 之後才建了同 Email 的聯絡人：本機還看不到，必須靠雲端回 CONFLICT(email)。
        api.contacts["contact_existing"] = cloudContact("contact_existing", "既有林", "taken@example.com", "經理", 1, listOf(brandA))
        presenter.openAddContact(brandB)
        presenter.changeContactField(ContactField.NAME, "另一位")
        presenter.changeContactField(ContactField.EMAIL, "TAKEN@Example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.existing != null }
        val editor = presenter.ui.value.contactEditor!!
        assertEquals("既有林", editor.existing?.name)
        assertEquals("taken@example.com", editor.existing?.email)
        assertEquals(listOf(brandA), editor.existing?.brandIds)
        assertEquals("另一位", editor.name)
        assertEquals(1, vault.allContacts().count { it.email == "taken@example.com" })
        assertEquals(3, vault.allContacts().size)
        assertEquals(3, api.contacts.size)
    }

    // ------------------------------------------------------------ 票 #292 修改與刪除

    @Test
    fun `只改電話等本機欄位直接寫手機_斷網照常_0次雲端請求`() {
        val local = uploaded()
        bindPresenter()
        val listCallsBefore = api.contactListCalls
        network.onlineState.value = false
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.PHONE, "0987-654-321")
        presenter.changeContactField(ContactField.COMPANY, "本機公司")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val updated = vault.contact(local.id)!!
        assertEquals("0987-654-321", updated.phone)
        assertEquals("本機公司", updated.company)
        assertEquals("cloud@example.com", updated.email)
        assertEquals(1L, updated.cloudRevision)
        assertEquals("contact_a", updated.cloudContactId)
        assertEquals("只改本機欄位不打雲端", 0, api.contactUpdateCalls.size + api.contactCreateCalls.size)
        assertEquals("也不補拉", listCallsBefore, api.contactListCalls)
    }

    @Test
    fun `改姓名Email職稱品牌等雲端回成功才寫手機_斷網留著輸入可重試`() {
        val local = uploaded()
        bindPresenter()
        api.contactUpdateGate = CompletableDeferred()
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "改後的名字")
        presenter.changeContactField(ContactField.EMAIL, "New@Example.com")
        presenter.changeContactField(ContactField.TITLE, "協理")
        presenter.changeContactField(ContactField.PHONE, "PHONE_SENTINEL_0987")
        presenter.toggleContactBrand(brandB)
        presenter.saveContact()
        awaitPresenter { api.contactUpdateCalls.size == 1 }
        assertEquals("雲端回覆前手機不能先改", "雲端舊名", vault.contact(local.id)!!.name)
        assertEquals("0912-777-888", vault.contact(local.id)!!.phone)
        assertTrue(presenter.ui.value.contactEditor?.saving == true)

        api.contactUpdateGate?.complete(Unit)
        api.contactUpdateGate = null
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val updated = vault.contact(local.id)!!
        assertEquals("改後的名字", updated.name)
        assertEquals("new@example.com", updated.email)
        assertEquals("協理", updated.title)
        assertEquals(listOf(brandA, brandB), updated.brandIds)
        assertEquals("PHONE_SENTINEL_0987", updated.phone)
        assertEquals(2L, updated.cloudRevision)
        val request = api.contactUpdateCalls.single()
        assertEquals("contact_a", request.mutation.entityId)
        assertEquals(1L, request.mutation.baseRevision)
        assertFalse("電話不上雲", ProtoJson.write(request).contains("PHONE_SENTINEL"))

        network.onlineState.value = false
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "斷網改名")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        assertEquals("沒有網路，連上後再試", presenter.ui.value.contactEditor?.saveError)
        assertEquals("斷網改名", presenter.ui.value.contactEditor?.name)
        assertEquals("改後的名字", vault.contact(local.id)!!.name)
        assertEquals(1, api.contactUpdateCalls.size)

        network.onlineState.value = true
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("斷網改名", vault.contact(local.id)!!.name)
        assertEquals(3L, vault.contact(local.id)!!.cloudRevision)
    }

    @Test
    fun `修改回應遺失後重開App_同一個mutation重送只改一次`() {
        val local = uploaded()
        bindPresenter()
        api.loseNextContactResponse = true
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "只改一次")
        presenter.changeContactField(ContactField.PHONE, "0900-000-111")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        assertEquals("雲端已改", 2L, api.contacts.getValue("contact_a").revision)
        assertEquals("手機還沒收到回覆", "雲端舊名", vault.contact(local.id)!!.name)

        repository = newRepository()
        val reopened = bindNewPresenter()
        awaitPresenter { reopened.ui.value.contactEditor != null }
        reopened.saveContact()
        awaitPresenter { reopened.ui.value.contactEditor == null }
        assertEquals(2, api.contactUpdateCalls.size)
        assertEquals(api.contactUpdateCalls[0].mutation.clientMutationId, api.contactUpdateCalls[1].mutation.clientMutationId)
        assertEquals("雲端只改一次", 2L, api.contacts.getValue("contact_a").revision)
        assertEquals("只改一次", vault.contact(local.id)!!.name)
        assertEquals("0900-000-111", vault.contact(local.id)!!.phone)
    }

    @Test
    fun `別的手機先改過_保留輸入與手機電話並顯示雲端內容_再按一次才覆蓋`() {
        val local = uploaded()
        bindPresenter()
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "我這邊改的名字")
        api.editContactElsewhere("contact_a") { setTitle("別台改的職稱").setEmail("other@example.com") }
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.cloudNotice != null }
        val editor = presenter.ui.value.contactEditor!!
        assertEquals("打的字保留", "我這邊改的名字", editor.name)
        assertEquals("電話保留", "0912-777-888", editor.phone)
        assertEquals("沒動過的欄位換成雲端現在的", "other@example.com", editor.email)
        assertEquals("別台改的職稱", editor.title)
        assertEquals("雲端舊名", editor.cloudNotice?.name)
        assertEquals("other@example.com", editor.cloudNotice?.email)
        assertEquals("別台改的職稱", editor.cloudNotice?.title)
        assertEquals("雲端沒被蓋掉", "雲端舊名", api.contacts.getValue("contact_a").name)
        assertEquals("手機跟上雲端", "別台改的職稱", vault.contact(local.id)!!.title)
        assertEquals("0912-777-888", vault.contact(local.id)!!.phone)

        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("我這邊改的名字", api.contacts.getValue("contact_a").name)
        assertEquals("別台改的職稱", api.contacts.getValue("contact_a").title)
        assertEquals("我這邊改的名字", vault.contact(local.id)!!.name)
    }

    @Test
    fun `修改時別的手機已刪除_告訴使用者且手機不留幽靈聯絡人`() {
        val local = uploaded()
        bindPresenter()
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "改一個已被刪的人")
        api.editContactElsewhere("contact_a") { setState(ContactState.CONTACT_STATE_DELETED) }
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.goneElsewhere == true }
        assertEquals("改一個已被刪的人", presenter.ui.value.contactEditor?.name)
        assertNull(vault.contact(local.id))
        assertEquals(ContactState.CONTACT_STATE_DELETED, api.contacts.getValue("contact_a").state)
    }

    @Test
    fun `改成別人的Email回既有卡片_本機與雲端都不改`() {
        val local = uploaded()
        bindPresenter()
        api.contacts["contact_c"] = cloudContact("contact_c", "剛建的王", "fresh-taken@example.com", "經理", 1, listOf(brandA))
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.EMAIL, "Fresh-Taken@Example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.existing != null }
        assertEquals("剛建的王", presenter.ui.value.contactEditor?.existing?.name)
        assertEquals("cloud@example.com", vault.contact(local.id)!!.email)
        assertEquals("cloud@example.com", api.contacts.getValue("contact_a").email)
    }

    @Test
    fun `改完後較舊版本的Pull不蓋掉較新的內容_也不刪掉剛建立的聯絡人`() {
        val local = uploaded()
        bindPresenter()
        api.contactListGate = CompletableDeferred()
        val gate = api.contactListGate!!
        val listCalls = api.contactListCalls
        val stale = scope.launch(Dispatchers.Default) { repository.syncContacts() }
        awaitPresenter { api.contactListCalls > listCalls }
        api.contactListGate = null

        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "新的名字")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "剛建的人")
        presenter.changeContactField(ContactField.PHONE, "0933-000-000")
        presenter.changeContactField(ContactField.EMAIL, "just@example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }

        gate.complete(Unit)
        awaitPresenter { stale.isCompleted }
        assertEquals("新的名字", vault.contact(local.id)!!.name)
        assertEquals(2L, vault.contact(local.id)!!.cloudRevision)
        assertEquals("0933-000-000", vault.allContacts().single { it.email == "just@example.com" }.phone)
    }

    @Test
    fun `重送拿回的舊回執不蓋掉手機上較新的內容`() {
        val local = uploaded()
        bindPresenter()
        api.loseNextContactResponse = true
        presenter.openEditContact(local.id)
        presenter.changeContactField(ContactField.NAME, "第一次改")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        api.editContactElsewhere("contact_a") { setTitle("別台後來改的") }
        assertTrue(runBlocking { repository.syncContacts() })
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val stored = vault.contact(local.id)!!
        assertEquals("別台後來改的", stored.title)
        assertEquals(3L, stored.cloudRevision)
        assertEquals("第一次改", stored.name)
    }

    @Test
    fun `刪除四秒內復原_什麼都不送聯絡人還在`() {
        val local = uploaded()
        bindPresenter()
        presenter.openBrand(brandA)
        awaitPresenter { cardIds().contains(local.id) }
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertFalse("4 秒窗內先從清單收起", cardIds().contains(local.id))
        assertNotNull("還沒送出，手機資料不動", vault.contact(local.id))
        val undo = presenter.ui.value.notice?.undo
        assertNotNull("要有 4 秒復原", undo)
        presenter.undo(undo!!.clientMutationId)
        awaitPresenter { cardIds().contains(local.id) }
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushContactDeletes() }
        assertEquals(0, api.contactDeleteCalls.size)
        assertNotNull(vault.contact(local.id))
    }

    @Test
    fun `刪除四秒後才送_雲端軟刪除成功才移除手機_Pull回來不復活`() {
        val local = uploaded()
        bindPresenter()
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        runBlocking { repository.flushContactDeletes() }
        assertEquals("4 秒內不送", 0, api.contactDeleteCalls.size)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushContactDeletes() }
        val request = api.contactDeleteCalls.single()
        assertEquals("contact_a", request.mutation.entityId)
        assertEquals(1L, request.mutation.baseRevision)
        assertNull(vault.contact(local.id))
        assertEquals(ContactState.CONTACT_STATE_DELETED, api.contacts.getValue("contact_a").state)
        assertTrue(runBlocking { repository.syncContacts() })
        assertTrue(vault.allContacts().isEmpty())
    }

    @Test
    fun `刪除送出前關App_聯絡人還在且不送刪除`() {
        val local = uploaded()
        bindPresenter()
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }

        val restarted = newRepository()
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { restarted.flushContactDeletes() }
        assertTrue(runBlocking { restarted.syncContacts() })
        assertEquals(0, api.contactDeleteCalls.size)
        assertNotNull(vault.contact(local.id))
    }

    @Test
    fun `刪除等復原時登出_到期不送出`() {
        val local = uploaded()
        bindPresenter()
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        assertNull(auth.signOut())
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushContactDeletes() }
        assertEquals("不能拿別的登入狀態送出上一個帳號的刪除", 0, api.contactDeleteCalls.size)
        assertNotNull(vault.contact(local.id))
    }

    @Test
    fun `刪除回應遺失_卡片留著可重試_同一個mutation只刪一次`() {
        val local = uploaded()
        bindPresenter()
        presenter.openBrand(brandA)
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        api.loseNextContactResponse = true
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushContactDeletes() }
        awaitPresenter { card(local.id)?.deleteFailed == true }
        assertNotNull(vault.contact(local.id))
        assertTrue("雲端清單已沒有，也不能讓 Pull 默默收掉待重試的卡", runBlocking { repository.syncContacts() })
        assertNotNull(vault.contact(local.id))

        presenter.retryContactDelete(local.id)
        awaitPresenter { vault.contact(local.id) == null }
        assertEquals(2, api.contactDeleteCalls.size)
        assertEquals(api.contactDeleteCalls[0].mutation.clientMutationId, api.contactDeleteCalls[1].mutation.clientMutationId)
        assertEquals(2L, api.contacts.getValue("contact_a").revision)
    }

    @Test
    fun `刪除沒送出去可以放棄_聯絡人留著`() {
        val local = uploaded()
        bindPresenter()
        presenter.openBrand(brandA)
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        network.onlineState.value = false
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushContactDeletes() }
        awaitPresenter { card(local.id)?.deleteFailed == true }
        assertEquals("斷網不送", 0, api.contactDeleteCalls.size)
        presenter.dismissContactDelete(local.id)
        awaitPresenter { card(local.id)?.deleteFailed == false }
        assertNotNull(vault.contact(local.id))
    }

    @Test
    fun `斷網按刪除不動手機_表單說沒有網路`() {
        val local = uploaded()
        bindPresenter()
        network.onlineState.value = false
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        assertEquals("沒有刪除", presenter.ui.value.contactEditor?.failedTitle)
        assertEquals("沒有網路，連上後再試", presenter.ui.value.contactEditor?.saveError)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushContactDeletes() }
        assertEquals(0, api.contactDeleteCalls.size)
        assertNotNull(vault.contact(local.id))
    }

    @Test
    fun `刪除時別的手機先改過_不刪_聯絡人帶雲端現在的內容回來`() {
        val local = uploaded()
        bindPresenter()
        presenter.openBrand(brandA)
        presenter.openEditContact(local.id)
        presenter.deleteContact()
        api.editContactElsewhere("contact_a") { setTitle("剛升協理") }
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { repository.flushContactDeletes() }
        awaitPresenter { presenter.ui.value.notice?.message == "這筆聯絡人已在其他裝置更新，沒有刪除" }
        assertEquals("剛升協理", vault.contact(local.id)!!.title)
        assertEquals("0912-777-888", vault.contact(local.id)!!.phone)
        assertEquals(ContactState.CONTACT_STATE_ACTIVE, api.contacts.getValue("contact_a").state)
        awaitPresenter { card(local.id)?.deleteFailed == false }
    }

    @Test
    fun `還沒上雲的聯絡人修改刪除只動手機`() {
        val named = saved(vault.createContact(ContactDraft(name = "舊的本機人", brandIds = listOf(brandA), phone = "0911-222-333")))
        bindPresenter()
        presenter.openEditContact(named.id)
        presenter.changeContactField(ContactField.NAME, "本機改名")
        presenter.changeContactField(ContactField.EMAIL, "later@example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertEquals("本機改名", vault.contact(named.id)!!.name)
        assertNull(vault.contact(named.id)!!.cloudContactId)
        presenter.openEditContact(named.id)
        presenter.deleteContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        assertNull(vault.contact(named.id))
        assertEquals(0, api.contactCreateCalls.size + api.contactUpdateCalls.size + api.contactDeleteCalls.size)
    }

    @Test
    fun `只記住號碼的聯絡人補上姓名才走新增上雲_同一列掛上雲端編號`() {
        val remembered = saved(
            vault.createContact(
                ContactDraft(name = "", brandIds = listOf(brandA), phone = "0911-444-555", origin = ContactOrigin.PHONE_REMEMBER),
            ),
        )
        bindPresenter()
        network.onlineState.value = false
        presenter.openEditContact(remembered.id)
        presenter.changeContactField(ContactField.NAME, "補上的姓名")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        assertEquals("", vault.contact(remembered.id)!!.name)

        network.onlineState.value = true
        api.loseNextContactResponse = true
        presenter.saveContact()
        awaitPresenter { api.contactCreateCalls.size == 1 && presenter.ui.value.contactEditor?.saving == false }
        assertTrue(runBlocking { repository.syncContacts() })
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor == null }
        val only = vault.allContacts().single()
        assertEquals("同一列", remembered.id, only.id)
        assertEquals("補上的姓名", only.name)
        assertEquals("0911-444-555", only.phone)
        assertEquals(ContactOrigin.PHONE_REMEMBER, only.origin)
        assertEquals("contact_fake_1", only.cloudContactId)
        assertEquals(1, api.contacts.size)
        assertEquals(api.contactCreateCalls[0].clientMutationId, api.contactCreateCalls[1].clientMutationId)
    }

    @Test
    fun `通話補姓名走雲端_斷網不寫手機_回應遺失再按不建第二位`() {
        val remembered = saved(
            vault.createContact(
                ContactDraft(name = "", brandIds = listOf(brandA), phone = "0911-444-555", origin = ContactOrigin.PHONE_REMEMBER),
            ),
        )
        seedLetterDraft("draft_call", recipientName = "周明德")
        vault.insertLocalCallMatchIfAbsent(
            LocalCallMatchRecord(
                recordingId = "rec_draft_call",
                source = CallSource.PHONE_CALL,
                chosenBrandId = brandA,
                rememberPrompted = true,
                rememberedContactId = remembered.id,
            ),
        )
        bindPresenter()
        network.onlineState.value = false
        presenter.saveCallContactName("draft_call", "周明德")
        awaitPresenter { presenter.ui.value.callNameSave?.error == "沒有網路，連上後再試" }
        assertEquals("", vault.contact(remembered.id)!!.name)

        network.onlineState.value = true
        api.loseNextContactResponse = true
        presenter.saveCallContactName("draft_call", "周明德")
        awaitPresenter { api.contactCreateCalls.size == 1 && presenter.ui.value.callNameSave?.saving == false }
        assertTrue(runBlocking { repository.syncContacts() })
        presenter.saveCallContactName("draft_call", "周明德")
        awaitPresenter { presenter.ui.value.callNameSave?.done == true && vault.contact(remembered.id)?.name == "周明德" }
        assertEquals(1, vault.allContacts().size)
        assertEquals("0911-444-555", vault.contact(remembered.id)!!.phone)
        assertEquals(1, api.contacts.size)
        assertEquals(api.contactCreateCalls[0].clientMutationId, api.contactCreateCalls[1].clientMutationId)
    }

    @Test
    fun `通話補姓名時別的手機已改過_先看到雲端現在的內容再決定`() {
        api.contacts["contact_call"] = cloudContact("contact_call", "", "call@example.com", "", 1, listOf(brandA))
        val remembered = saved(
            vault.createContact(
                ContactDraft(
                    name = "",
                    brandIds = listOf(brandA),
                    phone = "0911-444-555",
                    email = "call@example.com",
                    origin = ContactOrigin.PHONE_REMEMBER,
                    cloudContactId = "contact_call",
                    cloudRevision = 1,
                ),
            ),
        )
        seedLetterDraft("draft_call", recipientName = "周明德")
        vault.insertLocalCallMatchIfAbsent(
            LocalCallMatchRecord(
                recordingId = "rec_draft_call",
                source = CallSource.PHONE_CALL,
                chosenBrandId = brandA,
                rememberPrompted = true,
                rememberedContactId = remembered.id,
            ),
        )
        bindPresenter()
        api.editContactElsewhere("contact_call") { setName("周明得") }

        presenter.saveCallContactName("draft_call", "周明德")
        awaitPresenter { presenter.ui.value.callNameSave?.error != null }
        assertEquals("雲端還沒被蓋掉", "周明得", api.contacts.getValue("contact_call").name)
        assertEquals("要看得到雲端現在的姓名", "周明得", presenter.ui.value.callNameSave!!.cloudNotice?.name)
        assertEquals("打的字還在", "周明德", presenter.ui.value.callNameSave!!.name)

        // 看過之後再按一次才覆蓋。
        presenter.saveCallContactName("draft_call", "周明德")
        awaitPresenter { presenter.ui.value.callNameSave?.done == true }
        assertEquals("周明德", api.contacts.getValue("contact_call").name)
        assertEquals("0911-444-555", vault.contact(remembered.id)!!.phone)
    }

    @Test
    fun `信稿補Email存回已上雲聯絡人_斷網不寫手機_雲端成功才寫`() {
        api.contacts["contact_a"] = cloudContact("contact_a", "雲端舊名", "", "舊職稱", 1, listOf(brandA))
        val local = saved(
            vault.createContact(
                ContactDraft(name = "雲端舊名", brandIds = listOf(brandA), phone = "0912-777-888", title = "舊職稱", cloudContactId = "contact_a", cloudRevision = 1),
            ),
        )
        seedLetterDraft("draft_mail", recipientName = "雲端舊名")
        bindPresenter()
        presenter.openDraftById("draft_mail")
        awaitPresenter { presenter.ui.value.mailContacts != null }
        presenter.openMailRowRecipientPicker("letter_draft_mail", 0)
        presenter.pickMailRecipient("letter_draft_mail", local.id)
        presenter.setContactMailEmail("letter_draft_mail", "mail@example.com")

        network.onlineState.value = false
        awaitPresenter { !presenter.ui.value.sync.online }
        presenter.storeBackContactEmail("letter_draft_mail")
        awaitPresenter { presenter.ui.value.mailContacts?.updateFailed == "沒有網路，連上後再試" }
        assertNull(vault.contact(local.id)!!.email)
        assertEquals(0, api.contactUpdateCalls.size)

        network.onlineState.value = true
        awaitPresenter { presenter.ui.value.sync.online }
        api.contactUpdateGate = CompletableDeferred()
        presenter.storeBackContactEmail("letter_draft_mail")
        awaitPresenter { api.contactUpdateCalls.size == 1 }
        assertNull("雲端回覆前不先寫手機", vault.contact(local.id)!!.email)
        api.contactUpdateGate?.complete(Unit)
        awaitPresenter { vault.contact(local.id)?.email == "mail@example.com" }
        awaitPresenter { presenter.ui.value.mailContacts?.updateFailed == null && presenter.ui.value.mailContacts?.recipientContactId == null }
        assertEquals("0912-777-888", vault.contact(local.id)!!.phone)
        assertEquals("mail@example.com", api.contacts.getValue("contact_a").email)
    }

    @Test
    fun `換帳號時在途新增與Pull都不寫進任何一邊的本機`() = runBlocking {
        val otherVault = testVault(clock, taipei)
        val cloud = FakeCloudApi()
        cloud.contacts["contact_other"] = cloudContact("contact_other", "別人的", "other@example.com", "經理", 1, listOf(brandA))
        var owns = true
        val gate = CompletableDeferred<Unit>()
        cloud.contactCreateGate = gate
        val coordinator = ContactSyncCoordinator(vault, cloud, workspace, { true }, { owns })
        val draft = ContactDraft(name = "切換前", brandIds = listOf(brandA), email = "switch@example.com")
        var createOutcome: ContactCreateOutcome? = null
        val job = launch(Dispatchers.Default) {
            createOutcome = coordinator.createContact(draft, "cm_switch_account", vault::createContact)
        }
        awaitCondition { cloud.contactCreateCalls.size == 1 }
        owns = false
        gate.complete(Unit)
        cloud.contactCreateGate = null
        job.join()
        assertTrue("換帳號後結果要被丟掉", createOutcome is ContactCreateOutcome.Abandoned)
        assertTrue("舊帳號本機沒被寫", vault.allContacts().isEmpty())
        assertTrue("新帳號本機也沒被寫", otherVault.allContacts().isEmpty())

        assertFalse("換帳號後的 Pull 也不能寫回", coordinator.pullContacts())
        assertTrue(vault.allContacts().isEmpty())
        assertTrue(otherVault.allContacts().isEmpty())
    }

    @Test
    fun `修改送到一半換帳號_雲端結果不寫進本機`() = runBlocking {
        val local = uploaded()
        var owns = true
        val order = ContactWriteGate()
        val coordinator = ContactSyncCoordinator(vault, api, workspace, { true }, { owns }, gate = order)
        val edits = ContactEdits(vault, api, workspace, { true }, { owns }, order, coordinator)
        val gate = CompletableDeferred<Unit>()
        api.contactUpdateGate = gate
        val draft = ContactDraft(
            name = "切換前改名",
            brandIds = listOf(brandA),
            phone = "0912-777-888",
            email = "cloud@example.com",
            title = "舊職稱",
        )
        var outcome: ContactEditResult? = null
        val job = launch(Dispatchers.Default) {
            outcome = edits.save(local.id, null, draft, vault::updateContact)
        }
        awaitCondition { api.contactUpdateCalls.size == 1 }
        owns = false
        gate.complete(Unit)
        job.join()
        assertTrue("換帳號後結果要被丟掉", outcome is ContactEditResult.Failed)
        assertEquals(local, vault.contact(local.id))
    }

    @Test
    fun `Email衝突後改填正確Email再按儲存應能成功建立`() {
        bindPresenter()
        api.contacts["contact_existing"] = cloudContact("contact_existing", "既有林", "taken@example.com", "經理", 1, listOf(brandA))
        presenter.openAddContact(brandB)
        presenter.changeContactField(ContactField.NAME, "新窗口")
        presenter.changeContactField(ContactField.PHONE, "0912-555-666")
        presenter.changeContactField(ContactField.EMAIL, "TAKEN@Example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.existing != null }

        presenter.changeContactField(ContactField.EMAIL, "fresh@example.com")
        assertNull("改掉重複 Email 後應解除既有卡片阻擋", presenter.ui.value.contactEditor?.existing)
        presenter.saveContact()
        awaitPresenter(timeoutMs = 2_000) { presenter.ui.value.contactEditor == null }

        val saved = vault.allContacts().singleOrNull { it.email == "fresh@example.com" }
        assertNotNull("改填不重複 Email 後應成功建立聯絡人", saved)
        assertEquals("0912-555-666", saved?.phone)
        assertTrue("雲端也應建立新聯絡人", api.contacts.values.any { it.email == "fresh@example.com" })
    }

    @Test
    fun `回應遺失後重開App背景Pull先拉回雲端資料_再按儲存應補上本機電話不卡死_無Email`() {
        bindPresenter()
        api.loseNextContactResponse = true
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "林玉芬")
        presenter.changeContactField(ContactField.PHONE, "0912-345-678")
        presenter.changeContactField(ContactField.TITLE, "業務經理")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        assertEquals("雲端已建立一筆", 1, api.contacts.size)
        assertTrue("回應遺失時本機尚未寫入", vault.allContacts().isEmpty())

        val reopened = bindNewPresenter()
        awaitPresenter { vault.contactByCloudId("contact_fake_1") != null }
        assertNotNull("重開後表單草稿應保留", reopened.ui.value.contactEditor)
        assertEquals("0912-345-678", reopened.ui.value.contactEditor?.phone)

        reopened.saveContact()
        awaitPresenter(timeoutMs = 2_000) { reopened.ui.value.contactEditor == null }

        val stored = vault.allContacts().single()
        assertEquals("contact_fake_1", stored.cloudContactId)
        assertEquals("0912-345-678", stored.phone)
    }

    @Test
    fun `回應遺失後重開App背景Pull先拉回雲端資料_再按儲存應補上本機電話不誤判衝突_有Email`() {
        bindPresenter()
        api.loseNextContactResponse = true
        presenter.openAddContact(brandA)
        presenter.changeContactField(ContactField.NAME, "林玉芬")
        presenter.changeContactField(ContactField.PHONE, "0912-345-678")
        presenter.changeContactField(ContactField.EMAIL, "yufen@example.com")
        presenter.saveContact()
        awaitPresenter { presenter.ui.value.contactEditor?.failed == true }
        assertEquals(1, api.contacts.size)
        assertTrue(vault.allContacts().isEmpty())

        val reopened = bindNewPresenter()
        awaitPresenter { vault.contactByCloudId("contact_fake_1") != null }

        reopened.saveContact()
        awaitPresenter(timeoutMs = 2_000) { reopened.ui.value.contactEditor == null }

        val stored = vault.allContacts().single()
        assertEquals("contact_fake_1", stored.cloudContactId)
        assertEquals("yufen@example.com", stored.email)
        assertEquals("0912-345-678", stored.phone)
    }

    private fun seedLetterDraft(draftId: String, recipientName: String) {
        val base = dealLabelDraft(
            draftId = draftId,
            dealId = "deal_$brandA",
            dealShortName = "五店擴點",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            brandId = brandA,
            brandDisplayName = "晴禾選品",
        )
        val letter = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setLetterId("letter_$draftId")
            .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
            .setRevision(1)
            .setSubject("後續安排")
            .addParagraphs(letterParagraph { text = "您好：" })
            .addTo(Recipient.newBuilder().setName(recipientName).setEmail(""))
            .build()
        val draft = base.toBuilder().clearLetters().addLetters(letter).build()
        vault.saveDraft(draft)
        api.draft = draft
    }

    /** 雲端與手機各有同一位，手機多一支不上雲的電話。 */
    private fun uploaded(): Contact {
        api.contacts["contact_a"] = cloudContact("contact_a", "雲端舊名", "cloud@example.com", "舊職稱", 1, listOf(brandA))
        return saved(
            vault.createContact(
                ContactDraft(
                    name = "雲端舊名",
                    brandIds = listOf(brandA),
                    phone = "0912-777-888",
                    email = "cloud@example.com",
                    title = "舊職稱",
                    cloudContactId = "contact_a",
                    cloudRevision = 1,
                ),
            ),
        )
    }

    private fun card(contactId: String) = presenter.ui.value.brandPage?.contacts?.firstOrNull { it.id == contactId }

    private fun cardIds(): List<String> = presenter.ui.value.brandPage?.contacts?.map { it.id }.orEmpty()

    private fun bindNewPresenter(): T1Presenter {
        val beforeCalls = api.contactListCalls
        val reopened = T1Presenter(repository, auth, context, scope, clock = clock, zone = taipei)
        awaitPresenter { reopened.ui.value.home != null || reopened.ui.value.contactEditor != null }
        awaitPresenter { api.contactListCalls > beforeCalls }
        Thread.sleep(50)
        presenter = reopened
        return reopened
    }

    private fun saved(result: ContactWriteResult): Contact {
        assertTrue("預期成功：$result", result is ContactWriteResult.Saved)
        return (result as ContactWriteResult.Saved).contact
    }

    private fun seedDeal(target: Vault, brandId: String, brandName: String) {
        target.saveDeal(
            Deal.newBuilder()
                .setWorkspaceId(workspace)
                .setDealId("deal_$brandId")
                .setBrandId(brandId)
                .setBrandDisplayName(brandName)
                .setShortName("五店擴點")
                .setRevision(1)
                .setCreatedAt(timestampFromEpochMillis(1))
                .setUpdatedAt(timestampFromEpochMillis(1))
                .build(),
        )
    }

    private fun cloudContact(
        id: String,
        name: String,
        email: String,
        title: String,
        revision: Long,
        brandIds: List<String>,
    ): com.toptomcruise.missy.v2.Contact =
        com.toptomcruise.missy.v2.Contact.newBuilder()
            .setWorkspaceId(workspace)
            .setContactId(id)
            .addAllBrandIds(brandIds)
            .setName(name)
            .setEmail(email)
            .setTitle(title)
            .setRevision(revision)
            .setState(ContactState.CONTACT_STATE_ACTIVE)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private suspend fun awaitCondition(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private class FakeNetwork : NetworkMonitor {
        val onlineState = MutableStateFlow(true)
        override val online: Flow<Boolean> get() = onlineState
        override fun isOnlineNow(): Boolean = onlineState.value
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) { current = session }
        override fun clear() { current = null }
    }
}
