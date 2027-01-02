package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.toptomcruise.missy.v2.designsystem.LocalMissyImeBottom
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissyShadowSite
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.missyDashedBorder
import com.toptomcruise.missy.v2.designsystem.missyShadow
import com.toptomcruise.missy.v2.designsystem.noOrphan

/** 測試用：每個 Text 若被截斷就把原文記進來；畫面本身不讀這個值。 */
val LocalTextOverflowProbe = staticCompositionLocalOf<MutableList<String>?> { null }

internal val LocalArmedStatus = androidx.compose.runtime.compositionLocalOf { false }

@Composable
fun T1Text(
    text: String,
    style: TextStyle,
    color: Color = MissyColors.textPrimary,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
) {
    val probe = LocalTextOverflowProbe.current
    Text(
        text = noOrphan(if (LocalKeepWords.current) keepWords(text) else text),
        style = style,
        color = color,
        modifier = modifier,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = textAlign,
        onTextLayout = { result -> if (result.hasVisualOverflow) probe?.add(text) },
    )
}

@Composable
fun T1IconButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    IconButton(onClick = onClick, modifier = modifier.size(MissySizes.minTouch), enabled = enabled) {
        Box(Modifier.clearAndSetSemantics { contentDescription = description }) { icon() }
    }
}

@Composable
fun T1BackIcon(onClick: () -> Unit) = T1IconButton("返回", onClick) {
    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = MissyColors.textPrimary)
}

@Composable
fun T1MoreIcon(
    onClick: () -> Unit,
    description: String = "更多動作",
    modifier: Modifier = Modifier,
) = T1IconButton(description, onClick, modifier) {
    Icon(Icons.Rounded.MoreVert, contentDescription = null, tint = MissyColors.textPrimary)
}

@Composable
fun StatusChip(recording: Boolean, armed: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(Modifier.heightIn(min = MissySizes.minTouch).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(horizontal = MissySpacing.x8).testTag("status-chip"), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(RoundedCornerShape(percent = 50)).background(MissyColors.raised).border(1.dp, when { recording -> Color.Transparent; armed -> MissyColors.textPrimary; else -> MissyColors.borderSubtle }, RoundedCornerShape(percent = 50)).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).then(when { recording -> Modifier.background(MissyColors.record, CircleShape); armed -> Modifier.background(MissyColors.textPrimary, CircleShape); else -> Modifier.border(MissyBorders.emphasis, MissyColors.textPrimary, CircleShape) }))
            T1Text(when { recording -> "錄音中"; armed -> "待錄中"; else -> "待錄" }, MissyType.label, MissyColors.textPrimary)
        }
    }
}

@Composable
fun TopBar(
    title: String,
    recording: Boolean,
    onBack: (() -> Unit)? = null,
    onCalendar: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
    sub: Boolean = false,
    onRecheck: (() -> Unit)? = null,
    armed: Boolean? = null,
    onArmed: (() -> Unit)? = null,
    /** 票 #233：通話草稿頁的 48dp ⋯ 更多動作（放在待錄 chip 前）。 */
    onMore: (() -> Unit)? = null,
    /** 票 #536：內頁右上角 ⋯ 選單，跟卡片長按選單共用同一組動作。 */
    moreMenu: List<CardMenuItem> = emptyList(),
    moreDescription: String = "更多動作",
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .padding(
                start = if (onBack != null) MissySpacing.x4 else MissySpacing.x16,
                end = MissySpacing.x4,
                top = MissySpacing.x4,
                bottom = MissySpacing.x4,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) T1BackIcon(onBack)
        T1Text(
            title,
            if (sub) MissyType.titleSection else MissyType.titlePage,
            modifier = Modifier
                .weight(1f)
                .padding(start = if (onBack != null) 0.dp else MissySpacing.x4)
                .semantics { heading() },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (moreMenu.isNotEmpty()) {
                TopBarOverflowMenu(moreMenu, description = moreDescription)
            } else {
                onMore?.let { T1MoreIcon(onClick = it, description = "草稿更多動作") }
            }
            onRecheck?.let {
                T1IconButton("重新確認助手狀態", it) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MissyColors.textPrimary)
                }
            }
            StatusChip(recording, armed ?: LocalArmedStatus.current, onArmed)
            onCalendar?.let {
                T1IconButton("行事曆", it) {
                    Icon(Icons.Rounded.DateRange, contentDescription = null, tint = MissyColors.textPrimary)
                }
            }
            onSettings?.let {
                T1IconButton("設定", it) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, tint = MissyColors.textPrimary)
                }
            }
        }
    }
}

@Composable
fun ScreenColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().background(MissyColors.canvas)) { content() }
}

/**
 * 頁面主內容的共用捲動容器：鍵盤開著時，內容自己留出鍵盤的高度，
 * 正在打的欄位才捲得到鍵盤上方，而不是被裁掉。頁面不各自算鍵盤高度。
 */
@Composable
fun T1ScrollableContent(
    modifier: Modifier = Modifier,
    bottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = bottomPadding + LocalMissyImeBottom.current),
        content = content,
    )
}

@Composable
fun SectionLabel(text: String) {
    T1Text(
        text,
        MissyType.titleSection,
        modifier = Modifier.padding(top = MissySpacing.x24, bottom = MissySpacing.x8),
    )
}

@Composable
fun Meta(text: String, modifier: Modifier = Modifier, color: Color = MissyColors.textSecondary) =
    T1Text(text, MissyType.meta, color, modifier)

/** DESIGN 的輸入框：墨色 1.5dp 外框、圓角 12、內文 16/24、最多五行內捲；不用 M3 OutlinedTextField。 */
@Composable
fun T1Input(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = false,
    minHeight: androidx.compose.ui.unit.Dp = MissySizes.minTouch,
    maxLines: Int = 5,
    error: Boolean = false,
    autoFocus: Boolean = false,
    /** 點了「新增品牌」要把游標放進搜尋框：每次加一重新請求焦點。 */
    focusKey: Int = 0,
    /** 唯讀：可以選取、看得到字，但不能改（版本衝突時顯示被拒絕的那一句）。 */
    readOnly: Boolean = false,
    /** 送出鍵、完成鍵這類「跟這個欄位同一件事」的動作；放在同一列，捲動時一起被看見。 */
    action: (@Composable () -> Unit)? = null,
    /** 同上，但排在欄位下方（待辦改字的提示與「完成」）：鍵盤開著時跟欄位一起捲進可見範圍。 */
    below: (@Composable () -> Unit)? = null,
    /** 鍵盤上的「完成」；不給就照系統預設收鍵盤。 */
    onDone: (() -> Unit)? = null,
    keyboardType: androidx.compose.ui.text.input.KeyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
) {
    val focusRequester = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    val reveal = androidx.compose.runtime.remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    // 頁面由共用骨架往下傳鍵盤高度；面板是另一個視窗，直接讀它自己的 ime inset，兩邊都跟得到。
    val fromFrame = LocalMissyImeBottom.current
    val fromWindow = with(androidx.compose.ui.platform.LocalDensity.current) {
        WindowInsets.ime.getBottom(this).toDp()
    }
    val ime = maxOf(fromFrame, fromWindow)
    androidx.compose.runtime.LaunchedEffect(autoFocus, focusKey) {
        if (autoFocus || focusKey > 0) focusRequester.requestFocus()
    }
    // 鍵盤開著時，游標那一行和它的送出鍵一定要看得到：等這一幀的版面與鍵盤高度落定再要求祖先範圍把它們捲進來。
    // 打字換行欄位長高，排在下面的 [below] 會被推到鍵盤下：高度一變也要再捲一次。
    var belowBlockHeight by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(focused, ime, belowBlockHeight) {
        if (!focused) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        androidx.compose.runtime.withFrameNanos { }
        runCatching { reveal.bringIntoView() }
    }
    val field: @Composable () -> Unit = {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .clip(RoundedCornerShape(MissyRadii.compactMin))
                .background(MissyColors.raised)
                .border(
                    MissyBorders.emphasis,
                    if (error) MissyColors.record else MissyColors.textPrimary,
                    RoundedCornerShape(MissyRadii.compactMin),
                )
                .semantics { if (error) error("輸入內容不符合規則") }
                .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8)
                .focusRequester(focusRequester)
                .onFocusChanged { focused = it.isFocused },
            textStyle = MissyType.body.copy(color = MissyColors.textPrimary),
            cursorBrush = SolidColor(MissyColors.textPrimary),
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else maxLines,
            readOnly = readOnly,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                keyboardType = keyboardType,
                imeAction = if (singleLine) ImeAction.Done else ImeAction.Default,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() ?: defaultKeyboardAction(ImeAction.Done) }),
            decorationBox = { inner ->
                // 一行字置中於最小觸控高度，換行後隨內容長高。預留多行的編輯框從頂端開始。
                Box(contentAlignment = if (minHeight == MissySizes.minTouch || singleLine) Alignment.CenterStart else Alignment.TopStart) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(placeholder, style = MissyType.body, color = MissyColors.textSecondary)
                    }
                    inner()
                }
            },
        )
    }
    if (action == null) {
        Column(
            modifier
                .bringIntoViewRequester(reveal)
                .then(if (below == null) Modifier else Modifier.onSizeChanged { belowBlockHeight = it.height }),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            field()
            below?.invoke()
        }
        return
    }
    Row(
        modifier = modifier.bringIntoViewRequester(reveal),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Box(Modifier.weight(1f)) { field() }
        action()
    }
}

@Composable
fun Body(text: String, modifier: Modifier = Modifier, color: Color = MissyColors.textPrimary) =
    T1Text(text, MissyType.body, color, modifier)

/** 回覆期限的 48dp 送出鍵：待辦卡與單件待辦頁共用同一顆（T1Todo.kt、T1Due.kt）。 */
@Composable
fun ReplySendButton(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(MissySizes.minTouch)
            .clip(RoundedCornerShape(percent = 50))
            .background(if (enabled) MissyColors.textPrimary else MissyColors.sunken)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        T1Text("送出", MissyType.micro, if (enabled) MissyColors.textInverse else MissyColors.textSecondary)
    }
}

@Composable
fun RowText(text: String, modifier: Modifier = Modifier, color: Color = MissyColors.textPrimary) =
    T1Text(text, MissyType.titleRow, color, modifier)

@Composable
fun BrandMonogram(
    text: String,
    size: Int = 28,
    tone: Int = 2,
    modifier: Modifier = Modifier,
    /** 品牌未定：DESIGN §2 的虛線圓 `?`，不拿別的字冒充。 */
    dashed: Boolean = false,
) {
    if (dashed) {
        Box(
            modifier = modifier
                .size(size.dp)
                .missyDashedBorder(MissyColors.borderUi, cornerRadius = (size / 2).dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text.take(1),
                fontSize = (size * 0.44f).sp,
                lineHeight = (size * 0.44f).sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                color = MissyColors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Visible,
            )
        }
        return
    }
    val (ink, tint) = when (tone) {
        1 -> MissyColors.brand1Ink to MissyColors.brand1Tint
        3 -> MissyColors.brand3Ink to MissyColors.brand3Tint
        else -> MissyColors.brand2Ink to MissyColors.brand2Tint
    }
    Box(
        modifier = modifier
            .size(size.dp)
            .background(tint, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text.take(1),
            fontSize = (size * 0.44f).sp,
            lineHeight = (size * 0.44f).sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
            color = ink,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Visible,
        )
    }
}

@Composable
fun Chip(
    text: String,
    tint: Color,
    ink: Color,
    outlined: Boolean = false,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(MissyRadii.chip))
            .background(tint)
            .then(
                if (outlined) Modifier.border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.chip))
                else Modifier,
            )
            .padding(horizontal = MissySpacing.x8, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        icon?.let {
            Icon(it, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
        }
        T1Text(text, MissyType.micro, ink)
    }
}

/** 票 #233：通話草稿卡與草稿頁的「可能是私人」小標記，沿用既有 chip 樣式。 */
@Composable
fun SuspectedPrivateChip(modifier: Modifier = Modifier) {
    Box(modifier.testTag("personal-call-chip")) {
        Chip("可能是私人", MissyColors.sunken, MissyColors.textPrimary)
    }
}

/** 通話方向 chip（票 #182）：只顯示來電／去電，sunken 底墨字，不用來電紅綠或裝飾色。 */
@Composable
fun CallDirectionChip(label: String) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(MissyRadii.chip))
            .background(MissyColors.sunken)
            .padding(horizontal = MissySpacing.x8, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Icon(Icons.Rounded.Phone, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(14.dp))
        T1Text(label, MissyType.micro, MissyColors.textPrimary)
    }
}

/** 一列通話識別：方向 chip ＋「和〇〇的通話」或「這通通話”。沒有標籤時呼叫端整段不畫。 */
@Composable
fun CallIdentityLine(label: CallLabelView, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        label.directionLabel?.let { CallDirectionChip(it) }
        T1Text(label.title, MissyType.titleRow, modifier = Modifier.weight(1f))
    }
}

@Composable
fun PendingChip() = Chip("待查", MissyColors.highlighterTint, MissyColors.highlighterText)

@Composable
fun DoneChip(text: String = "已處理") = Chip(text, MissyColors.doneTint, MissyColors.done)

@Composable
fun TimecodeChip(timecode: String, onClick: (() -> Unit)? = null) {
    Box(
        modifier = Modifier
            .heightIn(min = MissySizes.minTouch)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(vertical = MissySpacing.x8),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(MissyRadii.chip))
                .background(MissyColors.penTint)
                .padding(horizontal = MissySpacing.x8, vertical = 3.dp),
        ) {
            T1Text(timecode, MissyType.label, MissyColors.pen)
        }
    }
}

@Composable
fun EvidenceBar(
    segments: List<EvidenceTone>,
    modifier: Modifier = Modifier,
    full: Boolean = false,
    onSegment: ((Int) -> Unit)? = null,
    enabledIndices: Set<Int>? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().testTag("evidence-bar"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        // 可點格外框是 48dp 熱區、不可點格只有 10dp；置中後兩者的可見墨跡才在同一條基線。
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { index, tone ->
            val cell = Modifier
                .weight(1f)
                .height(if (full) 10.dp else 6.dp)
                .clip(RoundedCornerShape(percent = 50))
                .then(
                    when (tone) {
                        EvidenceTone.Pen -> Modifier.background(MissyColors.pen)
                        EvidenceTone.Pending -> Modifier
                            .background(MissyColors.highlighter)
                            .border(
                                MissyBorders.emphasis,
                                MissyColors.highlighterText.copy(alpha = 0.6f),
                                RoundedCornerShape(percent = 50),
                            )
                        EvidenceTone.Manual -> Modifier.background(MissyColors.textPrimary)
                        EvidenceTone.Gap -> Modifier.border(
                            MissyBorders.emphasis,
                            MissyColors.borderUi,
                            RoundedCornerShape(percent = 50),
                        )
                    },
                )
            val clickable = onSegment != null && (enabledIndices == null || index in enabledIndices)
            if (clickable) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = MissySizes.minTouch)
                        .clickable(role = Role.Button) { onSegment?.invoke(index) },
                    contentAlignment = Alignment.Center,
                ) { Box(cell.fillMaxWidth()) }
            } else {
                Spacer(cell)
            }
        }
    }
}

enum class EvidenceTone { Pen, Pending, Manual, Gap }

@Composable
fun RecordPillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .heightIn(min = MissySizes.minTouch)
            .clip(RoundedCornerShape(percent = 50))
            .background(MissyColors.record)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = MissySpacing.x20, vertical = MissySpacing.x12),
        contentAlignment = Alignment.Center,
    ) {
        T1Text(text, MissyType.titleRow, MissyColors.textInverse)
    }
}

enum class BottomTab { Next, Brands }

/** 底部導覽：下一步與品牌兩頁；品牌頁以短名稱分案（S4）。 */
@Composable
fun BottomNav(
    onMissy: () -> Unit,
    selected: BottomTab = BottomTab.Next,
    onNext: (() -> Unit)? = null,
    onBrands: (() -> Unit)? = null,
) {
    val openMissy = LocalHomeGuide.current?.onMissy ?: onMissy
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MissyColors.navGlassFallback),
    ) {
        // 無聲攔截層：導覽列空白處與不可點分頁只吃掉觸控，不讓事件穿透到底層卡片。
        Box(
            modifier = Modifier
                .matchParentSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { change -> if (!change.isConsumed) change.consume() }
                        }
                    }
                },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MissySpacing.x8, vertical = MissySpacing.x8),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavTab(
                "下一步",
                selected = selected == BottomTab.Next,
                icon = { Icon(Icons.Rounded.Check, contentDescription = null, tint = if (selected == BottomTab.Next) MissyColors.textInverse else MissyColors.textSecondary) },
                onClick = onNext,
                testTag = "nav-next",
            )
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .missyShadow(MissyShadowSite.MissyEntry, CircleShape)
                    .clip(CircleShape)
                    .background(MissyColors.navGlassFallback)
                    .border(MissyBorders.emphasis, MissyColors.raised, CircleShape)
                    .clickable(role = Role.Button, onClick = openMissy)
                    .semantics { contentDescription = "Missy" }
                    .testTag("nav-missy"),
                contentAlignment = Alignment.Center,
            ) { MissyMark(40.dp, MissyMood.Idle) }
            NavTab(
                "品牌",
                selected = selected == BottomTab.Brands,
                icon = {
                    Icon(
                        Icons.Rounded.Person,
                        contentDescription = null,
                        tint = if (selected == BottomTab.Brands) MissyColors.textInverse else MissyColors.textSecondary,
                    )
                },
                onClick = onBrands,
                testTag = "nav-brands",
            )
        }
    }
}

/** 沒有入口的頁面才淡掉；有 callback 的頁面可點。 */
private const val DISABLED_ALPHA = 0.38f

@Composable
private fun NavTab(
    text: String,
    selected: Boolean,
    icon: @Composable () -> Unit,
    onClick: (() -> Unit)? = null,
    testTag: String? = null,
) {
    Column(
        modifier = Modifier
            .width(96.dp)
            .heightIn(min = 56.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .alpha(if (selected || onClick != null) 1f else DISABLED_ALPHA)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(30.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(if (selected) MissyColors.textPrimary else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) { icon() }
        T1Text(text, MissyType.micro, if (selected) MissyColors.textPrimary else MissyColors.textSecondary)
    }
}

enum class MissyMood { Idle, Listen, Think, Done, Fix }

/** Missy 的向量小蛇：身體三段、頭、腮紅；只在處理中與錄音頁出現。 */
@Composable
fun MissyMark(size: androidx.compose.ui.unit.Dp, mood: MissyMood) {
    val body = if (mood == MissyMood.Fix) MissyColors.textSecondary else MissyColors.missy
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        fun x(v: Float) = w * v
        fun y(v: Float) = h * v
        val under = Path().apply {
            moveTo(x(0.11f), y(0.83f))
            cubicTo(x(0.20f), y(0.86f), x(0.23f), y(0.60f), x(0.31f), y(0.60f))
            cubicTo(x(0.39f), y(0.60f), x(0.39f), y(0.87f), x(0.47f), y(0.87f))
            cubicTo(x(0.54f), y(0.87f), x(0.54f), y(0.60f), x(0.62f), y(0.60f))
            cubicTo(x(0.70f), y(0.60f), x(0.71f), y(0.87f), x(0.80f), y(0.87f))
            cubicTo(x(0.90f), y(0.87f), x(0.92f), y(0.69f), x(0.92f), y(0.34f))
        }
        drawPath(under, MissyColors.missyTint, style = Stroke(width = w * 0.10f, cap = StrokeCap.Round))
        val main = Path().apply {
            moveTo(x(0.07f), y(0.73f))
            cubicTo(x(0.14f), y(0.82f), x(0.21f), y(0.48f), x(0.31f), y(0.48f))
            cubicTo(x(0.39f), y(0.48f), x(0.41f), y(0.75f), x(0.47f), y(0.75f))
            cubicTo(x(0.53f), y(0.75f), x(0.55f), y(0.47f), x(0.62f), y(0.47f))
            cubicTo(x(0.70f), y(0.47f), x(0.72f), y(0.75f), x(0.79f), y(0.75f))
            cubicTo(x(0.86f), y(0.75f), x(0.86f), y(0.59f), x(0.86f), y(0.32f))
        }
        drawPath(main, body, style = Stroke(width = w * 0.22f, cap = StrokeCap.Round))
        drawCircle(body, radius = w * 0.19f, center = androidx.compose.ui.geometry.Offset(x(0.87f), y(0.20f)))
        drawCircle(MissyColors.missyBlush, radius = w * 0.035f, center = androidx.compose.ui.geometry.Offset(x(0.82f), y(0.23f)))
        drawCircle(MissyColors.missyBlush, radius = w * 0.033f, center = androidx.compose.ui.geometry.Offset(x(0.97f), y(0.17f)))
        if (mood == MissyMood.Done) {
            drawLine(
                MissyColors.textPrimary,
                androidx.compose.ui.geometry.Offset(x(0.80f), y(0.17f)),
                androidx.compose.ui.geometry.Offset(x(0.84f), y(0.13f)),
                strokeWidth = w * 0.02f,
                cap = StrokeCap.Round,
            )
            drawLine(
                MissyColors.textPrimary,
                androidx.compose.ui.geometry.Offset(x(0.93f), y(0.14f)),
                androidx.compose.ui.geometry.Offset(x(0.97f), y(0.10f)),
                strokeWidth = w * 0.02f,
                cap = StrokeCap.Round,
            )
        } else {
            drawCircle(MissyColors.textPrimary, radius = w * 0.022f, center = androidx.compose.ui.geometry.Offset(x(0.84f), y(0.16f)))
            drawCircle(MissyColors.textPrimary, radius = w * 0.022f, center = androidx.compose.ui.geometry.Offset(x(0.94f), y(0.13f)))
        }
    }
}
