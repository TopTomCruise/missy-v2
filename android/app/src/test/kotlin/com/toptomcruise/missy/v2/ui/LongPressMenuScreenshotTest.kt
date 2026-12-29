package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #536 驗收截圖（100% 與 130%）：
 * - 首頁長按選單打開
 * - 首頁到期待辦滑到一半
 * - 首頁到期待辦完成後的復原
 * - 草稿內頁三個點
 * - 待辦內頁三個點
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LongPressMenuScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val available = TodoActionAvailability(complete = true, snooze = true, remove = true, add = false, reply = true, editText = true)

    private val noNudge = object : T1Actions {
        override fun todoNudgeSeen(key: String): Boolean = true
    }

    private fun homeUi(withDueDoneNotice: Boolean = false): T1Ui {
        val base = catalogUi(T1StateId.D1)
        val draft = base.home.drafts.first()
        val due = HomeDueView(
            todoId = "todo_a",
            text = "整理 POS 欄位對照表寄給林經理",
            dateLabel = "今天",
            today = true,
            brandName = "晴禾選品",
            dealName = "五店擴點",
            actions = available,
        )
        return base.copy(
            home = base.home.copy(
                loaded = true,
                online = true,
                drafts = listOf(draft),
                dueTodos = if (withDueDoneNotice) emptyList() else listOf(due),
            ),
            notice = if (withDueDoneNotice) {
                NoticeView("已完成「整理 POS 欄位對照表寄給林經理」", UndoView("cm_done", "已完成"))
            } else {
                null
            },
        )
    }

    @Test
    fun captureTicket536Screenshots() {
        val out = File("build/reports/long-press-536").apply { mkdirs() }
        val fontScale = mutableFloatStateOf(1f)
        val generation = mutableIntStateOf(0)
        val currentUi = mutableStateOf(homeUi())

        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale.floatValue),
                LocalMissyReducedMotion provides true,
            ) {
                MissyTheme {
                    key(generation.intValue) {
                        T1CatalogScreen(currentUi.value, actions = noNudge)
                    }
                }
            }
        }

        fun show(ui: T1Ui, scale: Float) {
            ShadowDialog.reset()
            fontScale.floatValue = scale
            currentUi.value = ui
            generation.intValue++
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(300)
            compose.waitForIdle()
        }

        listOf(1f, 1.3f).forEach { scale ->
            val pct = (scale * 100).toInt()

            // 1. 首頁長按選單打開
            show(homeUi(), scale)
            compose.longPressCard("home-due-swipe:todo_a")
            capturePopup(out, "home-menu-$pct")

            // 2. 首頁到期待辦滑到一半（按住不放截當下露出的「完成」動作區）
            show(homeUi(), scale)
            compose.onNodeWithTag("home-due-swipe:todo_a").performScrollTo().performTouchInput {
                down(center)
                moveBy(Offset(width * 0.30f, 0f))
            }
            compose.waitForIdle()
            capture(out, "home-due-half-$pct")
            compose.onNodeWithTag("home-due-swipe:todo_a").performTouchInput { up() }

            // 3. 首頁到期待辦完成後的復原
            show(homeUi(withDueDoneNotice = true), scale)
            capture(out, "home-due-done-undo-$pct")

            // 4. 草稿內頁三個點（含商機歸屬，同時看得到「改歸到別的商機」與「刪除」）
            show(catalogUi(T1StateId.S1), scale)
            compose.openTopBarMenu()
            capturePopup(out, "draft-menu-$pct")

            // 5. 待辦內頁三個點
            show(catalogUi(T1StateId.N3), scale)
            compose.openTopBarMenu()
            capturePopup(out, "due-menu-$pct")
        }

        println("Long-press #536 screenshots: ${out.absolutePath}")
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
        bitmap.recycle()
    }

    private fun capturePopup(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            // DropdownMenu 是一個 PopupWindow：畫在同一張圖上才能看到打開的選單位置。
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            val popupViews = runCatching {
                val wmClass = Class.forName("android.view.WindowManagerGlobal")
                val wm = wmClass.getMethod("getInstance").invoke(null)
                val viewsField = wmClass.getDeclaredField("mViews").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (viewsField.get(wm) as List<android.view.View>).filter { it !== view && it.isShown }
            }.getOrDefault(emptyList())
            popupViews.forEach { popup ->
                val popLoc = IntArray(2)
                popup.getLocationOnScreen(popLoc)
                canvas.save()
                canvas.translate((popLoc[0] - location[0]).toFloat(), (popLoc[1] - location[1]).toFloat())
                popup.draw(canvas)
                canvas.restore()
            }
        }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        bitmap.recycle()
    }
}
