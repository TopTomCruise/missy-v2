package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.LocalMissySheetBottomInset
import com.toptomcruise.missy.v2.designsystem.LocalMissySheetTopInset
import com.toptomcruise.missy.v2.designsystem.MissyChatContainer
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.chatKeyboardPadding
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.designsystem.rememberMissyReducedMotion

/*
 * 票 #374：按下 Missy 打開的對話。外觀照 V0 `ui/MissyChat.kt` 搬（MissyReveal、TomSaid、MissySaid、
 * MissySentence、MissyComposer、SendCircle、ChatLoadingSkeleton），只換成 V2 的資料與動作。
 */

/** 空白時只有這一句招呼（V0 `MISSY_IDLE_LINE`）。 */
internal const val MISSY_IDLE_LINE = "想讓 Missy 做什麼，直接說"

/** 票 #514：正在問選哪一筆時，整張卡片就是那個選項；[label] 讀屏念的動作、[onPick] 跟下面的選項按鈕同一個動作。 */
internal data class ChoicePick(
    val label: String,
    val enabled: Boolean,
    val onPick: () -> Unit,
)

/** 票 #516：同一句使用者的回覆（一句話加接下來的卡片）放在同一個清單項目，才能量整段高度並從開頭看。 */
private data class ChatUnit(val key: String, val items: List<ChatItemView>)

private fun chatUnits(items: List<ChatItemView>): List<ChatUnit> {
    val units = mutableListOf<ChatUnit>()
    var index = 0
    while (index < items.size) {
        val first = items[index]
        if (first.mine) {
            units += ChatUnit(first.id, listOf(first))
            index++
            continue
        }
        val turn = first.id.substringBefore(':')
        val group = mutableListOf(first)
        index++
        while (index < items.size) {
            val next = items[index]
            if (next.mine || next.id.substringBefore(':') != turn) break
            group += next
            index++
        }
        units += ChatUnit(first.id, group)
    }
    return units
}

/** 對話裡的一列：一輪訊息，或一張提問待辦。 */
private sealed interface ChatRow {
    val key: String

    class Said(val unit: ChatUnit) : ChatRow {
        override val key = unit.key
    }

    class Asked(val ask: TodoAskView) : ChatRow {
        override val key = "ask:${ask.todoId}"
    }
}

/** 票 #543：提問待辦排在它出現（或被打字回答）的那一輪後面；那一輪不在了就放最下面。 */
private fun chatRows(units: List<ChatUnit>, asks: List<TodoAskView>): List<ChatRow> {
    val last = units.indices.associateBy { units[it].key.substringBefore(':') }
    val placed = asks.groupBy { if (it.after.isEmpty()) -1 else last[it.after] ?: units.lastIndex }
    return (-1..units.lastIndex).flatMap { index ->
        listOfNotNull(units.getOrNull(index)?.let(ChatRow::Said)) + placed[index].orEmpty().map(ChatRow::Asked)
    }
}

private suspend fun LazyListState.scrollToNewest(index: Int, offset: Int, animate: Boolean) =
    if (animate) animateScrollToItem(index, offset) else scrollToItem(index, offset)

@Composable
internal fun MissyChatSheet(chat: ChatView, actions: T1Actions, notice: @Composable () -> Unit = {}) {
    var openAskSourceId by rememberSaveable { mutableStateOf<String?>(null) }
    val wrapped = remember(actions) {
        object : T1Actions by actions {
            override fun openTodoAskSource(todoId: String) {
                openAskSourceId = todoId
                actions.openTodoAskSource(todoId)
            }
        }
    }
    MissyChatContainer(onDismissRequest = actions::closeMissy) {
        MissyReveal { MissyChatPanel(chat, wrapped, notice) }
    }
    openAskSourceId?.let { id ->
        chat.todoAsks.firstOrNull { it.todoId == id }?.let { ask ->
            TodoAskSourceSheet(
                ask = ask,
                onDismiss = { openAskSourceId = null },
                onOpenDraft = { draftId ->
                    actions.closeMissy()
                    actions.openDraftById(draftId, DraftTab.Summary)
                },
            )
        }
    }
    chat.renaming?.let { BrandNameSheet(it, actions) }
    chat.renamingDeal?.let { DealNameSheet(it, actions) }
    chat.profileEditor?.let { ProfileEditorSheet(it, actions) }
    chat.profileRecorder?.let { ProfileRecordingScreen(it, actions) }
    chat.companyInfoEditor?.let { CompanyInfoEditorSheet(it, actions) }
    chat.companyInfoCitation?.let { CompanyInfoCitationSheet(it, actions) }
}

@Composable
private fun MissyChatPanel(chat: ChatView, actions: T1Actions, notice: @Composable () -> Unit) {
    var text by rememberSaveable(chat.draftSeq) { mutableStateOf(chat.draft) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.95f).testTag("chat-panel")) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MissyMark(32.dp, MissyMood.Idle)
                Text("Missy", style = MissyType.titleSection, color = MissyColors.textPrimary, modifier = Modifier.semantics { heading() })
            }
            T1IconButton("收起 Missy", actions::closeMissy, modifier = Modifier.testTag("chat-close")) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = MissyColors.textPrimary)
            }
        }
        // 有新的一則或開始等回覆就回到最下面（V0 `MissyChat.kt`：最新的是清單第一項）。
        val listState = rememberLazyListState()
        val motion = !(rememberMissyReducedMotion() || LocalMissyReducedMotion.current)
        val rows = chatRows(chatUnits(chat.items), chat.todoAsks).asReversed()
        val newest = rows.firstNotNullOfOrNull { (it as? ChatRow.Said)?.unit }
        val followLatest = remember { mutableStateOf(true) }
        val autoScrolling = remember { mutableStateOf(false) }
        val autoTarget = remember { mutableStateOf<Pair<Int, Int>?>(null) }
        val initialized = remember { mutableStateOf(false) }
        LaunchedEffect(listState, chat.items.size, chat.waiting) {
            var previous = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .collect { position ->
                    if (position == previous) return@collect
                    previous = position
                    // 自己捲到回覆開頭不算使用者離開；其他位移都是使用者在看舊訊息。
                    if (!autoScrolling.value) {
                        if (position != autoTarget.value) {
                            followLatest.value = !listState.canScrollBackward
                        } else if (!listState.canScrollBackward) {
                            // 自己捲回最下面（也可能是剛剛送出後的終點）就重新跟隨最新。
                            followLatest.value = true
                        }
                    }
                }
        }
        suspend fun scrollNewest(index: Int, offset: Int, animate: Boolean = motion) {
            autoScrolling.value = true
            try {
                listState.scrollToNewest(index, offset, animate)
            } finally {
                autoTarget.value = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                autoScrolling.value = false
            }
        }
        LaunchedEffect(chat.waiting, newest?.key, chat.items.size) {
            if (!initialized.value) {
                initialized.value = true
                return@LaunchedEffect
            }
            val unit = newest ?: return@LaunchedEffect
            val mine = unit.items.first().mine
            if (mine) {
                // 剛送出：跟到最下面看自己的訊息和等待中的回覆。
                followLatest.value = true
                scrollNewest(0, 0)
                return@LaunchedEffect
            }
            if (chat.waiting) {
                if (followLatest.value) scrollNewest(0, 0)
                return@LaunchedEffect
            }
            if (!followLatest.value) return@LaunchedEffect
            // 量新的回覆整段有多高，再決定要停在最下面還是把開頭對到上面。
            var info = listState.layoutInfo
            var first = info.visibleItemsInfo.firstOrNull { it.index == 0 }
            if (first == null) {
                // 前一段看的是長回覆、人還停在它開頭時，新回覆還捲在畫面外；先捲到清單起點量高度。
                scrollNewest(0, 0, animate = false)
                info = listState.layoutInfo
                first = info.visibleItemsInfo.firstOrNull { it.index == 0 }
                if (first == null) return@LaunchedEffect
            }
            val offset = (first.size - info.viewportEndOffset).coerceAtLeast(0)
            scrollNewest(0, offset)
        }
        LazyColumn(
            state = listState,
            reverseLayout = true,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("chat-list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
        ) {
            if (chat.waiting) {
                item(key = "waiting") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        chat.progress?.let { MissySaid { MissySentence(it) } }
                        ChatLoadingSkeleton()
                    }
                }
            }
            // 同時只做一件：做著的時候其他會動到資料的鈕一起反灰，不能按了沒反應。
            items(rows, key = { it.key }) { row ->
                when (row) {
                    is ChatRow.Asked -> ChatTodoAskCard(ask = row.ask, canAct = chat.online && !chat.busy, actions = actions)
                    is ChatRow.Said -> if (row.unit.items.size == 1) {
                        ChatItem(row.unit.items.single(), chat.online && !chat.busy, chat.online, actions)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.unit.items.forEach { ChatItem(it, chat.online && !chat.busy, chat.online, actions) }
                        }
                    }
                }
            }
            if (chat.items.isEmpty() && chat.todoAsks.isEmpty()) item(key = "empty") { MissySaid { MissySentence(MISSY_IDLE_LINE) } }
        }
        // 完成、移除、改字的「復原」。
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { notice() }
        val note = if (!chat.online) "沒有網路，連上後再試" else chat.notice
        MissyComposer(
            text = text,
            onTextChange = {
                text = it
                actions.setChatDraft(it)
            },
            note = note,
            canSend = chat.online && !chat.busy && text.isNotBlank(),
            onSend = { actions.sendChat(text) },
        )
    }
}

@Composable
private fun ChatItem(item: ChatItemView, canAct: Boolean, online: Boolean, actions: T1Actions) {
    val retry: (@Composable () -> Unit)? = item.retryLabel?.let { label ->
        {
            SmallPillButton(
                label,
                onClick = { actions.retryChat(item.id) },
                enabled = canAct,
                modifier = Modifier.testTag("chat-retry:${item.id}"),
            )
        }
    }
    if (item.mine) {
        TomSaid(item.text, item.failure, retry)
    } else {
        MissySaid {
            if (item.text.isNotBlank()) MissySentence(item.text)
            if (item.points.isNotEmpty()) ChatPoints(item.id, item.points, actions)
            if (item.companyCitations.isNotEmpty()) ChatCompanyCitations(item.id, item.companyCitations, actions)
            ChatCards(item, canAct, online, actions)
            if (item.choices.isNotEmpty()) ChatChoiceList(item.choices, canAct, online, actions)
            retry?.invoke()
        }
    }
}

@Composable
private fun ChatCards(item: ChatItemView, canAct: Boolean, online: Boolean, actions: T1Actions, pick: ChoicePick? = null) {
    item.card?.let { ChatBrandCard(item.id, it, canAct, actions, pick) }
    item.contact?.let { ChatContactCard(item.id, it, canAct, actions, pick) }
    item.deal?.let { ChatDealCard(item.id, it, canAct, actions, pick) }
    item.todo?.let { ChatTodoCard(item.id, it, canAct, online, actions, pick) }
    item.profile?.let { ChatProfileCard(item.id, it, canAct, online, actions) }
    item.companyInfo?.let { ChatCompanyInfoCard(item.id, it, canAct, online, actions) }
    item.watch?.let { watch ->
        androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WatchCard(
                watch = watch,
                solo = false,
                enabled = canAct && online,
                onUpdate = { req -> actions.updateWatch(watch.watchId, req) },
                onStop = { actions.stopWatch(watch.watchId) },
                onResume = { actions.resumeWatch(watch.watchId) },
            )
            if (item.watchCanUndo || item.watchNote != null) {
                BrandCard { ChatCardFooter(item.id, item.watchNote, item.watchCanUndo, canAct, actions) }
            }
        }
    }
    if (item.watch == null && item.watchNote != null) {
        BrandCard { ChatCardFooter(item.id, item.watchNote, false, canAct, actions) }
    }
}

/** 票 #421、#540：重點一句一句列，出處收成一顆「看出處」；點開才列、同一筆只列一次，按了打開原本那一筆。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatPoints(entryId: String, points: List<ChatPointView>, actions: T1Actions) {
    val sources = remember(points) { uniqueChatSources(points) }
    var expanded by rememberSaveable(entryId) { mutableStateOf(false) }
    BrandCard(modifier = Modifier.testTag("chat-points:$entryId")) {
        points.forEachIndexed { index, point ->
            if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
            Text(
                noOrphan(point.text),
                style = MissyType.body,
                color = MissyColors.textPrimary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
            )
        }
    }
    if (sources.isNotEmpty()) {
        SmallPillButton(
            text = if (expanded) "收起出處" else "看出處（${numberWithUnit(sources.size, "筆")}）",
            onClick = { expanded = !expanded },
            modifier = Modifier
                .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
                .testTag("chat-sources-toggle:$entryId"),
        )
        MissyFoldContainer(expanded = expanded) {
            Column(
                Modifier.fillMaxWidth().padding(top = MissySpacing.x4),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    sources.forEach { source ->
                        SmallPillButton(
                            source.label,
                            onClick = { actions.openChatSource(source.id) },
                            enabled = !source.gone,
                            modifier = Modifier.testTag("chat-source:${source.id}"),
                        )
                    }
                }
                sources.forEach { source -> source.note?.let { Meta("${source.label}：$it") } }
            }
        }
    }
}

/**
 * 票 #436：問句下面的選項。某一筆＝原本的卡片；票 #514：還在問時整張卡片就是那個選項，不再重複放一顆鈕。
 * 其他是一排按鈕。選過的那一筆留一個記號，其他卡片回到原本的點法。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatChoiceList(choices: List<ChatChoiceView>, canAct: Boolean, online: Boolean, actions: T1Actions) {
    val (cards, words) = choices.partition { it.card != null }
    cards.forEach { choice ->
        val pick = choice.card?.takeIf { choice.open }?.let {
            ChoicePick(choice.label, canAct, onPick = { actions.retryChat(choice.id) })
        }
        choice.card?.let { card ->
            ChatCards(card, canAct, online, actions, pick)
            card.retryLabel?.let { label ->
                SmallPillButton(label, onClick = { actions.retryChat(card.id) }, enabled = canAct)
            }
        }
        if (choice.chosen) ChatChoiceButton(choice, canAct, actions)
    }
    if (words.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            words.forEach { ChatChoiceButton(it, canAct, actions) }
        }
    }
}

/** 按過的那一個不是按鈕：墨底打勾；其他反灰。 */
@Composable
private fun ChatChoiceButton(choice: ChatChoiceView, canAct: Boolean, actions: T1Actions) {
    val spoken = choice.name?.let { "${choice.label}：$it" } ?: choice.label
    if (choice.chosen) {
        // 外框和旁邊的膠囊按鈕一樣高（48dp），並排才不會高低不齊。
        Box(
            Modifier.testTag("chat-option-chosen:${choice.id}")
                .clearAndSetSemantics { contentDescription = "已選：$spoken" }
                .heightIn(min = MissySizes.minTouch),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier.heightIn(min = MissySizes.smallPillMinHeight)
                    .background(MissyColors.textPrimary, RoundedCornerShape(MissyRadii.cell))
                    .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = MissyColors.textInverse, modifier = Modifier.size(16.dp))
                Text(noOrphan(choice.label), style = MissyType.label, color = MissyColors.textInverse)
            }
        }
        return
    }
    SmallPillButton(
        choice.label,
        onClick = { actions.retryChat(choice.id) },
        enabled = canAct && choice.open,
        modifier = Modifier
            .testTag(if (choice.open) "chat-retry:${choice.id}" else "chat-option-off:${choice.id}")
            .semantics { contentDescription = spoken },
    )
}

/** 品牌卡就是品牌清單那一列（[BrandRow]）；下面多一顆「復原」。 */
@Composable
private fun ChatBrandCard(entryId: String, card: ChatBrandCardView, canAct: Boolean, actions: T1Actions, pick: ChoicePick? = null) {
    BrandCard(
        modifier = if (pick != null && card.row == null) Modifier.testTag("chat-brand:${card.brandId}") else Modifier,
        onClick = pick?.takeIf { card.row == null }?.onPick,
        enabled = pick?.enabled ?: true,
        onClickLabel = pick?.label,
    ) {
        val row = card.row
        if (row != null) {
            BrandRow(
                row,
                subtitle = brandRowSubtitle(row),
                tag = "chat-brand:${row.brandId}",
                stage = row.stage,
                // 平常點名稱＝改名，其他地方＝進品牌頁；正在問選哪一筆時整張卡都是那個選項。
                onName = if (pick == null) ({ actions.openRenameBrand(row.brandId) }) else null,
                nameModifier = if (pick != null) Modifier.testTag("chat-brand-name:${row.brandId}") else Modifier,
                enabled = pick?.enabled ?: true,
                onClickLabel = pick?.label,
                onClick = if (pick != null) {
                    pick.onPick
                } else {
                    {
                        actions.closeMissy()
                        actions.openBrand(row.brandId)
                    }
                },
            )
        }
        ChatCardFooter(entryId, card.note, card.canUndo, canAct, actions)
    }
}

/** 聯絡人卡就是聯絡人頁那一張（[ContactCardFields]）；下面多一顆「復原」。 */
@Composable
private fun ChatContactCard(entryId: String, contact: ChatContactCardView, canAct: Boolean, actions: T1Actions, pick: ChoicePick? = null) {
    BrandCard(
        modifier = if (pick != null) Modifier.testTag("chat-contact:${contact.contactId}") else Modifier,
        onClick = pick?.onPick,
        enabled = pick?.enabled ?: true,
        onClickLabel = pick?.label,
    ) {
        contact.card?.let { ContactCardFields(it, actions.contactCards, host = "chat:$entryId", readOnly = pick != null) }
        ChatCardFooter(entryId, contact.note, contact.canUndo, canAct, actions)
    }
}

/** 商機卡就是品牌頁那一列（[DealRow]），多了階段點；下面多一顆「復原」。 */
@Composable
private fun ChatDealCard(entryId: String, card: ChatDealCardView, canAct: Boolean, actions: T1Actions, pick: ChoicePick? = null) {
    BrandCard(
        modifier = if (pick != null && card.deal == null) Modifier.testTag("chat-deal:${card.dealId}") else Modifier,
        onClick = pick?.takeIf { card.deal == null }?.onPick,
        enabled = pick?.enabled ?: true,
        onClickLabel = pick?.label,
    ) {
        card.deal?.let { deal ->
            DealRow(
                deal,
                tag = "chat-deal:${deal.dealId}",
                stage = deal.stage,
                // 平常點名稱＝改名，其他地方＝進商機頁；正在問選哪一筆時整張卡都是那個選項。
                onName = if (pick == null) ({ actions.openRenameDeal(deal.dealId) }) else null,
                nameModifier = if (pick != null) Modifier.testTag("chat-deal-name:${deal.dealId}") else Modifier,
                enabled = pick?.enabled ?: true,
                onClickLabel = pick?.label,
                onClick = if (pick != null) {
                    pick.onPick
                } else {
                    {
                        actions.closeMissy()
                        actions.openDealOf(card.brandId, deal.dealId)
                    }
                },
            )
        }
        ChatCardFooter(entryId, card.note, card.canUndo, canAct, actions)
    }
}

/** 待辦就是商機頁那一列（[DealTodoRow]）：點文字改、右滑完成、左滑稍後都是原本的。 */
@Composable
private fun ChatTodoCard(entryId: String, card: ChatTodoCardView, canAct: Boolean, online: Boolean, actions: T1Actions, pick: ChoicePick? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (pick == null) {
                    Modifier
                } else {
                    Modifier.clickable(enabled = pick.enabled, role = Role.Button, onClickLabel = pick.label, onClick = pick.onPick)
                },
            )
            .testTag("chat-todo:${card.todoId}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        card.deal?.let { deal -> ChatDealCard(entryId, deal, canAct, actions, pick) }
        if (card.row != null) {
            if (card.deal == null && card.dealName.isNotEmpty()) Meta("商機：${card.dealName}", modifier = Modifier.padding(horizontal = 4.dp))
            if (pick != null) {
                TodoSwipeRow(
                    todoId = card.row.todoId,
                    text = card.row.text,
                    revision = card.row.revision,
                    dueLabel = card.row.dueLabel,
                    state = TodoState.TODO_STATE_ADDED,
                    hasWakeTime = card.row.hasWakeTime,
                    availability = card.row.actions,
                    sync = card.row.sync,
                    online = online,
                    actions = actions,
                    picking = true,
                )
            } else {
                DealTodoRow(card.row, actions, online)
            }
        }
        if (card.note != null || card.canUndo) BrandCard { ChatCardFooter(entryId, card.note, card.canUndo, canAct, actions) }
    }
}

@Composable
internal fun ChatCardFooter(entryId: String, note: String?, canUndo: Boolean, canAct: Boolean, actions: T1Actions) {
    note?.let { Meta(it, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).testTag("chat-note:$entryId")) }
    if (canUndo) {
        HorizontalDivider(color = MissyColors.borderSubtle)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
            SmallPillButton(
                "復原",
                onClick = { actions.undoChatCard(entryId) },
                enabled = canAct,
                modifier = Modifier.testTag("chat-undo:$entryId"),
            )
        }
    }
}

/**
 * R1-6 / DESIGN 10: the conversation grows out of the Missy circle at the bottom centre (520ms); with reduced
 * motion it is simply there.
 */
@Composable
private fun MissyReveal(content: @Composable () -> Unit) {
    val motion = !(rememberMissyReducedMotion() || LocalMissyReducedMotion.current)
    val progress = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (motion) progress.animateTo(1f, tween(MissyMotion.MISSY_OPEN_MS, easing = MissyMotion.Emphasized))
    }
    val top = LocalMissySheetTopInset.current
    val navBar = LocalMissySheetBottomInset.current
    Box(
        Modifier.graphicsLayer {
            val p = progress.value
            if (p < 1f) {
                clip = true
                shape = object : Shape {
                    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                        val origin = Offset(size.width / 2f, size.height)
                        val full = kotlin.math.hypot(size.width / 2f, size.height)
                        val start = with(density) { 28.dp.toPx() }
                        val r = start + (full - start) * p
                        return Outline.Generic(Path().apply { addOval(Rect(origin, r)) })
                    }
                }
            } else {
                clip = false
            }
        }.padding(top = top).chatKeyboardPadding(navBar),
    ) { content() }
}

@Composable
private fun TomSaid(text: String, status: String?, action: (@Composable () -> Unit)?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        // The bubble wraps its text and never takes more than 82% of the row.
        Column(
            Modifier.fillMaxWidth(0.82f),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                Modifier.background(MissyColors.textPrimary, RoundedCornerShape(20.dp, 20.dp, 8.dp, 20.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(noOrphan(text), style = MissyType.body, color = MissyColors.textInverse)
            }
            status?.let { Text(it, style = MissyType.meta, color = MissyColors.textSecondary) }
            action?.invoke()
        }
    }
}

@Composable
private fun MissySaid(content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.padding(top = 4.dp).size(28.dp).clip(CircleShape)
                .background(MissyColors.canvas, CircleShape)
                .border(1.dp, MissyColors.borderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) { MissyMark(25.dp, MissyMood.Idle) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun MissySentence(text: String) {
    Text(noOrphan(text), style = MissyType.body, color = MissyColors.textPrimary, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun MissyComposer(text: String, onTextChange: (String) -> Unit, note: String?, canSend: Boolean, onSend: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MissyColors.raised)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            note?.let {
                Text(noOrphan(it), style = MissyType.meta, color = MissyColors.textSecondary, modifier = Modifier.testTag("chat-composer-note"))
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    placeholder = { Text("跟 Missy 說", style = MissyType.body, color = MissyColors.textSecondary) },
                    modifier = Modifier.weight(1f).testTag("chat-input"),
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 4,
                )
                SendCircle(enabled = canSend, onClick = onSend)
            }
        }
    }
}

@Composable
private fun SendCircle(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.padding(bottom = 4.dp).size(48.dp).clip(CircleShape)
            .background(if (enabled) MissyColors.textPrimary else MissyColors.borderStrong, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag("chat-send"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "送出", tint = MissyColors.textInverse, modifier = Modifier.size(20.dp))
    }
}

/**
 * R0-12: while Missy's reply is on its way, two quiet card outlines hold its place; they carry 「載入中」 for
 * TalkBack and do not animate.
 */
@Composable
private fun ChatLoadingSkeleton() {
    Column(
        Modifier.fillMaxWidth().testTag("chat-waiting").semantics(mergeDescendants = true) { contentDescription = "載入中" },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        listOf(0.9f, 0.7f).forEach { widthFraction ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(28.dp).background(MissyColors.sunken, CircleShape))
                Column(
                    Modifier.weight(1f).background(MissyColors.raised, RoundedCornerShape(20.dp))
                        .border(1.dp, MissyColors.borderSubtle, RoundedCornerShape(20.dp)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.fillMaxWidth(0.4f).height(12.dp).background(MissyColors.sunken, RoundedCornerShape(8.dp)))
                    Box(Modifier.fillMaxWidth(widthFraction).height(16.dp).background(MissyColors.sunken, RoundedCornerShape(8.dp)))
                    Box(Modifier.fillMaxWidth(widthFraction * 0.8f).height(16.dp).background(MissyColors.sunken, RoundedCornerShape(8.dp)))
                }
            }
        }
    }
}
