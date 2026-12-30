package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.TermEditKind
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.brand.BrandRenameResult
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.LocalCallMatchRecord
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.deleteDraft
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.noOrphan
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertTrue
import org.junit.Before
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
 * 票 #578：使用者改掉聽錯的字，Missy 自動記住。
 * 每一個改動入口從畫面動作走到真的資料層與 Vault，再看詞表與畫面上那一行；模型判斷由假雲端代打。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class TermLearningJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val fontScale = mutableFloatStateOf(1f)
    private val brandId = "brand_shanwu"
    private val otherBrandId = "brand_qinghe"
    private val dealId = "deal_shanwu"
    private val draftId = "draft_s3"
    private val todoId = "todo_a"

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var cloud: FakeCloudApi
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    @Before
    fun setUp() {
        vault = Vault(testDatabase(), clock, { taipei })
        cloud = FakeCloudApi()
        api = DealFakeCloud(cloud)
        seedDeal(dealId, "五店擴點", brandId, "山霧設計", order = 0)
        seedDeal("deal_qinghe", "週年活動", otherBrandId, "晴禾選品", order = 1)
        listOf(brandId to "山霧設計", otherBrandId to "晴禾選品").forEach { (id, name) -> vault.upsertBrandCache(cloud.seedBrand(id, name)) }
        val draft = dealLabelDraft(
            draftId, dealId, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            todoList = listOf(dealTodo(todoId, draftId, "寄給王曉明報價")),
            brandId = brandId, brandDisplayName = "山霧設計",
        )
        vault.saveDraft(draft)
        api.seedDraft(draft)
        cloud.draft = draft
        vault.appendTranscriptLine(draft.recordingId, 0, 0, "講者 1", 0, 1_000, "山霧設計的王曉明想先看報價")
        repository = newRepository()
        presenter = present(repository)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.floatValue)) {
                MissyTheme { T1App(presenter) }
            }
        }
        presenter.openDraftById(draftId, DraftTab.Summary)
        awaitCondition { presenter.ui.value.draft?.draftId == draftId }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    // ---------------------------------------------------------------- 五個入口

    @Test
    fun 草稿頁換品牌_雲端收下後才判斷_一行提示可復原只收回詞() {
        cloud.judged = { listOf("山霧設計" to "晴禾選品") }
        // 「這場是哪個商機？」那張卡：品牌是 Missy 填的，商機還沒選。
        val unassigned = dealLabelDraft(
            draftId, "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            brandId = brandId, brandDisplayName = "山霧設計", revision = 2,
        )
        vault.saveDraft(unassigned)
        api.seedDraft(unassigned)
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick"), 5_000)
        compose.onNodeWithTag("deal-pick").performClick()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-row:deal_qinghe"), 5_000)
        compose.onNodeWithTag("deal-pick-row:deal_qinghe").performClick()
        awaitCondition { presenter.ui.value.draft?.deal?.brandId == otherBrandId }
        assertEquals("還能反悔的那幾秒不判斷", 0, cloud.judgeCalls.size)

        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        awaitTerms("山霧設計" to "晴禾選品")

        val request = cloud.judgeCalls.single()
        assertEquals(TermEditKind.TERM_EDIT_KIND_BRAND_ASSIGNMENT, request.kind)
        assertEquals("山霧設計", request.before)
        assertEquals("晴禾選品", request.after)
        assertTrue("附上那一場逐字稿", "王曉明想先看報價" in request.transcript)

        awaitText("記住「晴禾選品」")
        compose.onNodeWithText(noOrphan("復原")).performClick()
        awaitTerms()
        assertEquals("使用者的改動不動", otherBrandId, vault.draft(draftId).brandId)
    }

    @Test
    fun 品牌頁改品牌名_記住正確寫法() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        presenter.openBrand(brandId)
        presenter.openRenameBrand()
        presenter.submitBrandName("山嵐設計")

        awaitTerms("山霧" to "山嵐")
        assertEquals(TermEditKind.TERM_EDIT_KIND_BRAND_NAME, cloud.judgeCalls.single().kind)
        assertEquals("山霧設計", cloud.judgeCalls.single().before)
        assertEquals("山嵐設計", cloud.judgeCalls.single().after)
        awaitText("記住「山嵐」")
    }

    @Test
    fun 草稿頁改品牌名_記住正確寫法() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        presenter.renameDraftBrand(draftId, brandId, "山嵐設計")

        awaitTerms("山霧" to "山嵐")
        assertTrue("附上那一場逐字稿", "王曉明" in cloud.judgeCalls.single().transcript)
    }

    @Test
    fun 商機頁改商機名_記住正確寫法() {
        cloud.judged = { listOf("五店" to "舞點") }
        presenter.openDealOf(brandId, dealId)
        awaitCondition { presenter.ui.value.screen == T1Screen.Deal }
        presenter.openRenameDeal()
        presenter.submitDealName("舞點擴點", "")

        awaitTerms("五店" to "舞點")
        assertEquals(TermEditKind.TERM_EDIT_KIND_DEAL_NAME, cloud.judgeCalls.single().kind)
        assertEquals("五店擴點", cloud.judgeCalls.single().before)
    }

    @Test
    fun 草稿頁改商機名_記住正確寫法() {
        cloud.judged = { listOf("五店" to "舞點") }
        presenter.renameDraftDeal(draftId, dealId, "舞點擴點")

        awaitTerms("五店" to "舞點")
        assertEquals(TermEditKind.TERM_EDIT_KIND_DEAL_NAME, cloud.judgeCalls.single().kind)
    }

    @Test
    fun 改聯絡人名字_記住正確寫法() {
        cloud.judged = { listOf("王曉明" to "王小明") }
        presenter.openAddContact(brandId)
        presenter.changeContactField(ContactField.NAME, "王曉明")
        presenter.changeContactField(ContactField.PHONE, "0900-000-000")
        presenter.saveContact()
        awaitCondition { presenter.ui.value.contactEditor == null && vault.allContacts().size == 1 }
        assertEquals("新增不算改字", 0, cloud.judgeCalls.size)

        presenter.openEditContact(vault.allContacts().single().id)
        awaitCondition { presenter.ui.value.contactEditor != null }
        presenter.changeContactField(ContactField.NAME, "王小明")
        presenter.saveContact()

        awaitTerms("王曉明" to "王小明")
        assertEquals(TermEditKind.TERM_EDIT_KIND_CONTACT_NAME, cloud.judgeCalls.single().kind)
        assertEquals("王曉明", cloud.judgeCalls.single().before)
        assertEquals("王小明", cloud.judgeCalls.single().after)
    }

    @Test
    fun 通話卡改聯絡人姓名_記住正確寫法() {
        cloud.judged = { listOf("王曉明" to "王小明") }
        val contactId = seedContact("王曉明")
        vault.insertLocalCallMatchIfAbsent(
            LocalCallMatchRecord(
                recordingId = vault.draft(draftId).recordingId,
                source = CallSource.PHONE_CALL,
                chosenBrandId = brandId,
                rememberPrompted = true,
                rememberedContactId = contactId,
            ),
        )

        presenter.saveCallContactName(draftId, "王小明")

        awaitTerms("王曉明" to "王小明")
        assertTrue("附上那一通逐字稿", "王曉明" in cloud.judgeCalls.single().transcript)
    }

    @Test
    fun 聯絡人卡片改姓名_記住正確寫法() {
        cloud.judged = { listOf("王曉明" to "王小明") }
        val contactId = seedContact("王曉明")

        presenter.contactCards.edit(contactId, ContactField.NAME, "page")
        presenter.contactCards.type(contactId, ContactField.NAME, "王小明")
        presenter.contactCards.save(contactId, ContactField.NAME)

        awaitTerms("王曉明" to "王小明")
        assertEquals(TermEditKind.TERM_EDIT_KIND_CONTACT_NAME, cloud.judgeCalls.single().kind)
    }

    @Test
    fun 聯絡人卡片換品牌_記住正確寫法() {
        cloud.judged = { listOf("山霧設計" to "晴禾選品") }
        val contactId = seedContact("王曉明")

        presenter.contactCards.setBrands(contactId, listOf(otherBrandId), emptyList())

        awaitTerms("山霧設計" to "晴禾選品")
        assertEquals(TermEditKind.TERM_EDIT_KIND_BRAND_ASSIGNMENT, cloud.judgeCalls.single().kind)
    }

    @Test
    fun 改待辦文字_送出成功才判斷() {
        cloud.judged = { listOf("王曉明" to "王小明") }
        editTodo("寄給王小明報價")
        assertEquals("還沒送出不判斷", 0, cloud.judgeCalls.size)
        sendTodos()

        awaitTerms("王曉明" to "王小明")
        assertEquals(TermEditKind.TERM_EDIT_KIND_TODO_TEXT, cloud.judgeCalls.single().kind)
        assertEquals("寄給王曉明報價", cloud.judgeCalls.single().before)
    }

    // ---------------------------------------------------------------- 收回、連改、上限、失敗

    @Test
    fun 重開App後把那次改動改回去_收回剛學到的詞_不反過來學() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitTerms("山霧" to "山嵐")

        repository = newRepository()
        cloud.judged = { listOf("山嵐" to "山霧") }
        rename("山霧設計")

        awaitTerms()
        assertEquals("改回去不用再問模型", 1, cloud.judgeCalls.size)
    }

    @Test
    fun 收回時不動使用者後來自己記住的詞() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitTerms("山霧" to "山嵐")
        repository.rememberTerm("山霧", "杉霧")
        cloud.judged = { emptyList() }

        rename("山霧設計")
        editTodo("寄給王小明報價")
        sendTodos()

        awaitCalls(2)
        assertTrue("改回去不送判斷", cloud.judgeCalls.none { it.after == "山霧設計" })
        assertEquals(listOf("山霧" to "杉霧"), terms())
    }

    @Test
    fun 連續改同一個詞_只留最後的寫法() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitTerms("山霧" to "山嵐")
        cloud.judged = { listOf("山嵐" to "杉嵐") }

        rename("杉嵐設計")

        awaitTerms("山霧" to "杉嵐")
        // 快訊上的「復原」只退最後這一次。
        awaitText("記住「杉嵐」")
        presenter.undo(requireNotNull(presenter.ui.value.notice?.undo).clientMutationId)
        awaitTerms("山霧" to "山嵐")
        assertEquals("杉嵐設計", cloud.brands.getValue(brandId).displayName)
    }

    @Test
    fun 連改兩次重開後直接改回原名_詞表清空() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitTerms("山霧" to "山嵐")
        cloud.judged = { listOf("山嵐" to "杉嵐") }
        rename("杉嵐設計")
        awaitTerms("山霧" to "杉嵐")
        repository = newRepository()
        cloud.judged = { emptyList() }

        rename("山霧設計")

        awaitTerms()
    }

    @Test
    fun 連改兩次逐步改回_退一步留前一個詞_再退清空() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitTerms("山霧" to "山嵐")
        cloud.judged = { listOf("山嵐" to "杉嵐") }
        rename("杉嵐設計")
        awaitTerms("山霧" to "杉嵐")
        cloud.judged = { emptyList() }

        rename("山嵐設計")
        awaitTerms("山霧" to "山嵐")
        rename("山霧設計")

        awaitTerms()
    }

    @Test
    fun 等判斷時自己記了同一個詞_晚回來的結果不蓋掉() {
        val gate = CompletableDeferred<Unit>()
        cloud.judgeGate = gate
        cloud.judged = { if (it.after == "山嵐設計") listOf("山霧" to "山嵐") else emptyList() }
        rename("山嵐設計")
        awaitCalls(1)
        repository.rememberTerm("山霧", "杉霧")
        gate.complete(Unit)
        // 判斷是一件做完才做下一件：第二件送出時，第一件已經落地。
        editTodo("寄給王小明報價")
        sendTodos()

        awaitCalls(2)
        assertEquals(listOf("山霧" to "杉霧"), terms())
    }

    @Test
    fun 自己記住同樣寫法後按快訊復原_詞還在() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitText("記住「山嵐」")
        val undo = requireNotNull(presenter.ui.value.notice?.undo)
        repository.rememberTerm("山霧", "山嵐")

        presenter.undo(undo.clientMutationId)
        settle()

        assertEquals(listOf("山霧" to "山嵐"), terms())
    }

    @Test
    fun 一次記兩個詞_一行提示_復原兩個一起收回() {
        cloud.judged = { listOf("王曉明" to "王小明", "志鴻" to "志宏") }
        editTodo("寄給王小明和志宏報價")
        // 原詞要在改之前的文字或逐字稿裡由雲端確認；手機照雲端給的記。
        sendTodos()

        awaitText("記住「王小明」「志宏」")
        compose.onNodeWithText(noOrphan("復原")).performClick()
        awaitTerms()
        assertEquals("寄給王小明和志宏報價", vault.todo(todoId)?.text)
    }

    @Test
    fun 別處先改過_這次沒改成_不學() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        val result = runBlocking { repository.renameBrand(brandId, "山嵐設計", revision() + 7, "cm_stale") }
        settle()
        Thread.sleep(200)

        assertTrue(result is BrandRenameResult.Conflict)
        assertEquals(0, cloud.judgeCalls.size)
        assertEquals(emptyList<Pair<String, String>>(), terms())
    }

    @Test
    fun 判斷還沒回來就改回去_回來也不記() {
        val gate = CompletableDeferred<Unit>()
        cloud.judgeGate = gate
        cloud.judged = { request -> if (request.after == "山嵐設計") listOf("山霧" to "山嵐") else emptyList() }
        rename("山嵐設計")
        awaitCalls(1)
        rename("山霧設計")
        gate.complete(Unit)
        editTodo("寄給王小明報價")
        sendTodos()

        awaitCalls(2)
        assertTrue("改回去不送判斷", cloud.judgeCalls.none { it.after == "山霧設計" })
        assertEquals(emptyList<Pair<String, String>>(), terms())
    }

    @Test
    fun 判斷中把品牌改回原名_不反向記詞() {
        val gate = CompletableDeferred<Unit>()
        cloud.judgeGate = gate
        cloud.judged = { if (it.after == "杉霧設計") listOf("山霧" to "杉霧") else if (it.after == "山霧設計") listOf("杉霧" to "山霧") else emptyList() }
        rename("杉霧設計")
        awaitCalls(1)
        rename("山霧設計")
        gate.complete(Unit)
        editTodo("寄給王小明報價")
        sendTodos()
        awaitCondition { cloud.judgeCalls.any { it.after == "寄給王小明報價" } }
        assertEquals(emptyList<Pair<String, String>>(), terms())
    }

    @Test
    fun 手動記住後改回原名_不建立反向詞() {
        cloud.judged = { listOf("山霧" to "杉霧") }
        rename("杉霧設計")
        awaitTerms("山霧" to "杉霧")
        repository.rememberTerm("山霧", "杉霧")
        repository = newRepository()
        cloud.judged = { if (it.after == "山霧設計") listOf("杉霧" to "山霧") else emptyList() }
        rename("山霧設計")
        editTodo("寄給王小明報價")
        sendTodos()
        awaitCondition { cloud.judgeCalls.any { it.after == "寄給王小明報價" } }
        assertEquals(listOf("山霧" to "杉霧"), terms())
    }

    @Test
    fun 快訊復原後改回原名_不建立反向詞() {
        cloud.judged = { listOf("山霧" to "杉霧") }
        rename("杉霧設計")
        awaitText("記住「杉霧」")
        presenter.undo(requireNotNull(presenter.ui.value.notice?.undo).clientMutationId)
        awaitTerms()
        cloud.judged = { if (it.after == "山霧設計") listOf("杉霧" to "山霧") else emptyList() }
        rename("山霧設計")
        editTodo("寄給王小明報價")
        sendTodos()
        awaitCondition { cloud.judgeCalls.any { it.after == "寄給王小明報價" } }
        assertEquals(emptyList<Pair<String, String>>(), terms())
    }

    @Test
    fun 連改兩次_第二次判斷中直接退回原名_詞表清空() {
        cloud.judged = { listOf("山霧" to "杉霧") }
        rename("杉霧設計")
        awaitTerms("山霧" to "杉霧")
        val gate = CompletableDeferred<Unit>()
        cloud.judgeGate = gate
        cloud.judged = { if (it.after == "杉物設計") listOf("杉霧" to "杉物") else emptyList() }
        rename("杉物設計")
        awaitCalls(2)
        rename("山霧設計")
        gate.complete(Unit)
        editTodo("寄給王小明報價")
        sendTodos()
        awaitCondition { cloud.judgeCalls.any { it.after == "寄給王小明報價" } }
        assertEquals(emptyList<Pair<String, String>>(), terms())
    }

    @Test
    fun 刪掉那份草稿_待辦改過的文字不留在手機() {
        editTodo("寄給王小明報價")
        sendTodos()
        awaitCalls(1)
        assertTrue("刪之前記著改過的寫法", vault.settings().values.any { "王小明報價" in it })

        assertTrue(repository.deleteDraft(draftId) != null)
        settle()

        assertTrue(
            "刪掉的那一場還有文字留在設定裡：${vault.settings()}",
            vault.settings().values.none { "王小明報價" in it },
        )
    }

    @Test
    fun 詞表滿了_照樣改得成_說明這次沒記() {
        repeat(1_000) { vault.rememberTerm("錯字$it", "正字$it") }
        cloud.judged = { listOf("山霧" to "山嵐") }

        rename("山嵐設計")

        awaitText("記住的詞已滿，這次沒記「山嵐」")
        assertEquals("山嵐設計", cloud.brands.getValue(brandId).displayName)
        assertEquals(1_000, vault.rememberedTerms().size)
    }

    @Test
    fun 判斷失敗_改動照舊_不記不提示不重試() {
        cloud.judged = { error("模型掛了") }
        editTodo("寄給王小明報價")
        sendTodos()
        awaitCalls(1)
        sendTodos()
        settle()

        assertEquals(1, cloud.judgeCalls.size)
        assertEquals(emptyList<Pair<String, String>>(), terms())
        assertTrue(
            "不跳錯誤（${presenter.ui.value.notice?.message}）",
            presenter.ui.value.notice?.message.orEmpty().let { "記住" !in it && "失敗" !in it },
        )
        assertEquals("寄給王小明報價", vault.todo(todoId)?.text)
    }

    @Test
    fun 對話裡請Missy改名_不學() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        runBlocking { repository.renameBrand(brandId, "山嵐設計", revision(), "cm_chat_rename", learnTerms = false) }
        settle()
        Thread.sleep(200)

        assertEquals(0, cloud.judgeCalls.size)
        assertEquals(emptyList<Pair<String, String>>(), terms())
    }

    @Test
    fun 那一行提示在100與130字級都看得到復原() {
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitText("記住「山嵐」")
        for (scale in listOf(1f, 1.3f)) {
            fontScale.floatValue = scale
            settle()
            compose.onNodeWithText(noOrphan("復原")).assertIsDisplayed()
            capture("01-learned-${(scale * 100).toInt()}.png")
        }
    }

    // ---------------------------------------------------------------- 途中換掉、被關、讀不出來

    @Test
    fun 判斷途中換帳號_不寫進新帳號_不在新帳號跳提示() {
        val gate = CompletableDeferred<Unit>()
        cloud.judgeGate = gate
        cloud.judged = { listOf("山霧" to "山嵐") }
        rename("山嵐設計")
        awaitCalls(1)
        val other = Vault(testDatabase(), clock, { taipei })
        compose.runOnUiThread { presenter.bind(newRepository(other, "ws_other")) }
        settle()

        gate.complete(Unit)

        // 原帳號的判斷照樣落在原帳號。
        awaitTerms("山霧" to "山嵐")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        settle()
        assertTrue("新帳號的詞表是空的", other.rememberedTerms().isEmpty())
        assertTrue("新帳號的畫面不跳提示", "記住" !in presenter.ui.value.notice?.message.orEmpty())
    }

    @Test
    fun 判斷途中App被關_重開後不記_不留半筆也不重送() {
        val gate = CompletableDeferred<Unit>()
        cloud.judgeGate = gate
        cloud.judged = { listOf("山霧" to "山嵐") }
        val process = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        repository = newRepository(appScope = process)
        rename("山嵐設計")
        awaitCalls(1)

        process.cancel()
        gate.complete(Unit)
        repository = newRepository()
        Thread.sleep(300)
        settle()

        assertEquals(emptyList<Pair<String, String>>(), terms())
        assertTrue("沒有半筆收回紀錄", vault.settings().keys.none { it.startsWith("term_learned:") })
        assertEquals("重開不重送", 1, cloud.judgeCalls.size)
    }

    @Test
    fun 一筆收回紀錄壞掉_改名照常_其他的詞照學照收回() {
        vault.setSetting("term_learned:壞掉的詞", "{不是 JSON")
        cloud.judged = { listOf("山霧" to "山嵐") }

        rename("山嵐設計")
        awaitTerms("山霧" to "山嵐")
        rename("山霧設計")

        awaitTerms()
    }

    // ---------------------------------------------------------------- 底座

    private fun capture(name: String) {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val out = File("build/reports/misheard-578").apply { mkdirs() }
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun seedContact(name: String): String {
        val result = vault.createContact(
            ContactDraft(name = name, brandIds = listOf(brandId), phone = "0900-000-000", origin = ContactOrigin.PHONE_REMEMBER),
        )
        return (result as ContactWriteResult.Saved).contact.id
    }

    private fun revision(): Long = cloud.brands.getValue(brandId).revision

    private fun rename(name: String) {
        val applied = revision()
        runBlocking { repository.renameBrand(brandId, name, applied, "cm_ren_$applied") }
        settle()
    }

    private fun editTodo(text: String) {
        assertTrue(presenter.editTodoText(todoId, text) != null)
        settle()
    }

    private fun sendTodos() {
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        settle()
    }

    private fun terms(): List<Pair<String, String>> = vault.rememberedTerms().map { it.original to it.replacement }

    private fun awaitTerms(vararg expected: Pair<String, String>) {
        awaitCondition("詞表應為 ${expected.toList()}") { terms() == expected.toList() }
    }

    /** 判斷在背景執行緒：等它送到，再讓結果落地。 */
    private fun awaitCalls(count: Int) {
        awaitCondition("應判斷 $count 次（實際 ${cloud.judgeCalls.size}）") { cloud.judgeCalls.size == count }
        Thread.sleep(200)
        settle()
    }

    private fun awaitText(text: String) {
        awaitCondition("畫面上應有「$text」（notice=${presenter.ui.value.notice?.message}）") {
            // 前一則帶「復原」的快訊收掉後才輪得到這一行。
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(text)
            }
        }

    private fun tagMatcher(tag: String): SemanticsMatcher =
        SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
    }

    private fun awaitCondition(message: String = "逾時", predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue(message, predicate())
    }

    private fun seedDeal(id: String, shortName: String, brand: String, brandName: String, order: Long) {
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(id)
            .setBrandId(brand)
            .setBrandDisplayName(brandName)
            .setShortName(shortName)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal, sortOrder = order)
        api.seedDeal(deal)
    }

    /** 同一個本機金庫再建一次＝App 重開。 */
    private fun newRepository(
        store: Vault = vault,
        workspace: String = "ws_test",
        appScope: CoroutineScope = scope,
    ): MissyRepository {
        val deals = DealCoordinator(store, api, clock, { taipei })
        val editor = DraftEditor(
            vault = store,
            api = api,
            clock = clock,
            schedule = {},
            assignmentInFlight = { deals.hasAssignmentInFlight(it) },
            assignmentWaitingRetry = { deals.hasAssignmentWaitingRetry(it) },
        )
        val dir = TestDatabaseDirs.newDir("term-learning-")
        return MissyRepository(
            vault = store,
            editor = editor,
            processor = ProcessingCoordinator(store, api, SegmentUploader(api) { emptyList() }, clock, { taipei.id }),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = auth(),
            recovery = RecordingRecovery(dir, store),
            scope = appScope,
            zone = { taipei },
            cloudApi = api,
            deals = deals,
            dealNoticesFlow = MutableSharedFlow(extraBufferCapacity = 8),
        )
    }

    private fun present(repo: MissyRepository) = T1Presenter(repo, auth(), context, scope)

    private fun auth() = AuthRepository(
        api = cloud,
        session = object : SessionAccess {
            private var current: SessionPair? = SessionPair("tok", "ws_test")
            override fun session() = current
            override fun deviceId() = "dev_test"
            override fun save(session: SessionPair) {
                current = session
            }

            override fun clear() {
                current = null
            }
        },
        googleToken = { _, _ -> "id-token" },
        clientId = "client-id",
    )

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow() = state.value
    }
}
