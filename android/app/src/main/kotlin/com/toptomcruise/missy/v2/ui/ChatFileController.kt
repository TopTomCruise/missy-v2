package com.toptomcruise.missy.v2.ui

import com.google.protobuf.ByteString
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatFile
import com.toptomcruise.missy.v2.ChatFileOutcome
import com.toptomcruise.missy.v2.ChatFilePage
import com.toptomcruise.missy.v2.ChatFileState
import com.toptomcruise.missy.v2.ChatFileUse
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatFileImport
import com.toptomcruise.missy.v2.data.chat.ChatFileMeta
import com.toptomcruise.missy.v2.data.chat.ChatFileReplyRecord
import com.toptomcruise.missy.v2.data.chat.ChatFiles
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatLimits
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.chat.ChatUnclearValue
import com.toptomcruise.missy.v2.data.chat.ChatVoiceRecording
import com.toptomcruise.missy.v2.data.chat.PhoneMask
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val USER_FILE = setOf(ChatCard.FILE, ChatCard.FILE_ANSWER, ChatCard.FILE_SAVE)

private const val PICTURE = "圖片"
private const val ASK_TEXT = "收到這份了。要記成公司資料，還是只看這次？"
private const val LATER_TEXT = "現在讀不了檔案，過一陣子再試。檔案一天後會清掉，超過一天要重傳。"
private const val CLEARED_TEXT = "那份檔案一天後已經清掉了，要看請再傳一次。"
private const val SUMMARY_WORDS = "整理重點"
private const val SAVE_WORDS = "記成公司資料"
private const val ONCE_WORDS = "只看這次"
private const val CONFIRMED_TEXT = "都確認好了，我照你核對的數字記下。"
private const val REMOVED_TEXT = "已移掉這份檔案"
private const val VOICE_MAX_MS = 60_000L
private const val TICK_MS = 100L
/** 讀檔回覆帶進下一句歷史的只有這一句，不帶讀出的內容。 */
private const val FILE_HISTORY = "（讀他傳的檔案回的話）"
internal const val FILE_ANSWER_NOTE = "隨手傳的圖片一天後會清掉，不會留在公司資料裡。"
internal const val PDF_ANSWER_NOTE = "隨手傳的檔案一天後會清掉，不會留在公司資料裡。"
internal const val FILE_SAVE_NOTE = "原始檔一天後會清掉，上面記下的內容會留著。"

internal fun fileSize(bytes: Long): String {
    val megabytes = bytes / (1024.0 * 1024.0)
    return when {
        bytes < 1024 * 1024 -> "${maxOf(1L, (bytes + 1023) / 1024)}\u00A0KB"
        megabytes < 10 -> String.format(Locale.US, "%.1f MB", megabytes)
        else -> "${ceil(megabytes).toInt()}\u00A0MB"
    }
}

/**
 * 票 #527：對話裡的圖檔與「用說的」。讀檔不佔住對話（他可以先聊別的），所以不走 [ChatController] 的
 * 「一次一件」；讀回來要做的事仍交給同一套動作。
 */
internal class ChatFileController(
    internal val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    internal val rebuild: () -> Unit,
    internal val clock: () -> Long,
    internal val host: ChatFileHost,
) : ChatFileActions {
    /** 畫面接上系統相機、選照片與麥克風權限。 */
    var camera: () -> Unit = {}
    var photos: () -> Unit = {}
    var documents: () -> Unit = {}
    var microphone: () -> Unit = {}

    /** 相機正在寫的那一張。 */
    var pendingPhoto: File? = null

    private var picking = false
    /** 正在讀的那幾句。 */
    private val running = mutableSetOf<String>()
    private val queued = mutableSetOf<String>()
    private val jobs = mutableMapOf<String, Job>()
    /** 正在讀的 PDF 這一批從第幾頁起。 */
    internal val progress = mutableMapOf<String, Int>()
    /** 點開看的那一頁。 */
    private var source: ChatPageSourceView? = null
    private var editing: Pair<String, Int>? = null
    private var recorder: ChatVoiceRecording? = null
    private var voice: ChatVoiceView? = null
    private var voiceToken = 0

    val reading: Set<String> get() = running

    /** 現在登入的是誰；系統畫面回來時核對用。 */
    fun owner(): String? = repository()?.workspaceId

    fun reset() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        running.clear()
        queued.clear()
        progress.clear()
        picking = false
        editing = null
        source = null
        dropRecording()
    }

    fun view(data: MissyRepository): ChatComposerFileView = ChatComposerFileView(
        attached = data.chat.files.attached()?.let(::chip),
        picking = picking,
        voice = voice,
        unclear = editing?.let { (entryId, index) ->
            record(data.chat.log.entry(entryId))?.unclear?.getOrNull(index)?.let { ChatUnclearSheetView(entryId, index, it.label, it.value, located(it.page, it.hint)) }
        },
        source = source,
    )

    private fun chip(meta: ChatFileMeta) = if (meta.pages > 0) {
        ChatFileChip(meta.name, "${numberWithUnit(meta.pages, "頁")}・${fileSize(meta.bytes)}", pdf = true)
    } else {
        ChatFileChip(meta.name, "$PICTURE・${fileSize(meta.bytes)}")
    }

    // ---------------------------------------------------------------- 選檔

    override fun openPicker() = show(true)

    override fun closePicker() = show(false)

    private fun show(open: Boolean) {
        picking = open
        rebuild()
    }

    override fun takePhoto() {
        show(false)
        camera()
    }

    override fun pickPhoto() {
        show(false)
        photos()
    }

    override fun pickDocument() {
        show(false)
        documents()
    }

    fun cameraDenied() = host.composerNote("沒有相機權限，請到系統設定打開")

    fun cameraUnavailable() = host.composerNote("相機打不開")

    /** 相機或選照片回來的那一份；[done] 之後來源就可以刪。 */
    fun take(name: String, bytes: Long?, open: () -> InputStream?, done: () -> Unit = {}) {
        val data = repository() ?: return done()
        launchBound {
            val result = try {
                withContext(Dispatchers.IO) { data.chat.files.import(name, bytes, open) }
            } finally {
                done()
            }
            if (repository() !== data) return@launchBound
            when (result) {
                is ChatFileImport.Ready -> {
                    // 換一份：還沒送出的那一份直接丟掉。
                    release(data)
                    data.chat.files.attach(result.meta.id)
                    host.composerNote(null)
                }
                is ChatFileImport.TooLarge -> reject(data, "too_large", result.name, result.bytes)
                is ChatFileImport.Unreadable -> reject(data, "unreadable", result.name, result.bytes, result.pdf)
                is ChatFileImport.Encrypted -> reject(data, "encrypted", result.name, result.bytes, pdf = true)
            }
            rebuild()
        }
    }

    private fun reject(data: MissyRepository, reason: String, name: String, bytes: Long, pdf: Boolean = name.endsWith(".pdf", ignoreCase = true)) {
        val actions = JSONObject().put("name", name).put("bytes", bytes).put("pdf", pdf).toString()
        data.chat.log.add(
            ChatEntry(newId(), ChatKind.USER, "", ChatState.DONE, ChatCard(ChatCard.FILE_REJECTED, reason), actions, clock()),
            ChatFiles.KEEP_MS,
        )
    }

    override fun removeAttached() {
        val data = repository() ?: return
        release(data)
        rebuild()
    }

    /** 放掉輸入列上那一份；前面問過它的話還在就只放掉，不刪檔。 */
    private fun release(data: MissyRepository) {
        val file = data.chat.files.attached() ?: return
        if (asked(data, file.id)) data.chat.files.attach(null) else data.chat.files.remove(file.id)
    }

    override fun discard(entryId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(entryId) ?: return
        jobs.remove(entryId)?.cancel()
        data.chat.log.remove(entryId)
        data.chat.log.remove(pdfRecordId(entryId))
        entry.card?.takeIf { it.kind in USER_FILE && !asked(data, it.id) }?.let { data.chat.files.remove(it.id) }
        rebuild()
    }

    /** 還有別句在問這份檔案（第二題取消時，前一題照樣看得到）。 */
    private fun asked(data: MissyRepository, fileId: String) =
        data.chat.log.entries().any { it.kind == ChatKind.USER && it.card?.id == fileId }

    // ---------------------------------------------------------------- 送出

    /**
     * 輸入列上夾著檔案時的送出；沒夾回 false。[clear] 清輸入列，要在開始讀之前：
     * 讀檔失敗有時在送出當下就回來，之後才清會把提示和放回去的字蓋掉。
     */
    fun sendAttached(data: MissyRepository, said: String, use: String = ChatCard.FILE, clear: () -> Unit = {}): Boolean {
        val file = data.chat.files.attached() ?: return false
        data.chat.files.attach(null)
        clear()
        val card = ChatCard(use, file.id)
        if (said.isEmpty()) {
            // 什麼都沒說：直接問他要怎麼用，還不用送出去。
            val entry = ChatEntry(newId(), ChatKind.USER, "", ChatState.DONE, card, createdAtMs = clock())
            data.chat.log.add(entry)
            reply(data, "${entry.id}:reply", file.id, ASK_TEXT, ChatFileReplyRecord(ask = true))
            rebuild()
        } else {
            val entry = ChatEntry(newId(), ChatKind.USER, said, ChatState.SENDING, card, createdAtMs = clock())
            data.chat.log.add(entry)
            read(data, entry)
        }
        return true
    }

    override fun quick(save: Boolean) {
        val data = repository() ?: return
        if (!online()) return
        val words = if (save) SAVE_WORDS else SUMMARY_WORDS
        if (sendAttached(data, words, if (save) ChatCard.FILE_SAVE else ChatCard.FILE_ANSWER)) rebuild()
    }

    override fun choose(entryId: String, save: Boolean) {
        val data = repository() ?: return
        if (!online()) return
        val replied = data.chat.log.entry(entryId) ?: return
        val record = record(replied) ?: return
        val fileId = replied.card?.id ?: return
        if (record.chosen) return
        data.chat.log.update(replied.copy(actions = record.copy(chosen = true).write()))
        val entry = ChatEntry(
            newId(), ChatKind.USER, if (save) SAVE_WORDS else ONCE_WORDS, ChatState.SENDING,
            ChatCard(if (save) ChatCard.FILE_SAVE else ChatCard.FILE_ANSWER, fileId), createdAtMs = clock(),
        )
        data.chat.log.add(entry)
        read(data, entry)
    }

    /** 「再送一次」；不是帶檔案的那種句子回 false。 */
    fun retry(data: MissyRepository, entry: ChatEntry): Boolean {
        if (entry.kind != ChatKind.USER || entry.card?.kind !in USER_FILE) return false
        if (entry.id in running || entry.state == ChatState.DONE || !online()) return true
        val again = entry.copy(state = ChatState.SENDING)
        data.chat.log.update(again)
        read(data, again)
        return true
    }

    override fun cancelQueued(entryId: String) {
        if (entryId !in queued) return
        val data = repository() ?: return
        // 已經讀到一部分的 PDF：停下來就好，讀到的留著。
        if (pdfRecord(data, entryId) != null) return stopReading(pdfRecordId(entryId))
        val fileId = data.chat.log.entry(entryId)?.card?.id
        discard(entryId)
        if (fileId == null || !asked(data, fileId)) host.composerNote(REMOVED_TEXT)
    }

    override fun resumeReading(recordId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(recordId.removeSuffix(":pdf")) ?: return
        if (entry.id in running || !online()) return
        read(data, entry)
    }

    override fun stopReading(recordId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(recordId.removeSuffix(":pdf")) ?: return
        jobs.remove(entry.id)?.cancel()
        running -= entry.id
        queued -= entry.id
        val record = pdfRecord(data, entry.id) ?: return
        val stopped = record.copy(pdf = record.pdf!!.copy(stopped = true))
        data.chat.log.entry(recordId)?.let { data.chat.log.update(it.copy(actions = stopped.write())) }
        launchBound {
            settle(data, entry, stopped)
            if (repository() === data) rebuild()
        }
        rebuild()
    }

    // ---------------------------------------------------------------- 原頁

    override fun openPage(recordId: String, page: Int) {
        val data = repository() ?: return
        val fileId = data.chat.log.entry(recordId)?.card?.id ?: return
        source = ChatPageSourceView(page, null)
        rebuild()
        launchBound {
            val image = withContext(Dispatchers.IO) { data.chat.files.preview(fileId, page) }
            if (repository() === data && source?.page == page) {
                source = ChatPageSourceView(page, image, failed = image == null)
                rebuild()
            }
        }
    }

    override fun closePage() {
        source = null
        rebuild()
    }

    /** 接著問：最近傳過哪一份（沒傳過＝null）。清掉了也算傳過，雲端要看時才能照實說。 */
    fun earlierFile(data: MissyRepository, entry: ChatEntry): String? = data.chat.log.entries()
        .takeWhile { it.id != entry.id }
        .takeLast(ChatLimits.MAX_MESSAGES)
        .lastOrNull { it.kind == ChatKind.USER && it.card?.kind in USER_FILE }
        ?.card?.id

    /** 雲端說要看那份檔案才答得了：改走讀檔那一輪。 */
    fun takeOver(data: MissyRepository, entry: ChatEntry, response: ChatTurnResponse, fileId: String?): Boolean {
        if (fileId == null || !response.hasFile() || response.file.outcome != ChatFileOutcome.CHAT_FILE_OUTCOME_NEEDED) return false
        val kind = when (response.file.use) {
            ChatFileUse.CHAT_FILE_USE_SAVE -> ChatCard.FILE_SAVE
            ChatFileUse.CHAT_FILE_USE_ANSWER -> ChatCard.FILE_ANSWER
            else -> ChatCard.FILE
        }
        val card = ChatCard(kind, fileId)
        data.chat.log.link(entry.id, card)
        read(data, entry.copy(card = card))
        return true
    }

    private fun read(data: MissyRepository, entry: ChatEntry) {
        running += entry.id
        rebuild()
        jobs[entry.id] = launchBound {
            try {
                perform(data, entry)
            } finally {
                // 被叫停的那一次晚一步才收尾，不能清掉接著開始的下一次。
                if (jobs[entry.id] === coroutineContext[Job]) {
                    running -= entry.id
                    queued -= entry.id
                    progress -= entry.id
                    jobs -= entry.id
                }
                if (repository() === data) rebuild()
            }
        }
    }

    private suspend fun perform(data: MissyRepository, entry: ChatEntry) {
        // 上次已經聽懂、只是沒做完：照那一份做，不再送一次檔案。
        entry.actions?.let(::parse)?.let { return finish(data, entry, it) }
        val fileId = entry.card?.id ?: return
        val pdf = withContext(Dispatchers.IO) { data.chat.files.meta(fileId)?.takeIf { it.pages > 0 } }
        if (repository() !== data) return
        if (pdf != null) return readPdf(data, entry, pdf)
        val loaded = withContext(Dispatchers.IO) { data.chat.files.meta(fileId)?.let { meta -> data.chat.files.page(fileId)?.let { meta to it } } }
        if (repository() !== data) return
        if (loaded == null) return cleared(data, entry)
        val (meta, page) = loaded
        val mask = PhoneMask()
        val request = host.fileRequest(data, entry, mask).toBuilder()
            .setFile(
                ChatFile.newBuilder().setName(meta.name).addAllChecked(checked(data, fileId))
                    .addPages(ChatFilePage.newBuilder().setJpeg(ByteString.copyFrom(page.jpeg)).setCheckCode(page.checkCode)),
            )
            .apply {
                when (entry.card.kind) {
                    ChatCard.FILE_ANSWER -> setFileUse(ChatFileUse.CHAT_FILE_USE_ANSWER)
                    ChatCard.FILE_SAVE -> setFileUse(ChatFileUse.CHAT_FILE_USE_SAVE)
                }
            }
            .build()
        val response = try {
            turn(data, entry, request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (repository() === data) failed(data, entry, error)
            return
        } catch (_: Exception) {
            if (repository() === data) data.chat.log.update(entry.copy(state = ChatState.FAILED))
            return
        }
        if (repository() !== data) return
        finish(data, entry, unmaskPlan(response, mask, entry.text))
    }

    internal suspend fun turn(data: MissyRepository, entry: ChatEntry, request: ChatTurnRequest): ChatTurnResponse =
        data.chat.turn(request, onFileState = { state ->
            launchBound {
                if (entry.id in running) {
                    if (state == ChatFileState.CHAT_FILE_STATE_QUEUED) queued += entry.id else queued -= entry.id
                    rebuild()
                }
            }
        }) {}

    internal fun cleared(data: MissyRepository, entry: ChatEntry) {
        say(data, "${entry.id}:reply", CLEARED_TEXT)
        data.chat.log.update(entry.copy(state = ChatState.DONE))
    }

    /** 這份檔案他核對過的值：讀檔時帶上，不進對話歷史。 */
    internal fun checked(data: MissyRepository, fileId: String): List<String> = confirmed(data, fileId).map { "${it.label}：${it.value}" }

    /** PDF 的一批：只帶這幾頁核對過的值，前面寫第幾頁。不知道在哪一頁的不帶（寧可再問一次）。 */
    internal fun checked(data: MissyRepository, meta: ChatFileMeta, pages: List<Int>): List<String> = confirmed(data, meta.id).mapNotNull {
        val page = if (it.page == 0 && meta.pages == 1) 1 else it.page
        if (page in pages) "第 ${numberWithUnit(page, "頁")}・${it.label}：${it.value}" else null
    }.distinct()

    private fun confirmed(data: MissyRepository, fileId: String): List<ChatUnclearValue> = data.chat.log.entries()
        .filter { it.card?.id == fileId }
        .flatMap { record(it)?.unclear.orEmpty() }
        .filter { it.confirmed }

    internal suspend fun finish(data: MissyRepository, entry: ChatEntry, plan: ChatTurnResponse) {
        val fileId = entry.card?.id.orEmpty()
        if (plan.hasFile()) {
            val file = plan.file
            val ask = file.outcome == ChatFileOutcome.CHAT_FILE_OUTCOME_ASK
            if (ask || file.outcome == ChatFileOutcome.CHAT_FILE_OUTCOME_READ && file.use == ChatFileUse.CHAT_FILE_USE_ANSWER) {
                val record = ChatFileReplyRecord(
                    points = file.pointsList.map { it.text },
                    unclear = file.unclearList.map { ChatUnclearValue(it.label, it.value, it.hint) },
                    ask = ask,
                    answered = file.hasAnswer,
                )
                // 同一句還叫它做別的事：出自檔案的回答另外放一則（跟檔案一起到期），那些事的回覆不帶它。
                val alone = plan.actionsCount == 0
                val id = if (alone) "${entry.id}:reply" else "${entry.id}:file"
                val said = if (alone) plan.reply else file.reply
                if (alone || said.isNotEmpty() || record.points.isNotEmpty() || record.unclear.isNotEmpty()) {
                    reply(data, id, fileId, said, record)
                    if (!ask && data.chat.log.fileNoteAt == null) data.chat.log.fileNoteAt = id
                }
                if (alone) {
                    data.chat.log.update(entry.copy(state = ChatState.DONE, actions = null))
                    return
                }
            }
        }
        val save = plan.actionsList.indexOfFirst { it.fieldsCase == ChatAction.FieldsCase.COMPANY_INFO_SAVE }
        if (save >= 0 && data.chat.log.fileNoteAt == null) data.chat.log.fileNoteAt = "${entry.id}:$save"
        val rest = plan.toBuilder().clearFile().build()
        // 只有還要做事的才存起來續做；讀出來的內容不掛在他那一句上。
        if (rest.actionsCount > 0) data.chat.log.update(entry.copy(actions = ProtoJson.write(rest)))
        host.fileActions(data, entry, rest)
    }

    /** 重送也不會成功的（額度用完、被擋下）：說原因；輸入列空著就把檔案和字放回去，其他停在「沒送到」。 */
    internal fun failed(data: MissyRepository, entry: ChatEntry, error: ApiException) {
        if (error.code == ApiException.CODE_READER_UNAVAILABLE) {
            data.chat.log.update(entry.copy(state = ChatState.FILE_LATER, actions = null))
            return
        }
        val fileId = entry.card?.id
        val final = error.isQuota || !error.retryable
        if (final) host.composerNote(error.message)
        if (final && fileId != null && data.chat.files.attached() == null && host.draftBlank) {
            data.chat.files.attach(fileId)
            data.chat.log.remove(entry.id)
            host.restoreDraft(entry.text)
        } else {
            data.chat.log.update(entry.copy(state = ChatState.FAILED, actions = null))
        }
    }

    /** 出自檔案的回覆跟檔案同一刻到期，不從回覆那一刻重新算。 */
    internal fun reply(data: MissyRepository, id: String, fileId: String, text: String, record: ChatFileReplyRecord) {
        val imported = data.chat.files.meta(fileId)?.createdAtMs ?: return
        val now = clock()
        data.chat.log.add(
            ChatEntry(id, ChatKind.MISSY, text, ChatState.DONE, ChatCard(ChatCard.FILE_REPLY, fileId), record.write(), now),
            imported + ChatFiles.KEEP_MS - now,
        )
    }

    internal fun say(data: MissyRepository, id: String, text: String) =
        data.chat.log.add(ChatEntry(id, ChatKind.MISSY, text, ChatState.DONE, createdAtMs = clock()))

    internal fun parse(json: String): ChatTurnResponse? = runCatching {
        ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }.getOrNull()

    internal fun record(entry: ChatEntry?): ChatFileReplyRecord? =
        entry?.takeIf { it.card?.kind == ChatCard.FILE_REPLY }?.let { ChatFileReplyRecord.parse(it.actions) }

    // ---------------------------------------------------------------- 看不清楚的值

    override fun openUnclear(entryId: String, index: Int) {
        editing = entryId to index
        rebuild()
    }

    override fun closeUnclear() {
        editing = null
        rebuild()
    }

    override fun confirmUnclear(value: String) {
        val data = repository() ?: return
        val (entryId, index) = editing ?: return
        val entry = data.chat.log.entry(entryId) ?: return
        val record = record(entry) ?: return
        val rows = record.unclear.mapIndexed { at, row ->
            if (at == index) row.copy(value = value.trim().ifEmpty { row.value }, confirmed = true) else row
        }
        data.chat.log.update(entry.copy(actions = record.copy(unclear = rows).write()))
        closeUnclear()
    }

    // ---------------------------------------------------------------- 畫面

    /** 讀檔回覆帶進下一句歷史的內容；其他紀錄回 null（照原樣帶）。 */
    fun history(entry: ChatEntry): List<String>? = listOf(FILE_HISTORY).takeIf { entry.card?.kind == ChatCard.FILE_REPLY }

    /**
     * 跟檔案有關的那幾筆紀錄要怎麼畫；不相干的回 null。[shown]＝前面已經畫過檔案列的那幾份，
     * 同一份只在第一次傳的那一句顯示。
     */
    fun lines(data: MissyRepository, entry: ChatEntry, shown: MutableSet<String>): List<ChatItemView>? {
        val card = entry.card ?: return null
        return when {
            entry.kind == ChatKind.USER && card.kind == ChatCard.FILE_REJECTED -> rejected(entry, card.id)
            entry.kind == ChatKind.USER && card.kind in USER_FILE -> sent(data, entry, card.id, shown)
            // 檔案清掉了，讀出的內容跟著不顯示（對話開著也一樣）。
            card.kind == ChatCard.FILE_REPLY -> {
                val meta = data.chat.files.meta(card.id)
                val record = record(entry)
                when {
                    meta == null -> emptyList()
                    record?.pdf == null -> listOf(replied(data, entry, card.id))
                    // 還在讀：只顯示進度那張。
                    entry.id.removeSuffix(":pdf") in running -> emptyList()
                    else -> pdfLines(entry, record, meta.name, PDF_ANSWER_NOTE.takeIf { data.chat.log.fileNoteAt == entry.id })
                }
            }
            else -> null
        }
    }

    private fun rejected(entry: ChatEntry, reason: String): List<ChatItemView> {
        val saved = runCatching { JSONObject(checkNotNull(entry.actions)) }.getOrNull() ?: JSONObject()
        val large = reason == "too_large"
        val size = fileSize(saved.optLong("bytes"))
        val pdf = saved.optBoolean("pdf")
        val chip = ChatFileChip(saved.optString("name"), "${if (pdf) "PDF" else PICTURE}・$size", pdf = pdf)
        val encrypted = reason == "encrypted"
        val said = if (encrypted) {
            "這份 PDF 有設密碼，我打不開。換一份沒有密碼的檔案，或直接拍給我看。"
        } else if (large) {
            "這份檔案有 $size，超過 50\u00A0MB 上限。請壓小一點或分開傳。"
        } else {
            "這份檔案壞掉了，打不開。換一份正常的，或直接拍給我看。"
        }
        return listOf(
            ChatItemView(
                entry.id, mine = true, text = "", fileChip = chip,
                failure = when {
                    encrypted -> "有密碼，讀不到"
                    large -> "超過 50\u00A0MB"
                    else -> "檔案壞掉了"
                },
            ),
            ChatItemView("${entry.id}:rejected", mine = false, text = said, fileBlock = ChatFileBlock.Rejected(entry.id, retake = !large)),
        )
    }

    private fun sent(data: MissyRepository, entry: ChatEntry, fileId: String, shown: MutableSet<String>): List<ChatItemView> {
        val meta = data.chat.files.meta(fileId)
        val chip = if (shown.add(fileId)) {
            meta?.let(::chip) ?: ChatFileChip("檔案已清掉", "")
        } else {
            null
        }
        // 讀到一部分的 PDF 由那張卡接手（繼續讀）；只有動作還沒做到的才算沒送到。
        val partly = pdfRecord(data, entry.id)?.pdf?.let { it.remaining.isNotEmpty() || it.plan == null } == true
        val later = entry.state == ChatState.FILE_LATER && entry.id !in running
        val stuck = entry.state != ChatState.DONE && !later && !partly && entry.id !in running
        val own = ChatItemView(entry.id, mine = true, text = entry.text, fileChip = chip, failure = "沒送到".takeIf { stuck })
        val name = meta?.name.orEmpty()
        return when {
            entry.id in queued -> listOf(
                own,
                ChatItemView(
                    "${entry.id}:reading", mine = false,
                    text = "現在排在前面的人比較多，這份正在排隊，輪到就開始讀。你一樣可以先聊別的事。",
                    fileBlock = ChatFileBlock.Queued(entry.id, name),
                ),
            )
            entry.id in running -> listOf(
                own,
                ChatItemView(
                    "${entry.id}:reading", mine = false, text = "",
                    fileBlock = ChatFileBlock.Reading(entry.id, name, page = progress[entry.id] ?: 0, total = meta?.pages ?: 0),
                ),
            )
            later -> listOf(own, ChatItemView("${entry.id}:later", mine = false, text = LATER_TEXT, fileBlock = ChatFileBlock.Unsent(entry.id, "再試一次")))
            stuck -> listOf(
                own,
                ChatItemView(
                    "${entry.id}:unsent", mine = false,
                    text = "這份檔案沒送到，我沒有看到內容，所以不能判斷裡面有沒有寫。要再送一次嗎？",
                    fileBlock = ChatFileBlock.Unsent(entry.id),
                ),
            )
            else -> listOf(own)
        }
    }

    private fun replied(data: MissyRepository, entry: ChatEntry, fileId: String): ChatItemView {
        val record = ChatFileReplyRecord.parse(entry.actions) ?: ChatFileReplyRecord()
        val meta = data.chat.files.meta(fileId)
        val open = !record.chosen
        val block = when {
            record.ask -> ChatFileBlock.Ask(entry.id).takeIf { open }
            record.unclear.isNotEmpty() -> ChatFileBlock.Unclear(entry.id, meta?.name.orEmpty(), record.unclear)
            record.points.isNotEmpty() -> ChatFileBlock.Points(entry.id, record.points, open)
            else -> null
        }
        val confirmed = record.unclear.isNotEmpty() && record.unclear.all { it.confirmed }
        return ChatItemView(
            entry.id,
            mine = false,
            text = if (confirmed) CONFIRMED_TEXT else entry.text,
            fileBlock = block,
            fileNote = FILE_ANSWER_NOTE.takeIf { data.chat.log.fileNoteAt == entry.id },
        )
    }

    // ---------------------------------------------------------------- 用說的

    override fun startVoice() {
        if (online()) microphone()
    }

    fun microphoneDenied() = host.composerNote("沒有麥克風權限，無法錄音")

    /** 麥克風權限已經有了才呼叫。 */
    fun recordVoice() {
        val data = repository() ?: return
        if (recorder != null || voice != null) return
        if (ChatVoiceRecording.micBusy()) return host.composerNote("正在錄音，先停止那一場再說")
        val started = ChatVoiceRecording.start(data.chat.files.voiceFile(), VOICE_MAX_MS) ?: return host.composerNote("麥克風打不開")
        recorder = started
        voice = ChatVoiceView()
        host.composerNote(null)
        launchBound {
            while (recorder === started && !started.done) {
                voice = ChatVoiceView(started.elapsedMs, started.levels)
                rebuild()
                delay(TICK_MS)
            }
            // 到一分鐘上限：照「說完了」處理。
            if (recorder === started) finishVoice()
        }
    }

    override fun finishVoice() {
        val data = repository() ?: return
        val active = recorder ?: return
        val elapsed = active.stop()
        recorder = null
        if (elapsed <= 0) return heard(active.file, "沒聽到你說話，再說一次。")
        voice = ChatVoiceView(elapsed, processing = true)
        rebuild()
        val token = ++voiceToken
        launchBound {
            try {
                val text = data.chat.voice(withContext(Dispatchers.IO) { active.file.readBytes() }).trim()
                if (repository() !== data || token != voiceToken) return@launchBound
                voice = null
                if (text.isEmpty()) host.composerNote("沒聽到你說話，再說一次。") else host.sendSpoken(text)
                rebuild()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiException) {
                if (repository() === data && token == voiceToken) heard(active.file, error.message)
            } finally {
                active.file.delete()
            }
        }
    }

    override fun cancelVoice() {
        dropRecording()
        rebuild()
    }

    private fun heard(file: File, note: String?) {
        file.delete()
        voice = null
        host.composerNote(note)
    }

    private fun dropRecording() {
        recorder?.let {
            it.stop()
            it.file.delete()
        }
        recorder = null
        voice = null
        voiceToken++
    }

    private fun newId() = "chat_" + java.util.UUID.randomUUID().toString().replace("-", "")
}
