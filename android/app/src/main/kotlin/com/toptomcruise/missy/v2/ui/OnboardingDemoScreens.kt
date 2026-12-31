package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.domain.MeddicCell
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.data.domain.meddicCells
import com.toptomcruise.missy.v2.data.onboarding.DemoContent
import com.toptomcruise.missy.v2.data.onboarding.DemoPage
import com.toptomcruise.missy.v2.data.onboarding.DemoStatus
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyNoticeBar
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySkeletonCard
import com.toptomcruise.missy.v2.designsystem.MissySnackbarSlot
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.TimeSpineRow
import com.toptomcruise.missy.v2.designsystem.missyImeRoom

/** 頂層頁的天色（DESIGN §2.5）。 */
@Composable
internal fun OnboardingSky() {
    Box(
        Modifier.fillMaxWidth().height(380.dp).background(
            Brush.verticalGradient(0f to MissyColors.skyDayStart, 0.54f to MissyColors.skyDayEnd, 1f to MissyColors.canvas),
        ),
    )
}

/** 問卷與示範共用的白卡。 */
@Composable
internal fun OnboardingCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    BrandCard(modifier) {
        Column(
            Modifier.fillMaxWidth().padding(MissySpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            content = content,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PillRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        content()
    }
}

@Composable
private fun Chip(text: String, modifier: Modifier = Modifier, demo: Boolean = false) {
    val shape = RoundedCornerShape(MissyRadii.compactMin)
    Box(
        modifier
            .clip(shape)
            .background(if (demo) MissyColors.highlighterTint else MissyColors.sunken)
            .then(if (demo) Modifier.border(MissyBorders.emphasis, demoOutline, shape) else Modifier)
            .padding(horizontal = MissySpacing.x8, vertical = MissySpacing.x4),
    ) {
        T1Text(text, MissyType.micro, if (demo) MissyColors.highlighterText else MissyColors.textPrimary)
    }
}

/** 示範的標籤和示範卡的外框（照核定示意稿）。 */
private val demoOutline = MissyColors.highlighterText.copy(alpha = 0.55f)

/** 假資料一律掛這個。 */
@Composable
private fun DemoChip() = Chip("示範", Modifier.testTag("onboarding-demo-chip"), demo = true)

@Composable
private fun NameRow(name: String, modifier: Modifier = Modifier, trailing: Boolean = false, over: String? = null) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
        BrandMonogram(name, 40)
        Column(Modifier.weight(1f)) {
            over?.let { Meta(it) }
            T1Text(name, MissyType.titleCard)
        }
        if (trailing) Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

/** 首頁最上面那一行：Missy 記住了什麼，點一下改。 */
@Composable
private fun SummaryLine(home: OnboardingHome, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clip(RoundedCornerShape(MissyRadii.row))
                .background(MissyColors.raisedGlass)
                .clickable(role = Role.Button, onClickLabel = "改 Missy 記住的", onClick = onClick)
                .padding(MissySpacing.x12)
                .testTag("onboarding-summary"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text(home.summary, MissyType.body, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.Edit, contentDescription = null, tint = MissyColors.iconMuted)
        }
        if (home.unsaved) Meta("還沒存到雲端，有網路時會再送。")
    }
}

// ---------------------------------------------------------------- 示範

private fun coachLine(step: Int, page: DemoPage): String = when {
    page == DemoPage.BRANDS -> "品牌裡有這個示範客戶。點進去看。"
    page == DemoPage.DEAL -> "商機頁是這樣。點中間的 Missy 說一個真客戶。"
    step <= 1 -> "這是示範客戶。按「加入待辦」看下一步怎麼記。"
    step == 2 -> "待辦記好了。點下面的「品牌」看客戶頁。"
    else -> "看完了就點下面中間的 Missy，說一個真客戶。"
}

@Composable
private fun Coach(view: OnboardingView.Demo, onboarding: OnboardingActions) {
    val step = when (view.page) {
        DemoPage.HOME -> view.step
        DemoPage.BRANDS -> 3
        DemoPage.DEAL -> 4
    }
    OnboardingCard(Modifier.testTag("onboarding-coach:$step")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Chip("示範 $step/4", demo = true)
            Box(Modifier.weight(1f))
            SmallPillButton("結束示範", onboarding::endDemo, Modifier.testTag("onboarding-end-demo"))
        }
        if (view.resume) {
            Body("你回來了。示範還停在第 $step 步，要繼續嗎？")
            SmallPillButton("繼續示範", onboarding::resumeDemo, Modifier.testTag("onboarding-resume"), filled = true)
        } else {
            Body(coachLine(view.step, view.page))
        }
    }
}

@Composable
internal fun DemoScreen(view: OnboardingView.Demo, home: OnboardingHome?, onboarding: OnboardingActions, app: T1Actions) {
    androidx.activity.compose.BackHandler(enabled = view.page != DemoPage.HOME) {
        if (view.page == DemoPage.DEAL) onboarding.demoBrands() else onboarding.demoHome()
    }
    Column(Modifier.fillMaxSize().testTag("onboarding-demo:${view.page.name}")) {
        when (view.page) {
            DemoPage.HOME -> TopBar(title = "下一步", recording = false, onSettings = app::openSettings)
            DemoPage.BRANDS -> TopBar(title = "品牌", recording = false, onSettings = app::openSettings)
            DemoPage.DEAL -> TopBar(title = "商機", recording = false, onBack = onboarding::demoBrands, sub = true)
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState(), enabled = true)
                .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
        ) {
            if (view.page == DemoPage.HOME) home?.let { SummaryLine(it, onboarding::openEditor) }
            val content = view.content
            if (content == null) {
                PendingDemo(view, onboarding)
            } else {
                Coach(view, onboarding)
                when (view.page) {
                    DemoPage.HOME -> DemoHomeCard(content, view.todoAdded, onboarding)
                    DemoPage.BRANDS -> DemoBrandRow(content, onboarding)
                    DemoPage.DEAL -> DemoDeal(content, app)
                }
            }
        }
        BottomNav(
            onMissy = onboarding::demoMissy,
            selected = if (view.page == DemoPage.HOME) BottomTab.Next else BottomTab.Brands,
            onNext = onboarding::demoHome,
            onBrands = onboarding::demoBrands,
        )
    }
    home?.let { OnboardingEditor(it, onboarding) }
}

@Composable
private fun PendingDemo(view: OnboardingView.Demo, onboarding: OnboardingActions) {
    val failed = view.status == DemoStatus.FAILED
    OnboardingCard(
        Modifier.border(MissyBorders.emphasis, demoOutline, RoundedCornerShape(MissyRadii.card))
            .testTag(if (failed) "onboarding-demo-failed" else "onboarding-demo-pending"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            DemoChip()
            if (failed) T1Text("示範客戶生成失敗", MissyType.titleRow) else Meta("示範客戶還在生成…")
        }
        if (failed) {
            Meta("沒生成也可以先用通用示範，或直接開始記真客戶。")
        } else {
            MissySkeletonCard("示範客戶還在生成")
        }
        PillRow {
            if (failed) SmallPillButton("再試一次", onboarding::retryDemo, Modifier.testTag("onboarding-demo-retry"), filled = true)
            if (failed || view.slow) {
                SmallPillButton("先用通用示範", onboarding::useGenericDemo, Modifier.testTag("onboarding-demo-generic"), filled = !failed)
            }
            SmallPillButton("先不用示範", onboarding::endDemo, Modifier.testTag("onboarding-demo-skip"))
        }
    }
}

@Composable
private fun DemoHomeCard(demo: DemoContent, todoAdded: Boolean, onboarding: OnboardingActions) {
    OnboardingCard(
        Modifier.border(MissyBorders.emphasis, demoOutline, RoundedCornerShape(MissyRadii.card)).testTag("onboarding-demo-card"),
    ) {
        Box { DemoChip() }
        NameRow(demo.customer)
        Body(demo.nextStep)
        if (todoAdded) {
            Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Meta("待辦")
                Body(demo.todo, Modifier.weight(1f))
            }
            Box(
                Modifier.clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.doneTint)
                    .padding(horizontal = MissySpacing.x8, vertical = MissySpacing.x4).testTag("onboarding-todo-added"),
            ) {
                T1Text("已加入待辦", MissyType.micro, MissyColors.done)
            }
        } else {
            SmallPillButton("加入待辦", onboarding::addDemoTodo, Modifier.testTag("onboarding-add-todo"), filled = true)
        }
    }
}

@Composable
private fun DemoBrandRow(demo: DemoContent, onboarding: OnboardingActions) {
    SectionLabel("客戶")
    BrandCard(Modifier.testTag("onboarding-demo-brand"), onClick = onboarding::demoDeal, onClickLabel = "看示範客戶") {
        Column(Modifier.padding(MissySpacing.cardPadding), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Box { DemoChip() }
            NameRow(demo.customer, trailing = true)
            Meta("下一步：${demo.nextStep}")
        }
    }
}

/** M 和決策者有原文，其他是缺口（照核定示意稿）；點格子看不到來源，因為是假的。 */
private fun demoCells(): List<MeddicCell> = meddicCells(emptyList()).map {
    if (it.key == "M" || it.key == "E") it.copy(state = MeddicState.EVIDENCE) else it
}

@Composable
private fun DemoDeal(demo: DemoContent, app: T1Actions) {
    OnboardingCard(Modifier.testTag("onboarding-demo-deal")) {
        Box { DemoChip() }
        Meta("名稱")
        NameRow(demo.customer)
    }
    Meta("階段與預期成交日")
    BrandStageLadder(demo.stage.toPhase()) { app.notice("這是示範，沒有以前的紀錄。") }
    OnboardingCard {
        Meta("預期成交日")
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
            T1Text("下個月", MissyType.titleRow)
            Chip("Missy 估")
        }
    }
    Meta("待辦")
    OnboardingCard { Body(demo.todo) }
    Meta("往來")
    Column {
        TimeSpineRow(label = "剛剛", first = true, last = false) {
            Body(demo.lastTalk)
            Meta(demo.need)
        }
        TimeSpineRow(label = "下週", first = false, last = true) { Body(demo.nextStep) }
    }
    DealMeddicSection(demoCells()) {}
    Meta("客戶在意的事")
    demo.concerns.forEach { concern -> OnboardingCard { T1Text("「$concern」", MissyType.body, MissyColors.pen) } }
    Meta("聯絡人")
    OnboardingCard { NameRow(demo.contact, over = "聯絡人") }
}

// ---------------------------------------------------------------- 第一個真客戶

/** 例句用虛構名字；點一句只是放進輸入框，改成自己的客戶再送。 */
private val CAPTURE_EXAMPLES = listOf(
    "昨天跟禾日商行的周經理聊，他要先看樣品，下週二回覆",
    "我在追青禾工作室，他們想先看報價，下週三回覆，明早 9:00 提醒我打給李小姐",
)

@Composable
internal fun CaptureScreen(online: Boolean, onboarding: OnboardingActions) {
    var draft by rememberSaveable { mutableStateOf("") }
    androidx.activity.compose.BackHandler(onBack = onboarding::closeCapture)
    Column(Modifier.fillMaxSize().missyImeRoom().testTag("onboarding-capture")) {
        TopBar(title = "Missy", recording = false, onBack = onboarding::closeCapture, sub = true)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = MissySpacing.pageGutter),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                MissyMark(28.dp, MissyMood.Idle)
                Body("說一個你在追的客戶，和接下來要做什麼。", Modifier.weight(1f))
            }
            OnboardingCard {
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
                    Meta("例句")
                    Chip("實際由模型判斷")
                }
                Meta("點一句放到下面，改成你的客戶再送。")
                CAPTURE_EXAMPLES.forEachIndexed { index, example ->
                    if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight)
                            .clickable(role = Role.Button, onClickLabel = "放到輸入框") { draft = example }
                            .testTag("onboarding-example:$index"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        Body(example, Modifier.weight(1f))
                        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                    }
                }
            }
        }
        Column(Modifier.padding(MissySpacing.pageGutter), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            if (!online) Meta("沒有網路，連上後再送。")
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                T1Input(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = "想怎麼說都可以",
                    modifier = Modifier.weight(1f).testTag("onboarding-capture-input").semantics { contentDescription = "跟 Missy 說" },
                )
                val ready = online && draft.isNotBlank()
                Box(
                    Modifier.size(MissySizes.minTouch).clip(CircleShape)
                        .background(if (ready) MissyColors.textPrimary else MissyColors.borderStrong)
                        .clickable(enabled = ready, role = Role.Button) { onboarding.send(draft) }
                        .testTag("onboarding-capture-send"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "送出", tint = MissyColors.textInverse, modifier = Modifier.size(20.dp))
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(50))
                    .background(if (online) MissyColors.record else MissyColors.sunken)
                    .clickable(enabled = online, role = Role.Button, onClick = onboarding::speak)
                    .padding(horizontal = MissySpacing.x20, vertical = MissySpacing.x12)
                    .testTag("onboarding-capture-record"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.CenterHorizontally),
            ) {
                val tint = if (online) MissyColors.textInverse else MissyColors.textSecondary
                Icon(ChatMicIcon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                T1Text("按一下，用說的", MissyType.titleRow, tint)
            }
        }
    }
}

// ---------------------------------------------------------------- 真的首頁

/** 首頁（[HomeScreen]）要插進去的東西；沒走過問卷的帳號是 null。 */
internal class HomeGuide(
    val replacesEmptyDrafts: Boolean,
    /** 還沒有客戶時，中間的 Missy 去記第一個客戶那一頁（照核定示意稿）；null＝照平常。 */
    val onMissy: (() -> Unit)?,
    val top: @Composable () -> Unit,
)

internal val LocalHomeGuide = androidx.compose.runtime.compositionLocalOf<HomeGuide?> { null }

@Composable
internal fun OnboardingHomeBlocks(
    home: OnboardingHome,
    notificationsOff: Boolean,
    onboarding: OnboardingActions,
    app: T1Actions,
) {
    CompositionLocalProvider(LocalKeepWords provides true) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x16)) {
            SummaryLine(home, onboarding::openEditor)
            home.recent?.let { recent ->
                if (recent.reminder != null && notificationsOff) {
                    OnboardingCard(Modifier.testTag("onboarding-notification-off")) {
                        T1Text("通知沒開", MissyType.titleRow)
                        Meta("首頁還是看得到提醒。")
                        SmallPillButton("去開啟通知", onboarding::openNotificationSheet, Modifier.testTag("onboarding-notification-open"))
                    }
                }
                SectionLabel("剛剛記的")
                BrandCard(
                    Modifier.testTag("onboarding-recent"),
                    onClick = { recent.dealId?.let { app.openDealOf(recent.brandId, it) } ?: app.openBrand(recent.brandId) },
                    onClickLabel = "看商機頁",
                ) {
                    Column(Modifier.padding(MissySpacing.cardPadding), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        NameRow(recent.name, trailing = true, over = "剛剛記的")
                        recent.nextStep?.let { next ->
                            Body(next)
                            PillRow {
                                Chip("待辦")
                                recent.reminder?.let { Chip(it) }
                            }
                        }
                    }
                }
            }
            if (home.features.isNotEmpty()) {
                OnboardingCard(Modifier.testTag("onboarding-features")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T1Text("Missy 可以幫你做", MissyType.titleRow, modifier = Modifier.weight(1f))
                        SmallPillButton("收掉", onboarding::dismissFeatures, Modifier.testTag("onboarding-features-dismiss"))
                    }
                    home.features.forEachIndexed { index, phrase ->
                        if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight)
                                .clickable(role = Role.Button) { onboarding.feature(phrase) }
                                .testTag("onboarding-feature:$index"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            Body(phrase, Modifier.weight(1f))
                            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                        }
                    }
                }
            }
            if (home.emptyHint) {
                Column(
                    Modifier.fillMaxWidth().testTag("onboarding-empty-hint"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    MissyMark(64.dp, MissyMood.Idle)
                    Body("點下面中間的 Missy，跟我說一個客戶。")
                }
            }
        }
    }
}

@Composable
private fun OnboardingEditor(home: OnboardingHome, onboarding: OnboardingActions) {
    home.editor?.let { ProfileEditorSheet(it, onboarding::closeEditor, onboarding::saveEditor) }
}

/** 真首頁上的面板與復原提示。 */
@Composable
internal fun OnboardingHomeOverlays(home: OnboardingHome, onboarding: OnboardingActions, onOpenSettings: () -> Unit) {
    MissyTheme {
        CompositionLocalProvider(LocalKeepWords provides true) {
            OnboardingEditor(home, onboarding)
            if (home.notificationSheet) {
                MissyBottomSheet(title = "開啟通知", onDismissRequest = onboarding::closeNotificationSheet) {
                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        Body("到時候才叫得到你。")
                        PrimaryPillButton(
                            "開啟通知",
                            { onboarding.allowNotifications(onOpenSettings) },
                            Modifier.fillMaxWidth().testTag("onboarding-notification-allow"),
                            fill = true,
                        )
                        SecondaryPillButton(
                            "先不要",
                            onboarding::closeNotificationSheet,
                            Modifier.fillMaxWidth().testTag("onboarding-notification-later"),
                            fill = true,
                        )
                    }
                }
            }
            if (home.featuresUndo) {
                Box(Modifier.fillMaxSize()) {
                    MissySnackbarSlot(aboveBottomNav = true) {
                        MissyNoticeBar("已收掉", actionLabel = "復原", onAction = onboarding::undoDismissFeatures)
                    }
                }
            }
        }
    }
}
