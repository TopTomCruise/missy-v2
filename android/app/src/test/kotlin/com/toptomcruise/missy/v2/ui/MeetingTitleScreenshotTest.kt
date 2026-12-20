package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #186 第二半截圖自查：處理中卡、草稿卡、草稿頁的行程標題在 412dp 寬、100% 與 130% 字級，
 * 用長標題確認不破版。輸出在 android/app/build/reports/meeting-title/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MeetingTitleScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private enum class Shot { ProcessingCard, DraftCard, DraftPage }

    private val shot = mutableStateOf(Shot.ProcessingCard)
    private val scale = mutableFloatStateOf(1f)
    private val longTitle = "晴禾選品・五店擴點與年度合約條件暨新門市導入時程討論（含法務、財務、物流與門市人員訓練對接）"

    @Test
    fun captureMeetingTitleStates100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(shot.value, scale.floatValue) {
                    MissyTheme {
                        when (shot.value) {
                            Shot.ProcessingCard, Shot.DraftCard -> HomeScreen(ui(shot.value), NoActions)
                            Shot.DraftPage -> DraftScreen(draftUi(), NoActions)
                        }
                    }
                }
            }
        }
        val out = File("build/reports/meeting-title").apply { mkdirs() }
        Shot.entries.forEach { s ->
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                shot.value = s
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("${s.name} 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                val name = when (s) {
                    Shot.ProcessingCard -> "processing-card"
                    Shot.DraftCard -> "draft-card"
                    Shot.DraftPage -> "draft-page"
                }
                File(out, "$name-${(fontScale * 100).toInt()}.png").outputStream().use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
        listOf("processing-card", "draft-card", "draft-page").forEach { name ->
            listOf("100", "130").forEach { size ->
                assertTrue("$name-$size.png 沒有產生", File(out, "$name-$size.png").isFile)
            }
        }
        println("Meeting title screenshots: ${out.absolutePath}")
    }

    private fun ui(s: Shot): T1Ui {
        val base = catalogUi(T1StateId.C1)
        val processing = base.processing!!.copy(
            meetingTitle = longTitle,
            callLabel = null,
            startedLabel = "今天 14:06",
        )
        val card = DraftCardView(
            draftId = "draft_long",
            recordingId = "rec_long",
            brand = null,
            brandMonogram = "會",
            startedLabel = "今天 14:06",
            conclusion = "想先試兩家門市，週三前給導入時程。",
            pendingOpen = 1,
            pendingAnswered = 0,
            todoOpen = 2,
            letterCount = 1,
            handled = false,
            meetingTitle = longTitle,
        )
        return when (s) {
            Shot.ProcessingCard -> T1Ui(home = HomeView(processings = listOf(processing)))
            else -> T1Ui(home = HomeView(drafts = listOf(card)))
        }
    }

    private fun draftUi(): T1Ui {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val transcript = base.transcript ?: draft.transcript!!
        return base.copy(
            transcript = transcript,
            draft = draft.copy(
                meetingTitle = longTitle,
                callLabel = null,
                remoteOnly = false,
                transcript = transcript,
            ),
            tab = DraftTab.Summary,
        )
    }
}
