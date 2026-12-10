plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

/**
 * 呼叫括號內文比對（沿用 v0 寫法）：callPattern 命中呼叫開頭（含左括號），只在平衡括號內的文字找 contentPattern。
 */
data class CallContentRule(
    val callPattern: Regex,
    val contentPattern: Regex,
)

/**
 * 規則 ID、掃描範圍、偵測與修正訊息；新規則往 [architectureRules] 加一列，並在 rule-fixtures/<id>/ 補紅燈與綠燈 fixture。
 * fileAllOf：同一檔案全部命中才算違規，回報第一個 pattern 的第一處。
 */
data class ArchitectureRule(
    val id: String,
    val roots: List<String>,
    val glob: String,
    val message: String,
    val linePattern: Regex? = null,
    val callContentRules: List<CallContentRule> = emptyList(),
    val fileAllOf: List<Regex> = emptyList(),
    val excludedGlobs: List<String> = emptyList(),
)

val sourceRoots = listOf("app/src")
val designSystemGlob = "app/src/*/kotlin/com/toptomcruise/missy/v2/designsystem/**"
val colorTokenFile = "app/src/main/kotlin/com/toptomcruise/missy/v2/designsystem/MissyColors.kt"

val architectureRules = listOf(
    ArchitectureRule(
        id = "ds-wrapped-sheet-dialog",
        roots = sourceRoots,
        glob = "**/*.kt",
        excludedGlobs = listOf(designSystemGlob),
        linePattern = Regex("""\b(?:ModalBottomSheet|(?:Basic)?AlertDialog)\b"""),
        message = "底部面板與確認框只用 designsystem 的 MissyBottomSheet／MissyAlertDialog（DESIGN §5.5），不要直接用 M3 ModalBottomSheet／AlertDialog。",
    ),
    ArchitectureRule(
        id = "ds-no-textbutton-toast",
        roots = sourceRoots,
        glob = "**/*.kt",
        excludedGlobs = listOf(designSystemGlob),
        linePattern = Regex("""\b(?:TextButton|Toast)\b"""),
        message = "純文字不當動作入口、快訊不用 Toast（DESIGN §1.1、§5.5）：按鈕改用 PrimaryPillButton／SecondaryPillButton／SmallPillButton，快訊改用 showMissySnackbar。",
    ),
    ArchitectureRule(
        id = "ds-raw-color",
        roots = sourceRoots,
        glob = "**/*.kt",
        excludedGlobs = listOf(colorTokenFile),
        linePattern = Regex(
            """\bColor\s*\.\s*(?:White|Black|Red|Gray|Blue|Green|Yellow|LightGray|DarkGray|Cyan|Magenta)\b|\bparseColor\s*\(""",
        ),
        callContentRules = listOf(
            CallContentRule(
                callPattern = Regex("""\bColor\s*\("""),
                contentPattern = Regex("""^\s*(?:0x|0X|\d|red\s*=)"""),
            ),
        ),
        message = "元件只用 MissyColors／RecordingColors token（DESIGN §3）；需要新顏色先在 DESIGN §3 補一列，再只在 designsystem/MissyColors.kt 定義一次。",
    ),
    ArchitectureRule(
        id = "ds-icon-muted-text",
        roots = sourceRoots,
        glob = "**/*.kt",
        callContentRules = listOf(
            CallContentRule(
                callPattern = Regex("""\b(?:Text|BasicText|TextStyle|SpanStyle|copy)\s*\("""),
                contentPattern = Regex("""\bcolor\s*=[^,\n]*\biconMuted\b"""),
            ),
        ),
        message = "icon.muted 只給圖示與 chevron（對比 3.46:1），嚴禁當任何文字色（DESIGN §3）；次要字改用 MissyColors.textSecondary。",
    ),
    ArchitectureRule(
        id = "ds-no-shimmer",
        roots = sourceRoots,
        glob = "**/*.kt",
        linePattern = Regex("""(?i)shimmer"""),
        fileAllOf = listOf(
            Regex("""\b(?:rememberInfiniteTransition|infiniteRepeatable)\b"""),
            Regex("""\bBrush\s*\.\s*(?:linearGradient|horizontalGradient|sweepGradient)\b"""),
        ),
        message = "載入只用靜態骨架卡 MissySkeletonCard（DESIGN §5.5 禁掃光）；不要用 Shimmer 或無限循環的漸層掃光。",
    ),
    ArchitectureRule(
        id = "ds-no-dynamic-color",
        roots = sourceRoots,
        glob = "**/*.kt",
        linePattern = Regex("""\bdynamic(?:Light|Dark)ColorScheme\b"""),
        message = "每個顏色只代表唯一語義，關閉 Material You 動態配色（DESIGN §1.1 第 2 條）；一律包在 MissyTheme 裡。",
    ),
    ArchitectureRule(
        id = "ds-shadow-sites",
        roots = sourceRoots,
        glob = "**/*.kt",
        excludedGlobs = listOf(designSystemGlob),
        linePattern = Regex("""\.shadow\s*\(|\bshadowElevation\s*="""),
        message = "全 App 僅四處有陰影（DESIGN §4）；改用 Modifier.missyShadow(MissyShadowSite.…)，不要自行加 shadow。",
    ),
)

/** 一筆違規；path 相對於掃描根目錄，用 `/` 分隔。 */
data class RuleViolation(val ruleId: String, val path: String, val line: Int)

private fun globRegex(glob: String): Regex {
    val parts = glob.split("/")
    return Regex(
        buildString {
            parts.forEachIndexed { index, part ->
                if (part == "**") {
                    // `**/` 表示零或多層目錄；`**` 結尾表示任意路徑。
                    if (index == parts.lastIndex) append(".*") else append("(?:[^/]+/)*")
                } else {
                    if (index > 0 && parts[index - 1] != "**") append("/")
                    append(part.replace(".", "\\.").replace("*", "[^/]*"))
                }
            }
        },
    )
}

/**
 * 把註解換成空白（保留換行，行號不變），讓 KDoc 裡提到禁用 API 的名字不誤判；字串內容保留。
 * 支援 `//`、可巢狀的 `/* */`、一般字串（含跳脫）、`"""` 原始字串與字元常值。
 */
private fun stripComments(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    fun blank(c: Char) = if (c == '\n') '\n' else ' '
    while (i < text.length) {
        val c = text[i]
        when {
            text.startsWith("//", i) -> {
                while (i < text.length && text[i] != '\n') { out.append(' '); i++ }
            }
            text.startsWith("/*", i) -> {
                var depth = 0
                while (i < text.length) {
                    if (text.startsWith("/*", i)) { depth++; out.append("  "); i += 2; continue }
                    if (text.startsWith("*/", i)) { depth--; out.append("  "); i += 2; if (depth == 0) break; continue }
                    out.append(blank(text[i])); i++
                }
            }
            text.startsWith("\"\"\"", i) -> {
                out.append("\"\"\""); i += 3
                while (i < text.length && !text.startsWith("\"\"\"", i)) { out.append(text[i]); i++ }
                if (i < text.length) { out.append("\"\"\""); i += 3 }
            }
            c == '"' || c == '\'' -> {
                out.append(c); i++
                while (i < text.length && text[i] != c && text[i] != '\n') {
                    if (text[i] == '\\' && i + 1 < text.length) { out.append(text[i]).append(text[i + 1]); i += 2; continue }
                    out.append(text[i]); i++
                }
                if (i < text.length) { out.append(text[i]); i++ }
            }
            else -> { out.append(c); i++ }
        }
    }
    return out.toString()
}

private fun closingParen(text: String, open: Int, openChar: Char = '(', closeChar: Char = ')'): Int {
    var depth = 0
    var index = open
    while (index < text.length) {
        when (text[index]) {
            openChar -> depth++
            closeChar -> {
                depth--
                if (depth == 0) return index
            }
        }
        index++
    }
    return -1
}

private fun lineOf(text: String, offset: Int): Int = text.substring(0, offset).count { it == '\n' } + 1

/** 每個呼叫命中回報呼叫開始行與平衡括號內文；行號取呼叫所在行，不取參數行。 */
private fun callSites(text: String, pattern: Regex): List<Pair<Int, String>> {
    val sites = mutableListOf<Pair<Int, String>>()
    var from = 0
    while (from < text.length) {
        val match = pattern.find(text, from) ?: break
        val open = match.range.last
        val close = closingParen(text, open)
        if (close < 0) {
            from = open + 1
            continue
        }
        sites += lineOf(text, match.range.first) to text.substring(open + 1, close)
        from = open + 1
    }
    return sites
}

/** 以 [base] 為根目錄掃描單一規則；正式掃描用 android/，fixture 自測用 rule-fixtures/<id>/<case>/。 */
fun scanRule(rule: ArchitectureRule, base: File): List<RuleViolation> {
    val matcher = globRegex(rule.glob)
    val excluded = rule.excludedGlobs.map(::globRegex)
    val found = mutableListOf<RuleViolation>()
    rule.roots.forEach rootLoop@{ rootName ->
        val root = base.resolve(rootName)
        if (!root.isDirectory) return@rootLoop
        root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach fileLoop@{ file ->
            val relative = file.relativeTo(base).invariantSeparatorsPath
            if (!matcher.matches(relative)) return@fileLoop
            if (excluded.any { it.matches(relative) }) return@fileLoop
            val text = stripComments(file.readText())
            val lines = sortedSetOf<Int>()
            rule.callContentRules.forEach { callRule ->
                callSites(text, callRule.callPattern).forEach { (line, content) ->
                    if (callRule.contentPattern.containsMatchIn(content)) lines += line
                }
            }
            rule.linePattern?.let { pattern ->
                text.lineSequence().forEachIndexed { index, line ->
                    if (pattern.containsMatchIn(line)) lines += index + 1
                }
            }
            if (rule.fileAllOf.isNotEmpty() && rule.fileAllOf.all { it.containsMatchIn(text) }) {
                lines += lineOf(text, rule.fileAllOf.first().find(text)!!.range.first)
            }
            lines.forEach { found += RuleViolation(rule.id, relative, it) }
        }
    }
    return found
}

tasks.register("checkRules") {
    group = "verification"
    description = "掃描 designsystem 架構規則；任何違規都讓 task 失敗並印出 規則ID 路徑:行號。"
    doLast {
        val violations = architectureRules.flatMap { rule ->
            scanRule(rule, rootDir).onEach { logger.error("${rule.id} ${it.path}:${it.line} ${rule.message}") }
        }
        if (violations.isNotEmpty()) throw GradleException("checkRules 發現 ${violations.size} 個違規。")
        logger.lifecycle("checkRules：${architectureRules.size} 條規則，0 違規。")
    }
}

/** fixture 行尾標記：`// expect: <rule-id>` 表示這一行必須被該規則攔下。 */
val expectMarker = Regex("""//\s*expect:\s*([\w-]+)""")

tasks.register("checkRulesFixtures") {
    group = "verification"
    description = "證明每條 checkRules 規則真的擋得住：violation/ 必須剛好在標記行紅燈，allowed/ 必須零違規。"
    doLast {
        val fixtures = rootDir.resolve("rule-fixtures")
        val failures = mutableListOf<String>()
        val ruleIds = architectureRules.map { it.id }.toSet()
        fixtures.listFiles()?.filter { it.isDirectory && it.name !in ruleIds }?.forEach {
            failures += "rule-fixtures/${it.name}：沒有對應的規則（規則改名或刪除時要一起處理 fixture）"
        }
        architectureRules.forEach { rule ->
            val violationDir = fixtures.resolve("${rule.id}/violation")
            val expected = violationDir.takeIf { it.isDirectory }?.walkTopDown()?.filter { it.isFile }
                ?.flatMap { file ->
                    val relative = file.relativeTo(violationDir).invariantSeparatorsPath
                    file.readLines().mapIndexedNotNull { index, line ->
                        expectMarker.find(line)?.takeIf { it.groupValues[1] == rule.id }?.let { "$relative:${index + 1}" }
                    }
                }?.toSortedSet().orEmpty()
            if (expected.isEmpty()) {
                failures += "${rule.id}：缺少紅燈 fixture（rule-fixtures/${rule.id}/violation/ 至少一行 `// expect: ${rule.id}`）"
                return@forEach
            }
            val actual = scanRule(rule, violationDir).map { "${it.path}:${it.line}" }.toSortedSet()
            if (actual != expected) {
                failures += "${rule.id}：紅燈 fixture 預期攔下 $expected，實際 $actual"
            } else {
                logger.lifecycle("${rule.id}：紅燈 fixture 攔下 ${actual.size} 處 ✔")
            }
            val allowedDir = fixtures.resolve("${rule.id}/allowed")
            if (allowedDir.isDirectory) {
                val falsePositives = scanRule(rule, allowedDir)
                if (falsePositives.isNotEmpty()) {
                    failures += "${rule.id}：綠燈 fixture 不該違規，實際 ${falsePositives.map { "${it.path}:${it.line}" }}"
                }
            }
        }
        if (failures.isNotEmpty()) {
            failures.forEach { logger.error(it) }
            throw GradleException("checkRulesFixtures 失敗 ${failures.size} 項。")
        }
    }
}
