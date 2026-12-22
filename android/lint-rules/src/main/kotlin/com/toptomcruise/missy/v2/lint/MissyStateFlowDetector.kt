package com.toptomcruise.missy.v2.lint

import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiMember
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UPolyadicExpression
import org.jetbrains.uast.UPostfixExpression
import org.jetbrains.uast.UPrefixExpression
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.UastBinaryOperator
import org.jetbrains.uast.UastPostfixOperator
import org.jetbrains.uast.UastPrefixOperator
import org.jetbrains.uast.skipParenthesizedExprDown

/**
 * A `MutableStateFlow` stepped from its own value (`x.value++`, `x.value += n`, `x.value = x.value + n`) is a read
 * followed by a write: two writers reading the same old value move it once, so a redraw signal goes missing
 * (issue #317). The flow is recognised by its resolved type, so an alias or an implicit receiver reads the same.
 * Not seen: a value first copied into a local (`val old = x.value; x.value = old + 1`).
 */
class MissyStateFlowDetector : Detector(), SourceCodeScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> =
        listOf(UBinaryExpression::class.java, UPrefixExpression::class.java, UPostfixExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitBinaryExpression(node: UBinaryExpression) {
            val flow = flowOfValue(context, node.leftOperand) ?: return
            val stepped = when (node.operator) {
                UastBinaryOperator.PLUS_ASSIGN, UastBinaryOperator.MINUS_ASSIGN -> true
                UastBinaryOperator.ASSIGN -> stepsFrom(context, node.rightOperand, flow)
                else -> false
            }
            if (stepped) report(node)
        }

        override fun visitPrefixExpression(node: UPrefixExpression) {
            if ((node.operator == UastPrefixOperator.INC || node.operator == UastPrefixOperator.DEC) &&
                flowOfValue(context, node.operand) != null
            ) {
                report(node)
            }
        }

        override fun visitPostfixExpression(node: UPostfixExpression) {
            if ((node.operator == UastPostfixOperator.INC || node.operator == UastPostfixOperator.DEC) &&
                flowOfValue(context, node.operand) != null
            ) {
                report(node)
            }
        }

        private fun report(node: UExpression) = context.report(
            SELF_WRITE, node, context.getLocation(node),
            "MutableStateFlow 拿自己的舊值加減再寫回去，兩邊同時寫會少算一次；版號用 bumpRevision()，其他用 update { }。",
        )
    }

    companion object {
        private const val MUTABLE_STATE_FLOW = "kotlinx.coroutines.flow.MutableStateFlow"
        private val FLOW_CLASSES = setOf(MUTABLE_STATE_FLOW, "kotlinx.coroutines.flow.StateFlow")
        private val STEP_OPERATORS = setOf(UastBinaryOperator.PLUS, UastBinaryOperator.MINUS)
        private val STEP_FUNCTIONS = setOf("plus", "minus", "inc", "dec")

        /** Which flow `<flow>.value` (or a bare `value` on an implicit receiver) belongs to; null if it is not one. */
        private fun flowOfValue(context: JavaContext, expression: UExpression): String? {
            val node = expression.skipParenthesizedExprDown()
            if (node is UQualifiedReferenceExpression) {
                if ((node.selector as? USimpleNameReferenceExpression)?.identifier != "value") return null
                val type = context.evaluator.getTypeClass(node.receiver.getExpressionType()) ?: return null
                if (!context.evaluator.inheritsFrom(type, MUTABLE_STATE_FLOW, false)) return null
                return node.receiver.asSourceString().removePrefix("this.")
            }
            if (node !is USimpleNameReferenceExpression || node.identifier != "value") return null
            val target = node.resolve()
            val owner = MissyDesignSystemDetector.ownerClass(target)
                ?: (target as? PsiMember)?.containingClass?.qualifiedName
            return "this".takeIf { owner in FLOW_CLASSES }
        }

        /** `flow.value + n`, `n + flow.value`, `flow.value.inc()` and chains of them. */
        private fun stepsFrom(context: JavaContext, expression: UExpression, flow: String): Boolean {
            val node = expression.skipParenthesizedExprDown()
            fun reads(part: UExpression) = flowOfValue(context, part) == flow || stepsFrom(context, part, flow)
            return when {
                node is UPolyadicExpression -> node.operator in STEP_OPERATORS && node.operands.any(::reads)
                node is UQualifiedReferenceExpression ->
                    (node.selector as? UCallExpression)?.methodName in STEP_FUNCTIONS && reads(node.receiver)
                else -> false
            }
        }

        val SELF_WRITE: Issue = Issue.create(
            id = "MissyStateFlowSelfWrite",
            briefDescription = "MutableStateFlow stepped from its own value without an atomic update",
            explanation = "Two writers reading the same old value lose one step. Use bumpRevision() or update { }.",
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(MissyStateFlowDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
