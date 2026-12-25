package com.toptomcruise.missy.v2.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #448：滑到「放手就會執行」的那一刻，手機輕震一下。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SwipeHapticTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val buzzes = mutableListOf<HapticFeedbackType>()
    private val done = mutableListOf<String>()

    /** 手機的震動出口：記下震了幾次。 */
    private val phone = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            buzzes += hapticFeedbackType
        }
    }

    @After
    fun stopRecording() {
        RecorderState.capturing = false
    }

    private fun showCard(rightBlocked: Boolean = false, leftBlocked: Boolean = false) {
        compose.setContent {
            MissyTheme {
                CompositionLocalProvider(LocalHapticFeedback provides phone) {
                    // 手指的座標掛在不會跟著卡片移動的外層。
                    Box(Modifier.testTag("host")) {
                        SwipeCard(
                            rightLabel = "完成",
                            onRight = { done += "完成" },
                            onLeft = { done += "稍後" },
                            rightBlocked = rightBlocked,
                            leftBlocked = leftBlocked,
                        ) { Box(Modifier.fillMaxWidth().height(96.dp)) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun finger(block: TouchInjectionScope.() -> Unit) {
        compose.onNodeWithTag("host").performTouchInput(block)
        compose.waitForIdle()
    }

    /** 手指水平移動卡寬的幾分之幾（正＝右）。 */
    private fun TouchInjectionScope.slide(fraction: Float) {
        repeat(10) { moveBy(Offset(width * fraction / 10f, 0f)) }
    }

    /** 停住再放手：不算快甩。 */
    private fun TouchInjectionScope.restAndLift() {
        advanceEventTime(300)
        up()
    }

    @Test
    fun buzzesOnceAsSoonAsReleasingWouldExecute() {
        showCard()
        finger { down(center); slide(0.6f) }
        assertEquals("手還沒放開就要知道成立了", 1, buzzes.size)
        assertEquals(emptyList<String>(), done)
        finger { restAndLift() }
        assertEquals(listOf("完成"), done)
        assertEquals("一次成立只震一次", 1, buzzes.size)
    }

    @Test
    fun shortDragDoesNotBuzz() {
        showCard()
        finger { down(center); slide(0.25f); restAndLift() }
        assertEquals(emptyList<String>(), done)
        assertEquals(0, buzzes.size)
    }

    @Test
    fun neverBuzzesWhileRecording() {
        showCard()
        // 卡片已經在畫面上才開始錄：以震的那一刻有沒有在收音為準。
        RecorderState.capturing = true
        finger { down(center); slide(0.6f); restAndLift() }
        assertEquals("動作照做", listOf("完成"), done)
        assertEquals("錄音中不震，避免錄進去", 0, buzzes.size)

        RecorderState.capturing = false
        finger { down(center); slide(0.6f); restAndLift() }
        assertEquals("停止錄音後恢復", 1, buzzes.size)
    }

    @Test
    fun quickFlickThatExecutesBuzzesOnce() {
        showCard()
        // 沒拖過 40%，靠快甩執行：放手的那一刻才成立。
        finger {
            swipeRight(startX = center.x, endX = center.x + width * 0.25f, durationMillis = 50)
        }
        assertEquals(listOf("完成"), done)
        assertEquals(1, buzzes.size)
    }

    @Test
    fun blockedSideDoesNotBuzz() {
        showCard(rightBlocked = true)
        finger { down(center); slide(0.6f); restAndLift() }
        assertEquals(emptyList<String>(), done)
        assertEquals(0, buzzes.size)
    }

    @Test
    fun noBuzzWhenTheDragAlreadyHitABlockedSide() {
        showCard(leftBlocked = true)
        // 先往拉不動的那邊偏一下：這一下放手只會回彈，拖再遠也不算成立。
        finger { down(center); slide(-0.1f); slide(0.8f) }
        assertEquals(0, buzzes.size)
        finger { restAndLift() }
        assertEquals(emptyList<String>(), done)
    }

    @Test
    fun buzzesAgainOnlyAfterLeavingTheExecuteZone() {
        showCard()
        finger { down(center); slide(0.6f) }
        assertEquals(1, buzzes.size)
        finger { slide(-0.1f); slide(0.1f) }
        assertEquals("還在會執行的範圍裡晃，不重震", 1, buzzes.size)
        finger { slide(-0.35f) }
        assertEquals("滑回去不會執行了，不震", 1, buzzes.size)
        finger { slide(0.35f) }
        assertEquals("再滑過去再震一次", 2, buzzes.size)
        finger { restAndLift() }
        assertEquals(listOf("完成"), done)
        assertEquals(2, buzzes.size)
    }

    @Test
    fun leftSwipeAndSwitchingSidesBuzzToo() {
        showCard()
        finger { down(center); slide(0.6f) }
        finger { slide(-1.2f) }
        assertEquals("右邊一次、換到左邊一次", 2, buzzes.size)
        finger { restAndLift() }
        assertEquals(listOf("稍後"), done)
        assertEquals(2, buzzes.size)
    }

    @Test
    fun longPressAndTrayButtonDoNotBuzz() {
        showCard()
        finger { down(center); advanceEventTime(1_000); up() }
        assertEquals(emptyList<String>(), done)
        assertEquals("長按沒有功能，也不震", 0, buzzes.size)
        // 滑一半停住露出動作區，再點按鈕。
        finger { down(center); slide(0.25f); restAndLift() }
        compose.onNode(hasTestTag("swipe-tray") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("完成"), done)
        assertEquals("按鈕不震", 0, buzzes.size)
    }

    @Test
    fun usesSystemTouchFeedbackWithoutVibratePermission() {
        lateinit var view: View
        compose.setContent {
            MissyTheme {
                view = LocalView.current
                Box(Modifier.testTag("host")) {
                    SwipeCard(onLeft = {}) { Box(Modifier.fillMaxWidth().height(96.dp)) }
                }
            }
        }
        compose.waitForIdle()
        finger { down(center); slide(-0.6f) }

        // 走 View 的觸覺回饋：手機的觸覺設定關掉時由系統擋下。
        assertEquals(HapticFeedbackConstants.CONFIRM, shadowOf(view).lastHapticFeedbackPerformed())
        val context = compose.activity
        val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
        assertFalse("不自己開震動器", shadowOf(vibrator).isVibrating)
        val permissions = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toList()
        assertTrue("權限清單讀得到", Manifest.permission.INTERNET in permissions)
        assertFalse("不要求震動權限", Manifest.permission.VIBRATE in permissions)
    }

    @Test
    fun realTodoCardBuzzes() {
        val base = catalogUi(T1StateId.D5)
        val draft = base.draft ?: error("D5 需要草稿")
        val todo = draft.todos.first()
        val ui = base.copy(draft = draft.copy(todos = listOf(todo), todoSync = emptyMap()))
        compose.setContent {
            MissyTheme {
                CompositionLocalProvider(LocalHapticFeedback provides phone) {
                    DraftScreen(ui, object : T1Actions {
                        override fun todoNudgeSeen(key: String): Boolean = true
                    })
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(todoCard(todo.id)).performScrollTo().performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(1, buzzes.size)
    }
}
