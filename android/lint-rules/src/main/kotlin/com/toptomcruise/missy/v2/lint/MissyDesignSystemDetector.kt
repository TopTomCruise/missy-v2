package com.toptomcruise.missy.v2.lint

import com.android.resources.ResourceFolderType
import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Location
import com.android.tools.lint.detector.api.ResourceXmlDetector
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.android.tools.lint.detector.api.XmlContext
import com.android.tools.lint.detector.api.XmlScanner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UImportStatement
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.UastBinaryOperator
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.w3c.dom.Element
import java.util.EnumSet

/**
 * DESIGN.md design-system guard rails. Every decision uses the *resolved* call target (`resolve()` → real name,
 * package and owner class), never the spelling in the file, so star imports, `import … as alias`, string templates
 * line breaks inside an argument and callable references (`::dynamicLightColorScheme`, `Toast::makeText`) all reach
 * the same check. Values XML is checked too: colours only come from MissyColors, so `<color>` resources are banned.
 */
class MissyDesignSystemDetector : ResourceXmlDetector(), SourceCodeScanner, XmlScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UFile::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitFile(node: UFile) {
            val scope = FileScope(context, node)
            node.accept(scope)
            scope.reportSweep()
        }
    }

    override fun appliesTo(folderType: ResourceFolderType): Boolean = folderType == ResourceFolderType.VALUES

    override fun getApplicableElements(): Collection<String> = listOf("color", "item")

    override fun visitElement(context: XmlContext, element: Element) {
        if (element.tagName == "color" || element.getAttribute("type") == "color") {
            context.report(RAW_COLOR, element, context.getElementLocation(element), "顏色只在 designsystem/MissyColors.kt 定義（DESIGN §3）；values XML 不放 <color>。")
        }
    }

    private class FileScope(private val context: JavaContext, file: UFile) : AbstractUastVisitor() {
        private val packageName = file.packageName
        private val inDesignSystem = packageName == DESIGN_SYSTEM_PACKAGE || packageName.startsWith("$DESIGN_SYSTEM_PACKAGE.")
        private val isColorTokenFile = inDesignSystem && context.file.name == COLOR_TOKEN_FILE
        private var firstInfiniteAnimation: UCallExpression? = null
        private var drawsSweepGradient = false

        override fun visitImportStatement(node: UImportStatement): Boolean {
            val imported = node.importReference?.asSourceString().orEmpty()
            if (imported.contains("shimmer", ignoreCase = true)) {
                report(NO_SHIMMER, node, "Shimmer 掃光被禁止；載入只用靜態的 MissySkeletonCard（DESIGN §5.5）。")
            }
            return super.visitImportStatement(node)
        }

        override fun visitCallExpression(node: UCallExpression): Boolean {
            val method = node.resolve()
            val name = callName(method, node.methodName ?: node.methodIdentifier?.name)
            val pkg = checkTarget(node, method, name)

            if (method != null && isTextColorTarget(method, pkg, method.containingClass?.qualifiedName, name)) {
                val mapping = context.evaluator.computeArgumentMapping(node, method)
                val colorArgument = mapping.entries.firstOrNull { it.value.name == "color" }?.key
                if (colorArgument != null && referencesIconMuted(colorArgument)) {
                    report(ICON_MUTED_TEXT, node, "icon.muted 只給圖示與 chevron（3.46:1），嚴禁當文字色（DESIGN §3）；改用 MissyColors.textSecondary。")
                }
            }
            if (name == "provides") checkContentColor(node, node.receiver, node.valueArguments.firstOrNull())
            if (name in INFINITE_ANIMATIONS && (pkg == null || pkg == ANIMATION_CORE)) {
                if (firstInfiniteAnimation == null) firstInfiniteAnimation = node
            }
            if (!inDesignSystem && method != null) {
                val mapping = context.evaluator.computeArgumentMapping(node, method)
                if (mapping.values.any { it.name == "shadowElevation" }) {
                    report(SHADOW_SITES, node, "全 App 僅四處有陰影（DESIGN §4）；不要自行設定 shadowElevation。")
                }
            }
            // 沒有 android.jar 的 lint fixture 解析不到 android.graphics.Color；用來源文字補一刀，
            // 真實 App 有 SDK 時 method 不為 null，仍以解析結果為準。
            if (method == null) {
                val receiverText = (node.receiver?.asSourceString() ?: node.classReference?.asSourceString())
                    ?.trim()
                    .orEmpty()
                if (!isColorTokenFile && name == "parseColor" && receiverText.endsWith("Color")) {
                    report(RAW_COLOR, node, "顏色只在 designsystem/MissyColors.kt 定義（DESIGN §3）；這裡改用 MissyColors／RecordingColors token。")
                }
                // 沒有 android.jar 時 Toast.makeText 也解析不到；有 SDK 時會走上面的 owner 判定。
                if (!inDesignSystem && receiverText.endsWith("Toast") && name in setOf("makeText", "show")) {
                    report(NO_TEXT_BUTTON_TOAST, node, "快訊不用 Toast（DESIGN §5.5）；改用 showMissySnackbar。")
                }
            }
            return super.visitCallExpression(node)
        }

        /** `::dynamicLightColorScheme` or `Toast::makeText` hands out the banned function without calling it here. */
        override fun visitCallableReferenceExpression(node: UCallableReferenceExpression): Boolean {
            val method = node.resolve() as? PsiMethod
            if (method != null) checkTarget(node, method, callName(method, node.callableName))
            val owner = method?.containingClass?.qualifiedName
            // Kotlin 的成員參考（Toast::show）在解析失敗時 sourcePsi 只剩 "show"，
            // 退回上一層的來源文字才看得到限定詞。
            val sourceText = buildString {
                append(node.sourcePsi?.text ?: node.asSourceString())
                node.sourcePsi?.parent?.text?.let { append(' ').append(it) }
                node.qualifierType?.let { append(' ').append(it) }
            }
            if (!inDesignSystem && owner != "android.widget.Toast" && TOAST_REFERENCE.containsMatchIn(sourceText)) {
                // 同上：lint fixture 沒有 android.jar，Toast::makeText／Toast::show 解析不到時用來源文字判定。
                report(NO_TEXT_BUTTON_TOAST, node, "快訊不用 Toast（DESIGN §5.5）；改用 showMissySnackbar。")
            }
            return super.visitCallableReferenceExpression(node)
        }

        /** Checks that only depend on which function is used; returns its package for the call-only checks. */
        private fun checkTarget(node: UElement, method: PsiMethod?, name: String): String? {
            val pkg = method?.let { context.evaluator.getPackage(it)?.qualifiedName }
            val owner = method?.containingClass?.qualifiedName

            if (!inDesignSystem && ((pkg == MATERIAL3 && name in SHEET_AND_DIALOG) || (pkg == COMPOSE_WINDOW && name == "Dialog"))) {
                report(WRAPPED_SHEET_DIALOG, node, "$name 只能在 designsystem 內使用；改用 MissyBottomSheet／MissyAlertDialog（DESIGN §5.5）。")
            }
            if (!inDesignSystem && pkg in MATERIAL_PACKAGES && name == "TextButton") {
                report(NO_TEXT_BUTTON_TOAST, node, "純文字不當動作入口（DESIGN §1.1）；改用 PrimaryPillButton／SecondaryPillButton／SmallPillButton。")
            }
            if (!inDesignSystem && owner == "android.widget.Toast") {
                report(NO_TEXT_BUTTON_TOAST, node, "快訊不用 Toast（DESIGN §5.5）；改用 showMissySnackbar。")
            }
            if (!isColorTokenFile && isRawColorFactory(pkg, owner, name)) {
                report(RAW_COLOR, node, "顏色只在 designsystem/MissyColors.kt 定義（DESIGN §3）；這裡改用 MissyColors／RecordingColors token。")
            }
            if (name.contains("shimmer", ignoreCase = true)) {
                report(NO_SHIMMER, node, "Shimmer 掃光被禁止；載入只用靜態的 MissySkeletonCard（DESIGN §5.5）。")
            }
            if (name.endsWith("Gradient") && owner?.startsWith(BRUSH) == true) drawsSweepGradient = true
            if (name in DYNAMIC_SCHEMES) {
                report(NO_DYNAMIC_COLOR, node, "關閉 Material You 動態配色（DESIGN §1.1 第 2 條）；一律用 MissyTheme 的固定色票。")
            }
            if (!inDesignSystem && ((name in SHADOW_MODIFIERS && pkg == COMPOSE_DRAW) || (pkg == MATERIAL3 && name.startsWith("Elevated")))) {
                report(SHADOW_SITES, node, "全 App 僅四處有陰影（DESIGN §4）；改用 Modifier.missyShadow(MissyShadowSite.…)。")
            }
            return pkg
        }

        /** `LocalContentColor provides MissyColors.iconMuted` turns every Text below it icon.muted. */
        private fun checkContentColor(node: UElement, local: UExpression?, value: UExpression?) {
            val target = (local as? UReferenceExpression)?.resolve()
            // The getter getLocalContentColor decapitalizes to localContentColor, the source property keeps its capital.
            if (inDesignSystem || !propertyName(target).equals("LocalContentColor", ignoreCase = true) || value == null) return
            val pkg = (target as? PsiMember)?.let { context.evaluator.getPackage(it)?.qualifiedName }
            if ((pkg == null || pkg in MATERIAL_PACKAGES) && referencesIconMuted(value)) {
                report(ICON_MUTED_TEXT, node, "icon.muted 不可設成 LocalContentColor，底下的文字會變成 icon.muted（DESIGN §3）。")
            }
        }

        override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
            if (!isColorTokenFile) {
                val target = node.resolve()
                val owner = ownerClass(target)
                val name = propertyName(target)
                if ((owner == COMPOSE_COLOR || owner == COMPOSE_COLOR_COMPANION) && name?.lowercase() in NAMED_COLORS) {
                    report(RAW_COLOR, node, "具名色 Color.${node.identifier} 不在 DESIGN §3；改用 MissyColors token。")
                }
            }
            return super.visitSimpleNameReferenceExpression(node)
        }

        override fun visitBinaryExpression(node: UBinaryExpression): Boolean {
            val operator = node.resolveOperator()
            if (callName(operator, node.operatorIdentifier?.name) == "provides") checkContentColor(node, node.leftOperand, node.rightOperand)
            // `shadowElevation = …` and `this.shadowElevation = …` both resolve the left side to the property.
            if (!inDesignSystem && node.operator == UastBinaryOperator.ASSIGN &&
                propertyName(operator ?: (node.leftOperand as? UReferenceExpression)?.resolve()) == "shadowElevation"
            ) {
                report(SHADOW_SITES, node, "全 App 僅四處有陰影（DESIGN §4）；不要在 graphicsLayer 設定 shadowElevation。")
            }
            return super.visitBinaryExpression(node)
        }

        fun reportSweep() {
            val animation = firstInfiniteAnimation ?: return
            if (!inDesignSystem && drawsSweepGradient) {
                report(NO_SHIMMER, animation, "無限動畫加任何方向的 Brush 漸層就是掃光，被禁止；載入只用靜態的 MissySkeletonCard（DESIGN §5.5）。")
            }
        }

        private val TOAST_REFERENCE = Regex("""(android\.widget\.)?Toast::(makeText|show)""")

        private fun isRawColorFactory(pkg: String?, owner: String?, name: String): Boolean =
            (pkg == COMPOSE_GRAPHICS && name == "Color") || owner == "android.graphics.Color" ||
                (pkg == COMPOSE_RES && name == "colorResource")

        private fun isTextColorTarget(method: PsiMethod, pkg: String?, owner: String?, name: String): Boolean =
            (name in TEXT_COMPOSABLES && pkg in TEXT_PACKAGES) ||
                (owner in TEXT_STYLE_CLASSES && (method.isConstructor || name == "copy"))

        private fun referencesIconMuted(argument: UExpression): Boolean {
            var found = false
            argument.accept(object : AbstractUastVisitor() {
                override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                    val target = node.resolve()
                    val resolvedName = propertyName(target)
                    if (resolvedName == "iconMuted" || (target == null && node.identifier == "iconMuted")) found = true
                    return super.visitSimpleNameReferenceExpression(node)
                }
            })
            return found
        }

        private fun report(issue: Issue, node: UElement, message: String) {
            val location: Location = context.getLocation(node)
            context.report(issue, node, location, message)
        }
    }

    companion object {
        private const val DESIGN_SYSTEM_PACKAGE = "com.toptomcruise.missy.v2.designsystem"
        private const val COLOR_TOKEN_FILE = "MissyColors.kt"
        private const val MATERIAL3 = "androidx.compose.material3"
        private val MATERIAL_PACKAGES = setOf(MATERIAL3, "androidx.compose.material")
        private const val COMPOSE_GRAPHICS = "androidx.compose.ui.graphics"
        private const val COMPOSE_COLOR = "androidx.compose.ui.graphics.Color"
        private const val COMPOSE_COLOR_COMPANION = "androidx.compose.ui.graphics.Color.Companion"
        private const val BRUSH = "androidx.compose.ui.graphics.Brush"
        private const val ANIMATION_CORE = "androidx.compose.animation.core"
        private const val COMPOSE_WINDOW = "androidx.compose.ui.window"
        private const val COMPOSE_DRAW = "androidx.compose.ui.draw"
        private const val COMPOSE_RES = "androidx.compose.ui.res"
        private val SHADOW_MODIFIERS = setOf("shadow", "dropShadow")
        private val SHEET_AND_DIALOG = setOf("ModalBottomSheet", "AlertDialog", "BasicAlertDialog")
        private val TEXT_COMPOSABLES = setOf("Text", "BasicText")
        private val TEXT_PACKAGES = setOf(MATERIAL3, "androidx.compose.material", "androidx.compose.foundation.text")
        private val TEXT_STYLE_CLASSES = setOf("androidx.compose.ui.text.TextStyle", "androidx.compose.ui.text.SpanStyle")
        private val INFINITE_ANIMATIONS = setOf("rememberInfiniteTransition", "infiniteRepeatable")
        private val DYNAMIC_SCHEMES = setOf("dynamicLightColorScheme", "dynamicDarkColorScheme")
        /** Every named Compose colour except Transparent and Unspecified, lower-cased: getters lose the capital. */
        private val NAMED_COLORS = setOf(
            "black", "darkgray", "gray", "lightgray", "white", "red", "green", "blue", "yellow", "cyan", "magenta",
        )

        /** Compiled Kotlin functions taking value classes (Color, Dp, Offset) carry a JVM mangle: Text-fLXpl1I. */
        private fun callName(method: PsiMethod?, written: String?): String =
            (method?.name ?: written.orEmpty()).substringBefore('-')

        /** Kotlin properties resolve to their getter (`getIconMuted`) or backing field (`iconMuted`). */
        internal fun propertyName(target: PsiElement?): String? {
            val name = (target as? PsiNamedElement)?.name?.substringBefore('-') ?: return null
            return if (target is PsiMethod && name.length > 3 && (name.startsWith("get") || name.startsWith("set")) &&
                name[3].isUpperCase()
            ) {
                name[3].lowercaseChar() + name.substring(4)
            } else {
                name
            }
        }

        /** Owner class of a resolved member, whether it is a light/compiled member or a Kotlin source declaration. */
        internal fun ownerClass(target: PsiElement?): String? =
            (target as? PsiMember)?.containingClass?.qualifiedName
                ?: target?.toUElement()?.getParentOfType<UClass>(UClass::class.java, true)?.qualifiedName

        private val IMPLEMENTATION = Implementation(MissyDesignSystemDetector::class.java, Scope.JAVA_FILE_SCOPE)
        private val SOURCE_AND_VALUES = Implementation(
            MissyDesignSystemDetector::class.java,
            EnumSet.of(Scope.JAVA_FILE, Scope.RESOURCE_FILE),
            Scope.JAVA_FILE_SCOPE,
            Scope.RESOURCE_FILE_SCOPE,
        )

        private fun issue(id: String, brief: String, explanation: String, implementation: Implementation = IMPLEMENTATION) = Issue.create(
            id = id,
            briefDescription = brief,
            explanation = explanation,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = implementation,
        )

        val WRAPPED_SHEET_DIALOG = issue(
            "MissyWrappedSheetDialog", "M3 sheet or dialog used outside designsystem",
            "DESIGN.md §5.5: bottom panels are MissyBottomSheet and confirm dialogs are MissyAlertDialog.",
        )
        val NO_TEXT_BUTTON_TOAST = issue(
            "MissyNoTextButtonToast", "TextButton or Toast used",
            "DESIGN.md §1.1 / §5.5: plain text is never an action entry and notices use the Missy Snackbar.",
        )
        val RAW_COLOR = issue(
            "MissyRawColor", "Colour literal outside the token file",
            "DESIGN.md §3: components only reference MissyColors / RecordingColors, defined once in MissyColors.kt.",
            SOURCE_AND_VALUES,
        )
        val ICON_MUTED_TEXT = issue(
            "MissyIconMutedText", "icon.muted used as a text colour",
            "DESIGN.md §3: icon.muted is 3.46:1 and is reserved for icons and chevrons, never text.",
        )
        val NO_SHIMMER = issue(
            "MissyNoShimmer", "Shimmer or sweep loading animation",
            "DESIGN.md §5.5: loading uses the static MissySkeletonCard; shimmer sweeps are banned.",
        )
        val NO_DYNAMIC_COLOR = issue(
            "MissyNoDynamicColor", "Material You dynamic colour",
            "DESIGN.md §1.1 rule 2: every colour has one meaning, so dynamic colour stays off.",
        )
        val SHADOW_SITES = issue(
            "MissyShadowSites", "Shadow outside the four DESIGN sites",
            "DESIGN.md §4: only four places cast a shadow; use Modifier.missyShadow(MissyShadowSite.…).",
        )

        val ISSUES = listOf(
            WRAPPED_SHEET_DIALOG, NO_TEXT_BUTTON_TOAST, RAW_COLOR, ICON_MUTED_TEXT, NO_SHIMMER, NO_DYNAMIC_COLOR, SHADOW_SITES,
        )
    }
}
