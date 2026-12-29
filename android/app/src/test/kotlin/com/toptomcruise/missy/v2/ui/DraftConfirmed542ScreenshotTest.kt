package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #542 截圖驗收（Pixel 7：412×915dp，100% 與 130% 字級）：
 * 有新確認、點開看原話、沒有新確認、還有待查；輸出至 build/reports/draft-meddic-542/<phase>/（不進版控）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftConfirmed542ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val uiState = mutableStateOf(draftWithConfirmed())
    private val gen = mutableIntStateOf(0)
    private val phase = System.getenv("MISSY_SHOT_PHASE") ?: System.getProperty("missy.shotPhase", "after")
    private val out by lazy { File("build/reports/draft-meddic-542/$phase").apply { mkdirs() } }

    @Test
    fun captureAllStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(gen.intValue) {
                        DraftScreen(uiState.value, NoActions)
                    }
                }
            }
        }

        for (fontScale in listOf(1f, 1.3f)) {
            val pct = (fontScale * 100).toInt()

            // 1. 有新確認（收合）
            show(fontScale, draftWithConfirmed())
            capture("01-confirmed-$pct.png")

            // 2. 點開看原話（after 點展開列；before 切到 MEDDIC 分頁看改前對照）
            val toggle = hasTag("draft-confirmed-facets")
            if (toggle.isNotEmpty()) {
                compose.onNodeWithTag("draft-confirmed-facets").performScrollTo().performClick()
                compose.waitForIdle()
                capture("02-expanded-$pct.png")
            } else if (hasTag("draft-tab:Meddic").isNotEmpty()) {
                compose.onNodeWithTag("draft-tab:Meddic").performClick()
                compose.waitForIdle()
                capture("02-expanded-$pct.png")
            }

            // 3. 沒有新確認
            show(fontScale, draftWithNoConfirmed())
            capture("03-none-confirmed-$pct.png")

            // 4. 還有待查（含只綁在診斷格上的待查）
            show(fontScale, draftWithPending())
            if (hasTag("pending-action-swipe:q2").isNotEmpty()) {
                compose.onNodeWithTag("pending-action-swipe:q2").performScrollTo()
                compose.waitForIdle()
            }
            capture("04-pending-$pct.png")
        }
        println("DraftConfirmed542 ($phase) screenshots: ${out.absolutePath}")
    }

    private fun show(fontScale: Float, ui: T1Ui) {
        scale.floatValue = fontScale
        uiState.value = ui
        gen.intValue++
        compose.waitForIdle()
    }

    private fun hasTag(tag: String) = compose.onAllNodes(
        SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
    ).fetchSemanticsNodes()

    private fun capture(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun sampleSource(startMs: Long, excerpt: String): LocalSourceRef =
        LocalSourceRef.newBuilder()
            .setRecordingId("rec_1")
            .setStartMs(startMs)
            .setEndMs(startMs + 8_000L)
            .setExcerpt(excerpt)
            .build()

    private fun draftWithConfirmed(): T1Ui {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        return base.copy(
            tab = DraftTab.Summary,
            draft = draft.copy(
                callLabel = CallLabelView(title = "林經理", directionLabel = "來電"),
                callDraft = true,
                pending = emptyList(),
                framework = FrameworkView(
                    name = "MEDDIC",
                    facets = listOf(
                        FacetView("M", "量化指標", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("E", "預算決策者", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView(
                            "D1",
                            "決策標準",
                            "總部只看 POS 匯出格式能否對上",
                            listOf("04:18"),
                            null,
                            FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE,
                            sourceRefs = listOf(sampleSource(258_000L, "總部這邊只看 POS 匯出格式對不對得上，對上就能簽")),
                        ),
                        FacetView("D2", "決策流程", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("I", "痛點", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView(
                            "C",
                            "擁護者",
                            "林經理主動約下週三對欄位與導入起始日",
                            listOf("13:20"),
                            null,
                            FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED,
                            sourceRefs = listOf(sampleSource(800_000L, "下週三下午我拉資訊部一起對欄位")),
                        ),
                    ),
                ),
                summary = draft.summary.copy(
                    points = draft.summary.points.map { it.copy(pendingId = null) },
                ),
            ),
        )
    }

    private fun draftWithNoConfirmed(): T1Ui {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        return base.copy(
            tab = DraftTab.Summary,
            draft = draft.copy(
                callLabel = CallLabelView(title = "林經理", directionLabel = "來電"),
                callDraft = true,
                pending = emptyList(),
                framework = FrameworkView(
                    name = "MEDDIC",
                    facets = listOf(
                        FacetView("M", "量化指標", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("E", "預算決策者", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("D1", "決策標準", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("D2", "決策流程", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("I", "痛點", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("C", "擁護者", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                    ),
                ),
                summary = draft.summary.copy(
                    points = draft.summary.points.map { it.copy(pendingId = null) },
                ),
            ),
        )
    }

    private fun draftWithPending(): T1Ui {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        return base.copy(
            tab = DraftTab.Summary,
            draft = draft.copy(
                callLabel = CallLabelView(title = "林經理", directionLabel = "來電"),
                callDraft = true,
                pending = draft.pending.map { it.copy(status = PendingStatus.PENDING_STATUS_OPEN) },
                framework = FrameworkView(
                    name = "MEDDIC",
                    facets = listOf(
                        FacetView("M", "量化指標", "目標是兩家店第一個月客單提升 15%", emptyList(), "q2", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING),
                        FacetView("E", "預算決策者", "預算由總部財務長核准", emptyList(), "q1", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING),
                        FacetView(
                            "D1",
                            "決策標準",
                            "總部只看 POS 匯出格式能否對上",
                            listOf("04:18"),
                            null,
                            FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE,
                            sourceRefs = listOf(sampleSource(258_000L, "總部這邊只看 POS 匯出格式對不對得上，對上就能簽")),
                        ),
                        FacetView("D2", "決策流程", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView("I", "痛點", "", emptyList(), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED),
                        FacetView(
                            "C",
                            "擁護者",
                            "林經理主動約下週三對欄位與導入起始日",
                            listOf("13:20"),
                            null,
                            FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED,
                            sourceRefs = listOf(sampleSource(800_000L, "下週三下午我拉資訊部一起對欄位")),
                        ),
                    ),
                ),
            ),
        )
    }
}
