package com.toptomcruise.missy.v2.lint

import com.android.resources.ResourceFolderType
import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.ConstantEvaluator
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
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.ULiteralExpression
import org.jetbrains.uast.UPolyadicExpression
import org.jetbrains.uast.UastBinaryOperator
import org.jetbrains.uast.expressions.UInjectionHost
import org.w3c.dom.Element

/**
 * DESIGN.md §4 typesetting on every Kotlin string (a whole template or `+` concatenation is evaluated at once:
 * escapes are decoded, constants are inlined and a numeric `$value` stands in as a digit) and on every `<string>` /
 * `<item>` in values XML after Android's own unescaping (`\u0020`, quotes).
 */
class MissyTypographyDetector : ResourceXmlDetector(), SourceCodeScanner, XmlScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> =
        listOf(ULiteralExpression::class.java, UPolyadicExpression::class.java, UBinaryExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitLiteralExpression(node: ULiteralExpression) = check(node)
        override fun visitPolyadicExpression(node: UPolyadicExpression) = check(node)
        override fun visitBinaryExpression(node: UBinaryExpression) = check(node)

        /** Only the outermost text expression is checked, so a template is judged as the string it produces. */
        private fun check(node: UExpression) {
            val parent = node.uastParent as? UExpression
            if (parent != null && isText(parent)) return
            if (node !is ULiteralExpression && !isText(node)) return
            val text = textValue(node) ?: return
            problem(text)?.let { context.report(TYPOGRAPHY, node, context.getLocation(node), it) }
        }
    }

    override fun appliesTo(folderType: ResourceFolderType): Boolean = folderType == ResourceFolderType.VALUES

    override fun getApplicableElements(): Collection<String> = listOf("string", "item")

    override fun visitElement(context: XmlContext, element: Element) {
        problem(androidString(element.textContent.orEmpty()))?.let {
            context.report(TYPOGRAPHY, element, context.getElementLocation(element), it)
        }
    }

    companion object {
        private val NBSP = Char(0xA0)
        private val BACKSLASH = Char(92)
        /** Stands in for a non-constant, non-numeric `$value`: some text whose content is unknown. */
        private val UNKNOWN = Char(0xFFFC).toString()
        private val NUMBER_TYPES = setOf(
            "int", "long", "short", "byte", "float", "double",
            "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte", "java.lang.Float", "java.lang.Double",
        )

        /**
         * A breakable space touching `·` (`A · B`): the metadata separator written with ordinary spaces. A `·` with no
         * space at all (`安娜·李`) is a name interpunct or compact join, not a separator lint can tell apart, so it passes.
         */
        private val looseSeparator = Regex("""[\s　]·|·[\s　]""")
        /**
         * A number, an ordinary space, then a unit (`30 分鐘`, `30 min`, `5 MB`). Units are listed rather than "any Han
         * character", so `Android 15 已連線` is not mistaken for a number and its unit.
         */
        private val looseUnit = Regex(
            """\d[ \t]+(?:(?:秒|分鐘|分|小時|天|日|週|周|個月|月|年|次|件|封|則|筆|位|人|個|家|元|萬|億|張|頁|通|場|項|公里|公尺|公斤)|(?:ms|s|secs?|mins?|minutes?|seconds?|h|hrs?|hours?|days?|kb|mb|gb|tb|km|m|cm|mm|kg|g|%)(?![\p{L}\d]))""",
            RegexOption.IGNORE_CASE,
        )
        /** 「提案／報價」 may only break after `／`, so 提案 must be bound to it with U+2060. */
        private val unprotectedProposal = Regex("""提案／""")

        internal fun problem(text: String): String? = when {
            looseSeparator.containsMatchIn(text) ->
                "`·` 前後都要用不換行空格 U+00A0（DESIGN §4）；改用 metaLine(…)。"
            looseUnit.containsMatchIn(text) ->
                "數字與單位之間要用不換行空格 U+00A0（DESIGN §4，如 30 分鐘）；改用 numberWithUnit(…)。"
            unprotectedProposal.containsMatchIn(text) ->
                "「提案／報價」只允許在 `／` 後換行（DESIGN §4）；提案與／之間要加 U+2060。"
            else -> null
        }

        private fun isText(node: UExpression): Boolean =
            node is UInjectionHost ||
                (node is UPolyadicExpression && node.operator == UastBinaryOperator.PLUS &&
                    node.getExpressionType()?.canonicalText == "java.lang.String")

        private fun textValue(node: UExpression): String? = when {
            node is ULiteralExpression -> node.value?.toString()
            isText(node) -> (node as UPolyadicExpression).operands.joinToString("") { textValue(it) ?: UNKNOWN }
            else -> ConstantEvaluator.evaluate(null, node)?.toString()
                ?: if (node.getExpressionType()?.canonicalText in NUMBER_TYPES) "0" else UNKNOWN
        }

        /**
         * The string Android builds from a values entry: outside quotes a run of raw whitespace (a line break included)
         * folds to one space, quotes are dropped, and `\uXXXX`, `\n`, `\t` and `\x` are decoded.
         */
        internal fun androidString(raw: String): String {
            val out = StringBuilder(raw.length)
            var quoted = false
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '"') {
                    quoted = !quoted
                    i++
                } else if (!quoted && c.isWhitespace() && c != NBSP) {
                    out.append(' ')
                    while (i < raw.length && raw[i].isWhitespace() && raw[i] != NBSP) i++
                } else if (c != BACKSLASH || i + 1 >= raw.length) {
                    out.append(c)
                    i++
                } else {
                    val next = raw[i + 1]
                    val code = if (next == 'u' && i + 6 <= raw.length) raw.substring(i + 2, i + 6).toIntOrNull(16) else null
                    when {
                        code != null -> { out.append(Char(code)); i += 6 }
                        next == 'n' -> { out.append(Char(10)); i += 2 }
                        next == 't' -> { out.append(Char(9)); i += 2 }
                        else -> { out.append(next); i += 2 }
                    }
                }
            }
            return out.toString()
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
