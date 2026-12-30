package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatRole
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CompanyInfoChoice
import com.toptomcruise.missy.v2.CompanyInfoCitation
import com.toptomcruise.missy.v2.CompanyInfoSource
import com.toptomcruise.missy.v2.CompanyInfoSourceKind
import com.toptomcruise.missy.v2.CompanyInfoState
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #526：公司資料頁的使用者路徑。停用、刪除、救回都要讓「問產品問題的回答」跟著變。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CompanyInfoLibraryJourneyTest : CompanyInfoUiHarness() {
    private val answers = mutableListOf<String>()

    @Test
    fun 設定進公司資料_清單看得到每則內容與來源() {
        api.seed(PRICE, source = pasted())
        api.seed("全系列保固 3 年。", category = "保固", source = file("2027型錄.pdf", "第 7 頁"))
        api.seed("不提供水電施工。", category = "其他", source = url("senchuan.example/support"), state = CompanyInfoState.COMPANY_INFO_STATE_DISABLED)
        show()
        openSettings()
        settle { count("2 則使用中、1 則已停用") > 0 }

        openLibrary()

        assert(count(PRICE) > 0)
        assert(count("你貼的") > 0)
        assert(count("2027型錄.pdf") > 0 && count("第 7 頁") > 0)
        assert(count("senchuan.example/support") > 0)
        assert(count("回答不會用到") > 0)
    }

    @Test
    fun 停用後回答不再用到_打開後又用得到() {
        seedPriceAndOpenDetail()

        click("company-info-enabled-switch")
        settle { count("回答不會用到，內容仍保留") > 0 }
        assertEquals(NONE, askPrice())

        click("company-info-enabled-switch")
        settle { count("關掉就先停用") > 0 }
        assertEquals(PRICE, askPrice())
    }

    @Test
    fun 刪除後回答不再用到_提示列復原後又用得到() {
        seedPriceAndOpenDetail()

        delete()
        settle { count("已刪除「價格」") > 0 }
        assertEquals(CompanyInfoState.COMPANY_INFO_STATE_DELETED, api.item("cinfo_1").state)

        clickText("復原")
        settle { exists("company-info-item:cinfo_1") }
        assertEquals(PRICE, askPrice())
    }

    @Test
    fun 刪除後問價格答不出_從最近刪除救回後又答得出() {
        seedPriceAndOpenDetail()
        delete()
        settle { exists("company-info-deleted-entry") }
        assertEquals(NONE, askPrice())

        click("company-info-deleted-entry")
        settle { exists("company-info-restore:cinfo_1") }
        click("company-info-restore:cinfo_1")
        settle { count("沒有最近刪除的資料") > 0 }

        assertEquals(PRICE, askPrice())
    }

    @Test
    fun 刪除面板改用停用_內容留在清單且回答不用() {
        seedPriceAndOpenDetail()
        click("company-info-delete")
        settle { exists("company-info-delete-instead-disable") }
        click("company-info-delete-instead-disable")
        settle { count("已改成停用，回答不會用到") > 0 }
        assertEquals(PRICE, api.item("cinfo_1").content)
        assertEquals(NONE, askPrice())
    }

    @Test
    fun 刪除的回覆掉了再按一次_只生效一次() {
        seedPriceAndOpenDetail()
        api.loseNextWriteReply = true
        delete()
        settle { count("沒有改成，請稍後再試。") > 0 }

        delete()
        settle { count("已刪除「價格」") > 0 }
        assertEquals(2, api.stateRequests.size)
        assertEquals(api.stateRequests[0].clientMutationId, api.stateRequests[1].clientMutationId)
        assertEquals(2L, api.item("cinfo_1").revision)
    }

    @Test
    fun 清單回覆晚到_不會把剛刪掉的蓋回來() {
        seedPriceAndOpenDetail()
        val slow = CompletableDeferred<Unit>()
        api.holdLibrary = slow
        compose.runOnUiThread { presenter.value.companyPage.refresh() }
        compose.waitForIdle()

        delete()
        settle { count("已刪除「價格」") > 0 }
        compose.runOnUiThread { slow.complete(Unit) }
        settle { exists("company-info-deleted-entry") }

        assert(!exists("company-info-item:cinfo_1"))
    }

    @Test
    fun 修改儲存後_清單與回答用新內容() {
        seedPriceAndOpenDetail()
        edit("SL-240 崁燈單價 1,380 元。")
        click("company-info-save")
        settle { count("已儲存修改") > 0 && exists("company-info-detail") }
        assert(count("你改過這則") > 0)
        assertEquals("SL-240 崁燈單價 1,380 元。", askPrice())
    }

    @Test
    fun 沒有網路只能看_修改沒存到字還留著_重開App連上網再存一次() {
        api.seed(PRICE, source = pasted())
        show()
        openSettings()
        openLibrary()
        network.set(false)
        settle { count("先顯示手機存好的內容") > 0 }
        click("company-info-item:cinfo_1")
        settle { exists("company-info-detail") }
        compose.onNodeWithTag("company-info-delete").assertIsNotEnabled()
        compose.onNodeWithTag("company-info-edit-open").assertIsNotEnabled()

        // 連著網打開修改，打到一半斷網。
        network.set(true)
        settle { count("目前沒有網路") == 0 }
        edit("SL-240 崁燈單價 1,500 元。")
        network.set(false)
        compose.waitForIdle()
        click("company-info-save")
        settle { count("還沒存到") > 0 && count("再存一次") > 0 }
        assertEquals(PRICE, api.item("cinfo_1").content)

        network.set(true)
        reopen()
        openSettings()
        openLibrary()
        click("company-info-item:cinfo_1")
        settle { count("有一段修改還沒存到") > 0 }
        click("company-info-edit-open")
        settle { count("SL-240 崁燈單價 1,500 元。") > 0 }
        click("company-info-save")
        settle { count("已儲存修改") > 0 }
        assertEquals("SL-240 崁燈單價 1,500 元。", api.item("cinfo_1").content)
    }

    @Test
    fun 別處改過時不蓋掉_打的字留著_看過最新內容再存() {
        seedPriceAndOpenDetail()
        edit("SL-240 崁燈單價 1,500 元。")
        api.changeElsewhere("cinfo_1", "SL-240 崁燈單價 1,600 元。")
        click("company-info-save")
        settle { count("剛在別處改過") > 0 }
        assertEquals("SL-240 崁燈單價 1,600 元。", api.item("cinfo_1").content)
        assert(count("目前的內容：SL-240 崁燈單價 1,600 元。") > 0)
        assert(count("SL-240 崁燈單價 1,500 元。") > 0)

        click("company-info-save")
        settle { count("已儲存修改") > 0 }
        assertEquals("SL-240 崁燈單價 1,500 元。", api.item("cinfo_1").content)
    }

    @Test
    fun 有沒存的修改按返回先問_放棄才離開() {
        seedPriceAndOpenDetail()
        edit("改一半")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settle { count("放棄這次修改？") > 0 }
        click("company-info-keep-editing")
        settle { count("放棄這次修改？") == 0 }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settle { exists("company-info-discard") }
        click("company-info-discard")
        settle { exists("company-info-detail") }
        assert(count("有一段修改還沒存到") == 0)
    }

    @Test
    fun 待確認的數字全部點選完才算確認_回答才用得到() {
        api.seed(
            "SL-240 崁燈最小訂量 30 盞，交期約 21 天。",
            source = url("senchuan.example/custom"),
            state = CompanyInfoState.COMPANY_INFO_STATE_REVIEW,
            choices = listOf(choice("最小訂量", "30 盞", "50 盞"), choice("交期", "21 天", "24 天")),
        )
        show()
        openSettings()
        openLibrary()
        assert(count("回答暫不用到") > 0)
        click("company-info-item:cinfo_1")
        settle { exists("company-info-detail") }

        click("company-info-pick:0:50 盞")
        settle { count("再選「交期」就完成確認。") > 0 }
        assertEquals(NONE, askPrice())

        click("company-info-pick:1:21 天")
        settle { count("已確認，回答現在會用到") > 0 }
        assertEquals("SL-240 崁燈最小訂量 50 盞，交期約 21 天。", askPrice())
    }

    @Test
    fun 待確認目前值只有一處才給按_更長的數字和代碼不算() {
        api.seed(
            "量產 121 天，功率 21.5 瓦，型號 LED-21，接點 210 組，樣品 21 天。",
            source = pasted(),
            state = CompanyInfoState.COMPANY_INFO_STATE_REVIEW,
            choices = listOf(choice("樣品", "21", "24")),
        )
        openUncertain()

        click("company-info-pick:0:24")
        settle { count("已確認，回答現在會用到") > 0 }

        assertEquals("量產 121 天，功率 21.5 瓦，型號 LED-21，接點 210 組，樣品 24 天。", api.item("cinfo_1").content)
    }

    @Test
    fun 待確認目前值有兩處就不給按_改用修改核對後確認() {
        api.seed(
            "交期：標準款 21 天／客製款 21 天，樣品 1 天。",
            source = pasted(),
            state = CompanyInfoState.COMPANY_INFO_STATE_REVIEW,
            choices = listOf(choice("樣品", "1 天", "2 天"), choice("交期", "21 天", "24 天")),
        )
        openUncertain()

        assert(!exists("company-info-pick:0:2 天") && !exists("company-info-pick:1:24 天"))
        assert(count("請按下面的「修改」，核對後儲存。") > 0)
        click("company-info-edit-open")
        settle { exists("company-info-content-input") }
        click("company-info-save")
        settle { count("已儲存修改") > 0 }

        assertEquals("交期：標準款 21 天／客製款 21 天，樣品 1 天。", api.item("cinfo_1").content)
        assertEquals(CompanyInfoState.COMPANY_INFO_STATE_ACTIVE, api.item("cinfo_1").state)
    }

    @Test
    fun 待確認目前值已經不在內容裡就不給按() {
        api.seed(
            "交期約 30 天。",
            source = pasted(),
            state = CompanyInfoState.COMPANY_INFO_STATE_REVIEW,
            choices = listOf(choice("交期", "21 天", "24 天")),
        )
        openUncertain()

        assert(!exists("company-info-pick:0:24 天"))
        assert(count("請按下面的「修改」，核對後儲存。") > 0)
        assertEquals("交期約 30 天。", api.item("cinfo_1").content)
    }

    @Test
    fun 放棄修改後再開_看到的是目前內容() {
        seedPriceAndOpenDetail()
        edit("不該保留的價格")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settle { exists("company-info-discard") }
        click("company-info-discard")
        settle { exists("company-info-detail") }
        click("company-info-edit-open")
        settle { exists("company-info-content-input") }

        assertEquals(0, count("不該保留的價格"))
    }

    @Test
    fun 去對話補充記好後收起_清單跟著更新_在對話復原也是() {
        chatSavesPrice()
        show()
        openSettings()
        openLibrary()
        click("company-info-supplement")
        settle { exists("chat-panel") }
        say(PRICE)
        settle { count("已記成公司資料") > 0 }
        compose.runOnUiThread { presenter.value.closeMissy() }
        settle { exists("company-info-library") && !exists("chat-panel") }
        assertEquals(1, activeCount())
        assertEquals(0, count("還沒有公司資料"))
        assert(count(PRICE) > 0)

        openChat()
        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("已復原公司資料") > 0 }
        compose.runOnUiThread { presenter.value.closeMissy() }
        settle { !exists("chat-panel") }
        assert(count("還沒有公司資料") > 0)
    }

    @Test
    fun 清單回覆晚到_不會把對話剛記的蓋掉() {
        chatSavesPrice()
        show()
        openSettings()
        openLibrary()
        val slow = CompletableDeferred<Unit>()
        api.holdLibrary = slow
        compose.runOnUiThread { presenter.value.companyPage.refresh() }
        compose.waitForIdle()

        openChat()
        say(PRICE)
        settle { count("已記成公司資料") > 0 }
        compose.runOnUiThread { presenter.value.closeMissy() }
        settle { !exists("chat-panel") }
        compose.runOnUiThread { slow.complete(Unit) }
        compose.waitForIdle()

        settle { exists("company-info-item:cinfo_1") }
        assertEquals(0, count("還沒有公司資料"))
    }

    @Test
    fun 搜尋找內容與來源_找不到可清除_篩選只看已停用() {
        api.seed(PRICE, source = pasted())
        api.seed("全系列保固 3 年。", category = "保固", source = file("2027型錄.pdf", "第 7 頁"))
        api.seed("舊版早鳥折扣。", source = pasted(), state = CompanyInfoState.COMPANY_INFO_STATE_DISABLED)
        show()
        openSettings()
        openLibrary()

        type("2027型錄")
        settle { !exists("company-info-item:cinfo_1") && exists("company-info-item:cinfo_2") }
        type("海外")
        settle { count("找不到「海外」") > 0 }
        clickText("清除搜尋")
        settle { exists("company-info-item:cinfo_1") }

        click("company-info-filter:DISABLED")
        settle { !exists("company-info-item:cinfo_1") && exists("company-info-item:cinfo_3") }
    }

    @Test
    fun 讀不到清單時不說還沒有_再讀一次就有() {
        api.seed(PRICE, source = pasted())
        api.libraryDown = true
        show()
        openSettings()
        click("settings-company-info")
        settle { count("沒讀到公司資料") > 0 }
        assert(count("還沒有公司資料") == 0)

        api.libraryDown = false
        click("company-info-retry")
        settle { exists("company-info-item:cinfo_1") }
    }

    @Test
    fun 空清單去對話補充_Missy先說怎麼給_返回回到公司資料() {
        show()
        openSettings()
        openLibrary()
        click("company-info-supplement")
        settle { exists("chat-panel") && count("想記公司資料，直接貼上文字") > 0 }
        compose.runOnUiThread { presenter.value.closeMissy() }
        settle { exists("company-info-library") }
    }

    @Test
    fun 舊對話帶著公司資料編號給雲端過濾() {
        val sent = mutableListOf<ChatTurnRequest>()
        api.seed(PRICE, source = pasted())
        api.base.base.chatModel = { request ->
            sent += request
            ChatTurnResponse.newBuilder()
                .setReply(PRICE)
                .addCompanyCitations(CompanyInfoCitation.newBuilder().setInfoId("cinfo_1").setCategory("價格").setContent(PRICE))
                .build()
        }
        show()
        openChat()
        say("SL-240 單價多少？")
        settle { exists("chat-company-citation:cinfo_1") }
        say("再說一次")
        settle { sent.size == 2 }

        assertEquals(listOf("cinfo_1"), sent[1].messagesList.single { it.role == ChatRole.CHAT_ROLE_MISSY }.companyInfoIdsList)
    }

    /** 按鈕上的字有防孤字的接合符，照畫面看得到的字找。 */
    private fun clickText(text: String) {
        compose.onNode(
            SemanticsMatcher("按鈕 $text") { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.replace("\u2060", "") == text }
            } and hasClickAction(),
        ).performClick()
        compose.waitForIdle()
    }

    private fun type(query: String) {
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("company-info-search"))).performTextReplacement(query)
        compose.waitForIdle()
    }

    private fun edit(content: String) {
        click("company-info-edit-open")
        settle { exists("company-info-content-input") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("company-info-content-input"))).performTextReplacement(content)
        compose.waitForIdle()
    }

    private fun openUncertain() {
        show()
        openSettings()
        openLibrary()
        click("company-info-item:cinfo_1")
        settle { exists("company-info-detail") }
    }

    private fun chatSavesPrice() {
        api.base.base.chatModel = {
            ChatTurnResponse.newBuilder()
                .addActions(
                    ChatAction.newBuilder().setAction("companyInfo.save")
                        .setCompanyInfoSave(ChatCompanyInfoSave.newBuilder().addItems(draft("價格", PRICE))),
                )
                .build()
        }
    }

    private fun choice(label: String, vararg options: String): CompanyInfoChoice =
        CompanyInfoChoice.newBuilder().setLabel(label).addAllOptions(options.toList()).build()

    private fun seedPriceAndOpenDetail() {
        api.seed(PRICE, source = pasted())
        show()
        openSettings()
        openLibrary()
        click("company-info-item:cinfo_1")
        settle { exists("company-info-detail") }
    }

    private fun delete() {
        click("company-info-delete")
        settle { exists("company-info-delete-confirm") }
        click("company-info-delete-confirm")
    }

    protected fun openSettings() {
        compose.runOnUiThread { presenter.value.openSettings() }
        settle { exists("settings-company-info") }
    }

    private fun openLibrary() {
        click("settings-company-info")
        settle { exists("company-info-library") && !exists("company-info-loading") }
    }

    private fun click(tag: String) {
        val node = compose.onNodeWithTag(tag)
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    /** 打開對話問價格，回傳 Missy 這次的回答。替身模型只照雲端「使用中」的公司資料回答。 */
    private fun askPrice(): String {
        api.base.base.chatModel = {
            val reply = api.usable().firstOrNull { "SL-240" in it.content }?.content ?: NONE
            answers += reply
            ChatTurnResponse.newBuilder().setReply(reply).build()
        }
        val before = answers.size
        openChat()
        say("SL-240 單價多少？")
        settle { answers.size > before }
        compose.runOnUiThread { presenter.value.closeMissy() }
        compose.waitForIdle()
        return answers.last()
    }

    private fun source(kind: CompanyInfoSourceKind, label: String, ref: String = ""): CompanyInfoSource =
        CompanyInfoSource.newBuilder().setKind(kind).setLabel(label).setRef(ref).setDate("2026-12-28").setExcerpt(PRICE).build()

    private fun pasted() = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_PASTE, "貼上的文字")
    private fun file(name: String, page: String) = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE, name, page)
    private fun url(address: String) = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL, "官網網址", address)

    private companion object {
        const val PRICE = "SL-240 崁燈單價 1,450 元。"
        const val NONE = "公司資料裡沒有 SL-240 的單價。"
    }
}
