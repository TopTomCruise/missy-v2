package com.toptomcruise.missy.v2.data.onboarding

import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.data.db.Vault
import org.json.JSONArray
import org.json.JSONObject

/** 第一次打開走到哪：填資料、看示範、用過了。 */
enum class OnboardingPhase { QUESTIONNAIRE, DEMO, DONE }

enum class DemoStatus { PENDING, READY, FAILED }

/** 示範裡看到哪一頁。 */
enum class DemoPage { HOME, BRANDS, DEAL }

/** 虛構的示範客戶；只活在 [OnboardingState] 裡，永遠不寫進正式資料表。 */
data class DemoContent(
    val customer: String,
    val contact: String,
    val nextStep: String,
    val todo: String,
    val stage: DealStage,
    val lastTalk: String,
    val need: String,
    val concerns: List<String>,
)

/** 什麼都沒填、生成太慢或失敗時用的示範（文字照核定示意稿）。 */
val GENERIC_DEMO = DemoContent(
    customer = "晨光商行",
    contact = "王老闆",
    nextStep = "約時間介紹產品",
    todo = "打電話給王老闆",
    stage = DealStage.DEAL_STAGE_PROSPECT,
    lastTalk = "第一次通話：了解目前需求",
    need = "先了解目前需求",
    concerns = listOf("先了解目前需求", "安排時間介紹產品"),
)

/** 第一次打開的全部狀態；App 中途被關，下次照它接著走。 */
data class OnboardingState(
    val phase: OnboardingPhase,
    val company: String = "",
    val sells: String = "",
    val target: String = "",
    /** 一次講完時聽到的其他事實；問卷不顯示，跟著一起存。 */
    val other: String = "",
    val url: String = "",
    /** 走過問卷的帳號首頁才有「Missy 記住」那一行。 */
    val guided: Boolean = false,
    /** false＝填的內容還沒寫回雲端，下次打開再送。 */
    val profileSaved: Boolean = true,
    val step: Int = 1,
    val page: DemoPage = DemoPage.HOME,
    val todoAdded: Boolean = false,
    val demoStatus: DemoStatus = DemoStatus.PENDING,
    val demo: DemoContent? = null,
    /** 還沒聽懂的錄音，和他按的是哪一題（空字串＝一次講完）。 */
    val recordingId: String? = null,
    val recordingField: String = "",
    /** 讀網址、傳檔案那兩句在對話紀錄裡的編號。 */
    val urlEntryId: String? = null,
    /** 送出去讀的那個網址；欄位裡之後可能改了別的。 */
    val urlSent: String = "",
    /** 「好了，開始」那一次儲存自我介紹的編號來源。 */
    val profileOp: String = "",
    val fileEntryId: String? = null,
    /** 第一個真客戶，和首頁顯示「剛剛記的」的那一天。 */
    val recentBrandId: String? = null,
    val recentDay: Long = 0,
    val featuresDismissed: Boolean = false,
) {
    /** 結束示範或用完問卷：假資料整份丟掉，只留填過的公司資料。 */
    fun finished(): OnboardingState = copy(
        phase = OnboardingPhase.DONE,
        demo = null,
        demoStatus = DemoStatus.PENDING,
        step = 1,
        page = DemoPage.HOME,
        todoAdded = false,
        recordingId = null,
        recordingField = "",
        url = "",
    )
}

/**
 * 存在這個帳號自己的資料庫設定欄（`local_setting`）。不另開資料表：這一份只有手機自己讀寫、
 * 不同步、不查詢，清掉就是改寫這一格；放進品牌、待辦那些表反而會混進數量、搜尋和給模型的內容。
 */
class OnboardingStore(private val vault: Vault) {
    fun read(): OnboardingState? = vault.setting(KEY)?.let { runCatching { parse(JSONObject(it)) }.getOrNull() }

    fun write(state: OnboardingState) = vault.setSetting(KEY, encode(state).toString())

    fun hasRealWork(): Boolean = vault.queries.selectHasRealWork().executeAsOne()

    private fun encode(state: OnboardingState): JSONObject = JSONObject()
        .put("phase", state.phase.name)
        .put("company", state.company)
        .put("sells", state.sells)
        .put("target", state.target)
        .put("other", state.other)
        .put("url", state.url)
        .put("guided", state.guided)
        .put("profileSaved", state.profileSaved)
        .put("step", state.step)
        .put("page", state.page.name)
        .put("todoAdded", state.todoAdded)
        .put("demoStatus", state.demoStatus.name)
        .putOpt("demo", state.demo?.let(::encode))
        .putOpt("recordingId", state.recordingId)
        .put("recordingField", state.recordingField)
        .putOpt("urlEntryId", state.urlEntryId)
        .put("urlSent", state.urlSent)
        .put("profileOp", state.profileOp)
        .putOpt("fileEntryId", state.fileEntryId)
        .putOpt("recentBrandId", state.recentBrandId)
        .put("recentDay", state.recentDay)
        .put("featuresDismissed", state.featuresDismissed)

    private fun encode(demo: DemoContent): JSONObject = JSONObject()
        .put("customer", demo.customer)
        .put("contact", demo.contact)
        .put("nextStep", demo.nextStep)
        .put("todo", demo.todo)
        .put("stage", demo.stage.number)
        .put("lastTalk", demo.lastTalk)
        .put("need", demo.need)
        .put("concerns", JSONArray(demo.concerns))

    private fun parse(json: JSONObject): OnboardingState = OnboardingState(
        phase = OnboardingPhase.valueOf(json.getString("phase")),
        company = json.optString("company"),
        sells = json.optString("sells"),
        target = json.optString("target"),
        other = json.optString("other"),
        url = json.optString("url"),
        guided = json.optBoolean("guided"),
        profileSaved = json.optBoolean("profileSaved", true),
        step = json.optInt("step", 1),
        page = DemoPage.valueOf(json.optString("page", DemoPage.HOME.name)),
        todoAdded = json.optBoolean("todoAdded"),
        demoStatus = DemoStatus.valueOf(json.optString("demoStatus", DemoStatus.PENDING.name)),
        demo = json.optJSONObject("demo")?.let(::parseDemo),
        recordingId = json.optString("recordingId").ifEmpty { null },
        recordingField = json.optString("recordingField"),
        urlEntryId = json.optString("urlEntryId").ifEmpty { null },
        urlSent = json.optString("urlSent"),
        profileOp = json.optString("profileOp"),
        fileEntryId = json.optString("fileEntryId").ifEmpty { null },
        recentBrandId = json.optString("recentBrandId").ifEmpty { null },
        recentDay = json.optLong("recentDay"),
        featuresDismissed = json.optBoolean("featuresDismissed"),
    )

    private fun parseDemo(json: JSONObject): DemoContent = DemoContent(
        customer = json.getString("customer"),
        contact = json.getString("contact"),
        nextStep = json.getString("nextStep"),
        todo = json.getString("todo"),
        stage = DealStage.forNumber(json.getInt("stage")) ?: DealStage.DEAL_STAGE_PROSPECT,
        lastTalk = json.getString("lastTalk"),
        need = json.getString("need"),
        concerns = json.getJSONArray("concerns").let { list -> List(list.length()) { list.getString(it) } },
    )

    private companion object {
        const val KEY = "onboarding"
    }
}
