package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

    /**
     * 這一輪要看的六個畫面（412dp、100%）：待查輸入框、草稿上方、MEDDIC、逐項處理第一件／中間／已處理過的。
     * 逐項處理的「已處理過的」是互動後才有的狀態：先把第一題答掉，它留在清單原位並顯示剛才的結果。
     */
    @Test
    fun capturePixel7PolishStates() {
        val catalog = mutableStateOf(true)
        val id = mutableStateOf(T1StateId.D3E)
        val pager = mutableStateOf(catalogUi(T1StateId.FP))
        val driver = PagerDriver(pager)
        compose.setContent {
            if (catalog.value) {
                key(id.value) { T1CatalogApp(id.value) }
            } else {
                T1CatalogScreen(pager.value, actions = driver)
            }
        }
        val out = File("build/reports/pixel7-polish").apply { mkdirs() }

        // 待查輸入框是主角：先把它捲進畫面再截。
        compose.onNode(hasSetTextAction()).performScrollTo()
        capture(out, "01-pending-input")
        id.value = T1StateId.D2
        compose.waitForIdle()
        capture(out, "02-draft-top")
        id.value = T1StateId.D13
        compose.waitForIdle()
        capture(out, "03-meddic")

        catalog.value = false
        compose.waitForIdle()
        capture(out, "04-pager-first")
        pager.value = pager.value.copy(pagerIndex = 2)
        compose.waitForIdle()
        capture(out, "05-pager-middle")

        // 回到第一件，把它答掉：卡片留在原位，狀態變成處理好了。
        pager.value = pager.value.copy(pagerIndex = 0)
        compose.waitForIdle()
        driver.answerPending("q1", PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED, "")
        compose.waitForIdle()
        // 翻到下一件再翻回來：進度段要看得出「現在這件」也是「處理好了」。
        pager.value = pager.value.copy(pagerIndex = 1)
        compose.waitForIdle()
        pager.value = pager.value.copy(pagerIndex = 0)
        compose.waitForIdle()
        capture(out, "06-pager-processed")
        println("Pixel 7 polish screenshots: ${out.absolutePath}")
    }

    /**
     * 登入過期時的兩種首頁（票 #40）：有草稿、正在錄音。412dp 寬、字級 100% 與 130%。
     * 只有首頁那兩個狀態變：最上面一句、錄音卡上的登入按鈕。
     */
    @Test
    fun captureExpiredSessionHome() {
        val ui = mutableStateOf(catalogUi(T1StateId.D1).let { it.copy(home = it.home.copy(expired = true)) })
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                HomeScreen(ui.value, object : T1Actions {})
            }
        }
        val out = File("build/reports/session-expiry").apply { mkdirs() }

        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            ui.value = catalogUi(T1StateId.D1).let { it.copy(home = it.home.copy(expired = true)) }
            capture(out, "expired-home-${(fontScale * 100).toInt()}")

            ui.value = catalogUi(T1StateId.B1).let { it.copy(home = it.home.copy(expired = true)) }
            capture(out, "expired-recording-${(fontScale * 100).toInt()}")
        }
        println("Expired session screenshots: ${out.absolutePath}")
    }

    /** 票 #229：處理進度頁改成「雲端整理中」，100% 與 130% 各截一張。 */
    @Test
    fun captureProcessingDraftingCopy() {
        val id = T1StateId.C4
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(id, scale.floatValue) { T1CatalogApp(id) }
            }
        }
        val out = File("build/reports/tocc229-processing").apply { mkdirs() }
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture(out, "processing-progress-${(fontScale * 100).toInt()}")
        }
        println("Processing progress screenshots: ${out.absolutePath}")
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

    /** 示意稿的逐項處理：只改畫面狀態，不寫資料層。 */
    private class PagerDriver(private val state: MutableState<T1Ui>) : T1Actions {
        override fun openPagerAt(index: Int) {
            state.value = state.value.copy(pagerIndex = index.coerceAtLeast(0))
        }

        override fun nextPager() {
            state.value = state.value.copy(pagerIndex = (state.value.pagerIndex ?: 0) + 1)
        }

        override fun prevPager() {
            state.value = state.value.copy(pagerIndex = ((state.value.pagerIndex ?: 0) - 1).coerceAtLeast(0))
        }

        override fun closePager() {
            state.value = state.value.copy(screen = T1Screen.Home, pagerIndex = null)
        }

        override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
            val ui = state.value
            val draft = ui.draft ?: return null
            val status = when (kind) {
                PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
                PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
                else -> PendingStatus.PENDING_STATUS_ANSWERED
            }
            state.value = ui.copy(
                draft = draft.copy(
                    pending = draft.pending.map {
                        if (it.id == pendingId) it.copy(status = status, localAnswer = text) else it
                    },
                ),
            )
            return "cm_$pendingId"
        }

        override fun confirmPending(pendingId: String): String? =
            answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "")

        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
        ): String? = "cm_$todoId"

    }
}
