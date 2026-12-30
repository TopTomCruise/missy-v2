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
class ChatCompanyInfoJourneyTest : CompanyInfoUiHarness() {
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

        // 點第一列看單則、改價格，再一路返回到對話（票 #526：修改在公司資料頁）。
        openFromCard("cinfo_1")
        typeAndSave("SL-240 崁燈單價 1,380 元。")
        settle { count("已儲存修改") > 0 }
        backToChat()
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
    fun keptCanStillEdit() {
        seedReviewCard()
        settle { exists("company-info-row:cinfo_1") }
        openFromCard("cinfo_1")
        typeAndSave("A1 新規格")
        settle { count("已儲存修改") > 0 }
        backToChat()
        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("沒有復原：這則資料後面已經改過。") > 0 }
        assertEquals(1, activeCount())
        openFromCard("cinfo_1")
        compose.onNodeWithTag("company-info-edit-open").performScrollTo().performClick()
        settle { exists("company-info-content-input") }
    }

    @Test
    fun editorLongPaste() {
        seedReviewCard()
        settle { exists("company-info-row:cinfo_1") }
        openFromCard("cinfo_1")
        typeAndSave("甲".repeat(600) + "乙")
        compose.waitForIdle()
        assertEquals("A1 規格", api.store.single().item.content)
    }

    @Test
    fun 整批復原後可以再存一次() {
        seedReviewCard()
        settle { exists("company-info-row:cinfo_1") }
        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("已復原公司資料") > 0 }
        assertEquals(0, activeCount())

        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("已記成公司資料") > 0 }
        assertEquals(1, activeCount())

        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("已復原公司資料") > 0 }
        assertEquals(0, activeCount())
    }

    private fun openFromCard(infoId: String) {
        compose.onNodeWithTag("company-info-row:$infoId").performScrollTo().performClick()
        settle { exists("company-info-detail") }
    }

    private fun typeAndSave(content: String) {
        compose.onNodeWithTag("company-info-edit-open").performScrollTo().performClick()
        settle { exists("company-info-content-input") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("company-info-content-input")))
            .performScrollTo().performTextReplacement(content)
        compose.onNodeWithTag("company-info-save").performClick()
        compose.waitForIdle()
    }

    /** 單則 → 清單 → 回到對話。 */
    private fun backToChat() {
        compose.runOnUiThread {
            presenter.value.goBack()
            presenter.value.goBack()
        }
        settle { exists("chat-panel") }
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
}
