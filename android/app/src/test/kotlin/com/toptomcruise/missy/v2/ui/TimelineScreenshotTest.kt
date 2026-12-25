package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.timeline.TimelineItem
import com.toptomcruise.missy.v2.data.timeline.TimelineKind
import com.toptomcruise.missy.v2.data.timeline.timelineSpine
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/**
 * 票 #396：360dp 寬、100% 與 130% 字級下，往來、紀錄頁與品牌備註不截字；
 * 同時輸出截圖到 build/reports/timeline/（不進版控）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimelineScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val today = LocalDate.parse("2026-12-20")
    private val scale = mutableFloatStateOf(1f)
    private val screen = mutableStateOf("timeline")

    private val deal = catalogUi(T1StateId.S34).dealPage!!.copy(
        timeline = timelineSpine(
            listOf(
                TimelineItem(
                    TimelineKind.UPDATE, LocalDate.parse("2026-12-19"), 5, suggestionId = "upd_1", updateCount = 3,
                ),
                TimelineItem(
                    TimelineKind.NOTE, LocalDate.parse("2026-12-18"), 4,
                    title = "寄了三款樣品給王經理，請對方下週回覆要不要先進兩款試賣", noteId = "note_1",
                ),
                TimelineItem(
                    TimelineKind.CALL, LocalDate.parse("2026-12-15"), 3,
                    title = "王小明", durationMs = 312_000, hasTranscript = true, draftId = "draft_1",
                ),
                TimelineItem(TimelineKind.MEETING, LocalDate.parse("2026-11-02"), 2, durationMs = 3_720_000, draftId = "draft_2"),
                TimelineItem(TimelineKind.LINE_CALL, LocalDate.parse("2026-10-28"), 1, durationMs = 45_000, draftId = "draft_3"),
                TimelineItem(
                    TimelineKind.MAIL, LocalDate.parse("2026-10-20"), 0, title = "山霧美業採購王經理",
                    excerpt = "想請問年度方案如果改成分兩期付款，第一期最晚什麼時候要付清？", mailId = "mail_1",
                ),
            ),
            today,
        ),
    )

    @Composable
    private fun Content() {
        val ui = catalogUi(T1StateId.S34).copy(dealStagePanel = null)
        when (screen.value) {
            "timeline" -> Box(Modifier.fillMaxSize().background(MissyColors.canvas).padding(16.dp)) {
                DealTimelineSection(deal, NoActions)
            }
            "editor" -> NoteEditorScreen(
                ui,
                NoActions,
                NoteEditorView(
                    token = 1, dealId = deal.dealId, brandName = "晴禾選品", noteId = "note_1",
                    initialText = "寄了三款樣品給王經理，請對方下週回覆要不要先進兩款試賣",
                    initialDate = LocalDate.parse("2026-12-18"), today = today, online = true,
                    conflict = NoteConflictView("寄了樣品給王經理"),
                ),
            )
            else -> Box(Modifier.fillMaxSize().background(MissyColors.canvas).padding(16.dp)) {
                BrandNoteEntry("付款走月結 60 天；進貨窗口是王經理，週三下午通常找不到人。", NoActions)
            }
        }
    }

    @Test
    fun 三六零寬_百分百與一三零字級_往來與紀錄頁不截字() {
        val overflow = mutableListOf<String>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, scale.floatValue),
                LocalTextOverflowProbe provides overflow,
            ) {
                MissyTheme { Content() }
            }
        }
        val out = File("build/reports/timeline").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            for (name in listOf("timeline", "editor", "brand-note")) {
                scale.floatValue = fontScale
                screen.value = name
                compose.waitForIdle()
                capture(out, "$name-$percent")
            }
            assertEquals("@$percent% 截字", emptyList<String>(), overflow.distinct())
        }
    }

    private fun capture(out: File, name: String) {
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
