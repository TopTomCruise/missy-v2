package com.toptomcruise.missy.v2.lint

import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.checks.infrastructure.TestFiles
import com.android.tools.lint.checks.infrastructure.TestLintTask
import com.android.tools.lint.checks.infrastructure.TestMode
import com.android.tools.lint.checks.infrastructure.TestResultChecker
import com.android.tools.lint.detector.api.Issue
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Each issue has android/rule-fixtures/<IssueId>/violation/ (every line marked `expect: <IssueId>` must be reported,
 * and nothing else) and allowed/ (must be clean). Files keep their app-relative path so the package decides whether a
 * file is inside designsystem, exactly as in :app.
 */
class RuleFixturesTest {
    private val issues: List<Issue> = missyIssues
    private val fixtures = File(System.getProperty("missy.ruleFixtures") ?: "../rule-fixtures")

    /** SDK 位置由 Gradle 提供（見 build.gradle.kts）：沒有它就沒有可信的紅綠結果。 */
    private val sdkHome: File by lazy {
        val path = System.getProperty("missy.androidSdkDir")
        require(!path.isNullOrEmpty()) { "找不到 Android SDK，請設 ANDROID_HOME 或 local.properties 的 sdk.dir" }
        File(path)
    }

    @Test
    fun `every issue has fixtures and every fixture folder names an issue`() {
        val folders = fixtures.listFiles()?.filter { it.isDirectory }?.map { it.name }?.toSet().orEmpty()
        assertEquals(issues.map { it.id }.toSet(), folders)
    }

    @TestFactory
    fun `violation fixtures are red exactly on marked lines`(): List<DynamicTest> = issues.map { issue ->
        DynamicTest.dynamicTest(issue.id) {
            val dir = fixtures.resolve("${issue.id}/violation")
            val files = fixtureFiles(dir)
            val expected = files.flatMap { fixture ->
                fixture.source.lines().mapIndexedNotNull { index, line ->
                    marker.find(line)?.takeIf { it.groupValues[1] == issue.id }?.let { "${fixture.lintPath}:${index + 1}" }
                }
            }.toSortedSet()
            assertTrue(expected.isNotEmpty(), "${issue.id}: violation/ needs at least one `expect: ${issue.id}` line")
            assertEquals(expected, reported(issue, files), "${issue.id}: reported lines differ from markers")
        }
    }

    @TestFactory
    fun `allowed fixtures stay green`(): List<DynamicTest> = issues.map { issue ->
        DynamicTest.dynamicTest(issue.id) {
            val files = fixtureFiles(fixtures.resolve("${issue.id}/allowed"))
            assertTrue(files.isNotEmpty(), "${issue.id}: allowed/ needs at least one file")
            assertEquals(emptySet<String>(), reported(issue, files), "${issue.id}: false positives in allowed/")
        }
    }

    private class Fixture(val lintPath: String, val source: String)

    private fun fixtureFiles(dir: File): List<Fixture> =
        dir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.map { file ->
            val source = file.readText()
            val relative = file.relativeTo(dir).invariantSeparatorsPath
            val lintPath = when {
                file.extension == "kt" -> {
                    val pkg = packageLine.find(source)?.groupValues?.get(1)?.replace('.', '/') ?: ""
                    "src/${if (pkg.isEmpty()) "" else "$pkg/"}${file.name}"
                }
                "/res/" in "/$relative" -> "res/" + relative.substringAfter("res/")
                else -> error("unsupported fixture $relative")
            }
            Fixture(lintPath, source)
        }.toList()

    private fun testFile(fixture: Fixture): TestFile =
        if (fixture.lintPath.endsWith(".kt")) TestFiles.kotlin(fixture.lintPath, fixture.source)
        else TestFiles.xml(fixture.lintPath, fixture.source)

    /** Lines lint reports for [issue], limited to fixture files (stubs are not under test). */
    private fun reported(issue: Issue, files: List<Fixture>): Set<String> {
        val paths = files.map { it.lintPath }.toSet()
        var output = ""
        TestLintTask.lint()
            .files(*(stubs + files.map(::testFile)).toTypedArray())
            .issues(issue)
            .allowCompilationErrors()
            .sdkHome(sdkHome)
            .testModes(TestMode.DEFAULT)
            .run()
            .check(TestResultChecker { output = it })
        return reportLine.findAll(output)
            .filter { it.groupValues[3] == issue.id && it.groupValues[1] in paths }
            .map { "${it.groupValues[1]}:${it.groupValues[2]}" }
            .toSortedSet()
    }

    private val stubs: List<TestFile> by lazy {
        stubNames.map { name ->
            val source = javaClass.getResource("/stubs/$name.kt.txt")!!.readText()
            val pkg = packageLine.find(source)!!.groupValues[1].replace('.', '/')
            TestFiles.kotlin("src/$pkg/$name.kt", source)
        }
    }

    private companion object {
        val marker = Regex("""expect:\s*([A-Za-z]+)""")
        val packageLine = Regex("""(?m)^package\s+([\w.]+)""")
        val reportLine = Regex("""(?m)^(\S+?):(\d+): (?:Error|Warning|Information): .*\[(\w+)]$""")
        val stubNames = listOf(
            "ComposeRuntime", "ComposeUi", "ComposeUnit", "ComposeGeometry", "ComposeGraphics", "ComposeDraw",
            "ComposeText", "ComposeFoundation", "ComposeFoundationLayout", "ComposeAnimation", "ComposeMaterial3",
            "ComposePlatform", "ComposeShadow", "ComposeShape", "ComposeWindow", "ComposeRes", "CoroutinesFlow",
        )
    }
}
