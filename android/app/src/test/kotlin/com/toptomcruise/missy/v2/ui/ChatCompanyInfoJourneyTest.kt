package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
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
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatOption
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CompanyInfoCitation
import com.toptomcruise.missy.v2.CompanyInfoDraft
import com.toptomcruise.missy.v2.CompanyInfoSource
import com.toptomcruise.missy.v2.CompanyInfoSourceKind
import com.toptomcruise.missy.v2.CompanyInfoState
import com.toptomcruise.missy.v2.data.CompanyInfoFakeCloud
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.time.ZoneId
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

/**
 * 票 #463：貼文字→出卡片→點列修改→復原防覆蓋→問產品問題拿帶出處答案→重開 App 還在。
 * 走真的 Vault、MissyRepository、T1Presenter 與 CloudApi JSON 線路。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatCompanyInfoJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val api = CompanyInfoFakeCloud()
    private val network = OnlineMonitor()
    private val dir = TestDatabaseDirs.newDir("chat-company-info-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: MutableState<T1Presenter>

    @Before
    fun setUp() {
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSessionStore(), { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault)
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun 貼上產品介紹直接出卡_點列修改後復原不會蓋掉_重開App還在() {
        var seenRequest: ChatTurnRequest? = null
        api.base.base.chatModel = { req ->
            seenRequest = req
            ChatTurnResponse.newBuilder()
                .addActions(
                    ChatAction.newBuilder()
                        .setAction("companyInfo.save")
                        .setCompanyInfoSave(
                            ChatCompanyInfoSave.newBuilder()
                                .addItems(draft("價格", "SL-240 崁燈單價 1,450 元。"))
                                .addItems(draft("交期", "常備款下單後 14 天出貨。")),
                        ),
                )
                .build()
        }
        show()
        openChat()

        say("SL-240 崁燈單價 1,450 元。常備款下單後 14 天出貨。")
        settle { count("已記成公司資料") > 0 && count("2 則") > 0 }

        assertTrue(seenRequest!!.acceptsCompanyInfo)
        assertEquals(2, activeCount())
        assertTrue(count("SL-240 崁燈單價 1,450 元。") > 0)

        // 點第一列打開修改面板並改價格。
        compose.onNodeWithTag("company-info-row:cinfo_1").performScrollTo().performClick()
        settle { exists("company-info-content-input") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("company-info-content-input")))
            .performScrollTo()
            .performTextReplacement("SL-240 崁燈單價 1,380 元。")
        compose.onNodeWithTag("company-info-save").performScrollTo().performClick()
        settle { count("1,380") > 0 }

        val edited = api.store.first { it.item.infoId == "cinfo_1" }.item
        assertTrue(edited.edited)
        assertEquals("SL-240 崁燈單價 1,380 元。", edited.content)

        // 已經改過再按整批復原：雲端回 409，資料保留不被蓋掉。
        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("沒有復原：這則資料後面已經改過。") > 0 }
        assertEquals(2, activeCount())

        // 模擬重開 App（重建 presenter 與 repository，沿用同一個 Vault）。
        reopen()
        openChat()
        assertTrue(count("SL-240 崁燈單價 1,380 元。") > 0)
        assertTrue(count("常備款下單後 14 天出貨。") > 0)
    }

    @Test
    fun 沒改過時按復原整批清除() {
        api.base.base.chatModel = {
            ChatTurnResponse.newBuilder()
                .addActions(
                    ChatAction.newBuilder()
                        .setAction("companyInfo.save")
                        .setCompanyInfoSave(ChatCompanyInfoSave.newBuilder().addItems(draft("保固", "驅動模組保固 3 年。"))),
                )
                .build()
        }
        show()
        openChat()

        say("驅動模組保固 3 年。")
        settle { count("已記成公司資料") > 0 }
        assertEquals(1, activeCount())

        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("已復原公司資料") > 0 }
        assertEquals(0, activeCount())
    }

    @Test
    fun 問產品問題顯示出處膠囊_點開看完整來源與日期() {
        api.base.base.chatModel = {
            ChatTurnResponse.newBuilder()
                .setReply("SL-240 崁燈單價 1,450 元。")
                .addCompanyCitations(
                    CompanyInfoCitation.newBuilder()
                        .setInfoId("cinfo_9")
                        .setCategory("價格")
                        .setContent("SL-240 崁燈單價 1,450 元，附電源驅動器。")
                        .setSource(
                            CompanyInfoSource.newBuilder()
                                .setKind(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_PASTE)
                                .setLabel("貼上的文字")
                                .setDate("2026-12-29"),
                        ),
                )
                .build()
        }
        show()
        openChat()

        say("SL-240 單價多少？")
        settle { exists("chat-company-citation:cinfo_9") }

        compose.onNodeWithTag("chat-company-citation:cinfo_9").performScrollTo().performClick()
        settle { exists("company-citation-content") }
        assertTrue(count("SL-240 崁燈單價 1,450 元，附電源驅動器。") > 0)
        assertTrue(count("來源：貼上的文字 2026年12月29日") > 0)
    }

    @Test
    fun 貼網址按選項記成公司資料_之後問產品問題出處是那個網址() {
        val url = "https://www.qinghe.example/products/outdoor-solar-lighting/garden-series/sl-240-garden-light?lang=zh-TW&from=catalog"
        // 雲端的 ref 是編碼過的完整網址（含中文路徑）；面板要顯示看得懂的那一個。
        val ref = "$url&name=%E5%9C%92%E8%97%9D%E7%87%88"
        // 雲端給的出處名稱上限 80 字，超過的以「…」結尾。
        val label = url.removePrefix("https://").take(79) + "…"
        val source = CompanyInfoSource.newBuilder()
            .setKind(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL)
            .setLabel(label)
            .setRef(ref)
            .setDate("2026-12-30")
            .setExcerpt("SL-240 禮盒單價 480 元")
            .build()
        val asked = mutableListOf<List<String>>()
        api.base.base.chatModel = { req ->
            asked += req.messagesList.map { it.text }
            when (req.messagesList.last().text) {
                url -> ChatTurnResponse.newBuilder()
                    .setReply("這個網址要怎麼用？")
                    .addOptions(ChatOption.newBuilder().setLabel("整理重點"))
                    .addOptions(ChatOption.newBuilder().setLabel("記成公司資料"))
                    .build()
                "記成公司資料" -> ChatTurnResponse.newBuilder()
                    .addActions(
                        ChatAction.newBuilder().setAction("companyInfo.save").setCompanyInfoSave(
                            ChatCompanyInfoSave.newBuilder().addItems(
                                CompanyInfoDraft.newBuilder().setCategory("價格").setContent("SL-240 禮盒單價 480 元").setSource(source),
                            ),
                        ),
                    )
                    .build()
                else -> ChatTurnResponse.newBuilder()
                    .setReply("SL-240 禮盒單價 480 元。")
                    .addCompanyCitations(
                        CompanyInfoCitation.newBuilder().setInfoId("cinfo_1").setCategory("價格")
                            .setContent("SL-240 禮盒單價 480 元").setSource(source),
                    )
                    .build()
            }
        }
        show()
        openChat()

        say(url)
        settle { count("記成公司資料") > 0 && compose.onAllNodes(hasTag("chat-retry:")).fetchSemanticsNodes().size == 2 }
        compose.onAllNodes(hasTag("chat-retry:"))[1].performScrollTo().performClick()
        settle { count("已記成公司資料") > 0 }

        // 雲端要讀哪個網址，靠的是前面那一則還帶得到。
        assertTrue(asked.last().contains(url))
        assertEquals(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL, api.store.single().item.source.kind)
        assertEquals(ref, api.store.single().item.source.ref)
        // 卡片抬頭只放網域；完整網址留在出處面板。
        assertEquals(1, exactly("www.qinghe.example"))
        assertEquals(0, exactly(label))

        say("SL-240 單價多少？")
        settle { exists("chat-company-citation:cinfo_1") }
        compose.onNodeWithTag("chat-company-citation:cinfo_1").performScrollTo().performClick()
        settle { exists("company-citation-content") }
        assertTrue(count("來源：${url.removePrefix("https://")}&name=園藝燈 2026年12月30日") > 0)
    }

    @Test
    fun 網頁讀不到時照雲端的說法顯示_對話繼續能用() {
        api.base.base.chatModel = { req ->
            ChatTurnResponse.newBuilder()
                .setReply(
                    if ("member" in req.messagesList.last().text) "這個網頁要登入才看得到，我讀不到。可以把內容直接貼給我。"
                    else "好。",
                )
                .build()
        }
        show()
        openChat()

        say("www.qinghe.example/member 記成公司資料")
        settle { count("這個網頁要登入才看得到，我讀不到。可以把內容直接貼給我。") > 0 }
        say("知道了")
        settle { count("好。") > 0 }
        assertEquals(0, activeCount())
    }

    private fun draft(category: String, content: String): CompanyInfoDraft =
        CompanyInfoDraft.newBuilder()
            .setCategory(category)
            .setContent(content)
            .setSource(
                CompanyInfoSource.newBuilder()
                    .setKind(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_PASTE)
                    .setLabel("貼上的文字")
                    .setDate("2026-12-29")
                    .setExcerpt(content),
            )
            .build()

    private fun activeCount() = api.store.count { it.item.state == CompanyInfoState.COMPANY_INFO_STATE_ACTIVE }

    private fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            MissyTheme { androidx.compose.runtime.key(presenter.value) { T1App(presenter.value) } }
        }
        compose.waitForIdle()
    }

    private fun reopen() {
        compose.runOnUiThread {
            repository = buildRepository(vault)
            presenter.value = newPresenter()
        }
        compose.waitForIdle()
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

    private fun settle(predicate: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate()
        }
        compose.waitForIdle()
    }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun hasTag(prefix: String) = SemanticsMatcher("testTag 開頭 $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun exactly(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("就是 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "") == text }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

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
        zone = { ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { Long.MAX_VALUE / 4 },
        cloudApi = api,
        deals = DealCoordinator(vault = target, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope, clock = clock)
    }

    private class OnlineMonitor : NetworkMonitor {
        private val flow = MutableStateFlow(true)
        override val online: Flow<Boolean> = flow
        override fun isOnlineNow(): Boolean = flow.value
    }

    private class FakeSessionStore : SessionAccess {
        private var current: SessionPair? = SessionPair("tok_test", WORKSPACE)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) { current = session }
        override fun clear() { current = null }
    }

    @Test
    fun keptCanStillEdit() {
        seedReviewCard()
        settle { exists("company-info-row:cinfo_1") }
        compose.onNodeWithTag("company-info-row:cinfo_1").performScrollTo().performClick()
        settle { exists("company-info-content-input") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("company-info-content-input")))
            .performScrollTo().performTextReplacement("A1 新規格")
        compose.onNodeWithTag("company-info-save").performScrollTo().performClick()
        settle { count("A1 新規格") > 0 }
        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("沒有復原：這則資料後面已經改過。") > 0 }
        assertEquals(1, activeCount())
        compose.onNodeWithTag("company-info-row:cinfo_1").performScrollTo().performClick()
        settle { exists("company-info-content-input") }
    }

    @Test
    fun editorLongPaste() {
        seedReviewCard()
        settle { exists("company-info-row:cinfo_1") }
        compose.onNodeWithTag("company-info-row:cinfo_1").performScrollTo().performClick()
        settle { exists("company-info-content-input") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("company-info-content-input")))
            .performScrollTo().performTextReplacement("甲".repeat(600) + "乙")
        compose.onNodeWithTag("company-info-save").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("A1 規格", api.store.single().item.content)
    }

    private fun seedReviewCard() {
        api.base.base.chatModel = {
            ChatTurnResponse.newBuilder().addActions(
                ChatAction.newBuilder().setAction("companyInfo.save")
                    .setCompanyInfoSave(ChatCompanyInfoSave.newBuilder()
                        .addItems(draft("規格", "A1 規格"))),
            ).build()
        }
        show()
        openChat()
        say("A1 規格")
    }

    private companion object {
        const val WORKSPACE = "ws_ci_journey"
    }
}
