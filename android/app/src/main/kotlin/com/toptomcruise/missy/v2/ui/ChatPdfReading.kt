package com.toptomcruise.missy.v2.ui

import com.google.protobuf.ByteString
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatFile
import com.toptomcruise.missy.v2.ChatFileOutcome
import com.toptomcruise.missy.v2.ChatFilePage
import com.toptomcruise.missy.v2.ChatFileUse
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatFileMeta
import com.toptomcruise.missy.v2.data.chat.ChatFilePageData
import com.toptomcruise.missy.v2.data.chat.ChatFileReplyRecord
import com.toptomcruise.missy.v2.data.chat.ChatPdfRead
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.chat.ChatUnclearValue
import com.toptomcruise.missy.v2.data.chat.PhoneMask
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/* 票 #527：對話裡傳的 PDF。手機逐頁轉圖、分批送；每批回來併進同一張卡，停下來才做要做的事。 */

/** 與雲端 `MAX_CHAT_PDF_BATCH_PAGES` 相同。 */
internal const val PDF_BATCH_PAGES = 8
/** 一次最多讀幾頁、讀多久；超過就停下來問他要不要接著讀。 */
internal const val PDF_PAGES_PER_RUN = 40
internal const val PDF_RUN_MS = 5 * 60_000L
/** 與雲端一次最多記幾則相同。 */
private const val MAX_SAVE_ITEMS = 20

private const val SUMMARY = "幫你整理好重點了，點頁碼可以看原文。"
private const val NOTHING = "這份檔案裡沒看到直接寫到這件事。"
private const val NOTHING_TO_SAVE = "這份檔案裡沒看到可以記的公司或產品資料。"
private const val UNCLEAR = "標起來的人名、公司名和數字請確認一下，我先不當成確定。"
private const val NO_PAGE = "這份檔案我一頁都還沒讀到。"
private const val LATER = "現在讀不了檔案，過一陣子再按繼續。"
private const val SAVED = "記好了，之後問產品或寫信都會用到。"

internal fun pdfRecordId(entryId: String) = "$entryId:pdf"

internal fun ChatFileController.pdfRecord(data: MissyRepository, entryId: String): ChatFileReplyRecord? =
    record(data.chat.log.entry(pdfRecordId(entryId)))?.takeIf { it.pdf != null }

internal suspend fun ChatFileController.readPdf(data: MissyRepository, entry: ChatEntry, meta: ChatFileMeta) {
    val recordId = pdfRecordId(entry.id)
    var record = pdfRecord(data, entry.id)?.let { saved -> saved.copy(pdf = saved.pdf!!.copy(stopped = false, later = false)) }
    record?.let { write(data, recordId, it) }
    val todo = record?.pdf?.remaining ?: (1..meta.pages).toList()
    val started = clock()
    var later = false
    for ((index, numbers) in todo.take(PDF_PAGES_PER_RUN).chunked(PDF_BATCH_PAGES).withIndex()) {
        if (index > 0 && clock() - started >= PDF_RUN_MS) break
        progress[entry.id] = numbers.first()
        rebuild()
        val pages = withContext(Dispatchers.IO) { data.chat.files.pages(meta.id, numbers) }
        if (repository() !== data) return
        if (pages == null) return cleared(data, entry)
        if (pages.isEmpty()) continue
        val save = record?.pdf?.save
        val mask = PhoneMask()
        val request = host.fileRequest(data, entry, mask).toBuilder()
            .setFile(file(data, meta, pages))
            .apply {
                when {
                    save == true || save == null && entry.card?.kind == ChatCard.FILE_SAVE -> setFileUse(ChatFileUse.CHAT_FILE_USE_SAVE)
                    save == false || entry.card?.kind == ChatCard.FILE_ANSWER -> setFileUse(ChatFileUse.CHAT_FILE_USE_ANSWER)
                }
            }
            // 每一批是另一個請求。
            .apply { if (numbers.first() > 1) requestId = "${requestId}_p${numbers.first()}" }
            .build()
        val response = try {
            unmaskPlan(turn(data, entry, request), mask, entry.text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (repository() !== data) return
            if (record == null) return failed(data, entry, error)
            later = error.code == ApiException.CODE_READER_UNAVAILABLE
            if (!later) host.composerNote(error.message)
            break
        } catch (_: Exception) {
            if (repository() !== data) return
            if (record == null) return data.chat.log.update(entry.copy(state = ChatState.FAILED))
            break
        }
        if (repository() !== data) return
        if (record == null) {
            // 先問他怎麼用、或根本沒讀檔（只叫它做別的事）：照一般回覆走。
            if (!response.hasFile() || response.file.outcome != ChatFileOutcome.CHAT_FILE_OUTCOME_READ) return finish(data, entry, response)
            record = ChatFileReplyRecord(
                pdf = ChatPdfRead(meta.pages, todo, save = response.file.use == ChatFileUse.CHAT_FILE_USE_SAVE),
            )
        }
        record = merge(record, response, pages.map { it.page })
        write(data, recordId, record)
        if (!record.pdf!!.save && data.chat.log.fileNoteAt == null) data.chat.log.fileNoteAt = recordId
    }
    if (repository() !== data) return
    if (record == null) {
        say(data, "${entry.id}:reply", NO_PAGE)
        data.chat.log.update(entry.copy(state = ChatState.DONE))
        return
    }
    if (later) {
        record = record.copy(pdf = record.pdf!!.copy(later = true))
        write(data, recordId, record)
    }
    settle(data, entry, record)
}

/** 停下來了（讀完、到上限、斷在中間、他叫停）：做這次累積的動作，只做一次。 */
internal suspend fun ChatFileController.settle(data: MissyRepository, entry: ChatEntry, record: ChatFileReplyRecord) {
    val recordId = pdfRecordId(entry.id)
    val pdf = record.pdf ?: return
    val wanted = pdf.plan?.let(this::parse)?.let { noted(it, pdf.notes) }
    val plan = wanted?.let { after(pdf.done, it) }
    // 這一輪有結果卡，提醒就寫在那句話裡；沒有的話（整批沒記成）留在這張上講。
    val told = if (wanted?.actionsList?.any { it.hasCompanyInfoSave() } == true) pdf.notes.size else pdf.told
    // 記完、整份讀完、沒有要看或要講的東西：結果卡自己說，這張不用留。
    val spent = pdf.save && pdf.found && pdf.remaining.isEmpty() && told == pdf.notes.size && record.points.isEmpty() && record.unclear.isEmpty()
    if (spent) {
        data.chat.log.remove(recordId)
    } else if (pdf.plan != null) {
        write(data, recordId, record.copy(pdf = pdf.copy(plan = null, done = pdf.done + (wanted?.actionsCount ?: 0), told = told)))
    }
    if (plan == null) {
        data.chat.log.update(entry.copy(state = ChatState.DONE, actions = null))
    } else {
        finish(data, entry, plan)
    }
}

/** 前面做過 [done] 個動作：空位留著，這一輪的排在後面（動作的卡片編號是「那句話：第幾個」）。 */
private fun after(done: Int, plan: ChatTurnResponse): ChatTurnResponse = if (done == 0) {
    plan
} else {
    plan.toBuilder().clearActions().addAllActions(List(done) { ChatAction.getDefaultInstance() } + plan.actionsList).build()
}

/** 併一批：讀到的頁從沒讀清單拿掉；沒送到或模型沒看到的留著。 */
private fun ChatFileController.merge(record: ChatFileReplyRecord, response: ChatTurnResponse, sent: List<Int>): ChatFileReplyRecord {
    val pdf = record.pdf!!
    val file = response.file
    val read = sent.toSet() - file.unreadPagesList.toSet()
    val known = record.points.toSet()
    val points = file.pointsList.filter { it.text !in known }
    val unclear = file.unclearList.map { ChatUnclearValue(it.label, it.value, it.hint, page = it.page) }
        // 不同頁的同一個數字是兩處，各問各的。
        .filter { new -> record.unclear.none { it.copy(confirmed = false) == new } }
    val rest = response.toBuilder().clearFile().build()
    val before = pdf.plan?.let(this::parse)
    val plan = when {
        before == null -> rest.takeIf { it.actionsCount > 0 }
        else -> combined(before, rest)
    }
    // 分批讀的提醒要說是哪幾頁，不然兩批「有 1 則」看起來像同一件事。
    val note = file.reply.takeIf { pdf.save && it.isNotBlank() }
        ?.let { if (pdf.total > PDF_BATCH_PAGES) "第 ${sent.first()}～${numberWithUnit(sent.last(), "頁")}：$it" else it }
    return record.copy(
        points = record.points + points.map { it.text },
        pages = record.pages + points.map { it.page },
        unclear = record.unclear + unclear,
        pdf = pdf.copy(
            remaining = pdf.remaining.filter { it !in read },
            plan = plan?.let(ProtoJson::write),
            found = pdf.found || rest.actionsList.any { it.hasCompanyInfoSave() },
            notes = pdf.notes + listOfNotNull(note),
        ),
    )
}

/** 後面幾批只會多出公司資料條目：併進同一個動作，結果只有一張卡。 */
private fun combined(before: ChatTurnResponse, next: ChatTurnResponse): ChatTurnResponse {
    val items = next.actionsList.filter { it.hasCompanyInfoSave() }.flatMap { it.companyInfoSave.itemsList }
    if (items.isEmpty()) return before
    val merged = before.toBuilder()
    val index = before.actionsList.indexOfFirst { it.hasCompanyInfoSave() }
    if (index < 0) {
        merged.addActions(next.actionsList.first { it.hasCompanyInfoSave() })
        if (before.doneReply.isEmpty()) merged.setDoneReply(next.doneReply.ifEmpty { SAVED })
    } else {
        val action = before.getActions(index)
        merged.setActions(index, action.toBuilder().setCompanyInfoSave(action.companyInfoSave.toBuilder().addAllItems(items)))
    }
    return merged.build()
}

/** 要記的那一份：各批的提醒接在後面；整份加起來超過一次能記的量，多的沒記也照實說。 */
private fun noted(plan: ChatTurnResponse, notes: List<String>): ChatTurnResponse {
    val index = plan.actionsList.indexOfFirst { it.hasCompanyInfoSave() }
    if (index < 0) return plan
    val items = plan.getActions(index).companyInfoSave.itemsList
    val over = items.size - MAX_SAVE_ITEMS
    val said = notes + listOfNotNull("一次最多記 ${numberWithUnit(MAX_SAVE_ITEMS, "則")}，還有 ${numberWithUnit(over, "則")}沒記。".takeIf { over > 0 })
    val kept: ChatAction = plan.getActions(index).toBuilder()
        .setCompanyInfoSave(ChatCompanyInfoSave.newBuilder().addAllItems(items.take(MAX_SAVE_ITEMS))).build()
    fun joined(first: String) = (listOf(first) + said).filter(String::isNotBlank).joinToString("\n")
    return plan.toBuilder().setActions(index, kept)
        .setReply(joined(plan.reply)).setNotes(joined(plan.notes)).setDoneReply(joined(plan.doneReply.ifEmpty { SAVED })).build()
}

private fun ChatFileController.file(data: MissyRepository, meta: ChatFileMeta, pages: List<ChatFilePageData>) =
    ChatFile.newBuilder().setName(meta.name).setPageCount(meta.pages).addAllChecked(checked(data, meta, pages.map { it.page }))
        .addAllPages(
            pages.map { ChatFilePage.newBuilder().setJpeg(ByteString.copyFrom(it.jpeg)).setCheckCode(it.checkCode).setPage(it.page).build() },
        )
        .build()

private fun ChatFileController.write(data: MissyRepository, recordId: String, record: ChatFileReplyRecord) {
    val saved = data.chat.log.entry(recordId)
    if (saved != null) {
        data.chat.log.update(saved.copy(actions = record.write()))
    } else {
        val fileId = data.chat.log.entry(recordId.removeSuffix(":pdf"))?.card?.id ?: return
        reply(data, recordId, fileId, "", record)
    }
}

/** PDF 那一則怎麼畫：開頭那句由手機照讀到哪裡組，不照單全收模型的話。 */
internal fun pdfLines(entry: ChatEntry, record: ChatFileReplyRecord, name: String, note: String?): List<ChatItemView> {
    val pdf = record.pdf!!
    val left = pdf.remaining
    val tail = left.isNotEmpty() && left == (left.first()..pdf.total).toList()
    val reached = if (tail) left.first() - 1 else 0
    val lead = when {
        left.isEmpty() && record.unclear.isNotEmpty() && record.unclear.all { it.confirmed } -> "都確認好了，我照你核對的數字記下。"
        left.isEmpty() && record.points.isNotEmpty() -> SUMMARY
        left.isEmpty() && record.unclear.isNotEmpty() -> UNCLEAR
        left.isEmpty() -> if (pdf.save) NOTHING_TO_SAVE.takeIf { !pdf.found } else NOTHING
        left.size == pdf.total -> NO_PAGE
        !tail -> "${pageList(left)}沒讀到，以下只整理讀到的部分。"
        pdf.stopped -> "已停在第 ${numberWithUnit(reached, "頁")}，以下先整理讀到的部分。"
        else -> "這份有 ${numberWithUnit(pdf.total, "頁")}，目前只讀到第 ${numberWithUnit(reached, "頁")}。先整理讀到的部分，剩下的要不要接著讀？"
    }.let { said ->
        // 還沒寫進任何結果卡的原因（有卡的那一輪由卡那邊講）。
        val why = if (pdf.save && (!pdf.found || pdf.plan == null)) pdf.notes.drop(pdf.told).joinToString("\n") else ""
        if (why.isEmpty()) said else listOfNotNull(said.takeIf { it != NOTHING_TO_SAVE }, why).joinToString("\n")
    }?.let { if (pdf.later) "$LATER$it" else it }
    val block = when {
        left.isNotEmpty() -> ChatFileBlock.Partial(
            entry.id, name,
            title = if (tail && reached > 0) "只讀到第 $reached / ${numberWithUnit(pdf.total, "頁")}" else "還有 ${numberWithUnit(left.size, "頁")}沒讀到",
            fraction = (pdf.total - left.size).toFloat() / pdf.total,
            points = record.points, pages = record.pages, canStop = !pdf.stopped,
        )
        record.points.isNotEmpty() -> ChatFileBlock.Points(entry.id, record.points, canSave = !record.chosen && !pdf.save, pages = record.pages)
        else -> null
    }
    val first = ChatItemView(entry.id, mine = false, text = lead.orEmpty(), fileBlock = block, fileNote = note)
        .takeIf { lead != null || block != null }
    val unclear = ChatItemView("${entry.id}:unclear", mine = false, text = "", fileBlock = ChatFileBlock.Unclear(entry.id, name, record.unclear))
        .takeIf { record.unclear.isNotEmpty() }
    return listOfNotNull(first, unclear)
}

/** 「第 3、5 頁」。 */
private fun pageList(pages: List<Int>): String = "第 ${pages.dropLast(1).joinToString("") { "$it、" }}${numberWithUnit(pages.last(), "頁")}"
