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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 票 #224 截圖驗收：輸入（S28）、送出中（S30）、沒有建議（S31）、逐項看（S8）、
 * 完成後復原提示（S24）、已收掉收據（S24 無快訊），412dp 寬、100% 與 130% 各一張。
 * 只輸出到 build/reports/deal-update-224/。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealUpdateScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private data class Shot(
        val name: String,
        val id: T1StateId,
        val receiptOnly: Boolean = false,
        val answerPendingOnly: Boolean = false,
        val renameBrandOnly: Boolean = false,
    )

    private val current = mutableStateOf(T1StateId.S28)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)
    private val receiptOnly = mutableStateOf(false)
    private val answerPendingOnly = mutableStateOf(false)
    private val renameBrandOnly = mutableStateOf(false)

    @Test
    fun captureDealUpdateStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, generation.intValue, receiptOnly.value, answerPendingOnly.value, renameBrandOnly.value) {
                    when {
                        receiptOnly.value -> T1CatalogScreen(catalogUi(current.value).copy(notice = null))
                        renameBrandOnly.value -> {
                            val base = catalogUi(current.value)
                            val pager = base.statusPager?.copy(
                                suggestedFacts = emptyList(),
                                updatedTodos = emptyList(),
                                revisedLetters = emptyList(),
                                renamedBrands = listOf(DealUpdateItemView(DealUpdateItemKindUi.RENAME_BRAND, "晴禾選品 → 晴禾生活選品", "客戶說品牌正式名稱是晴禾生活選品")),
                            )
                            T1CatalogScreen(base.copy(statusPager = pager))
                        }
                        answerPendingOnly.value -> {
                            val base = catalogUi(current.value)
                            T1CatalogScreen(
                                base.copy(
                                    statusPager = base.statusPager?.copy(
                                        suggestedFacts = emptyList(),
                                        addedTodos = emptyList(),
                                        answeredPendings = listOf(
                                            DealUpdateItemView(
                                                kind = DealUpdateItemKindUi.ANSWER_PENDING,
                                                title = "預算上限 48 萬元，由陳協理核准",
                                                quote = "預算上限 48 萬元，由陳協理核准",
                                                pendingQuestion = "預算上限與最終核決人是誰？",
                                            ),
                                        ),
                                    ),
                                ),
                            )
                        }
                        else -> T1CatalogApp(current.value)
                    }
                }
            }
        }
        val out = File("build/reports/deal-update-224").apply { mkdirs() }
        val shots = listOf(
            Shot("S28-input", T1StateId.S28),
            Shot("S30-sending", T1StateId.S30),
            Shot("S31-unclear", T1StateId.S31),
            Shot("S8-pager", T1StateId.S8),
            Shot("S8-progress", T1StateId.S8),
            Shot("S8-answer-pending", T1StateId.S8, answerPendingOnly = true),
            Shot("S8-rename-brand", T1StateId.S8, renameBrandOnly = true),
            Shot("S24-undo", T1StateId.S24),
            Shot("S24-receipt", T1StateId.S24, receiptOnly = true),
        )
        for (shot in shots) {
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                receiptOnly.value = shot.receiptOnly
                answerPendingOnly.value = shot.answerPendingOnly
                renameBrandOnly.value = shot.renameBrandOnly
                current.value = shot.id
                generation.intValue++
                compose.waitForIdle()
                if (shot.id == T1StateId.S24) {
                    compose.onNodeWithTag("todo-receipt:todo_wudian_2").performScrollTo()
                    compose.waitForIdle()
                }
                if (shot.id == T1StateId.S8) {
                    val tag = when {
                        shot.renameBrandOnly -> "status-rename-brand:0"
                        shot.name == "S8-progress" -> "status-progress:4"
                        else -> "status-revise-letter:0"
                    }
                    compose.onNodeWithTag(tag).performScrollTo()
                    compose.waitForIdle()
                }
                capture(out, "${shot.name}-${(fontScale * 100).toInt()}")
            }
        }
        println("Deal update screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
