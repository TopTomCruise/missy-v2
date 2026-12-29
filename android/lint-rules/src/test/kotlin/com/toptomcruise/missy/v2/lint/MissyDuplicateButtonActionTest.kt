package com.toptomcruise.missy.v2.lint

import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.checks.infrastructure.TestFiles
import com.android.tools.lint.checks.infrastructure.TestLintTask
import com.android.tools.lint.checks.infrastructure.TestMode
import com.android.tools.lint.checks.infrastructure.TestResultChecker
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class MissyDuplicateButtonActionTest {
    private val sdkHome: File by lazy {
        val path = System.getProperty("missy.androidSdkDir")
        require(!path.isNullOrEmpty()) { "找不到 Android SDK，請設 ANDROID_HOME 或 local.properties 的 sdk.dir" }
        File(path)
    }

    private fun runLint(source: String): String {
        val stub = TestFiles.kotlin(
            "src/com/toptomcruise/missy/v2/designsystem/Buttons.kt",
            """
            package com.toptomcruise.missy.v2.designsystem
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            @Composable fun PrimaryPillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {}
            @Composable fun SecondaryPillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {}
            """.trimIndent(),
        )
        val runtime = TestFiles.kotlin(
            "src/androidx/compose/runtime/ComposeRuntime.kt",
            javaClass.getResource("/stubs/ComposeRuntime.kt.txt")!!.readText(),
        )
        val ui = TestFiles.kotlin(
            "src/androidx/compose/ui/ComposeUi.kt",
            javaClass.getResource("/stubs/ComposeUi.kt.txt")!!.readText(),
        )
        val target: TestFile = TestFiles.kotlin("src/com/toptomcruise/missy/v2/ui/Screen.kt", source)
        var output = ""
        TestLintTask.lint()
            .files(runtime, ui, stub, target)
            .issues(MissyDuplicateButtonActionDetector.ISSUE)
            .allowCompilationErrors()
            .sdkHome(sdkHome)
            .testModes(TestMode.DEFAULT)
            .run()
            .check(TestResultChecker { output = it })
        return output
    }

    @Test
    fun `diagnostic message names both buttons and the first button line`() {
        val output = runLint(
            """
            package com.toptomcruise.missy.v2.ui
            import androidx.compose.runtime.Composable
            import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
            import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
            @Composable
            fun Screen(onDone: () -> Unit) {
                PrimaryPillButton("開始使用", onClick = onDone)
                SecondaryPillButton("先跳過", onClick = onDone)
            }
            """.trimIndent(),
        )
        assertTrue("開始使用" in output, "Expected first button label in output:\n$output")
        assertTrue("先跳過" in output, "Expected second button label in output:\n$output")
        assertTrue("第 7 行" in output, "Expected first button line number in output:\n$output")
    }

    @Test
    fun `blank allow-duplicate-button reason explains reason is required`() {
        val output = runLint(
            """
            package com.toptomcruise.missy.v2.ui
            import androidx.compose.runtime.Composable
            import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
            import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
            @Composable
            fun Screen(onDone: () -> Unit) {
                PrimaryPillButton("開始使用", onClick = onDone)
                // allow-duplicate-button:
                SecondaryPillButton("先跳過", onClick = onDone)
            }
            """.trimIndent(),
        )
        assertTrue("必須寫明理由" in output, "Expected explicit blank-reason error message in output:\n$output")
        assertTrue("先跳過" in output, "Expected button label in output:\n$output")
    }

    @Test
    fun `ref and zero-arg lambda invocation match`() {
        val output = runLint(
            """
            package com.toptomcruise.missy.v2.ui
            import androidx.compose.runtime.Composable
            import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
            import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
            @Composable
            fun Screen(onDone: () -> Unit) {
                PrimaryPillButton("開始使用", onClick = onDone)
                SecondaryPillButton("先跳過", onClick = { onDone() })
            }
            """.trimIndent(),
        )
        assertTrue("MissyDuplicateButtonAction" in output, "Expected duplicate report, got:\n$output")
    }
}
