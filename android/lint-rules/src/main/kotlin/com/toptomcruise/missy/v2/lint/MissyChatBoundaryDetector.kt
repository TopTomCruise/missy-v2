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
import com.intellij.psi.PsiMember
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UFile
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.getContainingUFile

/**
 * Ticket #375: the components the conversation shows (and the screens share) follow the same rule.
 *
 * Ticket #374: the conversation with Missy only understands; what it does goes through the same action the screen
 * button uses. In the chat's UI files (`ui` package, name containing `Chat`) the data layer is closed except for the
 * conversation's own `data.chat` (its log and read-only cloud turn), so a new write path is red until someone adds it here on purpose. The brand card is the
 * brand list's row, so the chat may not assemble its own from `BrandMonogram`.
 */
class MissyChatBoundaryDetector : Detector(), SourceCodeScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(
        UCallExpression::class.java,
        USimpleNameReferenceExpression::class.java,
        UCallableReferenceExpression::class.java,
    )

    override fun createUastHandler(context: JavaContext): UElementHandler? {
        val file: UFile = context.uastFile ?: return null
        if (file.packageName != UI_PACKAGE || ("Chat" !in context.file.name && context.file.name !in SHARED_COMPONENTS)) return null
        return object : UElementHandler() {
            override fun visitCallExpression(node: UCallExpression) {
                if (node.methodName == "BrandMonogram") {
                    context.report(ISSUE, node, context.getLocation(node), "對話裡的品牌卡用品牌清單那一列（BrandRow），不要自己拼。")
                }
                check(node, node.resolve())
            }

            override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression) =
                check(node, node.resolve())

            override fun visitCallableReferenceExpression(node: UCallableReferenceExpression) = check(node, node.resolve())

            private fun check(node: UElement, target: PsiElement?) {
                val member = target as? PsiMember ?: return
                val owner = member.containingClass?.qualifiedName ?: return
                if (!owner.startsWith(DATA) || allowed(owner, member.name.orEmpty())) return
                context.report(
                    ISSUE, node, context.getLocation(node),
                    "對話程式只准聽懂和讀取；寫資料要走畫面按鈕用的同一個動作（T1Actions／BrandNameController）。",
                )
            }
        }
    }

    companion object {
        private const val UI_PACKAGE = "com.toptomcruise.missy.v2.ui"
        private const val DATA = "com.toptomcruise.missy.v2.data."
        private const val REPOSITORY = "${DATA}state.MissyRepository"

        /** Cards shown both in the conversation and on their own page: they draw and report taps, nothing else. */
        private val SHARED_COMPONENTS = setOf("ContactCard.kt", "DealRow.kt", "T1TodoRow.kt")

        /** Types that carry or check values only. */
        private val VALUE_TYPES = listOf(
            "${DATA}chat.",
            "${DATA}net.ProtoJson",
            "${DATA}net.ApiException",
            "${DATA}brand.BrandCreateResult",
            "${DATA}brand.BrandRenameResult",
            "${DATA}brand.BrandUndoResult",
            "${DATA}contact.Contact",
            "${DATA}contact.ContactCreateOutcome",
            "${DATA}contact.ContactDraft",
            "${DATA}contact.ContactOrigin",
            "${DATA}contact.ContactRules",
            // 票 #577：歸品牌的結果值（歸好／衝突／失敗）；寫入動作由 T1Presenter 交給對話，不在這裡開。
            "${DATA}deal.ChatBrandMove",
            "${DATA}deal.DealPhase",
            "${DATA}deal.DealWriteResult",
            "${DATA}draft.TodoActionAvailability",
            "${DATA}state.DealDataState",
            // 票 #521：改期限的結果值（成功／衝突／找不到／失敗），不是寫入入口。
            "${DATA}state.TodoDueWriteResult",
        )
        private val REPOSITORY_READS = setOf("getChat", "chat")

        /** Ticket #421/#540, reads only: private recordings, cited record presence, and MEDDIC facet labels. */
        private val CHAT_READS = setOf("chatHiddenRecordings", "chatSourceThere", "chatMeddicFacets")

        private fun allowed(owner: String, name: String): Boolean =
            VALUE_TYPES.any { if (it.endsWith(".")) owner.startsWith(it) else owner == it || owner.startsWith("$it.") } ||
                (owner == REPOSITORY && name in REPOSITORY_READS) ||
                (owner == "${REPOSITORY}TodoChatKt" && name in CHAT_READS)

        val ISSUE: Issue = Issue.create(
            id = "MissyChatBoundary",
            briefDescription = "Chat code reaching past the shared actions",
            explanation = "The chat only understands; every write goes through the action the screen button uses, " +
                "and its brand card is the brand list's row.",
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(MissyChatBoundaryDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
