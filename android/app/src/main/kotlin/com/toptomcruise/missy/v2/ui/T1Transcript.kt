package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

private data class Occurrence(
    val lineIndex: Int,
    val occurrence: Int,
    val timecode: String,
    val before: String,
    val after: String,
)

private fun occurrences(lines: List<TranscriptLineView>, needle: String): List<Occurrence> {
    if (needle.isBlank()) return emptyList()
    val out = mutableListOf<Occurrence>()
    lines.forEachIndexed { index, line ->
        var from = 0
        var n = 0
        while (from <= line.text.length - needle.length) {
            val at = line.text.indexOf(needle, from)
            if (at < 0) break
            out += Occurrence(
                lineIndex = index,
                occurrence = n,
                timecode = line.timecode,
                before = line.text.substring(maxOf(0, at - 12), at),
                after = line.text.substring(at + needle.length, minOf(line.text.length, at + needle.length + 12)),
            )
            n++
            from = at + needle.length
        }
    }
    return out
}

@Composable
fun TranscriptTab(
    ui: T1Ui,
    draft: DraftView?,
    transcript: TranscriptView?,
    session: DraftSession,
    actions: T1Actions,
) {
    if (transcript == null || transcript.lines.isEmpty()) {
        val live = transcript?.let { view -> ui.processing?.takeIf { it.recordingId == view.recordingId } }
        val emptyTranscript = live?.detail == ProcessingPhases.EmptyTranscript
        val active = live?.phase == ProcessingPhases.Uploading || live?.phase == ProcessingPhases.Drafting
        val title = when {
            transcript == null -> "正在讀取逐字稿"
            emptyTranscript -> "這段錄音沒有聽到說話"
            !ui.sync.online -> "等網路中"
            active -> "逐字稿還在轉"
            live?.phase == ProcessingPhases.Failed -> "逐字稿沒有轉出來"
            live?.phase == ProcessingPhases.Quota -> "今天的整理次數用完了"
            else -> "這裡還沒有逐字稿"
        }
        val meta = when {
            transcript == null -> "好了就會顯示在這裡。"
            emptyTranscript -> "麥克風有開著，但沒有收到能轉成文字的聲音。"
            !ui.sync.online -> "連上網路就會自動接著轉，轉好會出現在這裡。"
            active -> "轉好之後，這裡可以點句子直接改字。"
            live?.phase == ProcessingPhases.Failed -> "這段聲音還在手機，回處理頁可以看到原因。"
            live?.phase == ProcessingPhases.Quota -> "明天 00:00 後會自動接著轉。"
            else -> "轉好之後，這裡可以點句子直接改字。"
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .padding(MissySpacing.x20),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            RowText(title)
            Meta(meta)
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(18.dp))
        Meta(transcript.transcriptExpiresLabel?.let { "逐字稿保留到 $it，只在這支手機" } ?: "逐字稿只在這支手機")
    }
    Spacer(Modifier.height(MissySpacing.x8))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(horizontal = MissySpacing.x12),
    ) {
        ToolRow("修正用詞", "輸入原詞，列出所有位置，一次改掉") {
            session.sheet = SheetKind.Vocab
            session.vocabEdit = null
            session.vocabDraft = null
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
        ToolRow("Missy 記住的詞 ${transcript.terms.size}", "之後轉逐字稿會把這些詞當提示") {
            session.sheet = SheetKind.Vocab
            session.vocabEdit = null
            session.vocabDraft = null
        }
    }
    Spacer(Modifier.height(MissySpacing.x8))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Box(
            Modifier
                .clip(RoundedCornerShape(MissyRadii.chip))
                .background(MissyColors.highlighterTint)
                .padding(horizontal = MissySpacing.x8, vertical = 3.dp),
        ) { T1Text("可能聽錯", MissyType.micro) }
        Meta("黃色是可能聽錯的詞，點它會給建議；點任何一句都能直接改字。")
    }
    Meta("講者分錯、或要改名，點逐字稿上的講者。", Modifier.padding(vertical = MissySpacing.x8))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(horizontal = MissySpacing.x16),
    ) {
        transcript.missingRanges.forEach { range ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = MissySpacing.x8)
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(MissyRadii.compactMin))
                    .padding(MissySpacing.x12),
            ) {
                Meta("${T1Format.range(range.startMs, range.endMs)} 沒有逐字稿（這段略過了）")
            }
        }
        transcript.lines.forEachIndexed { index, line ->
            TranscriptLine(
                ui = ui,
                draft = draft,
                transcript = transcript,
                line = line,
                index = index,
                session = session,
                actions = actions,
            )
            if (index < transcript.lines.lastIndex) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
            }
        }
    }
}

@Composable
private fun ToolRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Column(Modifier.weight(1f)) {
            RowText(title)
            T1Text(subtitle, MissyType.micro)
        }
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

@Composable
private fun TranscriptLine(
    ui: T1Ui,
    draft: DraftView?,
    transcript: TranscriptView,
    line: TranscriptLineView,
    index: Int,
    session: DraftSession,
    actions: T1Actions,
) {
    val term = session.term
    val editingTerm = term != null && term.line == index
    Column(Modifier.fillMaxWidth().padding(vertical = MissySpacing.x8)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        ) {
            if (index > 0 && transcript.lines.getOrNull(index - 1)?.text?.isEmpty() == true) {
                // 拆段後半由資料層支援時再顯示「同段後半」。
            }
            Box(
                modifier = Modifier
                    .heightIn(min = MissySizes.minTouch)
                    .clickable(role = Role.Button) {
                        session.spkLine = index
                        session.spkTarget = line.speakerLabel
                        session.spkScope = SpeakerScope.One
                        session.spkRename = false
                        session.sheet = SheetKind.Speaker
                    }
                    .padding(end = MissySpacing.x4),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(MissyRadii.chip))
                        .background(MissyColors.sunken)
                        .padding(horizontal = MissySpacing.x8, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    T1Text(line.speakerName, MissyType.micro)
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(14.dp))
                }
            }
            TimecodeChip(line.timecode) {
                session.source = SourceView(
                    availability = sourceAvailability(transcript),
                    timecode = line.timecode,
                    text = line.text,
                    excerpt = line.text,
                    title = draft?.title.orEmpty(),
                    dateLabel = draft?.dateLabel,
                    audioUntilLabel = draft?.audioUntilLabel,
                    transcriptUntilLabel = draft?.transcriptUntilLabel,
                )
                session.sheet = SheetKind.Source
            }
            line.splitHint?.let {
                Chip("可能有兩個人", MissyColors.highlighterTint, MissyColors.highlighterText)
            }
        }
        if (session.lineEdit == index) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = MissySpacing.x8)
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(MissyColors.raised)
                    .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.compactMin))
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                T1Input(
                    value = session.lineDraft,
                    onValueChange = { session.lineDraft = it },
                    placeholder = "第 ${index + 1} 句逐字稿",
                    minHeight = 120.dp,
                    maxLines = 6,
                    autoFocus = true,
                )
                Meta("直接改聽錯的字；只改標點也可以。")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
                    SecondaryPillButton("取消", onClick = {
                        session.lineEdit = null
                        session.lineDraft = ""
                    })
                    PrimaryPillButton("完成", enabled = session.lineDraft.isNotBlank(), onClick = {
                        val before = line.text
                        val after = session.lineDraft
                        if (after == before) {
                            session.lineEdit = null
                            session.lineDraft = ""
                        } else {
                            val diff = diffSpan(before, after)
                            val others = if (diff.old.length >= 2 && !punctOnly(diff.old)) {
                                occurrences(transcript.lines, diff.old).filterNot { it.lineIndex == index }
                            } else {
                                emptyList()
                            }
                            if (others.isNotEmpty()) {
                                session.term = TermEditState(
                                    base = diff.old,
                                    replacement = diff.next.ifBlank { diff.old },
                                    line = index,
                                    all = true,
                                    fromLine = true,
                                    editedAfter = after,
                                )
                                session.lineEdit = null
                                session.lineDraft = ""
                            } else {
                                actions.editTranscriptLine(transcript.recordingId, line.ordinal, after)
                                session.localUndo = { actions.editTranscriptLine(transcript.recordingId, line.ordinal, before) }
                                session.notice = NoticeView(
                                    if (diff.old.isBlank()) "已改第 ${index + 1} 句" else "已改「${clip(diff.old)}」→「${clip(diff.next)}」",
                                    UndoView("local-line-$index", "已改第 ${index + 1} 句"),
                                )
                                session.lineEdit = null
                                session.lineDraft = ""
                            }
                        }
                    })
                }
            }
        } else {
            val annotated = buildAnnotatedString {
                var from = 0
                val pattern = Regex(transcript.suspectTerms.joinToString("|") { Regex.escape(it) })
                if (transcript.suspectTerms.isEmpty()) {
                    append(noOrphan(line.text))
                } else {
                    pattern.findAll(line.text).forEach { match ->
                        if (match.range.first > from) append(noOrphan(line.text.substring(from, match.range.first)))
                        val word = match.value
                        withLink(
                            LinkAnnotation.Clickable(
                                tag = word,
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        background = MissyColors.highlighterTint,
                                        color = MissyColors.textPrimary,
                                        textDecoration = TextDecoration.Underline,
                                    ),
                                ),
                                linkInteractionListener = {
                                    session.term = TermEditState(word, "", index, all = true)
                                },
                            ),
                        ) { append(word) }
                        from = match.range.last + 1
                    }
                    if (from < line.text.length) append(noOrphan(line.text.substring(from)))
                }
            }
            val probe = LocalTextOverflowProbe.current
            Text(
                text = annotated,
                style = MissyType.body.copy(color = MissyColors.textPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.minTouch)
                    .clickable(role = Role.Button) {
                        session.lineEdit = index
                        session.lineDraft = line.text
                        session.term = null
                    }
                    .padding(vertical = MissySpacing.x8),
                onTextLayout = { result ->
                    if (result.hasVisualOverflow) probe?.add(line.text)
                },
            )
        }
        if (editingTerm) {
            TermEditor(transcript, session, actions, term)
        }
    }
}

@Composable
private fun TermEditor(transcript: TranscriptView, session: DraftSession, actions: T1Actions, term: TermEditState) {
    val found = occurrences(transcript.lines, term.base)
    val count = found.size
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x8)
            .clip(RoundedCornerShape(MissyRadii.card))
            .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T1Text("改錯字", MissyType.label, modifier = Modifier.weight(1f))
            T1IconButton("收合", { session.term = null }) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
            }
        }
        Meta("「${term.base}」在這份逐字稿出現 $count 處")
        if (term.fromLine) Meta("這句已照你改的版本；下面只決定其他位置要不要一起改。")
        T1Text("改成", MissyType.label)
        T1Input(
            value = term.replacement,
            onValueChange = { session.term = term.copy(replacement = it) },
            singleLine = true,
            autoFocus = true,
        )
        transcript.suggestions[term.base]?.let { suggestion ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                T1Text("Missy 覺得是", MissyType.micro)
                SmallPillButton(suggestion, onClick = { session.term = term.copy(replacement = suggestion) })
            }
        }
        SwitchRow(
            checked = term.all,
            title = if (count > 1) "一起改這 $count 處" else "只改這一處",
            subtitle = if (count > 1) "同一份逐字稿裡一樣的錯字一次改掉" else "這份逐字稿只有這一處",
        ) { session.term = term.copy(all = it) }
        if (term.all && count > 0) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.compactMin))
                    .padding(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                found.forEach { occurrence ->
                    Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        T1Text(occurrence.timecode, MissyType.micro, MissyColors.pen)
                        T1Text("…${occurrence.before}${term.base}${occurrence.after}…", MissyType.meta)
                    }
                }
            }
        }
        T1Text("要不要記住", MissyType.label)
        RememberControl(term.remember) { session.term = term.copy(remember = it) }
        Meta("記住後，下次開會轉逐字稿會把正確的詞當提示；只存在這台手機。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("取消", onClick = { session.term = null })
            PrimaryPillButton(
                "改好",
                enabled = term.replacement.isNotBlank() && term.replacement.trim() != term.base,
                onClick = {
                    val replacement = term.replacement.trim()
                    val snapshot = transcript.lines.map { it.ordinal to it.text }
                    val changedLines = mutableListOf<Pair<Int, String>>()
                    transcript.lines.forEachIndexed { index, line ->
                        val chosen = if (term.all) {
                            replaceAll(line.text, term.base, replacement)
                        } else if (index == term.line) {
                            replaceOccurrence(line.text, term.base, replacement, term.occurrence)
                        } else {
                            line.text
                        }
                        val next = if (term.fromLine && index == term.line) {
                            replaceAll(term.editedAfter ?: line.text, term.base, replacement)
                        } else {
                            chosen
                        }
                        if (next != line.text) changedLines += line.ordinal to next
                    }
                    changedLines.forEach { (ordinal, text) ->
                        actions.editTranscriptLine(transcript.recordingId, ordinal, text)
                    }
                    val remembered = term.remember && actions.rememberTerm(term.base, replacement)
                    session.localUndo = {
                        snapshot.forEach { (ordinal, old) ->
                            actions.editTranscriptLine(transcript.recordingId, ordinal, old)
                        }
                        if (remembered) actions.forgetTerm(term.base)
                    }
                    session.notice = NoticeView(
                        "已改 ${found.size} 處「${term.base}」→「$replacement」" + if (remembered) "，並記住這個詞" else "",
                        UndoView("local-term-${term.line}", "已改詞"),
                    )
                    session.term = null
                    session.lineEdit = null
                },
            )
        }
    }
}

@Composable
fun VocabSheet(draft: DraftView?, transcript: TranscriptView?, session: DraftSession, actions: T1Actions) {
    val terms = transcript?.terms.orEmpty()
    if (transcript == null) return
    val found = if (session.vocabFound.isBlank()) emptyList() else occurrences(transcript.lines, session.vocabFound)
    MissyBottomSheet(title = "修正用詞", onDismissRequest = { session.sheet = null }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.compactMin))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text("改一個詞", MissyType.titleSection)
            Meta("輸入逐字稿上的原詞，就會列出所有出現的位置。快捷選項和自己打字效力相同。")
            T1Text("原詞", MissyType.label)
            T1Input(value = session.vocabBase, onValueChange = {
                session.vocabBase = it
                session.vocabFound = ""
            }, singleLine = true, placeholder = "例如九一APP")
            T1Text("正確的詞", MissyType.label)
            T1Input(value = session.vocabGood, onValueChange = { session.vocabGood = it }, singleLine = true, placeholder = "例如91APP")
            if (session.vocabFound.isNotBlank()) {
                if (found.isEmpty()) {
                    T1Text("這段逐字稿沒有這個詞。", MissyType.label, MissyColors.highlighterText)
                } else {
                    T1Text("「${session.vocabFound}」出現 ${found.size} 處，會一起改", MissyType.meta, MissyColors.textPrimary)
                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        found.forEach { occurrence ->
                            Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                                T1Text(occurrence.timecode, MissyType.micro, MissyColors.pen)
                                T1Text("…${occurrence.before}${session.vocabFound}${occurrence.after}…", MissyType.meta)
                            }
                        }
                    }
                }
            }
            T1Text("要不要記住", MissyType.label)
            RememberControl(session.vocabRemember) { session.vocabRemember = it }
            Meta("記住後，下次開會轉逐字稿會把正確的詞當提示；只存在這台手機。")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
                SecondaryPillButton(
                    "看所有位置",
                    enabled = session.vocabBase.isNotBlank(),
                    onClick = { session.vocabFound = session.vocabBase.trim() },
                )
                PrimaryPillButton(
                    "套用修正",
                    enabled = session.vocabBase.isNotBlank() && session.vocabGood.isNotBlank() && session.vocabBase.trim() != session.vocabGood.trim(),
                    onClick = {
                        val base = session.vocabBase.trim()
                        val good = session.vocabGood.trim()
                        val all = occurrences(transcript.lines, base)
                        if (all.isEmpty()) {
                            session.vocabFound = base
                        } else {
                            applyCorrection(transcript, base, good, all, session.vocabRemember, session, actions)
                            session.sheet = null
                        }
                    },
                )
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = MissySpacing.x12).height(1.dp).background(MissyColors.borderSubtle))
        T1Text("Missy 記住的詞${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${numberWithUnit(terms.size, "個")}", MissyType.titleSection)
        Meta("之後的會議轉逐字稿，Missy 會把這些正確的詞當提示。只存在這台手機。")
        terms.forEachIndexed { index, term ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
            if (session.vocabEdit == index) {
                val draftTerm = session.vocabDraft ?: term
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = MissySpacing.x12)
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.sunken)
                        .padding(MissySpacing.x12),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text("原本聽到的詞", MissyType.label)
                    T1Input(value = draftTerm.original, onValueChange = {
                        session.vocabDraft = draftTerm.copy(original = it)
                    }, singleLine = true)
                    T1Text("正確的詞", MissyType.label)
                    T1Input(value = draftTerm.replacement, onValueChange = {
                        session.vocabDraft = draftTerm.copy(replacement = it)
                    }, singleLine = true)
                    Meta("只影響之後的轉寫；已改的逐字稿不動。")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
                        SecondaryPillButton("取消", onClick = {
                            session.vocabEdit = null
                            session.vocabDraft = null
                        })
                        PrimaryPillButton(
                            "儲存",
                            enabled = draftTerm.original.isNotBlank() && draftTerm.replacement.isNotBlank() &&
                                draftTerm.original.trim() != draftTerm.replacement.trim(),
                            onClick = {
                                actions.forgetTerm(term.original)
                                actions.rememberTerm(draftTerm.original.trim(), draftTerm.replacement.trim())
                                session.vocabEdit = null
                                session.vocabDraft = null
                                session.localUndo = {
                                    actions.forgetTerm(draftTerm.original.trim())
                                    actions.rememberTerm(term.original, term.replacement)
                                }
                                session.notice = NoticeView(
                                    "已更新「${draftTerm.original.trim()} → ${draftTerm.replacement.trim()}」；只影響之後的轉寫",
                                    UndoView("local-vocab-$index", "已更新記住的詞"),
                                )
                            },
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().padding(vertical = MissySpacing.x12), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T1Text(term.original, MissyType.body, MissyColors.textSecondary)
                        T1Text(" → ", MissyType.body, MissyColors.textSecondary)
                        T1Text(term.replacement, MissyType.titleRow)
                    }
                    T1Text(
                        if (term.rememberedLabel.isBlank()) "只在這台手機" else "記住於 ${term.rememberedLabel}${NO_BREAK_SPACE}·${NO_BREAK_SPACE}只在這台手機",
                        MissyType.micro,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        SmallPillButton("修改", onClick = {
                            session.vocabEdit = index
                            session.vocabDraft = term
                        })
                        SmallPillButton("移除", onClick = {
                            actions.forgetTerm(term.original)
                            session.localUndo = { actions.rememberTerm(term.original, term.replacement) }
                            session.notice = NoticeView(
                                "已移除「${term.original} → ${term.replacement}」；已改的逐字稿不動",
                                UndoView("local-vocab-remove-$index", "已移除記住的詞"),
                            )
                        })
                    }
                }
            }
        }
    }
}

@Composable
fun SpeakerSheet(
    ui: T1Ui,
    draft: DraftView?,
    transcript: TranscriptView?,
    session: DraftSession,
    actions: T1Actions,
) {
    if (transcript == null) return
    val lineIndex = session.spkLine ?: 0
    val line = transcript.lines.getOrNull(lineIndex) ?: return
    val speakers = transcript.lines.map { it.speakerLabel to it.speakerName }.distinct()
    if (session.spkRename) {
        val current = line.speakerLabel
        val currentName = line.speakerName
        val otherNames = speakers.filter { it.first != current }.map { it.second }
        val name = session.renameDraft.trim()
        val valid = name.isNotEmpty() && name != currentName && name !in otherNames
        MissyBottomSheet(title = "講者改名", onDismissRequest = { session.sheet = null }) {
            Meta("$currentName${NO_BREAK_SPACE}·${NO_BREAK_SPACE}全場 ${transcript.lines.count { it.speakerLabel == current }} 段")
            T1Text("講者的名字", MissyType.label)
            T1Input(value = session.renameDraft, onValueChange = { session.renameDraft = it }, singleLine = true, placeholder = "輸入名字", autoFocus = true)
            if (transcript.speakerSuggestions.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    T1Text("這場提到", MissyType.micro)
                    transcript.speakerSuggestions.forEach { suggestion ->
                        SmallPillButton(suggestion, onClick = { session.renameDraft = suggestion })
                    }
                }
            }
            Meta("改名會套用到全場 ${transcript.lines.count { it.speakerLabel == current }} 段；名字不能和另一位講者一樣。之後新的一場會議會重新分講者。")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
                SecondaryPillButton("返回", onClick = { session.spkRename = false })
                PrimaryPillButton("改好", enabled = valid, onClick = {
                    actions.renameSpeaker(transcript.recordingId, current, name)
                    session.localUndo = { actions.renameSpeaker(transcript.recordingId, current, currentName) }
                    session.notice = NoticeView(
                        "已把「$currentName」改名為「$name」，全場 ${transcript.lines.count { it.speakerLabel == current }} 段一起改",
                        UndoView("local-rename-$current", "已改名"),
                    )
                    session.sheet = null
                    session.spkRename = false
                })
            }
        }
        return
    }
    val run = runLength(transcript.lines, lineIndex)
    val target = session.spkTarget ?: line.speakerLabel
    val targetName = speakers.firstOrNull { it.first == target }?.second ?: target
    MissyBottomSheet(title = "這段是誰說的？", onDismissRequest = { session.sheet = null }) {
        Meta(metaLine(listOf(line.timecode, "第 ${lineIndex + 1} 句")))
        T1Text("「${line.text}」", MissyType.body, MissyColors.pen)
        T1Text("改成", MissyType.titleSection)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            speakers.forEach { (label, name) ->
                val selected = target == label
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = MissySizes.rowMinHeight)
                        .clip(RoundedCornerShape(MissyRadii.row))
                        .border(
                            if (selected) MissyBorders.emphasis else MissyBorders.glass,
                            if (selected) MissyColors.textPrimary else MissyColors.borderSubtle,
                            RoundedCornerShape(MissyRadii.row),
                        )
                        .background(MissyColors.raised)
                        .clickable(role = Role.RadioButton) { session.spkTarget = label }
                        .padding(MissySpacing.x12),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .border(MissyBorders.emphasis, if (selected) MissyColors.textPrimary else MissyColors.borderUi, RoundedCornerShape(percent = 50)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) Box(Modifier.size(10.dp).background(MissyColors.textPrimary, RoundedCornerShape(percent = 50)))
                    }
                    Column(Modifier.weight(1f)) {
                        RowText(name)
                        T1Text("${transcript.lines.count { it.speakerLabel == label }} 段", MissyType.micro)
                    }
                }
            }
        }
        T1Text("套用範圍", MissyType.titleSection)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.compactMax))
                .background(MissyColors.sunken)
                .padding(4.dp),
        ) {
            listOf(SpeakerScope.One to "只有這段", SpeakerScope.Run to if (run > 1) "這 $run 段一起改" else "後面沒有連續段落").forEach { (scope, label) ->
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = MissySizes.minTouch)
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(if (session.spkScope == scope) MissyColors.raised else MissyColors.sunken)
                        .clickable(enabled = scope == SpeakerScope.One || run > 1, role = Role.Tab) { session.spkScope = scope },
                    contentAlignment = Alignment.Center,
                ) { T1Text(label, MissyType.label) }
            }
        }
        Meta(if (run > 1) "連後面一起改，會改到這 $run 段，直到下一個不同講者。" else "後面沒有連續同一位講者的段落。")
        line.splitHint?.let { hint ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .background(MissyColors.highlighterTint)
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = MissyColors.highlighterText)
                    Column {
                        RowText("這段可能有兩個人")
                        T1Text("後面「$hint…」聽起來是另一個人。", MissyType.meta, MissyColors.textPrimary)
                    }
                }
                SecondaryPillButton("拆成兩段", onClick = { actions.unsupported("這一版還不能拆段") })
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clip(RoundedCornerShape(MissyRadii.row))
                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
                .clickable(role = Role.Button) {
                    session.spkRename = true
                    session.renameDraft = ""
                }
                .padding(MissySpacing.x12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                RowText("${line.speakerName} 不是這個名字？")
                T1Text("改名，全場套用", MissyType.micro)
            }
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
        Meta("講者分離不一定準：快速對話時會標錯，兩個人也可能被併成一段。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("取消", onClick = { session.sheet = null })
            PrimaryPillButton("改好", enabled = target != line.speakerLabel, onClick = {
                actions.unsupported("這一版還不能改這段講者")
            })
        }
    }
}

@Composable
private fun RememberControl(remember: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMax))
            .background(MissyColors.sunken)
            .padding(4.dp),
    ) {
        listOf(false to "只改這次", true to "記住這個詞").forEach { (value, label) ->
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = MissySizes.minTouch)
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(if (remember == value) MissyColors.raised else MissyColors.sunken)
                    .clickable(role = Role.RadioButton) { onChange(value) },
                contentAlignment = Alignment.Center,
            ) { T1Text(label, MissyType.label) }
        }
    }
}

@Composable
private fun SwitchRow(checked: Boolean, title: String, subtitle: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.minTouch)
            .clickable(role = Role.Checkbox) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Box(
            Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(if (checked) MissyColors.textPrimary else MissyColors.raised)
                .border(MissyBorders.emphasis, if (checked) MissyColors.textPrimary else MissyColors.borderUi, RoundedCornerShape(7.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) T1Text("✓", MissyType.label, MissyColors.textInverse)
        }
        Column(Modifier.weight(1f)) {
            RowText(title)
            Meta(subtitle)
        }
    }
}

private fun applyCorrection(
    transcript: TranscriptView,
    base: String,
    replacement: String,
    all: List<Occurrence>,
    remember: Boolean,
    session: DraftSession,
    actions: T1Actions,
) {
    val snapshot = transcript.lines.map { it.ordinal to it.text }
    val byLine = all.groupBy { it.lineIndex }
    byLine.forEach { (index, list) ->
        val line = transcript.lines[index]
        var text = line.text
        list.map { it.occurrence }.sortedDescending().forEach { occurrence ->
            text = replaceOccurrence(text, base, replacement, occurrence)
        }
        actions.editTranscriptLine(transcript.recordingId, line.ordinal, text)
    }
    val remembered = remember && actions.rememberTerm(base, replacement)
    session.localUndo = {
        snapshot.forEach { (ordinal, old) -> actions.editTranscriptLine(transcript.recordingId, ordinal, old) }
        if (remembered) actions.forgetTerm(base)
    }
    session.notice = NoticeView(
        "已改 ${all.size} 處「$base」→「$replacement」" + if (remembered) "，並記住這個詞" else "",
        UndoView("local-correction-$base", "已改詞"),
    )
}

private fun replaceAll(text: String, base: String, replacement: String): String {
    if (base.isEmpty()) return text
    return text.replace(base, replacement)
}

private fun replaceOccurrence(text: String, base: String, replacement: String, occurrence: Int): String {
    if (base.isEmpty()) return text
    var index = -1
    repeat(occurrence + 1) {
        index = text.indexOf(base, index + 1)
        if (index < 0) return text
    }
    return text.substring(0, index) + replacement + text.substring(index + base.length)
}

private fun runLength(lines: List<TranscriptLineView>, index: Int): Int {
    val speaker = lines.getOrNull(index)?.speakerLabel ?: return 1
    var n = 1
    while (index + n < lines.size && lines[index + n].speakerLabel == speaker) n++
    return n
}

private data class DiffSpan(val prefix: Int, val old: String, val next: String)

private fun diffSpan(before: String, after: String): DiffSpan {
    val min = minOf(before.length, after.length)
    var prefix = 0
    while (prefix < min && before[prefix] == after[prefix]) prefix++
    var suffix = 0
    while (suffix < min - prefix && before[before.length - 1 - suffix] == after[after.length - 1 - suffix]) suffix++
    return DiffSpan(
        prefix = prefix,
        old = before.substring(prefix, before.length - suffix),
        next = after.substring(prefix, after.length - suffix),
    )
}

private val punctOnly = Regex("^[\\s\\u3000.,，。、；;：:！!？?「」『』（）()［］\\[\\]｛｝{}〈〉《》…—–\\-－~～·]+$")

private fun punctOnly(text: String): Boolean = punctOnly.matches(text)

private fun clip(text: String): String = if (text.length > 12) text.take(12) + "…" else text
