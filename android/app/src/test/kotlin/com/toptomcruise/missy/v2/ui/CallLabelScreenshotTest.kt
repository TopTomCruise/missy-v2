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
import com.toptomcruise.missy.v2.data.domain.CallLabels
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #182 合成截圖：412dp、100% 與 130% 字級的本機通話標籤各狀態（A1–D3 代表畫面）。
 * 圖片輸出在 android/app/build/reports/call-label/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallLabelScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private enum class Shot { A1, A2, A3, A4, A5, B1, B2, C1, C3, D1, D2, D3 }

    private val shot = mutableStateOf(Shot.A1)
    private val scale = mutableFloatStateOf(1f)

    @Test
    fun captureCallLabelStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(shot.value, scale.floatValue) {
                    MissyTheme {
                        when (shot.value) {
                            Shot.A1, Shot.B1, Shot.C1, Shot.D1, Shot.A3, Shot.B2 -> HomeScreen(homeUi(shot.value), NoActions)
                            Shot.A2 -> ProcessingScreen(processingUi(shot.value), NoActions)
                            Shot.A4, Shot.A5, Shot.C3, Shot.D2, Shot.D3 -> DraftScreen(draftUi(shot.value), NoActions)
                        }
                    }
                }
            }
        }
        val out = File("build/reports/call-label").apply { mkdirs() }
        Shot.entries.forEach { s ->
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                shot.value = s
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("${s.name} 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                File(out, "${s.name}-${(fontScale * 100).toInt()}.png").outputStream().use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
        println("Call label screenshots: ${out.absolutePath}")
    }

    private fun homeUi(s: Shot): T1Ui {
        val base = catalogUi(T1StateId.C1)
        val processing = base.processing!!.copy(startedLabel = "今天 14:06")
        val draftCard = catalogUi(T1StateId.D2).copy()
        val card = DraftCardView(
            draftId = "draft_call",
            recordingId = "rec_call",
            brand = null,
            brandMonogram = "會",
            startedLabel = "今天 14:06",
            conclusion = "晴禾選品想先試兩家門市，週三前給導入時程。",
            pendingOpen = 1,
            pendingAnswered = 0,
            todoOpen = 2,
            letterCount = 1,
            handled = false,
            callLabel = when (s) {
                Shot.A3 -> CallLabelView("來電", CallLabels.title("林玉芬"))
                Shot.B2 -> CallLabelView("去電", CallLabels.title(null))
                else -> null
            },
        )
        return when (s) {
            Shot.A1 -> T1Ui(home = HomeView(processings = listOf(processing.copy(callLabel = CallLabelView("來電", CallLabels.title("林玉芬"))))))
            Shot.B1 -> T1Ui(home = HomeView(processings = listOf(processing.copy(callLabel = CallLabelView("去電", CallLabels.title(null)), startedLabel = "今天 10:24"))))
            Shot.C1 -> T1Ui(home = HomeView(processings = listOf(processing.copy(callLabel = CallLabelView("來電", CallLabels.title(null))))))
            Shot.D1 -> T1Ui(home = HomeView(processings = listOf(processing.copy(callLabel = null))))
            Shot.A3 -> T1Ui(home = HomeView(drafts = listOf(card)))
            Shot.B2 -> T1Ui(home = HomeView(drafts = listOf(card.copy(startedLabel = "今天 10:24"))))
            else -> draftCard
        }
    }

    private fun processingUi(s: Shot): T1Ui {
        val base = catalogUi(T1StateId.C1)
        val processing = base.processing!!.copy(
            startedLabel = "今天 14:06",
            callLabel = CallLabelView("來電", CallLabels.title("林玉芬")),
            callDurationLabel = "18 分鐘",
        )
        return base.copy(screen = T1Screen.Processing, processing = processing)
    }

    private fun draftUi(s: Shot): T1Ui {
        val base = catalogUi(T1StateId.D2)
        val draft = base.draft!!
        val transcript = base.transcript ?: draft.transcript!!
        fun labeled(direction: String, name: String?) = CallLabelView(direction, CallLabels.title(name))
        return when (s) {
            Shot.A4 -> base.copy(
                transcript = transcript,
                draft = draft.copy(title = "通話草稿", callLabel = labeled("來電", "林玉芬"), remoteOnly = false, transcript = transcript),
                tab = DraftTab.Summary,
            )
            Shot.A5 -> base.copy(
                transcript = transcript,
                draft = draft.copy(title = "通話草稿", callLabel = labeled("來電", "林玉芬"), remoteOnly = false, transcript = transcript),
                tab = DraftTab.Transcript,
            )
            Shot.C3 -> base.copy(
                transcript = transcript,
                draft = draft.copy(title = "通話草稿", callLabel = labeled("來電", null), remoteOnly = false, transcript = transcript),
                tab = DraftTab.Transcript,
            )
            Shot.D2 -> base.copy(
                transcript = transcript,
                draft = draft.copy(title = "通話草稿", callLabel = null, remoteOnly = true, transcript = transcript),
                tab = DraftTab.Summary,
            )
            Shot.D3 -> base.copy(
                transcript = transcript,
                draft = draft.copy(title = "通話草稿", callLabel = null, remoteOnly = false, transcript = transcript),
                tab = DraftTab.Transcript,
            )
            else -> base
        }
    }
}
