package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.domain.MeddicCell
import com.toptomcruise.missy.v2.data.domain.MeddicSource
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.WORD_JOINER
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import kotlinx.coroutines.delay

/*
 * 商機頁的 MEDDIC 小蛇卡（票 #411）：版面與數值搬 V0 的 `BrandMeddicHeaderRow`、`drawMeddicScale`、
 * `MeddicSummaryCell` 與 `BrandMeddicSourceSheet` 列來源的部分。確認、補充都在草稿那頁做。
 */

private class MeddicFacet(val key: String, val letter: String, val name: String, val short: String)

/** 順序同 [com.toptomcruise.missy.v2.data.domain.MEDDIC_KEYS]。 */
private val MeddicFacets = listOf(
    MeddicFacet("M", "M", "指標", "量化指標"),
    MeddicFacet("E", "E", "決策者", "預算決策者"),
    MeddicFacet("D1", "D", "決策標準", "決策標準"),
    MeddicFacet("D2", "D", "決策流程", "決策流程"),
    MeddicFacet("I", "I", "痛點", "痛點"),
    MeddicFacet("C", "C", "支持者", "內部支持者"),
)

private val MEDDIC_ENGLISH_KEYS = mapOf(
    "metrics" to "M",
    "economic_buyer" to "E",
    "decision_criteria" to "D1",
    "decision_process" to "D2",
    "pain" to "I",
    "champion" to "C",
)

private fun facetOf(key: String): MeddicFacet = MeddicFacets.first { it.key == key }

/** 單一來源：把 MEDDIC 代號（V2 短碼或英文 key）轉成畫面上的欄位名稱。 */
internal fun meddicFacetName(key: String): String? =
    (MEDDIC_ENGLISH_KEYS[key] ?: key).let { normalized -> MeddicFacets.firstOrNull { it.key == normalized }?.name }

internal fun MeddicState.label(): String = when (this) {
    MeddicState.GAP -> "缺口"
    MeddicState.NEEDS_REVIEW -> "待確認"
    MeddicState.EVIDENCE -> "有原文"
    MeddicState.CONFIRMED -> "已確認"
    MeddicState.MANUAL -> "你補的"
}

/** 只有待查不算有依據。 */
private val MeddicState.documented: Boolean
    get() = this == MeddicState.CONFIRMED || this == MeddicState.EVIDENCE || this == MeddicState.MANUAL

private const val GAP_FLASH_MILLIS = 1200L

/** DESIGN.md §4 詞彙保護：面向名與「缺：」「待確認：」不從中間換行。 */
internal fun keepWord(word: String): String = word.toList().joinToString(WORD_JOINER.toString())

/** 頁首兩行與讀屏那一句（V0 `summarizeBrandMeddicHeader`）；[missing]、[pending] 沒有就是 null。 */
internal data class MeddicHeader(val headline: String, val missing: String?, val pending: String?, val spoken: String)

internal fun meddicHeader(cells: List<MeddicCell>, protect: (String) -> String = { it }): MeddicHeader {
    val documented = cells.count { it.state.documented }
    val headline = "MEDDIC $documented／${cells.size} ${protect("有依據")}"
    fun names(state: MeddicState): String? = cells.filter { it.state == state }.takeIf { it.isNotEmpty() }
        ?.joinToString("、") { protect(facetOf(it.key).short) }
    val missing = names(MeddicState.GAP)
    val pending = names(MeddicState.NEEDS_REVIEW)
    // 讀屏念的是沒有接字符號、沒有冒號的那一句（V0 同樣組法）。
    val spoken = listOfNotNull(headline, missing?.let { "缺$it" }, pending?.let { "待確認$it" })
        .joinToString("，")
        .replace(WORD_JOINER.toString(), "")
    return MeddicHeader(headline, missing?.let { "${protect("缺：")}$it" }, pending?.let { "${protect("待確認：")}$it" }, spoken)
}

@Composable
internal fun DealMeddicSection(cells: List<MeddicCell>, onOpenDraft: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var openKey by rememberSaveable { mutableStateOf<String?>(null) }
    var flash by remember { mutableStateOf(false) }
    LaunchedEffect(flash) {
        if (flash) {
            delay(GAP_FLASH_MILLIS)
            flash = false
        }
    }
    Column(Modifier.fillMaxWidth()) {
        MeddicHeaderRow(cells, expanded) {
            expanded = !expanded
            flash = expanded
        }
        MissyFoldContainer(expanded) {
            Column(
                Modifier.padding(top = MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                cells.chunked(3).forEach { rowCells ->
                    Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.Top) {
                        rowCells.forEach { cell ->
                            MeddicSummaryCell(cell, flash && cell.state == MeddicState.GAP, Modifier.weight(1f)) {
                                openKey = cell.key
                            }
                        }
                    }
                }
            }
        }
    }
    cells.firstOrNull { it.key == openKey }?.let { cell ->
        MeddicSourceSheet(cell, onDismiss = { openKey = null }) { draftId ->
            openKey = null
            onOpenDraft(draftId)
        }
    }
}

@Composable
private fun MeddicHeaderRow(cells: List<MeddicCell>, expanded: Boolean, onClick: () -> Unit) {
    val header = meddicHeader(cells, ::keepWord)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deal-meddic")
            .clip(RoundedCornerShape(MissyRadii.row))
            .heightIn(min = MissySizes.rowMinHeight)
            .background(MissyColors.raisedGlass)
            .clickable(role = Role.Button, onClickLabel = if (expanded) "收起" else "展開", onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = header.spoken
                stateDescription = if (expanded) "已展開" else "已收合"
            }
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        MeddicSnake(MissySizes.brandHeaderSnakeWidth, cells.map { it.state })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            T1Text(header.headline, MissyType.titleRow)
            // 缺口與待確認各一行：併成一行時「·」兩側綁住，大字級會從詞中間斷。
            listOfNotNull(header.missing, header.pending).forEach { T1Text(it, MissyType.meta, MissyColors.textSecondary) }
        }
        Icon(
            if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = MissyColors.iconMuted,
        )
    }
}

@Composable
private fun MeddicSummaryCell(cell: MeddicCell, framed: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val facet = facetOf(cell.key)
    val shape = RoundedCornerShape(MissyRadii.compactMax)
    val fill = when (cell.state) {
        MeddicState.NEEDS_REVIEW -> MissyColors.highlighterTint
        MeddicState.EVIDENCE -> MissyColors.penTint
        MeddicState.CONFIRMED -> MissyColors.doneTint
        MeddicState.MANUAL, MeddicState.GAP -> MissyColors.raised
    }
    val edge = when (cell.state) {
        MeddicState.NEEDS_REVIEW -> MissyColors.highlighter
        MeddicState.EVIDENCE -> MissyColors.pen
        MeddicState.CONFIRMED -> MissyColors.done
        MeddicState.MANUAL -> MissyColors.textPrimary
        MeddicState.GAP -> MissyColors.borderUi
    }
    val ink = when (cell.state) {
        MeddicState.NEEDS_REVIEW -> MissyColors.highlighterText
        MeddicState.EVIDENCE -> MissyColors.pen
        MeddicState.CONFIRMED -> MissyColors.done
        MeddicState.MANUAL, MeddicState.GAP -> MissyColors.textSecondary
    }
    Column(
        modifier
            .testTag("meddic-cell-${cell.key}")
            .heightIn(min = MeddicCellMinHeight)
            .clip(shape)
            .background(fill)
            .border(
                if (framed) MissyBorders.emphasis else MissyBorders.glass,
                if (framed) MissyColors.textPrimary else edge,
                shape,
            )
            .clickable(role = Role.Button, onClickLabel = "看來源", onClick = onClick)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T1Text(facet.letter, MissyType.titleRow, ink, Modifier.weight(1f))
            T1Text(cell.state.label(), MissyType.micro, ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        T1Text(facet.name, MissyType.meta)
        if (cell.items.isNotEmpty()) {
            T1Text(numberWithUnit(cell.items.size, "個來源"), MissyType.micro, MissyColors.textSecondary)
        }
    }
}

private val MeddicCellMinHeight = 68.dp

/** 一格的每一個來源：哪一天哪一場、那句話；點一筆開那場草稿的 MEDDIC。 */
@Composable
private fun MeddicSourceSheet(cell: MeddicCell, onDismiss: () -> Unit, onOpenDraft: (String) -> Unit) {
    val facet = facetOf(cell.key)
    MissyBottomSheet(
        title = "${facet.letter} ${facet.name}${NO_BREAK_SPACE}·${NO_BREAK_SPACE}來源",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            if (cell.items.isEmpty()) T1Text("還沒有內容", MissyType.body, MissyColors.textSecondary)
            cell.items.forEach { item -> MeddicSourceCard(item) { onOpenDraft(item.draftId) } }
        }
    }
}

@Composable
private fun MeddicSourceCard(item: MeddicSource, onClick: () -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("meddic-source-${item.draftId}")
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .clickable(role = Role.Button, onClickLabel = "看這場", onClick = onClick)
            .padding(MissySpacing.x16),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Text(
                metaLine(listOf(item.kindLabel.ifEmpty { "錄音" }, T1Format.date(item.date), item.title)),
                MissyType.meta,
                MissyColors.textSecondary,
            )
            if (item.state == MeddicState.NEEDS_REVIEW) {
                T1Text(item.state.label(), MissyType.micro, MissyColors.highlighterText)
            }
            ProvenanceCardBody(
                statement = item.statement,
                quotes = item.quotes,
                answer = item.answer,
                state = item.state,
            )
        }
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

/** 商機頁來源卡與草稿頁展開的確認卡共用的出處內容：判斷、客戶原話與使用者答案。 */
@Composable
internal fun ProvenanceCardBody(
    statement: String,
    quotes: List<String>,
    answer: String,
    state: MeddicState,
    showAnswerLabel: Boolean = true,
) {
    if (statement.isNotBlank()) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.compactMin))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        ) {
            T1Text("Missy 建議", MissyType.micro)
            T1Text(statement, MissyType.body)
        }
    }
    quotes.forEach { quote ->
        T1Text("「${quote.trim('「', '」')}」", MissyType.body, MissyColors.pen)
    }
    if (answer.isNotBlank()) {
        if (showAnswerLabel) {
            val who = if (state == MeddicState.CONFIRMED) MeddicState.CONFIRMED else MeddicState.MANUAL
            T1Text(who.label(), MissyType.micro, MissyColors.textSecondary)
        }
        T1Text(answer, MissyType.body)
    }
}

/** V0 `MissyVectorAvatar` 的靜止姿勢（viewBox 100×64.2），背上六片鱗由尾到頭。 */
@Composable
private fun MeddicSnake(width: Dp, scales: List<MeddicState>) {
    Canvas(Modifier.size(width = width, height = width * 0.642f)) {
        val u = minOf(size.width / 100f, size.height / 64.2f)
        val ox = (size.width - 100f * u) / 2f
        val oy = (size.height - 64.2f * u) / 2f
        fun pt(x: Float, y: Float) = Offset(ox + x * u, oy + y * u)
        fun Path.start(x: Float, y: Float) = pt(x, y).let { moveTo(it.x, it.y) }
        fun Path.curve(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {
            val a = pt(x1, y1)
            val b = pt(x2, y2)
            val c = pt(x, y)
            cubicTo(a.x, a.y, b.x, b.y, c.x, c.y)
        }

        val bodyStroke = Stroke(width = 16.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = MissyColors.missy.copy(alpha = 0.72f)
        val belly = Path().apply {
            start(11.5f, 56.5f)
            curve(20.5f, 58.0f, 23.0f, 40.5f, 30.9f, 40.5f)
            curve(39.0f, 40.5f, 39.0f, 58.8f, 46.3f, 58.8f)
            curve(53.8f, 58.8f, 54.2f, 40.5f, 61.7f, 40.5f)
            curve(69.5f, 40.5f, 70.5f, 58.8f, 79.5f, 58.8f)
            curve(89.5f, 58.8f, 91.5f, 47.0f, 92.0f, 23.0f)
        }
        drawPath(belly, MissyColors.missyTint, style = Stroke(7.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val tail = Path().apply {
            start(7.2f, 49.5f)
            curve(14.0f, 55.5f, 20.5f, 32.5f, 30.9f, 32.5f)
            curve(39.0f, 32.5f, 40.5f, 50.8f, 46.3f, 51.0f)
        }
        drawPath(tail, body, style = bodyStroke)
        val middle = Path().apply {
            start(46.3f, 51.0f)
            curve(52.5f, 51.0f, 53.5f, 32.2f, 61.7f, 32.2f)
            curve(70.0f, 32.2f, 71.5f, 51.2f, 78.8f, 51.2f)
        }
        drawPath(middle, body, style = bodyStroke)
        val neck = Path().apply {
            start(78.8f, 51.2f)
            curve(85.5f, 51.2f, 85.2f, 40.0f, 85.6f, 22.0f)
        }
        drawPath(neck, body, style = bodyStroke)

        drawOval(MissyColors.missy, topLeft = pt(73.2f, 1.0f), size = Size(26.8f * u, 25.0f * u))
        drawArc(
            MissyColors.missyTint,
            startAngle = 12f,
            sweepAngle = 62f,
            useCenter = false,
            topLeft = pt(75.5f, 4.0f),
            size = Size(24.0f * u, 22.0f * u),
            style = Stroke(width = 4.2f * u, cap = StrokeCap.Round),
        )
        val cheek = 2.4f * u
        drawCircle(MissyColors.missyBlush, radius = cheek, center = pt(81.6f, 16.0f))
        drawCircle(MissyColors.missyBlush, radius = cheek * 0.92f, center = pt(97.5f, 11.2f))
        val eye = 1.95f * u
        drawCircle(MissyColors.textPrimary, radius = eye, center = pt(83.6f, 11.0f))
        drawCircle(MissyColors.textPrimary, radius = eye, center = pt(93.6f, 8.0f))

        val points = listOf(
            pt(13.5f, 49.5f),
            pt(24.5f, 34.5f),
            pt(36.8f, 35.5f),
            pt(55.0f, 35.5f),
            pt(67.2f, 34.5f),
            pt(82.5f, 45.5f),
        )
        scales.zip(points).forEach { (state, center) -> drawMeddicScale(center, 4.6f * u, state, u) }
    }
}

private fun DrawScope.drawMeddicScale(center: Offset, radius: Float, state: MeddicState, unit: Float) {
    fun dot(fill: androidx.compose.ui.graphics.Color, edge: androidx.compose.ui.graphics.Color, stroke: Stroke) {
        drawCircle(fill, radius, center)
        drawCircle(edge, radius, center, style = stroke)
    }
    when (state) {
        MeddicState.EVIDENCE -> dot(MissyColors.missy, MissyColors.raised, Stroke(1.6f * unit))
        MeddicState.CONFIRMED -> {
            dot(MissyColors.missy, MissyColors.raised, Stroke(1.6f * unit))
            val check = Path().apply {
                moveTo(center.x - radius * 0.42f, center.y + radius * 0.02f)
                lineTo(center.x - radius * 0.10f, center.y + radius * 0.36f)
                lineTo(center.x + radius * 0.45f, center.y - radius * 0.32f)
            }
            drawPath(check, MissyColors.textInverse, style = Stroke(1.5f * unit, cap = StrokeCap.Round))
        }
        MeddicState.NEEDS_REVIEW -> dot(MissyColors.highlighter, MissyColors.highlighterText, Stroke(1.8f * unit))
        MeddicState.MANUAL -> dot(MissyColors.textPrimary, MissyColors.raised, Stroke(1.6f * unit))
        MeddicState.GAP -> dot(
            MissyColors.raised,
            MissyColors.borderUi,
            Stroke(1.5f * unit, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.4f * unit, 1.8f * unit))),
        )
    }
}
