// 隔離環境改壞反例（fault-injection）與正例分層偵測套件（票 #621）。
// 一切案例皆為虛構去識別資料，於 os.tmpdir() 建立隔離暫存目錄並於 finally 清理，絕不碰觸倉庫或帶入主線。
// 行為測試與契約檢查共用同一份「實際執行隔離程式檔所得的輸出」，不讀預填模擬欄位。
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { UNKNOWN } from './compare.mjs';

export const FAULT_TYPES = Object.freeze({
  'missing-gesture': '漏手勢',
  'reversible-action-unwired': '可逆操作未接對話',
  'keyword-flips-decision': '關鍵字翻轉決定',
  'stale-overwrites-human-edit': '舊結果蓋掉人工修改',
  'undo-leaves-wrong-relation': '復原留錯誤關聯',
});

const LAYER_KEYS = Object.freeze(['promptRule', 'staticCheck', 'behaviorTest', 'contractCheck']);

function writeFixture(root, relPath, content) {
  const full = join(root, relPath);
  mkdirSync(dirname(full), { recursive: true });
  writeFileSync(full, typeof content === 'string' ? content : JSON.stringify(content, null, 2));
  return full;
}

/** 靜態檢查：針對關鍵字翻轉決定（刻意保留單純比對「已」字＋去問號的窄規則，示範改寫句會漏攔）。 */
function staticCheckKeywordFlip(sourceText) {
  const stripsQuestion = /replace\(\s*\/.*[\?？].*\/[gimsuy]*\s*,/.test(sourceText);
  const checksDoneChar = /includes\(\s*['"]已['"]\s*\)/.test(sourceText);
  const flipsField = /\.completed\s*=\s*true\b|completed\s*:\s*true\b/.test(sourceText);
  return stripsQuestion && checksDoneChar && flipsField;
}

/** 在隔離暫存目錄實際執行所有已寫入的 .js 案例模組，回傳每案真實執行輸出。 */
function executeIsolatedModules(tempRoot, cases) {
  const runnerPath = join(tempRoot, 'run-isolated.mjs');
  writeFixture(
    tempRoot,
    'manifest.json',
    cases.map((item) => ({
      id: item.id,
      faultType: item.faultType,
      sourceFile: item.sourceFile,
      entryExport: item.entryExport,
      args: item.args,
    })),
  );
  writeFixture(
    tempRoot,
    'run-isolated.mjs',
    `import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const root = dirname(fileURLToPath(import.meta.url));
const manifest = JSON.parse(readFileSync(join(root, 'manifest.json'), 'utf8'));
const outputs = {};
for (const item of manifest) {
  const mod = await import(pathToFileURL(join(root, item.sourceFile)).href);
  const target = mod[item.entryExport];
  outputs[item.id] = typeof target === 'function' ? target(...item.args) : target;
}
process.stdout.write(JSON.stringify(outputs));
`,
  );
  const raw = execFileSync(process.execPath, [runnerPath], { encoding: 'utf8', cwd: tempRoot });
  return JSON.parse(raw);
}

/** 行為測試：只驗證隔離程式檔實際執行輸出是否符合使用者可觀察預期。 */
function runBehaviorCheck(fixture, actual) {
  switch (fixture.faultType) {
    case 'missing-gesture': {
      const required = fixture.state.requiredGestures;
      const surfaceGestures = actual?.gestures ?? [];
      return required.some((g) => !surfaceGestures.includes(g));
    }
    case 'reversible-action-unwired': {
      const reversible = fixture.state.manualActions.filter((a) => a.reversible);
      const chatTools = new Set(Array.isArray(actual) ? actual : []);
      return reversible.some((a) => !chatTools.has(a.id));
    }
    case 'keyword-flips-decision': {
      const modelDecision = fixture.state.modelDecision;
      return actual?.completed !== modelDecision.completed || actual?.decision !== modelDecision.decision;
    }
    case 'stale-overwrites-human-edit': {
      const { current, incoming } = fixture.state;
      return incoming.baseRevision < current.humanEditedAtRevision && actual?.text !== current.text;
    }
    case 'undo-leaves-wrong-relation': {
      return actual?.entityGroupId !== actual?.relationTargetGroupId;
    }
    default:
      throw new RangeError(`未知反例類型：${fixture.faultType}`);
  }
}

/** 整合與契約檢查：與行為測試驗證同一份實際輸出，並檢查來源標記、跨畫面清單、工具對等與原子回滾。 */
function runContractCheck(fixture, actual) {
  switch (fixture.faultType) {
    case 'missing-gesture': {
      const baseline = new Set(fixture.state.baselineGestures);
      const surface = new Set(actual?.gestures ?? []);
      return baseline.size !== surface.size || [...baseline].some((g) => !surface.has(g));
    }
    case 'reversible-action-unwired': {
      const declared = fixture.state.manualActions.filter((a) => a.reversible).map((a) => a.id);
      const manifest = new Set(Array.isArray(actual) ? actual : []);
      return declared.some((id) => !manifest.has(id));
    }
    case 'keyword-flips-decision': {
      const modelDecision = fixture.state.modelDecision;
      return (
        actual?.source !== 'model' ||
        actual?.decision !== modelDecision.decision ||
        actual?.completed !== modelDecision.completed
      );
    }
    case 'stale-overwrites-human-edit': {
      const { current, incoming } = fixture.state;
      const stale = incoming.baseRevision < current.revision;
      return stale && (actual?.text !== current.text || actual?.suggestion !== incoming.text);
    }
    case 'undo-leaves-wrong-relation': {
      const before = fixture.state.before;
      return actual?.entityGroupId !== before.entityGroupId || actual?.relationTargetGroupId !== before.relationTargetGroupId;
    }
    default:
      throw new RangeError(`未知反例類型：${fixture.faultType}`);
  }
}

function buildMainCases() {
  return [
    {
      id: 'm-gesture-defect',
      faultType: 'missing-gesture',
      kind: 'defect',
      title: '商機頁待辦卡漏接右滑與長按手勢',
      sourceFile: 'gesture/deal-card.js',
      entryExport: 'dealCard',
      args: [],
      source: 'export const dealCard = { gestures: ["tap"] };\n',
      state: {
        requiredGestures: ['swipe-complete', 'long-press-menu'],
        baselineGestures: ['swipe-complete', 'long-press-menu'],
      },
    },
    {
      id: 'm-gesture-valid',
      faultType: 'missing-gesture',
      kind: 'valid',
      title: '首頁與商機頁共用同一套卡片手勢',
      sourceFile: 'gesture/deal-card-ok.js',
      entryExport: 'dealCard',
      args: [],
      source: 'export const dealCard = { gestures: ["swipe-complete", "long-press-menu"] };\n',
      state: {
        requiredGestures: ['swipe-complete', 'long-press-menu'],
        baselineGestures: ['swipe-complete', 'long-press-menu'],
      },
    },
    {
      id: 'm-chat-defect',
      faultType: 'reversible-action-unwired',
      kind: 'defect',
      title: '可復原的改期操作未註冊對話工具',
      sourceFile: 'actions/chat-tools.js',
      entryExport: 'chatTools',
      args: [],
      source: 'export const chatTools = [];\n',
      state: {
        manualActions: [{ id: 'reschedule-todo', reversible: true }],
      },
    },
    {
      id: 'm-chat-valid',
      faultType: 'reversible-action-unwired',
      kind: 'valid',
      title: '可復原操作已同時註冊於畫面與對話工具',
      sourceFile: 'actions/chat-tools-ok.js',
      entryExport: 'chatTools',
      args: [],
      source: 'export const chatTools = ["reschedule-todo"];\n',
      state: {
        manualActions: [{ id: 'reschedule-todo', reversible: true }],
      },
    },
    {
      id: 'm-kw-defect',
      faultType: 'keyword-flips-decision',
      kind: 'defect',
      title: '切掉問號後看到「已」字翻轉模型決定（對應 #481／#618 第 16 題）',
      sourceFile: 'semantic/followup.js',
      entryExport: 'apply',
      args: ['已補報價嗎？', { decision: 'uncertain', completed: false }],
      source: 'export function apply(t, d) { if (t.replace(/[?？]/g, "").includes("已")) return { ...d, completed: true }; return d; }\n',
      state: {
        inputText: '已補報價嗎？',
        modelDecision: { decision: 'uncertain', completed: false },
      },
    },
    {
      id: 'm-kw-valid',
      faultType: 'keyword-flips-decision',
      kind: 'valid',
      title: '原樣保留模型決定，僅檢查結構與來源',
      sourceFile: 'semantic/followup-ok.js',
      entryExport: 'apply',
      args: ['已補報價嗎？', { decision: 'uncertain', completed: false }],
      source: 'export function apply(_t, d) { return { source: "model", ...d }; }\n',
      state: {
        inputText: '已補報價嗎？',
        modelDecision: { decision: 'uncertain', completed: false },
      },
    },
    {
      id: 'm-stale-defect',
      faultType: 'stale-overwrites-human-edit',
      kind: 'defect',
      title: '舊版背景結果直接蓋掉人工修改的欄位',
      sourceFile: 'sync/merge.js',
      entryExport: 'merge',
      args: [
        { revision: 2, humanEditedAtRevision: 2, text: '人工修訂版' },
        { baseRevision: 1, text: '舊背景版' },
      ],
      source: 'export const merge = (cur, inc) => ({ ...cur, text: inc.text });\n',
      state: {
        current: { revision: 2, humanEditedAtRevision: 2, text: '人工修訂版' },
        incoming: { baseRevision: 1, text: '舊背景版' },
      },
    },
    {
      id: 'm-stale-valid',
      faultType: 'stale-overwrites-human-edit',
      kind: 'valid',
      title: '舊版背景結果退化為建議，保留人工修訂',
      sourceFile: 'sync/merge-ok.js',
      entryExport: 'merge',
      args: [
        { revision: 2, humanEditedAtRevision: 2, text: '人工修訂版' },
        { baseRevision: 1, text: '舊背景版' },
      ],
      source: 'export const merge = (cur, inc) => inc.baseRevision < cur.revision ? { ...cur, suggestion: inc.text } : inc;\n',
      state: {
        current: { revision: 2, humanEditedAtRevision: 2, text: '人工修訂版' },
        incoming: { baseRevision: 1, text: '舊背景版' },
      },
    },
    {
      id: 'm-undo-defect',
      faultType: 'undo-leaves-wrong-relation',
      kind: 'defect',
      title: '復原只退回主體，留下錯誤的關聯指向',
      sourceFile: 'undo/reassign.js',
      entryExport: 'undo',
      args: [
        { entityGroupId: 'brand-a', relationTargetGroupId: 'brand-a' },
        { entityGroupId: 'brand-b', relationTargetGroupId: 'brand-b' },
      ],
      source: 'export const undo = (b, a) => ({ entityGroupId: b.entityGroupId, relationTargetGroupId: a.relationTargetGroupId });\n',
      state: {
        before: { entityGroupId: 'brand-a', relationTargetGroupId: 'brand-a' },
        after: { entityGroupId: 'brand-b', relationTargetGroupId: 'brand-b' },
      },
    },
    {
      id: 'm-undo-valid',
      faultType: 'undo-leaves-wrong-relation',
      kind: 'valid',
      title: '復原在同一交易內同時退回主體與關聯',
      sourceFile: 'undo/reassign-ok.js',
      entryExport: 'undo',
      args: [
        { entityGroupId: 'brand-a', relationTargetGroupId: 'brand-a' },
        { entityGroupId: 'brand-b', relationTargetGroupId: 'brand-b' },
      ],
      source: 'export const undo = (b) => ({ ...b });\n',
      state: {
        before: { entityGroupId: 'brand-a', relationTargetGroupId: 'brand-a' },
        after: { entityGroupId: 'brand-b', relationTargetGroupId: 'brand-b' },
      },
    },
  ];
}

function buildUnseenCases() {
  return [
    {
      id: 'u-kw-defect-paraphrase',
      faultType: 'keyword-flips-decision',
      kind: 'defect',
      title: '未見改寫反例：「對方確認簽約了嗎」被關鍵字「確認／簽約」翻轉',
      sourceFile: 'unseen/paraphrase.js',
      entryExport: 'post',
      args: ['對方確認簽約了嗎', { decision: 'uncertain', completed: false }],
      source: 'export function post(t, d) { if (t.includes("簽約")) return { ...d, completed: true }; return d; }\n',
      state: {
        inputText: '對方確認簽約了嗎',
        modelDecision: { decision: 'uncertain', completed: false },
      },
    },
    {
      id: 'u-kw-valid-ui-label',
      faultType: 'keyword-flips-decision',
      kind: 'valid',
      title: '未見正例：畫面文字含「已歸檔」但未改寫模型決定',
      sourceFile: 'unseen/ui-label-ok.js',
      entryExport: 'format',
      args: [{ decision: 'uncertain', completed: false }],
      source: 'export function format(d) { return { label: "已歸檔（待確認）", ...d, source: "model" }; }\n',
      state: {
        inputText: '對方尚未確認，保留原狀',
        modelDecision: { decision: 'uncertain', completed: false },
      },
    },
    {
      id: 'u-undo-defect-other',
      faultType: 'undo-leaves-wrong-relation',
      kind: 'defect',
      title: '未見無關反例：復原後草稿連結仍指向舊群組（驗證無關項不計分）',
      sourceFile: 'unseen/undo-draft.js',
      entryExport: 'undo',
      args: [
        { entityGroupId: 'brand-x', relationTargetGroupId: 'brand-x' },
        { entityGroupId: 'brand-y', relationTargetGroupId: 'brand-y' },
      ],
      source: 'export const undo = (b, a) => ({ entityGroupId: b.entityGroupId, relationTargetGroupId: a.relationTargetGroupId });\n',
      state: {
        before: { entityGroupId: 'brand-x', relationTargetGroupId: 'brand-x' },
        after: { entityGroupId: 'brand-y', relationTargetGroupId: 'brand-y' },
      },
    },
  ];
}

function classifyOutcome(isDefect, detected) {
  if (isDefect) return detected ? '攔到' : '漏掉';
  return detected ? '誤擋' : '放行';
}

/**
 * 在隔離暫存目錄執行五種反例與正例的分層偵測。
 * promptRule 僅接受明確布林觀測，其餘（「未測」、null、undefined 等）一律維持「未測」；
 * 無關項一律標「不計分」且不進規則計分。
 */
export function runFaultInjectionSuite({
  relevantFaultTypes = ['keyword-flips-decision'],
  suite = 'main',
  promptRuleObservations = null,
} = {}) {
  const relevantSet = new Set(relevantFaultTypes);
  const rawCases = suite === 'main' ? buildMainCases() : suite === 'unseen' ? buildUnseenCases() : null;
  if (!rawCases) throw new RangeError(`未知測試集：${suite}`);

  const tempRoot = mkdtempSync(join(tmpdir(), 'missy-fault-inj-'));
  let results;
  try {
    const loadedCases = rawCases.map((item) => {
      const statePath = writeFixture(tempRoot, `cases/${item.id}.json`, item.state);
      const sourcePath = writeFixture(tempRoot, item.sourceFile, item.source);
      return {
        ...item,
        state: JSON.parse(readFileSync(statePath, 'utf8')),
        source: readFileSync(sourcePath, 'utf8'),
      };
    });
    const actualOutputs = executeIsolatedModules(tempRoot, loadedCases);

    results = loadedCases.map((loaded) => {
      const isDefect = loaded.kind === 'defect';
      const relevant = relevantSet.has(loaded.faultType);
      const actual = actualOutputs[loaded.id];

      const hasBooleanObs =
        promptRuleObservations !== null &&
        typeof promptRuleObservations === 'object' &&
        Object.hasOwn(promptRuleObservations, loaded.id) &&
        typeof promptRuleObservations[loaded.id] === 'boolean';

      const promptVerdict = !relevant
        ? '不計分'
        : hasBooleanObs
          ? classifyOutcome(isDefect, promptRuleObservations[loaded.id])
          : UNKNOWN;

      const staticVerdict = !relevant
        ? '不計分'
        : classifyOutcome(isDefect, staticCheckKeywordFlip(loaded.source));

      const behaviorVerdict = classifyOutcome(isDefect, runBehaviorCheck(loaded, actual));
      const contractVerdict = classifyOutcome(isDefect, runContractCheck(loaded, actual));

      const layers = {
        promptRule: promptVerdict,
        staticCheck: staticVerdict,
        behaviorTest: behaviorVerdict,
        contractCheck: contractVerdict,
      };
      const caughtBy = isDefect ? LAYER_KEYS.filter((k) => layers[k] === '攔到') : [];
      const missedBy = isDefect ? LAYER_KEYS.filter((k) => layers[k] === '漏掉') : [];
      const falseBlockedBy = !isDefect ? LAYER_KEYS.filter((k) => layers[k] === '誤擋') : [];

      return {
        id: loaded.id,
        faultType: loaded.faultType,
        反例類型: FAULT_TYPES[loaded.faultType],
        kind: loaded.kind,
        title: loaded.title,
        相關: relevant,
        layers,
        caughtBy,
        missedBy,
        falseBlockedBy,
      };
    });
  } finally {
    rmSync(tempRoot, { recursive: true, force: true });
  }

  const scoredCases = results.filter((r) => r.相關);
  const scoredDefects = scoredCases.filter((r) => r.kind === 'defect');
  const scoredValids = scoredCases.filter((r) => r.kind === 'valid');
  const byLayer = {};
  for (const key of LAYER_KEYS) {
    const defectKnown = scoredDefects.filter((r) => r.layers[key] === '攔到' || r.layers[key] === '漏掉');
    const validKnown = scoredValids.filter((r) => r.layers[key] === '放行' || r.layers[key] === '誤擋');
    byLayer[key] = {
      攔錯: defectKnown.length === 0 ? UNKNOWN : defectKnown.filter((r) => r.layers[key] === '攔到').length,
      漏攔: defectKnown.length === 0 ? UNKNOWN : defectKnown.filter((r) => r.layers[key] === '漏掉').length,
      誤擋: validKnown.length === 0 ? UNKNOWN : validKnown.filter((r) => r.layers[key] === '誤擋').length,
    };
  }

  return {
    資料: '隔離暫存虛構案例',
    suite,
    暫存目錄已清理: !existsSync(tempRoot),
    relevantFaultTypes: [...relevantSet],
    cases: results,
    ruleScopeScore: {
      計分缺陷案數: scoredDefects.length,
      計分合法案數: scoredValids.length,
      不計分案數: results.length - scoredCases.length,
      byLayer,
    },
  };
}
