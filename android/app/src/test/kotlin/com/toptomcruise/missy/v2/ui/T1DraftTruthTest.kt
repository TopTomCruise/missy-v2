package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * 模擬器補驗抓到的草稿頁真相：
 * 1. 「N／6 有依據」與進度條必須用同一個 facetTone 判斷（摘要與 MEDDIC 共用）。
 * 2. MEDDIC 進度條的可點格與不可點格要沿同一條基線（100% 與 130% 字級）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1DraftTruthTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)

    @Test
    fun emptyFacetsAreNotBasisOnSummaryOrMeddic() {
        val draft = draftWithFacets(
            facets = listOf(
                facet("M", "量化指標", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                facet("E", "預算決策者", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                facet("D1", "決策標準", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                facet("D2", "決策流程", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                // 識別痛點、擁護者完全沒有內容：進度條留空，數字也不能算。
                facet("I", "痛點", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED, point = ""),
                facet("C", "支持者", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED, point = ""),
            ),
        )
        var ui by mutableStateOf(catalogUi(T1StateId.D2).copy(draft = draft))
        compose.setContent { MissyTheme { DraftScreen(ui, NoActions) } }
        compose.waitForIdle()
        assertBasisCount("4／6 有依據")

        ui = catalogUi(T1StateId.D13).copy(draft = draft)
        compose.waitForIdle()
        assertBasisCount("4／6 有依據")
    }

    @Test
    fun closedWithoutAnswerIsNotBasisOnSummaryOrMeddic() {
        val base = draftWithFacets(
            facets = listOf(
                facet("M", "量化指標", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING, pendingId = "q1"),
                facet("E", "預算決策者", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                facet("D1", "決策標準", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                facet("D2", "決策流程", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                facet("I", "痛點", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
                facet("C", "支持者", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
            ),
        )
        var ui by mutableStateOf(catalogUi(T1StateId.D2).copy(draft = base))
        compose.setContent { MissyTheme { DraftScreen(ui, NoActions) } }
        // 「不用再問」「這場沒談到」都只是結束這一題，沒有多出任何依據。
        listOf(PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN, PendingStatus.PENDING_STATUS_NOT_DISCUSSED).forEach { status ->
            val draft = base.copy(pending = base.pending.map { if (it.id == "q1") it.copy(status = status) else it })
            listOf(T1StateId.D2, T1StateId.D13).forEach { tab ->
                ui = catalogUi(tab).copy(draft = draft)
                compose.waitForIdle()
                assertBasisCount("5／6 有依據")
            }
        }
    }

    @Test
    fun meddicEvidenceBarKeepsOneBaselineAt100And130Percent() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Box(Modifier.padding(top = 100.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                        EvidenceBar(
                            segments = listOf(EvidenceTone.Gap, EvidenceTone.Pen),
                            full = true,
                            onSegment = {},
                            // MEDDIC 只有待查格可點，實心證據格不可點；這正是 20px 高低差的來源。
                            enabledIndices = setOf(1),
                        )
                    }
                }
            }
        }
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            val centers = segmentCenters()
            assertEquals("$fontScale 應量到兩格進度條，實際 $centers", 2, centers.size)
            assertTrue(
                "${fontScale} 字級進度條空格與實心格不在同一條基線：$centers",
                abs(centers[0] - centers[1]) <= 2f,
            )
        }
    }

    private fun assertBasisCount(expected: String) {
        compose.onAllNodes(hasNormalized(expected)).assertCountEquals(1)
        compose.onAllNodes(hasNormalized("6／6 有依據")).assertCountEquals(0)
    }

    private fun hasNormalized(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace("\u2060", "").replace("\u00A0", " ").contains(text)
            }
        }

    private fun draftWithFacets(facets: List<FacetView>): DraftView {
        val base = catalogUi(T1StateId.D2).draft!!
        return base.copy(framework = base.framework.copy(name = "MEDDIC", facets = facets))
    }

    private fun facet(
        key: String,
        label: String,
        status: FacetEvidenceStatus,
        point: String = "有原話依據",
        pendingId: String? = null,
    ) = FacetView(
        key = key,
        label = label,
        point = point,
        timecodes = emptyList(),
        pendingId = pendingId,
        status = status,
    )

    /** 逐欄掃描非白像素，回傳每一格可見墨跡的垂直中心（px）。 */
    private fun segmentCenters(): List<Float> {
        val view = compose.activity.window.decorView
        assertTrue("畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val ink = Color.White.toArgb()
        val yRange = 100 until minOf(view.height, 700)
        val columns = (0 until view.width).filter { x ->
            yRange.any { y -> bitmap.getPixel(x, y) != ink }
        }
        val runs = mutableListOf<IntRange>()
        var start = columns.firstOrNull() ?: return emptyList()
        var last = start
        columns.drop(1).forEach { x ->
            if (x - last > 1) {
                runs += start..last
                start = x
            }
            last = x
        }
        runs += start..last
        return runs.filter { it.last - it.first > 20 }.map { run ->
            val ys = mutableListOf<Int>()
            for (x in run) {
                for (y in yRange) {
                    if (bitmap.getPixel(x, y) != ink) ys += y
                }
            }
            assertTrue("進度條格子沒有畫出來：$run", ys.isNotEmpty())
            (ys.min() + ys.max()) / 2f
        }
    }
}
