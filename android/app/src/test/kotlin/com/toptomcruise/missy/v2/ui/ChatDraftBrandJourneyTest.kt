package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatBrandCreate
import com.toptomcruise.missy.v2.ChatCardKind
import com.toptomcruise.missy.v2.ChatCardRef
import com.toptomcruise.missy.v2.ChatDraftAsk
import com.toptomcruise.missy.v2.ChatDraftAssignBrand
import com.toptomcruise.missy.v2.ChatOption
import com.toptomcruise.missy.v2.ChatPoint
import com.toptomcruise.missy.v2.ChatSource
import com.toptomcruise.missy.v2.ChatSourceKind
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #577 第 4 點：還沒歸品牌的那一場，對話裡問一句就歸好並回答。走真的資料層；
 * 「他那句話是什麼意思」由每一條測試的雲端替身決定（模型判斷另有雲端測試與真模型評測）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatDraftBrandJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val api = DealFakeCloud()
    private val network = FakeNetwork()
    private val dir = TestDatabaseDirs.newDir("chat-draft-brand-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: MutableState<T1Presenter>
    private lateinit var brand: String

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSession(), { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault, WORKSPACE)
        brand = knownBrand("山霧美業")
        seedUnassignedMeeting()
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun 按是_歸好那一場_同一輪看到答案() {
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }
        assertEquals("還沒確認前不動那一場", 0, api.brandAssignCalls.size)
        assertEquals(0, count(ANSWER))

        api.fallback.chatModel = { assignPlan(brand) }
        press("是")

        settle { count(ANSWER) > 0 && count(ASSIGNED) > 0 }
        assertEquals(1, api.brandAssignCalls.single().baseRevision)
        assertEquals(brand, vault.draft(DRAFT)!!.brandId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, vault.draft(DRAFT)!!.brandAssignmentStatus)
        val first = api.fallback.chatCalls.first()
        assertTrue("新版要說自己做得到", first.acceptsDraftBrand)
        assertTrue(first.draftAsksList.isEmpty())
        val asked = api.fallback.chatCalls.last().draftAsksList.single()
        assertEquals(ChatDraftAsk.newBuilder().setDraftId(DRAFT).setBrandId(brand).setWaiting(true).build(), asked)
    }

    @Test
    fun 用說的回答_走同一條路() {
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }

        api.fallback.chatModel = { assignPlan(brand) }
        say("對啊就是他們")

        settle { count(ANSWER) > 0 && count(ASSIGNED) > 0 }
        assertEquals(1, api.brandAssignCalls.size)
        assertEquals(brand, vault.draft(DRAFT)!!.brandId)
        assertTrue(api.fallback.chatCalls.last().draftAsksList.single().waiting)
    }

    @Test
    fun 答否之後_品牌先列四家_看全部找得到最後一家_選了就歸() {
        val others = listOf("晴川茶行", "海線食品", "木日設計", "田森生技").map(::knownBrand)
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }

        val all = others + brand
        api.fallback.chatModel = { brandList(all) }
        press("否")
        settle { exists("chat-brand:${all[3]}") }
        assertTrue("第五家先收著", !exists("chat-brand:${all[4]}"))

        compose.onNode(button("看全部品牌（5 家）")).performScrollTo().performClick()
        settle { exists("chat-brand:${all[4]}") }

        api.fallback.chatModel = { assignPlan(all[4]) }
        // 品牌列整張就是那個選項。
        compose.onNodeWithTag("chat-brand:${all[4]}").performScrollTo().performClick()

        settle { count(ASSIGNED) > 0 }
        assertEquals(all[4], vault.draft(DRAFT)!!.brandId)
        val picked = api.fallback.chatCalls.last()
        assertEquals(ChatCardKind.CHAT_CARD_KIND_BRAND, picked.picked.kind)
        assertEquals(all[4], picked.picked.id)
    }

    @Test
    fun 說先不用_不歸_下一句告訴雲端別再提那一場() {
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }
        api.fallback.chatModel = { reply("好，那一場先不歸。").toBuilder().setSkippedDraftId(DRAFT).build() }
        say("先不用")
        settle { count("好，那一場先不歸。") > 0 }

        api.fallback.chatModel = { reply("沒查到。") }
        say("上次到底答應什麼")
        settle { count("沒查到。") > 0 }

        assertEquals(0, api.brandAssignCalls.size)
        assertTrue(api.fallback.chatCalls.last().draftAsksList.any { it.draftId == DRAFT && it.skipped })
    }

    @Test
    fun 換話題之後_那一題不再算在等回答() {
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }
        api.fallback.chatModel = { reply("沒有待辦。") }
        say("今天有什麼要做")
        settle { count("沒有待辦。") > 0 }
        api.fallback.chatModel = { reply("好。") }
        say("好")
        settle { count("好。") > 0 }

        assertTrue(api.fallback.chatCalls[1].draftAsksList.single().waiting)
        assertEquals(listOf(false), api.fallback.chatCalls[2].draftAsksList.map { it.waiting })
    }

    @Test
    fun 歸屬沒送成_不拿那份內容回答_再試一次只歸一次() {
        answerYes(before = { api.brandAssignFailures += ApiException("upstream_unavailable", 503, "暫時連不上") })

        settle { count("那一場還沒歸好：暫時連不上") > 0 && !ui().missy!!.chat.busy }
        assertEquals("沒歸好就不顯示答案", 0, count(ANSWER))
        assertEquals("brand_rec_blank", vault.draft(DRAFT)!!.brandId)

        compose.onNode(button("再試一次")).performScrollTo().performClick()

        settle { count(ANSWER) > 0 && count(ASSIGNED) > 0 }
        assertEquals(0, count("那一場還沒歸好"))
        assertEquals(1, api.brandAssignCalls.map { it.clientMutationId }.distinct().size)
        assertEquals(1, api.appliedBrandAssignments.size)
    }

    @Test
    fun 雲端收下但回應遺失_再試一次只歸一次() {
        answerYes(before = { api.dropNextBrandAssignmentResponse = true })
        settle { count("那一場還沒歸好") > 0 && !ui().missy!!.chat.busy }

        compose.onNode(button("再試一次")).performScrollTo().performClick()

        settle { count(ASSIGNED) > 0 }
        assertEquals(1, api.appliedBrandAssignments.size)
        assertEquals(2, api.serverDrafts.getValue(DRAFT).revision)
    }

    @Test
    fun 歸到一半被關掉_重開再送一次只歸一次() {
        val gate = CompletableDeferred<Unit>()
        answerYes(before = { api.brandAssignGate = gate })
        settle { api.brandAssignCalls.size == 1 }
        api.brandAssignGate = null

        rebuildPresenter()
        openChat()
        compose.onNode(button("再送一次")).performScrollTo().performClick()

        settle { count(ANSWER) > 0 && count(ASSIGNED) > 0 }
        assertEquals(1, api.appliedBrandAssignments.size)
        assertEquals(1, api.brandAssignCalls.map { it.clientMutationId }.distinct().size)
    }

    @Test
    fun 別處先改過那一場_不蓋掉_也不拿它回答() {
        answerYes(before = {
            val server = api.serverDrafts.getValue(DRAFT)
            api.serverDrafts[DRAFT] = server.toBuilder().setRevision(server.revision + 1).build()
        })

        settle { count("那一場剛在別處改過，這次沒有歸。") > 0 && !ui().missy!!.chat.busy }
        assertEquals(0, count(ANSWER))
        assertEquals("brand_rec_blank", api.serverDrafts.getValue(DRAFT).brandId)
    }

    @Test
    fun 復原_那一場回到沒歸_答案一起收掉() {
        answerYes()
        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }

        compose.onNode(button("復原")).performScrollTo().performClick()

        settle { count("復原了，那一場還沒歸品牌。") > 0 }
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, vault.draft(DRAFT)!!.brandAssignmentStatus)
        assertEquals("brand_rec_blank", vault.draft(DRAFT)!!.brandId)
        assertEquals("brand_rec_blank", api.serverDrafts.getValue(DRAFT).brandId)
        assertEquals(0, count(ANSWER))
        assertEquals(0, count(ASSIGNED))
        assertEquals(0, count(PROMISE))
    }

    @Test
    fun 對話裡歸品牌與復原_不拿去學詞() {
        // 票 #578 只學使用者自己改的字；請 Missy 歸品牌、再按復原都不算。
        api.fallback.judged = { listOf(it.before to it.after) }
        answerYes()
        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }
        press("復原")
        settle { count("復原了，那一場還沒歸品牌。") > 0 }
        // 判斷在背景執行緒送出：留時間給它，沒送才算數。
        Thread.sleep(500)
        compose.waitForIdle()

        assertTrue("不該送去判斷：${api.fallback.judgeCalls}", api.fallback.judgeCalls.isEmpty())
        assertTrue("詞表不該多東西：${vault.rememberedTerms()}", vault.rememberedTerms().isEmpty())
    }

    @Test
    fun 按是_告訴雲端指的是剛問的那一家() {
        answerYes()
        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }

        val sent = api.fallback.chatCalls.last()
        assertEquals(ChatCardKind.CHAT_CARD_KIND_BRAND, sent.picked.kind)
        assertEquals(brand, sent.picked.id)
    }

    @Test
    fun 復原_待辦和品牌頁不留下那一場的東西() {
        val seeded = api.serverDrafts.getValue(DRAFT).toBuilder()
            .addTodos(TodoCard.newBuilder().setWorkspaceId(WORKSPACE).setTodoId("td_sample").setDraftId(DRAFT).setText(TODO_TEXT))
            .build()
        vault.saveDraft(seeded)
        api.serverDrafts[DRAFT] = seeded
        val todos = vault.allTodos()
        assertTrue("這一場要有待辦才驗得到", todos.any { it.text == TODO_TEXT })
        val deals = repository.brandsWithDeals()
        answerYes()
        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }

        compose.onNode(button("復原")).performScrollTo().performClick()
        settle { count("復原了，那一場還沒歸品牌。") > 0 }

        assertEquals(todos, vault.allTodos())
        assertEquals(deals, repository.brandsWithDeals())
        assertEquals("", vault.draft(DRAFT)!!.dealId)
        compose.runOnUiThread { presenter.value.openBrand(brand) }
        settle { ui().screen == T1Screen.Brand }
        assertEquals(0, count(TODO_TEXT))
        assertEquals(0, count(PROMISE))
    }

    @Test
    fun 歸好後別處又改過_按復原不蓋掉() {
        answerYes()
        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }
        val server = api.serverDrafts.getValue(DRAFT)
        api.serverDrafts[DRAFT] = server.toBuilder().setRevision(server.revision + 1).build()

        compose.onNode(button("復原")).performScrollTo().performClick()

        settle { count("沒有復原：那一場後面又改過。") > 0 }
        assertEquals(brand, api.serverDrafts.getValue(DRAFT).brandId)
    }

    @Test
    fun 斷網按復原_說沒有復原_連上再按才收回() {
        answerYes()
        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }
        api.offline = true
        compose.onNode(button("復原")).performScrollTo().performClick()
        settle { count("沒有復原，請連上網路後再按一次。") > 0 }
        assertEquals(brand, vault.draft(DRAFT)!!.brandId)

        api.offline = false
        compose.onNode(button("復原")).performScrollTo().performClick()
        settle { count("復原了，那一場還沒歸品牌。") > 0 }
    }

    @Test
    fun 講的是還沒建過的客戶_先建品牌再歸() {
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }
        api.fallback.chatModel = {
            answer()
                .addActions(ChatAction.newBuilder().setAction("brand.create").setBrandCreate(ChatBrandCreate.newBuilder().setDisplayName("北原牧場")))
                .addActions(assignAction(ChatDraftAssignBrand.newBuilder().setBrandActionIndex(0)))
                .build()
        }

        say("不是，是北原牧場")

        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }
        val made = api.brands.values.single { it.displayName == "北原牧場" }.brandId
        assertEquals(made, vault.draft(DRAFT)!!.brandId)
    }

    @Test
    fun 新客戶沒建成_按歸屬那顆再試_先建好再歸() {
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }
        api.fallback.chatModel = {
            answer()
                .addActions(ChatAction.newBuilder().setAction("brand.create").setBrandCreate(ChatBrandCreate.newBuilder().setDisplayName("北原牧場")))
                .addActions(assignAction(ChatDraftAssignBrand.newBuilder().setBrandActionIndex(0)))
                .build()
        }
        api.brandCreateFailures += ApiException("upstream_unavailable", 503, "暫時連不上")
        say("不是，是北原牧場")
        settle { count("那一場還沒歸好：品牌還沒建好。") > 0 && !ui().missy!!.chat.busy }
        assertEquals(0, count(ANSWER))

        compose.onAllNodes(button("再試一次"))[1].performScrollTo().performClick()

        settle { count(ASSIGNED) > 0 && count(ANSWER) > 0 && !ui().missy!!.chat.busy }
        assertEquals(api.brands.values.single { it.displayName == "北原牧場" }.brandId, vault.draft(DRAFT)!!.brandId)
    }

    @Test
    fun 歸屬途中換帳號_不寫進新帳號() {
        val gate = CompletableDeferred<Unit>()
        answerYes(before = { api.brandAssignGate = gate })
        settle { api.brandAssignCalls.size == 1 }

        val otherVault = testVault(clock)
        val other = buildRepository(otherVault, "ws_other")
        compose.runOnUiThread { presenter.value.bind(other) }
        api.brandAssignGate = null
        gate.complete(Unit)
        compose.waitForIdle()

        assertEquals(emptyList<Any>(), other.chat.log.entries())
    }

    /** 回覆照契約向量（雲端測試驗它第一次回的就是這一份），比對手機實際送出的歷史。 */
    @Test
    fun 摘要只在畫面上_換話題和再下一輪送出的歷史都不帶() {
        val vector = org.json.JSONObject(java.io.File(System.getProperty("missy.contractVectors")!!, "chat-draft-ask.json").readText())
        val says = vector.getJSONArray("says")
        val first = vector.getJSONObject("first")
        val preview = first.getString("preview")
        val named = knownBrand(vector.getString("brand"))
        val asking = askPlan(named).toBuilder()
        api.fallback.chatModel = {
            asking.setReply(first.getString("reply")).setDraftAsk(asking.draftAsk.toBuilder().setPreview(preview)).build()
        }
        show()
        openChat()
        say(says.getString(0))
        settle { count(preview) == 1 }

        api.fallback.chatModel = { reply(vector.getJSONObject("second").getString("reply")) }
        say(says.getString(1))
        settle { count(vector.getJSONObject("second").getString("reply")) > 0 && !ui().missy!!.chat.busy }
        api.fallback.chatModel = { reply("好。") }
        say(says.getString(2))
        settle { count("好。") > 0 && !ui().missy!!.chat.busy }

        listOf("second" to api.fallback.chatCalls[1], "third" to api.fallback.chatCalls[2]).forEach { (turn, call) ->
            val wanted = vector.getJSONObject("sent").getJSONArray(turn)
            assertEquals(
                List(wanted.length()) { wanted.getJSONObject(it).run { getString("role") to getString("text") } },
                call.messagesList.map { it.role.name to it.text },
            )
            assertTrue("追問帶回去也不帶摘要", call.draftAsksList.all { it.preview.isEmpty() })
        }
        assertEquals("畫面上照樣看得到是哪一場", 1, count(preview))
    }

    @Test
    fun 沒有選項可按的那一問_畫面上一樣看得到是哪一場() {
        api.fallback.chatModel = { askPlan(brand).toBuilder().clearOptions().build() }
        show()
        openChat()

        say("上次會議答應了什麼")

        settle { count(PREVIEW) == 1 }
    }

    // ---------------------------------------------------------------- 截圖（360dp，100% 與 130%）

    @Test
    fun captureAt100() = capture(1f)

    @Test
    fun captureAt130() = capture(1.3f)

    private fun capture(fontScale: Float) {
        // 寬度 360dp、畫面拉長拍整串。
        org.robolectric.RuntimeEnvironment.setQualifiers("w360dp-h1100dp-xhdpi")
        org.robolectric.RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val percent = (fontScale * 100).toInt()
        val others = listOf("晴川茶行", "海線食品", "木日設計", "田森生技").map(::knownBrand)
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }
        shot("1-ask-$percent")

        api.fallback.chatModel = { brandList(others + brand) }
        press("否")
        settle { exists("chat-brand:${others[3]}") }
        shot("2-brands-$percent")

        compose.onNode(button("看全部品牌（5 家）")).performScrollTo().performClick()
        settle { exists("chat-brand:$brand") }
        api.fallback.chatModel = { assignPlan(brand) }
        api.brandAssignFailures += ApiException("upstream_unavailable", 503, "暫時連不上")
        compose.onNodeWithTag("chat-brand:$brand").performScrollTo().performClick()
        settle { count("那一場還沒歸好") > 0 && !ui().missy!!.chat.busy }
        shot("3-failed-$percent")

        compose.onNode(button("再試一次")).performScrollTo().performClick()
        settle { count(ASSIGNED) > 0 && !ui().missy!!.chat.busy }
        shot("4-assigned-$percent")

        compose.onNode(button("復原")).performScrollTo().performClick()
        settle { count("復原了，那一場還沒歸品牌。") > 0 && !ui().missy!!.chat.busy }
        shot("5-undone-$percent")
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = android.graphics.Canvas(bitmap)
            view.draw(canvas)
            org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
        }
        val out = java.io.File("build/reports/chat-draft-brand-577").apply { mkdirs() }
        java.io.File(out, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ---------------------------------------------------------------- 資料與畫面

    private fun seedUnassignedMeeting() {
        val meeting = dealLabelDraft(
            draftId = DRAFT,
            dealId = "",
            dealShortName = "",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            brandId = "brand_rec_blank",
            brandDisplayName = "未命名品牌",
        ).toBuilder()
            .setBrandAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
            .build()
        vault.saveDraft(meeting)
        api.serverDrafts[DRAFT] = meeting
        api.unlistedBrandIds += "brand_rec_blank"
        // 復原歸回備用品牌時，雲端回的名字是「未命名品牌」，不是那一場剛掛的那家。
        api.brands["brand_rec_blank"] = com.toptomcruise.missy.v2.brand {
            brandId = "brand_rec_blank"
            displayName = "未命名品牌"
        }
    }

    /** 問過「是這家嗎」、按下「是」。[before] 在按之前動手腳。 */
    private fun answerYes(before: () -> Unit = {}) {
        api.fallback.chatModel = { askPlan(brand) }
        show()
        openChat()
        say("上次會議答應了什麼")
        settle { count(QUESTION) > 0 }
        api.fallback.chatModel = { assignPlan(brand) }
        before()
        press("是")
    }

    private fun press(label: String) {
        compose.onNode(button(label)).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun reply(text: String) = ChatTurnResponse.newBuilder().setReply(text).build()

    private fun askPlan(guess: String): ChatTurnResponse = ChatTurnResponse.newBuilder()
        .setReply(QUESTION)
        .addOptions(
            ChatOption.newBuilder().setLabel("是")
                .setPicks(ChatCardRef.newBuilder().setKind(ChatCardKind.CHAT_CARD_KIND_BRAND).setId(guess)),
        )
        .addOptions(ChatOption.newBuilder().setLabel("否"))
        .setDraftAsk(ChatDraftAsk.newBuilder().setDraftId(DRAFT).setBrandId(guess).setPreview(PREVIEW))
        .build()

    private fun brandList(brands: List<String>): ChatTurnResponse = ChatTurnResponse.newBuilder()
        .setReply("那是哪一家的？")
        .addAllOptions(brands.map { ChatOption.newBuilder().setCard(ChatCardRef.newBuilder().setKind(ChatCardKind.CHAT_CARD_KIND_BRAND).setId(it)).build() })
        .addOptions(ChatOption.newBuilder().setLabel("先不用"))
        .setDraftAsk(ChatDraftAsk.newBuilder().setDraftId(DRAFT).setPreview(PREVIEW))
        .build()

    private fun answer(): ChatTurnResponse.Builder = ChatTurnResponse.newBuilder()
        .setReply(ANSWER)
        .addPoints(
            ChatPoint.newBuilder().setText(PROMISE).addSources(
                ChatSource.newBuilder().setKind(ChatSourceKind.CHAT_SOURCE_KIND_MEETING)
                    .setId(DRAFT).setDraftId(DRAFT).setRecordingId("rec_$DRAFT").setDate("2025-12-15"),
            ),
        )

    private fun assignPlan(brandId: String): ChatTurnResponse =
        answer().addActions(assignAction(ChatDraftAssignBrand.newBuilder().setBrandId(brandId))).build()

    private fun assignAction(move: ChatDraftAssignBrand.Builder) = ChatAction.newBuilder()
        .setAction("draft.assignBrand")
        .setDraftAssignBrand(move.setDraftId(DRAFT).setBaseRevision(1))

    private fun knownBrand(name: String): String = runBlocking {
        val brandId = api.createBrand("seed_$name", name).brandId
        repository.refreshBrandCatalog()
        brandId
    }

    private fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            MissyTheme { androidx.compose.runtime.key(presenter.value) { T1App(presenter.value) } }
        }
        compose.waitForIdle()
    }

    /** App 被關掉再開：同一份本機資料，換一個全新的畫面狀態。 */
    private fun rebuildPresenter() {
        val next = newPresenter()
        compose.runOnUiThread { presenter.value = next }
        compose.waitForIdle()
    }

    private fun ui() = presenter.value.ui.value

    private fun settle(predicate: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                compose.waitForIdle()
                predicate()
            }
        }
        compose.waitForIdle()
        assertTrue("沒等到：screen=${ui().screen} chat=${ui().missy?.chat} notice=${ui().notice?.message}", predicate())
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

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** 按得到的膠囊按鈕；排版用的不斷行字元不算。 */
    private fun button(label: String) = SemanticsMatcher("按鈕 $label") { node ->
        node.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Button &&
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }.replace("\u2060", "").replace("\u00A0", " ") == label
    }

    private fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun buildRepository(target: Vault, workspaceId: String) = MissyRepository(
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
        workspaceId = workspaceId,
        deviceId = { "dev_test" },
        auth = auth,
        recovery = RecordingRecovery(dir, target),
        scope = repositoryScope,
        zone = { java.time.ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { Long.MAX_VALUE / 4 },
        cloudApi = api,
        deals = DealCoordinator(vault = target, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope, clock = clock)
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
    }

    private companion object {
        const val WORKSPACE = "ws_test"
        const val DRAFT = "draft_blank"
        const val QUESTION = "有一場 12月15日的會議還沒歸品牌。可能是「山霧美業」嗎？"
        const val ANSWER = "查到山霧美業的紀錄。"
        const val PREVIEW = "對方要中秋禮盒兩百組"
        const val PROMISE = "答應下週寄樣品"
        const val TODO_TEXT = "寄紅茶樣品盒"
        const val ASSIGNED = "那一場歸到這一家了。"
    }
}
