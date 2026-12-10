package com.toptomcruise.missy.v2.lint

import com.android.resources.ResourceFolderType
import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.ResourceXmlDetector
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.android.tools.lint.detector.api.XmlContext
import com.android.tools.lint.detector.api.XmlScanner
import java.util.EnumSet
import org.jetbrains.uast.UElement
import org.jetbrains.uast.ULiteralExpression
import org.w3c.dom.Element

/**
 * DESIGN.md §4 typesetting on every Kotlin string literal (evaluated value, so ` ` escapes count) and every
 * `<string>` / `<item>` in values XML.
 */
class MissyTypographyDetector : ResourceXmlDetector(), SourceCodeScanner, XmlScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(ULiteralExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitLiteralExpression(node: ULiteralExpression) {
            val text = node.value as? String ?: return
            problem(text)?.let { context.report(TYPOGRAPHY, node, context.getLocation(node), it) }
        }
    }

    override fun appliesTo(folderType: ResourceFolderType): Boolean = folderType == ResourceFolderType.VALUES

    override fun getApplicableElements(): Collection<String> = listOf("string", "item")

    override fun visitElement(context: XmlContext, element: Element) {
        problem(element.textContent.orEmpty())?.let {
            context.report(TYPOGRAPHY, element, context.getElementLocation(element), it)
        }
    }

    companion object {
        /** `·` touching an ordinary space or tab instead of U+00A0. */
        private val looseSeparator = Regex("""[ \t]·|·[ \t]""")
        /** A number followed by an ordinary space and a Chinese unit (`30 分鐘`). */
        private val looseUnit = Regex("""\d[ \t]+\p{IsHan}""")
        /** 「提案／報價」 may only break after `／`, so 提案 must be bound to it with U+2060. */
        private val unprotectedProposal = Regex("""提案／""")

        internal fun problem(text: String): String? = when {
            looseSeparator.containsMatchIn(text) ->
                "`·` 前後要用不換行空格 U+00A0（DESIGN §4）；改用 metaLine(…) 或寫成 \u00A0·\u00A0。"
            looseUnit.containsMatchIn(text) ->
                "數字與單位之間要用不換行空格 U+00A0（DESIGN §4，如 30\u00A0分鐘）；改用 numberWithUnit(…)。"
            unprotectedProposal.containsMatchIn(text) ->
                "「提案／報價」只允許在 `／` 後換行（DESIGN §4）；寫成 提案\u2060／報價。"
            else -> null
        }

        val TYPOGRAPHY: Issue = Issue.create(
            id = "MissyTypography",
            briefDescription = "Breakable space or unprotected wording in UI text",
            explanation = "DESIGN.md §4: `·` and number–unit pairs use U+00A0; 「提案／報價」 only breaks after `／`.",
            category = Category.TYPOGRAPHY,
            priority = 6,
            severity = Severity.ERROR,
            implementation = Implementation(
                MissyTypographyDetector::class.java,
                EnumSet.of(Scope.JAVA_FILE, Scope.RESOURCE_FILE),
                Scope.JAVA_FILE_SCOPE,
                Scope.RESOURCE_FILE_SCOPE,
            ),
        )
    }
}
