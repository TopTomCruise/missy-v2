package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.DealPaymentTerms
import com.toptomcruise.missy.v2.DealPaymentTermsOption
import com.toptomcruise.missy.v2.DealProgressCandidateState
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DraftProgressRow
import com.toptomcruise.missy.v2.data.domain.StageSuggestion
import com.toptomcruise.missy.v2.data.domain.meddicCells
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/**
 * 票 #413：360dp、100% 與 130% 字級的推進清單，輸出對照截圖到 build/reports/deal-progress/（不進版控）。
 * 沒有任何資料的商機：小蛇卡、階段進度條、成交日與推進要放得下一個 800dp 高的畫面。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h1400dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealProgressScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val page = mutableStateOf("empty")

    private fun entry(id: String, done: Boolean = false, note: String = "", value: DealTermValue.Builder? = null) =
        DealProgressEntry.newBuilder()
            .setItemId(id)
            .setDone(done)
            .setNote(note)
            .setRevision(1)
            .setRecordedAt(com.google.protobuf.Timestamp.newBuilder().setSeconds(1_796_868_000L))
            .apply { value?.let(::setValue) }
            .build()

    private val filled = listOf(
        entry("negotiation_outcome", done = true, note = "折扣談定九折"),
        entry("cooperation_and_launch_timeline", value = DealTermValue.newBuilder().setText("一月簽約，三月第一批上線")),
        entry(
            "payment_terms",
            value = DealTermValue.newBuilder().setPaymentTerms(
                DealPaymentTerms.newBuilder()
                    .setOption(DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS)
                    .setDays(30),
            ),
        ),
    ).associateBy { it.itemId }

    private fun deal(stage: DealPhase, progress: DealProgressUi) = DealSummaryView(
        dealId = "deal_wudian",
        shortName = "五店擴點",
        facts = emptyList(),
        todos = emptyList(),
        stage = stage,
        expectedClose = ExpectedClose.getDefaultInstance(),
        progress = progress,
    )

    private val empty = deal(DealPhase.PROSPECT, DealProgressUi(today = LocalDate.of(2026, 12, 14)))
    private val negotiating = deal(
        DealPhase.NEGOTIATION,
        DealProgressUi(
            revision = 3,
            entries = filled,
            done = filled.keys,
            suggestion = StageSuggestion(DealPhase.WON, filled.keys.toList()),
            today = LocalDate.of(2026, 12, 14),
        ),
    )

    @Test
    fun 三六零寬_百分百與一三零字級() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    // 換畫面或字級就重新排，展開狀態不帶過去。
                    key(page.value, scale.floatValue) {
                        val deal = if (page.value == "empty") empty else negotiating
                        Column(
                            Modifier.fillMaxSize().background(MissyColors.canvas).padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                        ) {
                            DealMeddicSection(meddicCells(emptyList())) {}
                            BrandStageLadder(deal.stage) {}
                            ExpectedCloseRow(deal, online = true, busy = false, actions = object : T1Actions {})
                            Column(Modifier.testTag("shot-progress")) {
                                DealProgressSection(deal, online = true, busy = false, actions = object : T1Actions {}, expanded = true) {}
                            }
                        }
                    }
                }
            }
        }
        val out = File("build/reports/deal-progress").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            for (name in listOf("empty", "suggestion", "all", "editor")) {
                page.value = name
                compose.waitForIdle()
                if (name == "empty") {
                    val bottom = compose.onNodeWithTag("shot-progress").fetchSemanticsNode().boundsInRoot.bottom
                    val limit = 800 * compose.activity.resources.displayMetrics.density
                    assertTrue("$percent%：沒有資料的商機超出一個畫面（$bottom > $limit）", bottom <= limit)
                }
                if (name == "all") {
                    compose.onNodeWithTag("progress-all").performClick()
                    compose.onNodeWithTag("progress-stage-WON").performClick()
                }
                if (name == "editor") compose.onNodeWithTag("progress-payment_terms").performClick()
                capture(out, "$name-$percent")
            }
        }
    }

    /** 會後草稿的建議卡：待按、兩個值並列、已記下、不採用。 */
    @Test
    fun 會後草稿建議_百分百與一三零字級() {
        val pending = DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING
        fun date(value: String) = DealTermValue.newBuilder().setDate(value).build()
        fun row(
            itemId: String,
            term: DealTermValue? = null,
            current: DealTermValue? = null,
            quote: String,
            state: DealProgressCandidateState = pending,
        ) = DraftProgressRow("deal_wudian", itemId, term, current, quote, state, 1)
        val rows = listOf(
            row("contract_signed_back", quote = "王經理簽好的合約今天寄回來了"),
            row("signing_date", date("2027-01-08"), date("2027-01-15"), "那就 1 月 8 號簽約"),
            row("launch_date", date("2027-03-01"), date("2027-03-01"), "上線日定在 3 月 1 日", DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_CONFIRMED),
            row("negotiation_outcome", quote = "價格就照第二版", state = DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_REJECTED),
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(scale.floatValue) {
                        Column(Modifier.fillMaxSize().background(MissyColors.canvas).padding(horizontal = 16.dp)) {
                            DraftProgressSection("draft_a", rows, enabled = true, online = true, actions = object : T1Actions {})
                        }
                    }
                }
            }
        }
        val out = File("build/reports/deal-progress").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            capture(out, "draft-${(fontScale * 100).toInt()}")
        }
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
