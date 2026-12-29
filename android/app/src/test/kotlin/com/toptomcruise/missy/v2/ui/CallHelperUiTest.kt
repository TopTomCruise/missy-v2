package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #183 設定與通話自動錄音 Compose：正在確認只留一個重查入口、未安裝只給唯一主動作、
 * 兩個說明面板真的開得起來也關得掉；文字與資料都走 T1CatalogApp 的同一份投影。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallHelperUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    @Test
    fun checkingShowsOneRecheckEntryAndNoZeroSegments() {
        val recorder = Recorder()
        show(T1StateId.H3, recorder)

        compose.onNodeWithTag("call-helper-status-card").assertIsDisplayed()
        compose.onNodeWithTag("call-helper-title").assertTextIs("正在確認")
        compose.onNodeWithTag("call-helper-body").assertTextIs("正在確認手機上的通話錄音助手，請稍等。")
        compose.onNodeWithTag("call-helper-pending").assertTextIs("正在確認")
        compose.onNodeWithTag("call-helper-last").assertTextIs("正在確認")

        compose.onAllNodes(hasTextPart("0 段")).assertCountEquals(0)
        compose.onAllNodes(hasTextPart("可用")).assertCountEquals(0)
        compose.onAllNodes(hasClickAction() and hasTextPart("重新確認")).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription("重新確認助手狀態")).assertCountEquals(0)

        compose.onNodeWithTag("call-helper-action").performClick()
        compose.waitForIdle()
        assertEquals(listOf("recheckCallHelper"), recorder.calls)
    }

    @Test
    fun notInstalledHasOnlyDownloadAsPrimaryAndShowsHonestPlaceholders() {
        val recorder = Recorder()
        show(T1StateId.H4, recorder)

        compose.onNodeWithTag("call-helper-title").assertTextIs("還沒安裝助手")
        compose.onNodeWithTag("call-helper-body").assertTextIs("安裝 Missy 通話錄音助手後，通話結束會自動交給 Missy。")
        compose.onNodeWithTag("call-helper-action").assertTextIs("下載助手")
        compose.onNodeWithTag("call-helper-pending").assertTextIs("尚未開始")
        compose.onNodeWithTag("call-helper-last").assertTextIs("還沒有交接")
        listOf("PHONE", "LINE_CALL", "CLOUD_PBX", "GOOGLE_MEET").forEach { kind ->
            compose.onNodeWithTag("call-helper-source-$kind").assertTextIs("尚未安裝")
        }
        compose.onAllNodes(hasTextPart("可用")).assertCountEquals(0)
        compose.onNodeWithTag("call-helper-action").performClick()
        compose.waitForIdle()
        assertEquals(listOf("openCallHelperDownloadNotice"), recorder.calls)
    }

    @Test
    fun downloadNoticePanelOpensWithApprovedCopyAndCloses() {
        val state = mutableStateOf(catalogUi(T1StateId.H4))
        val actions = PanelActions(state)
        compose.setContent { T1CatalogScreen(state.value, actions = actions) }
        compose.waitForIdle()

        compose.onNodeWithTag("call-helper-action").performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        waitForTag("call-helper-sheet-body")
        compose.onAllNodes(hasTextPart("V2 版錄音助手尚未開放下載。")).assertCountEquals(1)
        assertEquals(1, actions.opened)

        compose.onNodeWithTag("call-helper-sheet-close").performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("call-helper-sheet-body")).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(1, actions.dismissed)
        assertEquals(1, actions.opened)
    }

    @Test
    fun updateNoticePanelOpensWithApprovedCopyAndCloses() {
        val state = mutableStateOf(catalogUi(T1StateId.H6))
        val actions = PanelActions(state)
        compose.setContent { T1CatalogScreen(state.value, actions = actions) }
        compose.waitForIdle()
        compose.onNodeWithTag("call-helper-pending").assertTextIs("更新後顯示")
        compose.onNodeWithTag("call-helper-last").assertTextIs("今天 13:40")
        compose.onNodeWithTag("call-helper-source-PHONE").assertTextIs("更新後顯示")
        compose.onNodeWithTag("call-helper-action").assertTextIs("更新助手")

        compose.onNodeWithTag("call-helper-action").performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        waitForTag("call-helper-sheet-body")
        compose.onAllNodes(hasTextPart("V2 版錄音助手尚未提供更新下載。")).assertCountEquals(1)
        assertEquals(1, actions.opened)

        compose.onNodeWithTag("call-helper-sheet-close").performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("call-helper-sheet-body")).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(1, actions.dismissed)
        assertEquals(1, actions.opened)
    }

    @Test
    fun readyAndReportedUnavailableShowRealReportedNumbersAndActions() {
        val recorder = Recorder()
        val state = mutableStateOf(T1StateId.H8)
        showSwitching(state, recorder)

        compose.onNodeWithTag("call-helper-title").assertTextIs("可用")
        compose.onNodeWithTag("call-helper-body").assertTextIs("通話結束後自動交給 Missy。")
        compose.onNodeWithTag("call-helper-pending").assertTextIs("0 段")
        compose.onNodeWithTag("call-helper-last").assertTextIs("今天 14:20")
        compose.onNodeWithTag("call-helper-source-PHONE").assertTextIs("已開啟")
        compose.onNodeWithTag("call-helper-source-LINE_CALL").assertTextIs("已開啟")
        compose.onNodeWithTag("call-helper-source-CLOUD_PBX").assertTextIs("未開啟")
        compose.onNodeWithTag("call-helper-action").assertTextIs("開啟助手")
        compose.onNodeWithTag("call-helper-action").performClick()
        compose.waitForIdle()
        assertEquals(listOf("openCallHelperApp"), recorder.calls)

        state.value = T1StateId.H7
        compose.waitForIdle()
        waitForTag("call-helper-status-card")
        compose.onNodeWithTag("call-helper-title").assertTextIs("助手目前無法使用")
        compose.onNodeWithTag("call-helper-body").assertTextIs("手機重新開機後，助手還沒重新連上。開啟助手重新連線後再回來。")
        compose.onNodeWithTag("call-helper-pending").assertTextIs("2 段")
        compose.onNodeWithTag("call-helper-source-PHONE").assertTextIs("已開啟")
        compose.onNodeWithTag("call-helper-action").assertTextIs("開啟助手修復")
    }

    @Test
    fun untrustedAndUnreadableOnlyOfferRecheckAndNeverFakeAvailable() {
        val recorder = Recorder()
        val state = mutableStateOf(T1StateId.H9)
        showSwitching(state, recorder)

        compose.onNodeWithTag("call-helper-title").assertTextIs("助手目前無法使用")
        compose.onNodeWithTag("call-helper-body").assertTextIs("無法確認助手來源，請確認安裝的是 V2 版錄音助手。")
        compose.onNodeWithTag("call-helper-pending").assertTextIs("無法確認")
        compose.onNodeWithTag("call-helper-source-PHONE").assertTextIs("無法確認")
        compose.onAllNodes(hasClickAction() and hasTextPart("重新確認")).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription("重新確認助手狀態")).assertCountEquals(0)
        compose.onAllNodes(hasTextPart("可用")).assertCountEquals(0)

        state.value = T1StateId.H10
        compose.waitForIdle()
        waitForTag("call-helper-status-card")
        compose.onNodeWithTag("call-helper-body").assertTextIs("讀不到助手狀態，請重新確認。")
        compose.onNodeWithTag("call-helper-pending").assertTextIs("讀不到")
        compose.onNodeWithTag("call-helper-source-PHONE").assertTextIs("讀不到")
        compose.onAllNodes(hasClickAction() and hasTextPart("重新確認")).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription("重新確認助手狀態")).assertCountEquals(0)
        compose.onAllNodes(hasTextPart("已停止")).assertCountEquals(0)
        compose.onAllNodes(hasTextPart("重新開機")).assertCountEquals(0)
        compose.onNodeWithTag("call-helper-action").performClick()
        compose.waitForIdle()
        assertEquals(listOf("recheckCallHelper"), recorder.calls)
    }

    @Test
    fun settingsRowCarriesSummaryAndOpensCallRecordingPage() {
        val recorder = Recorder()
        val state = mutableStateOf(T1StateId.H1)
        showSwitching(state, recorder)
        compose.onNodeWithTag("settings-call-helper").assertIsDisplayed()
        compose.onNodeWithTag("settings-call-helper-summary", useUnmergedTree = true).assertTextIs("正在確認")

        state.value = T1StateId.H2
        compose.waitForIdle()
        waitForTag("settings-call-helper")
        compose.onNodeWithTag("settings-call-helper-summary", useUnmergedTree = true).assertTextIs("可用")
        compose.onNodeWithTag("settings-call-helper").performClick()
        compose.waitForIdle()
        assertEquals(listOf("openCallHelperPage"), recorder.calls)
    }

    @Test
    fun fourSourcesStayInApprovedOrder() {
        val recorder = Recorder()
        show(T1StateId.H8, recorder)
        val nodes = listOf("PHONE", "LINE_CALL", "CLOUD_PBX", "GOOGLE_MEET")
            .map { compose.onNodeWithTag("call-helper-source-$it").fetchSemanticsNode().boundsInRoot.top }
        assertTrue("來源順序必須是 電話→LINE 通話→雲端分機→Google Meet：$nodes", nodes == nodes.sorted())
    }

    @Test
    fun skippedCallsEntryIsAlwaysVisibleAndOpensSkippedListEvenWhenEmpty() {
        val recorder = Recorder()
        show(T1StateId.H8, recorder)

        compose.onNodeWithTag("call-helper-skipped").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("call-helper-skipped", useUnmergedTree = true)
            .let { compose.onAllNodes(hasTextPart("已略過的通話")).assertCountEquals(1) }
        compose.onNodeWithTag("call-helper-skipped").performClick()
        compose.waitForIdle()
        assertEquals(listOf("openSkippedCalls"), recorder.calls)
    }

    private fun show(id: T1StateId, actions: Recorder) {
        compose.setContent { T1CatalogApp(id, actions = actions) }
        compose.waitForIdle()
    }

    private fun showSwitching(state: androidx.compose.runtime.MutableState<T1StateId>, actions: Recorder) {
        compose.setContent {
            key(state.value) { T1CatalogApp(state.value, actions = actions) }
        }
        compose.waitForIdle()
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun hasTextPart(text: String) = SemanticsMatcher("text contains $text") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        values.any { normalize(it).contains(normalize(text)) }
    }

    private fun normalize(text: String): String = text.replace('\u00A0', ' ').replace("\u2060", "").replace("\n", "")

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTextIs(expected: String) {
        val actual = fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
            .orEmpty().joinToString("") { normalize(it.text) }
        assertEquals(expected, actual)
    }

    private class Recorder : T1Actions {
        val calls = mutableListOf<String>()
        override fun recheckCallHelper() {
            calls += "recheckCallHelper"
        }

        override fun openCallHelperApp() {
            calls += "openCallHelperApp"
        }

        override fun openCallHelperDownloadNotice() {
            calls += "openCallHelperDownloadNotice"
        }

        override fun openCallHelperUpdateNotice() {
            calls += "openCallHelperUpdateNotice"
        }

        override fun openCallHelperPage() {
            calls += "openCallHelperPage"
        }

        override fun dismissCallHelperSheet() {
            calls += "dismissCallHelperSheet"
        }

        override fun openSkippedCalls() {
            calls += "openSkippedCalls"
        }
    }

    private class PanelActions(private val state: androidx.compose.runtime.MutableState<T1Ui>) : T1Actions {
        var opened = 0
        var dismissed = 0

        override fun openCallHelperDownloadNotice() {
            opened++
            state.value = state.value.copy(callHelperSheet = CallHelperSheetKind.DOWNLOAD_NOTICE)
        }

        override fun openCallHelperUpdateNotice() {
            opened++
            state.value = state.value.copy(callHelperSheet = CallHelperSheetKind.UPDATE_NOTICE)
        }

        override fun dismissCallHelperSheet() {
            dismissed++
            state.value = state.value.copy(callHelperSheet = null)
        }
    }
}
