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
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiVariable
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UBlockExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UIfExpression
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.ULiteralExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParenthesizedExpression
import org.jetbrains.uast.UPolyadicExpression
import org.jetbrains.uast.UPostfixExpression
import org.jetbrains.uast.UPrefixExpression
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.UReturnExpression
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.USwitchClauseExpression
import org.jetbrains.uast.USwitchExpression
import org.jetbrains.uast.UastBinaryOperator
import org.jetbrains.uast.UastPrefixOperator
import org.jetbrains.uast.skipParenthesizedExprDown
import org.jetbrains.uast.visitor.AbstractUastVisitor

/**
 * Ticket #552: two buttons that can appear together in the same screen scope must not invoke the same action.
 *
 * Scopes:
 * - Each `@Composable` function body (excluding `designsystem` definitions and `@Preview` / `@MissyPreviews`).
 * - Modal overlays (`MissyBottomSheet`, `MissyChatContainer`, `ModalBottomSheet`, `Dialog`, `AlertDialog`,
 *   `BasicAlertDialog`, `DropdownMenu`) form their own child scopes; their `onDismissRequest` is scrim/back
 *   dismissal and is never counted as a button.
 * - `MissyAlertDialog` is checked internally only when `dismissLabel != null` (`onConfirm` vs `onDismissRequest`).
 *
 * Known intentional omissions (preferring zero false positives over noisy heuristics):
 * - Generic `Modifier.clickable` rows/cards are not treated as buttons.
 * - Two differently named functions that happen to produce the same effect are out of scope (static check cannot know).
 * - Actions aliased through local `val action = { ... }` vs written inline `{ ... }` are not inlined.
 */
class MissyDuplicateButtonActionDetector : Detector(), SourceCodeScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UMethod::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitMethod(node: UMethod) {
            val pkg = context.uastFile?.packageName.orEmpty()
            if (pkg == DESIGN_SYSTEM_PACKAGE || pkg.startsWith("$DESIGN_SYSTEM_PACKAGE.")) return
            if (!isComposable(node) || isPreview(node)) return
            val body = node.uastBody ?: return
            val sourceLines = context.getContents()?.toString()?.lines().orEmpty()
            val collector = ScopeCollector(context, sourceLines, body)
            body.accept(collector)
            collector.checkAllScopes()
        }
    }

    private enum class AllowState { NONE, VALID, BLANK }

    private data class ButtonSpec(
        val actionParam: String,
        val labelParam: String? = null,
        val fixedLabel: String? = null,
    )

    private data class ButtonHit(
        val reportNode: UElement,
        val treeNode: UElement,
        val actionKey: String,
        val label: String,
        val displayAction: String,
        val allowState: AllowState,
    )

    private class ScreenScope(val root: UElement) {
        val buttons = mutableListOf<ButtonHit>()
    }

    private class ScopeCollector(
        private val context: JavaContext,
        private val sourceLines: List<String>,
        root: UElement,
    ) : AbstractUastVisitor() {
        private val scopeStack = ArrayDeque<ScreenScope>().apply { addLast(ScreenScope(root)) }
        val allScopes = mutableListOf(scopeStack.last())

        override fun visitClass(node: UClass): Boolean = true

        override fun visitMethod(node: UMethod): Boolean = true

        override fun visitCallExpression(node: UCallExpression): Boolean {
            val method = node.resolve() ?: return super.visitCallExpression(node)
            val pkg = context.evaluator.getPackage(method)?.qualifiedName ?: return super.visitCallExpression(node)
            val name = method.name.substringBefore('-')
            val key = pkg to name

            // MissyAlertDialog: separate modal window; compare confirm vs dismiss ONLY when dismissLabel != null.
            if (key == MISSY_ALERT_DIALOG) {
                checkAlertDialog(node, method)
                return true
            }

            // Other modal containers: separate window scope for content/actions; ignore scrim/back onDismissRequest.
            if (key in MODAL_CONTAINERS) {
                val childScope = ScreenScope(node)
                allScopes += childScope
                scopeStack.addLast(childScope)
                val mapping = context.evaluator.computeArgumentMapping(node, method)
                for (arg in node.valueArguments) {
                    if (mapping[arg]?.name in IGNORED_MODAL_PARAMS) continue
                    arg.accept(this)
                }
                scopeStack.removeLast()
                return true
            }

            // Known button composable.
            val spec = BUTTON_SPECS[key]
            if (spec != null) {
                val mapping = context.evaluator.computeArgumentMapping(node, method)
                val actionExpr = mapping.entries.firstOrNull { it.value.name == spec.actionParam }?.key
                if (actionExpr != null) {
                    val actionKey = normalizeAction(context, actionExpr)
                    if (actionKey != null) {
                        val label = extractLabel(spec, mapping.entries.firstOrNull { it.value.name == spec.labelParam }?.key)
                        val allow = allowState(context, sourceLines, node)
                        scopeStack.last().buttons += ButtonHit(
                            reportNode = node,
                            treeNode = node,
                            actionKey = actionKey,
                            label = label,
                            displayAction = formatAction(actionExpr),
                            allowState = allow,
                        )
                    }
                }
                return true
            }

            return super.visitCallExpression(node)
        }

        private fun checkAlertDialog(node: UCallExpression, method: PsiMethod) {
            val mapping = context.evaluator.computeArgumentMapping(node, method)
            val dismissLabel = mapping.entries.firstOrNull { it.value.name == "dismissLabel" }?.key
                ?.skipParenthesizedExprDown()
            if (dismissLabel == null || dismissLabel.isNullLiteral()) return
            val confirmExpr = mapping.entries.firstOrNull { it.value.name == "onConfirm" }?.key ?: return
            val dismissExpr = mapping.entries.firstOrNull { it.value.name == "onDismissRequest" }?.key ?: return
            val confirmKey = normalizeAction(context, confirmExpr) ?: return
            val dismissKey = normalizeAction(context, dismissExpr) ?: return
            if (confirmKey != dismissKey) return
            val confirmLabel = extractStringOrSource(
                mapping.entries.firstOrNull { it.value.name == "confirmLabel" }?.key,
                "確認",
            )
            val dismissLabelText = extractStringOrSource(dismissLabel, "取消")
            val allow = allowState(context, sourceLines, node)
            if (allow == AllowState.VALID) return
            val message = if (allow == AllowState.BLANK) {
                "allow-duplicate-button 必須寫明理由（對話框「$confirmLabel」與「$dismissLabelText」都呼叫 ${formatAction(confirmExpr)}）。"
            } else {
                "同一個對話框有兩顆按鈕做同一件事（「$confirmLabel」、「$dismissLabelText」，都呼叫 ${formatAction(confirmExpr)}）。" +
                    "真的要留兩顆，請在這一行或上一行加 // allow-duplicate-button: <理由>。"
            }
            context.report(ISSUE, node, context.getLocation(node), message)
        }

        fun checkAllScopes() {
            for (scope in allScopes) {
                val buttons = scope.buttons
                for (i in buttons.indices) {
                    val second = buttons[i]
                    val conflict = (0 until i).firstOrNull { j ->
                        val first = buttons[j]
                        first.actionKey == second.actionKey && !mutuallyExclusive(context, scope.root, first.treeNode, second.treeNode)
                    }?.let { buttons[it] } ?: continue

                    if (second.allowState == AllowState.BLANK) {
                        context.report(
                            ISSUE,
                            second.reportNode,
                            context.getLocation(second.reportNode),
                            "allow-duplicate-button 必須寫明理由（「${conflict.label}」與「${second.label}」都呼叫 ${second.displayAction}）。",
                        )
                        continue
                    }
                    if (conflict.allowState == AllowState.VALID || second.allowState == AllowState.VALID) continue
                    val firstLine = context.getLocation(conflict.reportNode).start?.line?.plus(1) ?: 0
                    context.report(
                        ISSUE,
                        second.reportNode,
                        context.getLocation(second.reportNode),
                        "同一個畫面有兩顆按鈕做同一件事（「${conflict.label}」第 $firstLine 行、「${second.label}」，都呼叫 ${second.displayAction}）。" +
                            "真的要留兩顆，請在這一行或上一行加 // allow-duplicate-button: <理由>。",
                    )
                }
            }
        }
    }

    companion object {
        private const val DESIGN_SYSTEM_PACKAGE = "com.toptomcruise.missy.v2.designsystem"
        private const val UI_PACKAGE = "com.toptomcruise.missy.v2.ui"
        private const val MATERIAL3 = "androidx.compose.material3"
        private const val MATERIAL = "androidx.compose.material"
        private const val COMPOSE_WINDOW = "androidx.compose.ui.window"
        private const val COMPOSABLE = "androidx.compose.runtime.Composable"
        private const val PREVIEW = "androidx.compose.ui.tooling.preview.Preview"
        private const val MISSY_PREVIEWS = "$DESIGN_SYSTEM_PACKAGE.MissyPreviews"

        private val MISSY_ALERT_DIALOG = DESIGN_SYSTEM_PACKAGE to "MissyAlertDialog"
        private val MODAL_CONTAINERS = setOf(
            DESIGN_SYSTEM_PACKAGE to "MissyBottomSheet",
            DESIGN_SYSTEM_PACKAGE to "MissyChatContainer",
            MATERIAL3 to "ModalBottomSheet",
            MATERIAL3 to "AlertDialog",
            MATERIAL3 to "BasicAlertDialog",
            MATERIAL3 to "DropdownMenu",
            MATERIAL to "AlertDialog",
            MATERIAL to "DropdownMenu",
            COMPOSE_WINDOW to "Dialog",
        )
        private val IGNORED_MODAL_PARAMS = setOf("onDismissRequest", "onBlockedDismiss", "onConfirm")
        private val LAMBDA_IT_OWNERS = setOf(
            "let", "also", "forEach", "map", "filter", "items", "withIndex",
        )

        private val ALLOW_COMMENT = Regex("""(?://|/\*)\s*allow-duplicate-button\s*:(.*?)(?:\*/|$)""")

        private val BUTTON_SPECS: Map<Pair<String, String>, ButtonSpec> = mapOf(
            (DESIGN_SYSTEM_PACKAGE to "PrimaryPillButton") to ButtonSpec("onClick", labelParam = "text"),
            (DESIGN_SYSTEM_PACKAGE to "SecondaryPillButton") to ButtonSpec("onClick", labelParam = "text"),
            (DESIGN_SYSTEM_PACKAGE to "SmallPillButton") to ButtonSpec("onClick", labelParam = "text"),
            (UI_PACKAGE to "T1IconButton") to ButtonSpec("onClick", labelParam = "description"),
            (UI_PACKAGE to "T1BackIcon") to ButtonSpec("onClick", fixedLabel = "返回"),
            (UI_PACKAGE to "T1MoreIcon") to ButtonSpec("onClick", labelParam = "description", fixedLabel = null),
            (UI_PACKAGE to "RecordPillButton") to ButtonSpec("onClick", labelParam = "text"),
            (UI_PACKAGE to "ReplySendButton") to ButtonSpec("onClick", fixedLabel = "送出"),
            (UI_PACKAGE to "GmailActionButton") to ButtonSpec("onClick", labelParam = "text"),
            (UI_PACKAGE to "GmailSmallActionButton") to ButtonSpec("onClick", labelParam = "text"),
            (UI_PACKAGE to "MoreRow") to ButtonSpec("onClick", labelParam = "label"),
            (MATERIAL3 to "Button") to ButtonSpec("onClick", fixedLabel = "Button"),
            (MATERIAL3 to "OutlinedButton") to ButtonSpec("onClick", fixedLabel = "OutlinedButton"),
            (MATERIAL3 to "FilledTonalButton") to ButtonSpec("onClick", fixedLabel = "FilledTonalButton"),
            (MATERIAL3 to "ElevatedButton") to ButtonSpec("onClick", fixedLabel = "ElevatedButton"),
            (MATERIAL3 to "FloatingActionButton") to ButtonSpec("onClick", fixedLabel = "FloatingActionButton"),
            (MATERIAL3 to "ExtendedFloatingActionButton") to ButtonSpec("onClick", fixedLabel = "ExtendedFloatingActionButton"),
            (MATERIAL3 to "IconButton") to ButtonSpec("onClick", fixedLabel = "IconButton"),
            (MATERIAL3 to "FilledTonalIconButton") to ButtonSpec("onClick", fixedLabel = "FilledTonalIconButton"),
            (MATERIAL3 to "OutlinedIconButton") to ButtonSpec("onClick", fixedLabel = "OutlinedIconButton"),
            (MATERIAL to "Button") to ButtonSpec("onClick", fixedLabel = "Button"),
            (MATERIAL to "OutlinedButton") to ButtonSpec("onClick", fixedLabel = "OutlinedButton"),
            (MATERIAL to "IconButton") to ButtonSpec("onClick", fixedLabel = "IconButton"),
        )

        private fun isComposable(method: UMethod): Boolean =
            method.uAnnotations.any { it.qualifiedName == COMPOSABLE }

        private fun isPreview(method: UMethod): Boolean =
            method.uAnnotations.any {
                it.qualifiedName == PREVIEW || it.qualifiedName == MISSY_PREVIEWS
            }

        private fun extractLabel(spec: ButtonSpec, arg: UExpression?): String {
            spec.fixedLabel?.let { return it }
            return extractStringOrSource(arg, spec.labelParam ?: "按鈕")
        }

        private fun extractStringOrSource(arg: UExpression?, fallback: String): String {
            val expr = arg?.skipParenthesizedExprDown() ?: return fallback
            val evaluated = expr.evaluate() as? String
            val literal = evaluated ?: (expr as? ULiteralExpression)?.value as? String
            return literal ?: expr.asSourceString().trim().trim('"').take(24).ifEmpty { fallback }
        }

        private fun formatAction(expr: UExpression): String =
            expr.asSourceString().replace(Regex("""\s+"""), " ").trim().take(60)

        private fun allowState(context: JavaContext, lines: List<String>, node: UElement): AllowState {
            val lineIndex = context.getLocation(node).start?.line ?: return AllowState.NONE
            var sawBlank = false
            val candidates = listOfNotNull(lines.getOrNull(lineIndex), lines.getOrNull(lineIndex - 1))
            for (line in candidates) {
                val match = ALLOW_COMMENT.find(line) ?: continue
                val reason = match.groupValues[1].trim()
                if (reason.length >= 2 && reason.any { it.isLetterOrDigit() }) {
                    return AllowState.VALID
                }
                sawBlank = true
            }
            return if (sawBlank) AllowState.BLANK else AllowState.NONE
        }

        private fun UExpression.isNullLiteral(): Boolean =
            this is ULiteralExpression && this.value == null

        // --- Action Normalization ---

        private fun normalizeAction(context: JavaContext, expression: UExpression): String? {
            val expr = expression.skipParenthesizedExprDown()
            if (expr is ULambdaExpression) {
                val stmts = lambdaStatements(expr)
                if (stmts.isEmpty()) return null
                return stmts.joinToString(";") { normalizeExpr(context, it) }
            }
            return normalizeExpr(context, expr).takeIf { it.isNotEmpty() }
        }

        private fun lambdaStatements(lambda: ULambdaExpression): List<UExpression> {
            val body = lambda.body.skipParenthesizedExprDown()
            val raw = if (body is UBlockExpression) body.expressions else listOf(body)
            return raw.map { stmt ->
                if (stmt is UReturnExpression && stmt.returnExpression != null) {
                    stmt.returnExpression!!.skipParenthesizedExprDown()
                } else {
                    stmt.skipParenthesizedExprDown()
                }
            }
        }

        private fun normalizeExpr(context: JavaContext, raw: UExpression): String {
            val expr = raw.skipParenthesizedExprDown()
            return when (expr) {
                is ULiteralExpression -> {
                    val v = expr.value
                    if (v == null) "lit:null" else "lit:${v::class.simpleName}:$v"
                }
                is USimpleNameReferenceExpression -> refKey(expr)
                is UCallableReferenceExpression -> {
                    val qual = expr.qualifierExpression?.let { normalizeExpr(context, it) }
                    val name = expr.callableName
                    if (qual != null) "$qual.$name" else "mref:$name"
                }
                is UQualifiedReferenceExpression -> {
                    val receiver = normalizeExpr(context, expr.receiver)
                    val selector = expr.selector
                    if (selector is UCallExpression && selector.valueArguments.isEmpty()) {
                        // Match `actions::save` with `{ actions.save() }` and `onDone` with `{ onDone.invoke() }`.
                        val methodName = selector.methodName ?: selector.methodIdentifier?.name.orEmpty()
                        if (methodName == "invoke") receiver else "$receiver.$methodName"
                    } else {
                        "$receiver.${normalizeExpr(context, selector)}"
                    }
                }
                is UCallExpression -> {
                    val methodName = expr.methodName ?: expr.methodIdentifier?.name.orEmpty()
                    val receiver = expr.receiver?.let { normalizeExpr(context, it) }
                    val args = normalizeCallArgs(context, expr)
                    val resolved = expr.resolve()
                    // Kotlin invoking a function variable (`onDone()` or `onDone.invoke()`): UAST resolves the method
                    // to `Function0.invoke` with `receiver = onDone` (or null receiver in older UAST).
                    val isFunctionInvoke = resolved?.name == "invoke" &&
                        resolved.containingClass?.qualifiedName?.startsWith("kotlin.jvm.functions.") == true
                    val effectiveName = if (isFunctionInvoke) expr.methodIdentifier?.name ?: methodName else methodName
                    if (args.isEmpty()) {
                        // Match `onDone` with `{ onDone() }` / `{ onDone.invoke() }` and `actions::save` with `{ actions.save() }`.
                        if (isFunctionInvoke) {
                            val rec = expr.receiver
                            if (receiver != null && receiver.startsWith("var:")) {
                                receiver
                            } else if (rec == null || rec is USimpleNameReferenceExpression || !rec.asSourceString().contains('.')) {
                                resolveVariableKeyByName(expr, effectiveName)
                            } else {
                                receiver ?: resolveVariableKeyByName(expr, effectiveName)
                            }
                        } else if (receiver != null) {
                            "$receiver.$effectiveName"
                        } else if (resolved != null && resolved.containingClass?.qualifiedName != null) {
                            "fn:${resolved.containingClass?.qualifiedName}.$effectiveName"
                        } else {
                            resolveVariableKeyByName(expr, effectiveName)
                        }
                    } else {
                        val target = if (receiver != null) "$receiver.$effectiveName" else "name:$effectiveName"
                        "$target($args)"
                    }
                }
                is UBinaryExpression -> {
                    val lhs = normalizeExpr(context, expr.leftOperand)
                    val rhs = normalizeExpr(context, expr.rightOperand)
                    "bin:${expr.operator.text}:$lhs:$rhs"
                }
                is UPrefixExpression -> "pre:${expr.operator.text}:${normalizeExpr(context, expr.operand)}"
                is UPostfixExpression -> "post:${expr.operator.text}:${normalizeExpr(context, expr.operand)}"
                is UPolyadicExpression -> "poly:${expr.operator.text}:${expr.operands.joinToString(",") { normalizeExpr(context, it) }}"
                is ULambdaExpression -> {
                    val stmts = lambdaStatements(expr)
                    "lambda:{${stmts.joinToString(";") { normalizeExpr(context, it) }}}"
                }
                else -> stripCommentsAndWhitespace(expr.asSourceString())
            }
        }

        private fun normalizeCallArgs(context: JavaContext, call: UCallExpression): String {
            if (call.valueArguments.isEmpty()) return ""
            val resolved = call.resolve()
            if (resolved != null) {
                val mapping = context.evaluator.computeArgumentMapping(call, resolved)
                if (mapping.isNotEmpty()) {
                    val paramIndex = resolved.parameterList.parameters.withIndex().associate { it.value to it.index }
                    return mapping.entries
                        .sortedBy { paramIndex[it.value] ?: Int.MAX_VALUE }
                        .joinToString(",") { (arg, param) -> "${param.name}=${normalizeExpr(context, arg)}" }
                }
            }
            return call.valueArguments.joinToString(",") { normalizeExpr(context, it) }
        }

        private fun refKey(node: USimpleNameReferenceExpression): String {
            val resolved = node.resolve()
            val name = node.identifier
            // Implicit `it` can resolve to a light parameter with offset 0 across different lambdas;
            // always anchor it to the enclosing lambda that accepts a parameter (skipping 0-arg `onClick = { ... }`).
            if (name == "it") {
                val lambdaOffset = findOwningLambdaOffset(node)
                if (lambdaOffset != null) return "it@$lambdaOffset"
            }
            if (resolved != null) {
                if (resolved is PsiParameter || resolved is PsiLocalVariable) {
                    return varKey(name, resolved)
                }
                if (resolved is PsiMethod) {
                    return "fn:${resolved.containingClass?.qualifiedName ?: ""}.${resolved.name}"
                }
            }
            return "name:$name"
        }

        private fun varKey(name: String, element: PsiElement): String {
            val offset = element.navigationElement?.textOffset ?: element.textOffset
            return if (offset > 0) "var:$name@$offset" else "name:$name"
        }

        /** Match `onDone()` with `onDone` by finding the enclosing method parameter or local variable of the same name. */
        private fun resolveVariableKeyByName(node: UElement, name: String): String {
            var cur = node.uastParent
            while (cur != null) {
                if (cur is UMethod) {
                    val param = cur.uastParameters.firstOrNull { it.name == name }
                    val psi = param?.javaPsi ?: param?.sourcePsi
                    if (psi != null) return varKey(name, psi)
                }
                cur = cur.uastParent
            }
            return "name:$name"
        }

        private fun findOwningLambdaOffset(node: UElement): Int? {
            var cur = node.uastParent
            while (cur != null) {
                if (cur is ULambdaExpression) {
                    val isParameterOwner = cur.valueParameters.isNotEmpty() ||
                        (cur.uastParent as? UCallExpression)?.methodName in LAMBDA_IT_OWNERS
                    if (isParameterOwner) {
                        return cur.sourcePsi?.textOffset ?: cur.hashCode()
                    }
                }
                cur = cur.uastParent
            }
            return null
        }

        private fun stripCommentsAndWhitespace(text: String): String =
            text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("""//[^\n]*"""), "")
                .replace(Regex("""\s+"""), "")

        // --- Branch Mutual Exclusion ---

        private fun mutuallyExclusive(context: JavaContext, root: UElement, a: UElement, b: UElement): Boolean {
            val pathA = ancestorPath(a, root)
            val pathB = ancestorPath(b, root)
            val minSize = minOf(pathA.size, pathB.size)
            var lcaIndex = -1
            for (i in 0 until minSize) {
                if (pathA[i] === pathB[i]) lcaIndex = i else break
            }
            if (lcaIndex < 0) return false
            val lca = pathA[lcaIndex]
            val childA = pathA.getOrNull(lcaIndex + 1) ?: return false
            val childB = pathB.getOrNull(lcaIndex + 1) ?: return false
            if (childA === childB) return false

            // 1. if / else (and nested else-if)
            if (lca is UIfExpression) {
                val aInThen = lca.thenExpression === childA
                val aInElse = lca.elseExpression === childA
                val bInThen = lca.thenExpression === childB
                val bInElse = lca.elseExpression === childB
                if ((aInThen && bInElse) || (aInElse && bInThen)) return true
            }

            // 2. when different clauses (in Kotlin UAST the LCA can be either USwitchExpression or its body UExpressionList)
            if (lca is USwitchExpression || lca.uastParent is USwitchExpression) {
                val clauseA = pathA.drop(lcaIndex + 1).firstOrNull { it is USwitchClauseExpression }
                val clauseB = pathB.drop(lcaIndex + 1).firstOrNull { it is USwitchClauseExpression }
                if (clauseA != null && clauseB != null && clauseA !== clauseB) return true
            }

            // 3. Same block: early return in if branch OR provably disjoint sibling ifs
            if (lca is UBlockExpression) {
                val stmts = lca.expressions
                val idxA = stmts.indexOfFirst { it === childA }
                val idxB = stmts.indexOfFirst { it === childB }
                if (idxA >= 0 && idxB >= 0 && idxA != idxB) {
                    val (firstIdx, firstPath, secondIdx, secondPath) = if (idxA < idxB) {
                        BranchInfo(idxA, pathA, idxB, pathB)
                    } else {
                        BranchInfo(idxB, pathB, idxA, pathA)
                    }
                    val firstStmt = stmts[firstIdx]
                    val secondStmt = stmts[secondIdx]
                    if (firstStmt is UIfExpression) {
                        val firstBranch = firstPath.getOrNull(lcaIndex + 2)
                        if (firstBranch === firstStmt.thenExpression && alwaysExits(firstStmt.thenExpression)) return true
                        if (firstBranch === firstStmt.elseExpression && alwaysExits(firstStmt.elseExpression)) return true
                    }
                    if (firstStmt is UIfExpression && secondStmt is UIfExpression) {
                        val firstInThen = firstPath.getOrNull(lcaIndex + 2) === firstStmt.thenExpression
                        val secondInThen = secondPath.getOrNull(lcaIndex + 2) === secondStmt.thenExpression
                        if (firstInThen && secondInThen && areDisjointConditions(context, firstStmt.condition, secondStmt.condition)) {
                            return true
                        }
                    }
                }
            }

            return false
        }

        private data class BranchInfo(val idx: Int, val path: List<UElement>, val otherIdx: Int, val otherPath: List<UElement>)

        private fun ancestorPath(node: UElement, root: UElement): List<UElement> {
            val path = mutableListOf<UElement>()
            var cur: UElement? = node
            while (cur != null) {
                path += cur
                if (cur === root) break
                cur = cur.uastParent
            }
            return path.asReversed()
        }

        private fun alwaysExits(expr: UExpression?): Boolean {
            val node = expr?.skipParenthesizedExprDown() ?: return false
            return when (node) {
                is UReturnExpression -> true
                is UBlockExpression -> node.expressions.any { alwaysExits(it) }
                is UIfExpression -> alwaysExits(node.thenExpression) && alwaysExits(node.elseExpression)
                else -> false
            }
        }

        private fun areDisjointConditions(context: JavaContext, rawA: UExpression, rawB: UExpression): Boolean {
            val termsA = expandConjuncts(rawA, depth = 2)
            val termsB = expandConjuncts(rawB, depth = 2)
            return termsA.any { a -> termsB.any { b -> areAtomicDisjoint(context, a, b) } }
        }

        private fun expandConjuncts(raw: UExpression, depth: Int): List<UExpression> {
            val expr = raw.skipParenthesizedExprDown()
            if (expr is UBinaryExpression && expr.operator == UastBinaryOperator.LOGICAL_AND) {
                return expandConjuncts(expr.leftOperand, depth) + expandConjuncts(expr.rightOperand, depth)
            }
            if (expr is UPolyadicExpression && expr.operator == UastBinaryOperator.LOGICAL_AND) {
                return expr.operands.flatMap { expandConjuncts(it, depth) }
            }
            if (depth > 0 && expr is USimpleNameReferenceExpression) {
                val init = findLocalValInitializer(expr)
                if (init != null) return listOf(expr) + expandConjuncts(init, depth - 1)
            }
            return listOf(expr)
        }

        private fun findLocalValInitializer(ref: USimpleNameReferenceExpression): UExpression? {
            val targetName = ref.identifier
            var cur = ref.uastParent
            while (cur != null) {
                if (cur is UBlockExpression) {
                    for (stmt in cur.expressions) {
                        if (stmt is org.jetbrains.uast.UDeclarationsExpression) {
                            for (decl in stmt.declarations) {
                                val localVar = decl as? org.jetbrains.uast.ULocalVariable ?: continue
                                if (localVar.name == targetName && (localVar.isFinal || localVar.sourcePsi?.text?.trimStart()?.startsWith("val ") == true)) {
                                    return localVar.uastInitializer
                                }
                            }
                        }
                    }
                }
                if (cur is UMethod) break
                cur = cur.uastParent
            }
            return null
        }

        private fun areAtomicDisjoint(context: JavaContext, rawA: UExpression, rawB: UExpression): Boolean {
            val a = rawA.skipParenthesizedExprDown()
            val b = rawB.skipParenthesizedExprDown()

            // c vs !c
            if (isNegationOf(context, a, b) || isNegationOf(context, b, a)) return true

            // Comparisons on the same expression
            if (a is UBinaryExpression && b is UBinaryExpression) {
                val opA = a.operator
                val opB = b.operator
                if (isEqualityOp(opA) && isEqualityOp(opB)) {
                    val leftA = normalizeExpr(context, a.leftOperand)
                    val rightA = normalizeExpr(context, a.rightOperand)
                    val leftB = normalizeExpr(context, b.leftOperand)
                    val rightB = normalizeExpr(context, b.rightOperand)

                    // x == y vs x != y (in either operand order)
                    if (opA != opB && ((leftA == leftB && rightA == rightB) || (leftA == rightB && rightA == leftB))) {
                        return true
                    }
                    // x == CONST_1 vs x == CONST_2
                    if (opA == UastBinaryOperator.EQUALS && opB == UastBinaryOperator.EQUALS) {
                        val eqA = extractConstComparison(context, a)
                        val eqB = extractConstComparison(context, b)
                        if (eqA != null && eqB != null && eqA.first == eqB.first && eqA.second != eqB.second) {
                            return true
                        }
                    }
                }
            }
            return false
        }

        private fun isNegationOf(context: JavaContext, maybeNeg: UExpression, other: UExpression): Boolean {
            if (maybeNeg !is UPrefixExpression || maybeNeg.operator != UastPrefixOperator.LOGICAL_NOT) return false
            return normalizeExpr(context, maybeNeg.operand) == normalizeExpr(context, other)
        }

        private fun isEqualityOp(op: UastBinaryOperator): Boolean =
            op == UastBinaryOperator.EQUALS || op == UastBinaryOperator.NOT_EQUALS

        private fun extractConstComparison(context: JavaContext, expr: UBinaryExpression): Pair<String, String>? {
            val lConst = constKey(expr.leftOperand)
            val rConst = constKey(expr.rightOperand)
            return when {
                lConst == null && rConst != null -> normalizeExpr(context, expr.leftOperand) to rConst
                lConst != null && rConst == null -> normalizeExpr(context, expr.rightOperand) to lConst
                else -> null
            }
        }

        private fun constKey(raw: UExpression): String? {
            val expr = raw.skipParenthesizedExprDown()
            if (expr is ULiteralExpression) {
                val v = expr.value
                return if (v == null) "null" else "lit:${v::class.simpleName}:$v"
            }
            val resolved: PsiElement? = when (expr) {
                is UQualifiedReferenceExpression -> expr.selector.let { (it as? USimpleNameReferenceExpression)?.resolve() }
                is USimpleNameReferenceExpression -> expr.resolve()
                else -> null
            }
            if (resolved is PsiEnumConstant) {
                return "enum:${resolved.containingClass?.qualifiedName}.${resolved.name}"
            }
            val evaluated = expr.evaluate()
            if (evaluated != null && (evaluated is String || evaluated is Number || evaluated is Boolean || evaluated is Char)) {
                return "const:${evaluated::class.simpleName}:$evaluated"
            }
            if (resolved is PsiField && resolved.hasModifierProperty("static") && resolved.hasModifierProperty("final")) {
                return "const:${resolved.containingClass?.qualifiedName}.${resolved.name}"
            }
            return null
        }

        val ISSUE: Issue = Issue.create(
            id = "MissyDuplicateButtonAction",
            briefDescription = "Two buttons on the same screen perform the same action",
            explanation = "Two simultaneously visible buttons must not call the same action. " +
                "If both are intentionally kept, add `// allow-duplicate-button: <reason>` on the button line or the line above it.",
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(MissyDuplicateButtonActionDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
