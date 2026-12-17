package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #145：T3 前拿掉所有可按的寄出入口。
 * 掃過 catalog 每個狀態與逐項處理的信稿卡，畫面不能出現寄出按鈕、寄出面板、已寄出／待查假狀態或只為假寄出存在的文案。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class NoSendEntryTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val ui = mutableStateOf(catalogUi(T1StateId.A0))
    private val tag = mutableStateOf("t1:A0")
    private val generation = mutableIntStateOf(0)

    private val sendEntryLabels = setOf("寄出", "核對寄出", "確認寄出", "寄出中", "寄出中…")
    private val sendCopyFragments = listOf(
        "寄出這封信",
        "確認寄出",
        "寄出中",
        "寄出功能會在 T3",
        "沒有網路，連上網路才能寄出",
        "收件人還沒有 Email，補上才能寄出",
        "核對後才寄出",
        "已寄出",
        "寄送結果待查",
        "這封可能已寄出",
    )

    private fun normalize(raw: String) = raw.replace("\u2060", "").replace("\u00A0", " ").trim()

    private fun scan(screen: T1Ui, screenTag: String, label: String, done: MutableList<String>) {
        ui.value = screen
        tag.value = screenTag
        generation.intValue++
        compose.awaitScreen(hasTestTag(screenTag))
        compose.waitForIdle()
        val nodes = compose.onAllNodes(SemanticsMatcher("所有節點") { true }).fetchSemanticsNodes()
        nodes.forEach { node ->
            val labels = (
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { normalize(it.text) } +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().map(::normalize)
                ).filter { it.isNotEmpty() }
            if (node.config.getOrNull(SemanticsActions.OnClick) != null) {
                labels.filter { it in sendEntryLabels }.forEach { text ->
                    done += "$label｜還有可按的寄出入口「$text」"
                }
            }
            labels.forEach { text ->
                sendCopyFragments.filter { text.contains(it) }.forEach { fragment ->
                    done += "$label｜畫面還有寄出相關文字「$fragment」：$text"
                }
            }
            node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().forEach { action ->
                val actionLabel = normalize(action.label)
                if (actionLabel.contains("寄出")) done += "$label｜滑動手勢還有寄出入口「$actionLabel」"
            }
        }
    }

    @Test
    fun noScreenOffersASendEntryOrFakeSendState() {
        val removedSendStates = setOf("D14", "D15", "D16", "D17", "D18")
        val remainingSendStates = T1StateId.entries.map { it.name }.filter { it in removedSendStates }
        assertTrue("catalog 還留著寄出示意狀態：$remainingSendStates", remainingSendStates.isEmpty())

        compose.setContent {
            key(generation.intValue) { T1CatalogScreen(ui.value, testTag = tag.value) }
        }
        val failures = mutableListOf<String>()
        T1StateId.entries.forEach { id ->
            scan(catalogUi(id), "t1:${id.name}", id.name, failures)
        }
        // 逐項處理的第 6 件是信稿卡（2 待查 + 3 待辦 + 1 封 email）。
        scan(catalogUi(T1StateId.FP).copy(pagerIndex = 5), "t1:FP-mail", "FP-mail", failures)

        val report = java.io.File("build/reports/no-send-entry-failures.txt").apply {
            parentFile?.mkdirs()
            writeText(failures.joinToString("\n"), Charsets.UTF_8)
        }
        assertTrue("畫面還有寄出入口（詳見 ${report.absolutePath}）：\n${failures.joinToString("\n")}", failures.isEmpty())
    }
}
