package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.data.state.DealFactSourceUi
import com.toptomcruise.missy.v2.data.state.DealFactState
import com.toptomcruise.missy.v2.data.state.DealFactUi
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.localSourceRef
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 票 #539 Android 行為測試：
 * - 完整原話超過 60 字不截斷
 * - 逐字稿還在：點時間打開來源面板，按「看逐字稿」跳到該場逐字稿
 * - 逐字稿已清掉：完整原話還在、不給跳、顯示「逐字稿已清除」
 * - 多筆出處展開看得到全部，並可用「復原」退回新會議的更新
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
class CareItems539Test {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val longQuoteAlive =
        "我們希望北區五間直營門市可以在明年三月底以前同一個月份一起完成 POS 系統切換與教育訓練，不然總部對帳會很麻煩而且店長也會抱怨。"
    private val longQuoteCleared =
        "上一次電話討論的時候財務主管有特別提醒，如果每一間門市要分開開立統一發票，系統一定要支援自動帶出對應的統一編號與抬頭。"

    @Test
    fun 逐字稿還在_展開看完整原話並可點時間開來源面板跳逐字稿() {
        var openedRecording: String? = null
        val ref = localSourceRef {
            deviceId = "dev_a"
            recordingId = "rec_alive_1"
            startMs = 125_000
            endMs = 140_000
            localDigest = "dig_1"
            excerpt = longQuoteAlive
        }
        val fact = DealFactView(
            factId = "bfact_1",
            text = "五店三月同月上線",
            state = DealFactStateUi.CUSTOMER_HOPE,
            source = DealFactSourceView(
                quote = longQuoteAlive,
                chip = "會議 02:05",
                sourceRef = ref,
                timecode = "02:05",
                transcriptAvailable = true,
            ),
            sources = listOf(
                DealFactSourceView(
                    quote = longQuoteAlive,
                    chip = "會議 02:05",
                    sourceRef = ref,
                    timecode = "02:05",
                    transcriptAvailable = true,
                ),
            ),
        )
        val actions = object : T1Actions {
            override fun source(ref: SourceTargetView): SourceView = SourceView(
                availability = SourceAvailability.SOURCE_AVAILABILITY_AUDIO_EXPIRED,
                timecode = "02:05",
                text = ref.excerpt,
                excerpt = ref.excerpt,
                title = "晴禾五店會議",
                dateLabel = "12月28日（一）",
                audioUntilLabel = null,
                transcriptUntilLabel = "1月27日",
                recordingId = ref.recordingId,
            )

            override fun openTranscript(recordingId: String) {
                openedRecording = recordingId
            }
        }
        compose.setContent { MissyTheme { DealScreen(uiWith(listOf(fact)), actions) } }

        compose.onNodeWithTag("fact-toggle:bfact_1").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasCleanText("「$longQuoteAlive」")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasCleanText("會議 02:05")).performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("source-open-transcript").assertIsDisplayed().performClick()
        assertEquals("rec_alive_1", openedRecording)
    }

    @Test
    fun 逐字稿已清除_完整原話仍看得到但不給跳() {
        val clearedSource = DealFactSourceView(
            quote = longQuoteCleared,
            chip = "會議 03:10",
            sourceRef = null,
            timecode = "03:10",
            transcriptAvailable = false,
            transcriptCleared = true,
        )
        val fact = DealFactView(
            factId = "bfact_2",
            text = "發票依門市分開開立",
            state = DealFactStateUi.CUSTOMER_HOPE,
            source = clearedSource,
            sources = listOf(clearedSource),
        )
        compose.setContent { MissyTheme { DealScreen(uiWith(listOf(fact)), object : T1Actions {}) } }

        compose.onNodeWithTag("fact-toggle:bfact_2").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasCleanText("「$longQuoteCleared」")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasCleanText("逐字稿已清除")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasCleanText("會議 03:10") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun 多筆出處展開顯示全部並可按復原() {
        var undoneDraft: String? = null
        var undoneFact: String? = null
        val srcNew = DealFactSourceView(
            quote = longQuoteAlive,
            chip = "12月28日 02:05",
            transcriptAvailable = false,
            transcriptCleared = true,
        )
        val srcOld = DealFactSourceView(
            quote = longQuoteCleared,
            chip = "12月20日 03:10",
            transcriptAvailable = false,
            transcriptCleared = true,
        )
        val fact = DealFactView(
            factId = "bfact_3",
            text = "改為三店先上線",
            state = DealFactStateUi.CUSTOMER_HOPE,
            source = srcNew,
            sources = listOf(srcNew, srcOld),
        )
        val mergeAction = DraftAutoAction.newBuilder()
            .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CARE_ITEM)
            .setDraftId("draft_merge_2")
            .setItemId("bfact_3")
            .setDealId("deal_539")
            .setQuote(longQuoteAlive)
            .setOccurredAt(Timestamp.newBuilder().setSeconds(1_766_900_000L))
            .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
            .setText("改為三店先上線")
            .build()
        val actions = object : T1Actions {
            override fun undoDraftCareItem(draftId: String, factId: String) {
                undoneDraft = draftId
                undoneFact = factId
            }
        }
        compose.setContent { MissyTheme { DealScreen(uiWith(listOf(fact), listOf(mergeAction)), actions) } }

        compose.onNode(hasCleanText("2 處出處")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("fact-toggle:bfact_3").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasCleanText("「$longQuoteAlive」")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasCleanText("「$longQuoteCleared」")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("fact-undo:bfact_3").performScrollTo().performClick()
        assertEquals("draft_merge_2", undoneDraft)
        assertEquals("bfact_3", undoneFact)
    }

    private fun hasCleanText(expected: String): SemanticsMatcher =
        SemanticsMatcher("text == $expected (ignoring U+2060/U+00A0)") { node ->
            node.config.getOrNull(SemanticsProperties.Text)
                ?.any { it.text.replace("\u2060", "").replace("\u00A0", " ") == expected } == true
        }

    @Test
    fun dealFactView映射完整保留多筆出處與逐字稿可用性() {
        val ui = DealFactUi(
            factId = "bfact_m",
            text = "五店同月上線",
            state = DealFactState.CUSTOMER_HOPE,
            source = DealFactSourceUi("draft_2", longQuoteAlive, 125_000, 1_766_900_000_000L, recordingId = "rec_2", transcriptAvailable = true, endMs = 140_000),
            sources = listOf(
                DealFactSourceUi("draft_2", longQuoteAlive, 125_000, 1_766_900_000_000L, recordingId = "rec_2", transcriptAvailable = true, endMs = 140_000),
                DealFactSourceUi("draft_1", longQuoteCleared, 190_000, 1_766_200_000_000L, recordingId = "rec_1", transcriptAvailable = false),
            ),
        )
        val view = dealFactView(ui, ZoneId.of("Asia/Taipei"))
        assertEquals(2, view.sources.size)
        assertTrue(view.sources[0].transcriptAvailable)
        assertEquals("rec_2", view.sources[0].sourceRef?.recordingId)
        assertEquals(140_000L, view.sources[0].sourceRef?.endMs)
        assertFalse(view.sources[1].transcriptAvailable)
        assertTrue(view.sources[1].transcriptCleared)
    }

    private fun uiWith(facts: List<DealFactView>, autoActions: List<DraftAutoAction> = emptyList()): T1Ui = T1Ui(
        screen = T1Screen.Deal,
        home = HomeView(),
        brandPage = BrandPageView(
            brandId = "brand_qinghe",
            brandDisplayName = "晴禾選品",
            data = DealDataState.READY,
            deals = emptyList(),
        ),
        dealPage = DealSummaryView(
            dealId = "deal_539",
            shortName = "五店 POS 導入",
            data = DealDataState.READY,
            stage = DealPhase.PROPOSAL,
            stageHistory = emptyList(),
            facts = facts,
            todos = emptyList(),
            autoActions = autoActions,
        ),
    )
}
