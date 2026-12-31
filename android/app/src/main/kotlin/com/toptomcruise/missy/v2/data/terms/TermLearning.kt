package com.toptomcruise.missy.v2.data.terms

import com.toptomcruise.missy.v2.JudgeTermsRequest
import com.toptomcruise.missy.v2.RememberedTerm
import com.toptomcruise.missy.v2.TermEditKind
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * 使用者改掉了一處 Missy 寫的字，而且改動已經生效。
 *
 * @param entityId 改的是哪一個東西（含種類前綴）：之後改回原樣要認得出是同一個。
 * @param draftId 有對應的那一場才給；判斷時附上它的逐字稿。
 * @param learn 對話裡請 Missy 改的不學，但改回去照樣要收回。
 */
data class UserEdit(
    val kind: TermEditKind,
    val entityId: String,
    val before: String,
    val after: String,
    val draftId: String? = null,
    val learn: Boolean = true,
)

/** 要跟使用者說的一行。 */
sealed interface TermNews {
    /** [token] 給「復原」用：只收回剛學到的詞，不動使用者的改動。 */
    data class Learned(val token: String, val words: List<String>) : TermNews

    data class Full(val words: List<String>) : TermNews
}

/**
 * 票 #578：改掉聽錯的字就自動記進「記住的詞」。
 *
 * 是不是聽錯字由雲端的模型判斷；沒網路或判斷失敗就這次不記，不排隊、不重試、不跳錯。
 * 自動學到的每一個詞在手機記下是哪一次改動來的：那次改動之後被改回去（重開 App 後也一樣）就收回；
 * 使用者自己後來改過或手動記住的詞不再碰。
 * 每個東西改過哪些寫法另外記，與詞表無關：詞是誰的、記了沒、判斷回來沒，改回去都認得出、不學反方向。
 */
class TermLearning(
    private val vault: Vault,
    private val api: CloudApi?,
    private val scope: CoroutineScope,
    private val isOnline: () -> Boolean,
    private val maxTerms: Int,
) {
    /** [before] 是那一步改之前的整段文字；[from] 是被換掉的寫法；[was] 是那一步之前自動記的寫法（還沒記就是 null）。 */
    private data class Step(val entityId: String, val before: String, val from: String, val was: String?)

    /** 自動記的一個詞：[previous] 是自動記之前詞表裡的寫法（沒有就是 null）。 */
    private data class Learned(val original: String, val replacement: String, val previous: String?, val steps: List<Step>)

    private val _news = MutableSharedFlow<TermNews>(extraBufferCapacity = 8)
    val news: SharedFlow<TermNews> = _news.asSharedFlow()

    private val lock = Any()
    /** 一次只判斷一件：同一個詞連續改，照改的順序落地。 */
    private val judging = Mutex()
    /** 快訊上的「復原」：這一次動到的詞原本長什麼樣。快訊只有幾秒，不必落地。 */
    private val undoable = HashMap<String, List<Pair<Learned?, Learned>>>()
    /** 使用者自己動過哪個詞、第幾次動的：之前送出的判斷回來不能蓋掉它。 */
    private val released = HashMap<String, Long>()
    private var releases = 0L

    fun edited(edit: UserEdit) {
        if (edit.before.trim() == edit.after.trim()) return
        if (rewind(edit)) return
        if (!edit.learn || edit.before.isBlank() || edit.after.isBlank()) return
        if (edit.before.length > MAX_EDIT_CHARS || edit.after.length > MAX_EDIT_CHARS) return
        if (!isOnline()) return
        val client = api ?: return
        val since = synchronized(lock) { releases }
        scope.launch(Dispatchers.IO) {
            judging.withLock {
                try {
                    val request = JudgeTermsRequest.newBuilder()
                        .setKind(edit.kind)
                        .setBefore(edit.before)
                        .setAfter(edit.after)
                        .setTranscript(transcriptFor(edit))
                        .build()
                    learn(edit, client.judgeTerms(request).termsList, since)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // 判斷失敗就這次不記。
                }
            }
        }
    }

    /** 使用者自己記住、改掉或刪掉這個詞：之後晚到的判斷、快訊復原與自動收回都不再碰它。 */
    fun release(original: String): Unit = synchronized(lock) {
        val word = original.trim()
        released[word] = ++releases
        undoable.replaceAll { _, changes -> changes.filterNot { it.second.original == word } }
        drop(word)
    }

    /** 快訊上的「復原」：只退回剛學到的詞。 */
    fun undo(token: String): Boolean = synchronized(lock) {
        val changes = undoable.remove(token) ?: return false
        var undone = false
        for ((earlier, learned) in changes.asReversed()) {
            if (current(learned.original) != learned.replacement) continue
            vault.transaction {
                restore(learned.original, if (earlier == null) learned.previous else earlier.replacement)
                if (earlier == null) drop(learned.original) else write(earlier)
            }
            undone = true
        }
        undone
    }

    /**
     * 接上這個東西的修改歷史。回到先前出現過的寫法，或把學到的詞換回原字，都是收回：
     * 退掉之後那幾步學到的詞，這一次不拿去判斷。
     */
    private fun rewind(edit: UserEdit): Boolean = synchronized(lock) {
        val before = edit.before.trim()
        val after = edit.after.trim()
        val known = versions(edit.entityId)
        // 接不上（中間被別處改過）就從這次重新算。
        val chain = known.take(known.lastIndexOf(before) + 1).ifEmpty { listOf(before) }
        val back = chain.lastIndexOf(after)
        val undone = if (back < 0) emptySet() else chain.drop(back).toSet()
        val next = if (back < 0) chain + after else chain.take(back + 1)
        vault.setSetting(HISTORY_PREFIX + edit.entityId, JSONArray(next.takeLast(MAX_STEPS + 1)).toString())
        val retracted = retractReverted(edit, undone)
        back >= 0 || retracted
    }

    private fun versions(entityId: String): List<String> = runCatching {
        val rows = JSONArray(vault.setting(HISTORY_PREFIX + entityId).orEmpty())
        List(rows.length(), rows::getString)
    }.getOrDefault(emptyList())

    /** [undone] 是這次被退掉的那幾步各自「改之前」的寫法。 */
    private fun retractReverted(edit: UserEdit, undone: Set<String>): Boolean {
        var reverted = false
        for (record in read().values) {
            val index = record.steps.indexOfFirst {
                it.entityId == edit.entityId && (it.before.trim() in undone || reverts(edit.before, edit.after, it, record.replacement))
            }
            if (index < 0) continue
            reverted = true
            val was = record.steps[index].was
            vault.transaction {
                if (current(record.original) != record.replacement) {
                    drop(record.original)
                } else if (was == null) {
                    restore(record.original, record.previous)
                    drop(record.original)
                } else {
                    restore(record.original, was)
                    write(record.copy(replacement = was, steps = record.steps.take(index)))
                }
            }
        }
        return reverted
    }

    private fun learn(edit: UserEdit, terms: List<RememberedTerm>, since: Long) {
        val words = mutableListOf<String>()
        val full = mutableListOf<String>()
        val token = UUID.randomUUID().toString()
        synchronized(lock) {
            // 那一步已經被改回去（或那一場刪掉、歷史跟著清了）就整筆不記。
            val chain = versions(edit.entityId)
            val after = edit.after.trim()
            if (after !in chain) return
            val now = chain.last()
            val records = read()
            val changes = mutableListOf<Pair<Learned?, Learned>>()
            for (term in terms) {
                val from = term.original.trim()
                val to = term.replacement.trim()
                if (from.isEmpty() || to.isEmpty() || from == to) continue
                if (now != after && reverts(after, now, Step(edit.entityId, edit.before, from, was = null), to)) continue
                // 同一個詞連續改：先前自動記成「這次的錯字」的那幾個，直接改指最後的寫法。
                val chained = records.values.filter { it.replacement == from && current(it.original) == from }
                for (original in chained.map { it.original }.ifEmpty { listOf(from) }) {
                    if ((released[original] ?: 0L) > since) continue
                    val before = current(original)
                    if (before == to) continue
                    val earlier = records[original]?.takeIf { it.replacement == before }
                    if (original == to) {
                        // 改了一圈回到原詞：那一條不用記了。
                        if (earlier != null) {
                            vault.transaction {
                                restore(original, earlier.previous)
                                drop(original)
                            }
                            records.remove(original)
                        }
                        continue
                    }
                    if (before == null && vault.rememberedTerms().size >= maxTerms) {
                        full += to
                        continue
                    }
                    val learned = Learned(
                        original = original,
                        replacement = to,
                        // 先前自動記過就沿用最早那一次之前的寫法（可能是「本來沒有」）。
                        previous = if (earlier == null) before else earlier.previous,
                        steps = earlier?.steps.orEmpty() + Step(edit.entityId, edit.before, from, earlier?.replacement),
                    )
                    vault.transaction {
                        vault.rememberTerm(original, to)
                        write(learned)
                    }
                    records[original] = learned
                    changes += earlier to learned
                    words += to
                }
            }
            if (changes.isNotEmpty()) undoable[token] = changes
        }
        if (words.isNotEmpty()) _news.tryEmit(TermNews.Learned(token, words.distinct()))
        if (full.isNotEmpty()) _news.tryEmit(TermNews.Full(full.distinct()))
    }

    private fun current(original: String): String? =
        vault.rememberedTerms().firstOrNull { it.original == original }?.replacement

    private fun restore(original: String, replacement: String?) {
        if (replacement == null) vault.forgetTerm(original) else vault.rememberTerm(original, replacement)
    }

    /** [before]→[after] 把 [replacement] 拿掉，而且回到那一步之前的樣子。只比字面：這是認改回去，不是判斷錯字。 */
    private fun reverts(before: String, after: String, step: Step, replacement: String): Boolean {
        if (!occurs(before, replacement, step.from) || occurs(after, replacement, step.from)) return false
        if (after.trim() == step.before.trim()) return true
        return occurs(step.before, step.from, replacement) && occurs(after, step.from, replacement)
    }

    /** [word] 有沒有出現；較長的 [other] 裡面那一段不算（「旭海」不算出現在「旭海科技」改成的詞裡）。 */
    private fun occurs(text: String, word: String, other: String): Boolean =
        (if (other != word && other.contains(word)) text.replace(other, "\u0000") else text).contains(word)

    /** 有提到改之前那個字的行排前面，超過上限才不會剛好切掉。 */
    private fun transcriptFor(edit: UserEdit): String {
        val recordingId = edit.draftId?.let { vault.draftRow(it)?.recording_id } ?: return ""
        val (near, rest) = vault.transcriptLines(recordingId).map { it.text }.partition { edit.before in it }
        return (near + rest).joinToString("\n").take(MAX_TRANSCRIPT_CHARS)
    }

    /**
     * 一個詞一筆本機設定：私人刪除會清掉提到那份草稿的設定，只帶走跟它有關的紀錄，
     * 不會連別的詞一起清掉、也不會讓之後的紀錄整包寫不進去。
     */
    private fun read(): LinkedHashMap<String, Learned> {
        val records = LinkedHashMap<String, Learned>()
        for ((key, value) in vault.settings()) {
            if (!key.startsWith(KEY_PREFIX)) continue
            runCatching {
                val row = JSONObject(value)
                val steps = row.getJSONArray("steps")
                val original = key.removePrefix(KEY_PREFIX)
                records[original] = Learned(
                    original = original,
                    replacement = row.getString("replacement"),
                    previous = row.optString("previous").ifEmpty { null },
                    steps = (0 until steps.length()).map { i ->
                        val step = steps.getJSONObject(i)
                        Step(step.getString("entity"), step.getString("before"), step.getString("from"), step.optString("was").ifEmpty { null })
                    },
                )
            }
        }
        return records
    }

    private fun write(record: Learned) {
        val steps = JSONArray()
        for (step in record.steps.takeLast(MAX_STEPS)) {
            steps.put(JSONObject().put("entity", step.entityId).put("before", step.before).put("from", step.from).put("was", step.was.orEmpty()))
        }
        vault.setSetting(
            KEY_PREFIX + record.original,
            JSONObject().put("replacement", record.replacement).put("previous", record.previous.orEmpty()).put("steps", steps).toString(),
        )
    }

    private fun drop(original: String) = vault.clearSetting(KEY_PREFIX + original)

    private companion object {
        const val KEY_PREFIX = "term_learned:"
        /** 一個東西一筆；鍵帶著它的 id，私人刪除那一場時跟著清掉。 */
        const val HISTORY_PREFIX = "term_history:"
        /** 與雲端同一個上限。 */
        const val MAX_EDIT_CHARS = 2_000
        const val MAX_TRANSCRIPT_CHARS = 12_000
        const val MAX_STEPS = 8
    }
}
