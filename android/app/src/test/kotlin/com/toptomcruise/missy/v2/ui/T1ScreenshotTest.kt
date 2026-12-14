package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * 把這一輪改到的狀態輸出成 PNG，供 Tom 對照；圖片只在 build/ 底下，不進版控。
 * 這是截圖工具，不是畫面驗收本身（驗收在 T1CatalogRenderTest 與 T1JourneyTest）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.D2W)
    private val scale = mutableFloatStateOf(1f)

    @Test
    fun captureChangedStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, scale.floatValue) { T1CatalogApp(current.value) }
            }
        }
        val out = File("build/reports/t1-confirm-sync").apply { mkdirs() }
        val ids = listOf(
            T1StateId.D2W,
            T1StateId.D5R,
            T1StateId.D5A,
            T1StateId.D5Q,
            T1StateId.D13N,
            T1StateId.D3,
            T1StateId.D3E,
            T1StateId.D2,
            T1StateId.D5,
            T1StateId.D7G,
            T1StateId.D9,
            T1StateId.E1,
            T1StateId.E1P,
            T1StateId.E1F,
            T1StateId.C9,
            T1StateId.C9T,
            T1StateId.C10,
        )
        ids.forEach { id ->
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                current.value = id
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("${id.name} 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                val file = File(out, "t1-${id.name}-${(fontScale * 100).toInt()}.png")
                file.outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }

                val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
                if (dialog != null && dialog.width > 0 && dialog.height > 0) {
                    val sheet = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    compose.runOnUiThread {
                        val canvas = Canvas(sheet)
                        view.draw(canvas)
                        dialog.draw(canvas)
                    }
                    val sheetFile = File(out, "t1-${id.name}-${(fontScale * 100).toInt()}-sheet.png")
                    sheetFile.outputStream().use { stream -> sheet.compress(Bitmap.CompressFormat.PNG, 100, stream) }
                }
            }
        }
        println("T1 screenshots: ${out.absolutePath}")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w412dp-h2400dp-xhdpi", application = Application::class)
    fun captureStoppedTodoRetryAndDiscard() {
        val base = catalogUi(T1StateId.D5)
        val draft = base.draft ?: error("D5 需要草稿")
        val todos = listOf(
            stoppedTodo("todo_stopped_open", "還沒決定的停住", TodoState.TODO_STATE_SUGGESTED),
            stoppedTodo("todo_stopped_added", "已加入的停住", TodoState.TODO_STATE_ADDED),
            stoppedTodo("todo_stopped_snoozed", "稍後的停住", TodoState.TODO_STATE_SNOOZED),
            stoppedTodo("todo_stopped_removed", "移除的停住", TodoState.TODO_STATE_DISMISSED),
        )
        val ui = base.copy(
            draft = draft.copy(
                todos = todos,
                todoSync = todos.associate {
                    it.id to MutationSyncView(
                        MutationSyncStateUi.REJECTED,
                        "cm_${it.id}",
                        MutationRejectionUi.VERSION_CONFLICT,
                    )
                },
            ),
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                DraftScreen(ui, object : T1Actions {})
            }
        }
        val out = File("build/reports/todo-retry").apply { mkdirs() }
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            val view = compose.activity.window.decorView
            assertTrue("待辦畫面還沒有尺寸", view.width > 0 && view.height > 0)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "stopped-todos-${(fontScale * 100).toInt()}.png").outputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w412dp-h900dp-xhdpi", application = Application::class)
    fun captureRetryInFlight() {
        val base = catalogUi(T1StateId.D5)
        val draft = base.draft ?: error("D5 需要草稿")
        val todo = stoppedTodo("todo_retrying", "正在重試的待辦", TodoState.TODO_STATE_SUGGESTED)
        val ui = base.copy(
            draft = draft.copy(
                todos = listOf(todo),
                todoSync = mapOf(
                    todo.id to MutationSyncView(
                        MutationSyncStateUi.REJECTED,
                        "cm_retrying",
                        MutationRejectionUi.VERSION_CONFLICT,
                        retrying = true,
                    ),
                ),
            ),
        )
        compose.setContent { DraftScreen(ui, object : T1Actions {}) }
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("重試畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val out = File("build/reports/todo-retry").apply { mkdirs() }
        File(out, "retry-in-flight-100.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }

    private fun stoppedTodo(id: String, text: String, state: TodoState) = TodoView(
        id = id,
        text = text,
        dueLabel = "期限待確認",
        dueState = TodoDueState.TODO_DUE_STATE_PENDING,
        timecode = null,
        quote = "",
        state = state,
        snoozedUntil = null,
        acceptsInput = false,
        quickReplies = emptyList(),
    )

    @Test
    fun captureHomeStackStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, scale.floatValue) { T1CatalogApp(current.value) }
            }
        }
        val out = File("build/reports/t1-home-stack").apply { mkdirs() }
        val ids = listOf(
            T1StateId.F1,
            T1StateId.F2,
            T1StateId.F3,
            T1StateId.F4,
            T1StateId.F5,
            T1StateId.F6,
            T1StateId.F7,
            T1StateId.FP,
        )
        ids.forEach { id ->
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                current.value = id
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("${id.name} 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                val file = File(out, "t1-${id.name}-${(fontScale * 100).toInt()}.png")
                file.outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
            }
        }
        println("T1 home stack screenshots: ${out.absolutePath}")
    }
}
