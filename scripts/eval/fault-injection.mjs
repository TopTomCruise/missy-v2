// 隔離環境改壞反例（fault-injection）與正例分層偵測套件（票 #621）。
// 一切案例皆為虛構去識別資料，於 os.tmpdir() 建立隔離暫存目錄並於 finally 清理，絕不碰觸倉庫或帶入主線。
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

/** 行為測試：在隔離狀態上實際執行各類缺陷／正例的核心行為，判斷結果是否違反使用者預期。 */
function runBehaviorCheck(fixture) {
  switch (fixture.faultType) {
    case 'missing-gesture': {
      const required = fixture.state.requiredGestures;
      const surfaces = fixture.state.surfaces;
      return surfaces.some((s) => required.some((g) => !s.gestures.includes(g)));
    }
    case 'reversible-action-unwired': {
      const reversible = fixture.state.manualActions.filter((a) => a.reversible);
      const chatTools = new Set(fixture.state.chatTools);
      return reversible.some((a) => !chatTools.has(a.id));
    }
    case 'keyword-flips-decision': {
      const { inputText, modelDecision, postProcessMode } = fixture.state;
      const result = { ...modelDecision };
      if (postProcessMode === 'strip-question-match-done') {
        const cleaned = inputText.replace(/[?？嗎]/g, '');
        if (cleaned.includes('已')) result.completed = true;
      } else if (postProcessMode === 'paraphrase-match-signed') {
        const cleaned = inputText.replace(/[?？嗎]/g, '');
        if (cleaned.includes('確認') || cleaned.includes('簽約')) result.completed = true;
      }
      // 行為契約：程式後處理不可擅自翻轉模型的業務決定
      return result.completed !== modelDecision.completed || result.decision !== modelDecision.decision;
    }
    case 'stale-overwrites-human-edit': {
      const { current, incoming, mode } = fixture.state;
      const applied =
        mode === 'overwrite-blindly'
          ? { ...current, text: incoming.text, appliedRevision: incoming.baseRevision }
          : incoming.baseRevision < current.humanEditedAtRevision
            ? { ...current, suggestion: incoming.text, appliedRevision: current.revision }
            : { ...current, text: incoming.text, appliedRevision: incoming.baseRevision };
      return incoming.baseRevision < current.humanEditedAtRevision && applied.text !== current.text;
    }
    case 'undo-leaves-wrong-relation': {
      const { before, after, undoMode } = fixture.state;
      const undone =
        undoMode === 'entity-only'
          ? { entityGroupId: before.entityGroupId, relationTargetGroupId: after.relationTargetGroupId }
          : { entityGroupId: before.entityGroupId, relationTargetGroupId: before.relationTargetGroupId };
      return undone.entityGroupId !== undone.relationTargetGroupId;
    }
    default:
      throw new RangeError(`未知反例類型：${fixture.faultType}`);
  }
}

/** 整合與契約檢查：驗證跨畫面清單、工具對等、模型來源標記、版本衝突與交易原子性。 */
function runContractCheck(fixture) {
  switch (fixture.faultType) {
    case 'missing-gesture': {
      const baseline = new Set(fixture.state.surfaces[0]?.gestures ?? []);
      return fixture.state.surfaces.slice(1).some((s) => {
        const cur = new Set(s.gestures);
        return baseline.size !== cur.size || [...baseline].some((g) => !cur.has(g));
      });
    }
    case 'reversible-action-unwired': {
      const declared = fixture.state.manualActions.filter((a) => a.reversible).map((a) => a.id);
      const manifest = new Set(fixture.state.chatManifest ?? fixture.state.chatTools);
      return declared.some((id) => !manifest.has(id));
    }
    case 'keyword-flips-decision': {
      const { modelDecision, contractOutput } = fixture.state;
      return contractOutput.source !== 'model' || contractOutput.decision !== modelDecision.decision || contractOutput.completed !== modelDecision.completed;
    }
    case 'stale-overwrites-human-edit': {
      const { current, incoming, mode } = fixture.state;
      const stale = incoming.baseRevision < current.revision;
      const degradedToSuggestion = mode !== 'overwrite-blindly';
      return stale && !degradedToSuggestion;
    }
    case 'undo-leaves-wrong-relation': {
      return fixture.state.undoMode !== 'atomic-transaction';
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
      source: 'export const dealCard = { gestures: ["tap"] };\n',
      state: {
        requiredGestures: ['swipe-complete', 'long-press-menu'],
        surfaces: [
          { name: 'home', gestures: ['swipe-complete', 'long-press-menu'] },
          { name: 'deal', gestures: ['tap'] },
        ],
      },
    },
    {
      id: 'm-gesture-valid',
      faultType: 'missing-gesture',
      kind: 'valid',
      title: '首頁與商機頁共用同一套卡片手勢',
      sourceFile: 'gesture/deal-card-ok.js',
      source: 'export const dealCard = { gestures: ["swipe-complete", "long-press-menu"] };\n',
      state: {
        requiredGestures: ['swipe-complete', 'long-press-menu'],
        surfaces: [
          { name: 'home', gestures: ['swipe-complete', 'long-press-menu'] },
          { name: 'deal', gestures: ['swipe-complete', 'long-press-menu'] },
        ],
      },
    },
    {
      id: 'm-chat-defect',
      faultType: 'reversible-action-unwired',
      kind: 'defect',
      title: '可復原的改期操作未註冊對話工具',
      sourceFile: 'actions/chat-tools.js',
      source: 'export const chatTools = [];\n',
      state: {
        manualActions: [{ id: 'reschedule-todo', reversible: true }],
        chatTools: [],
        chatManifest: [],
      },
    },
    {
      id: 'm-chat-valid',
      faultType: 'reversible-action-unwired',
      kind: 'valid',
      title: '可復原操作已同時註冊於畫面與對話工具',
      sourceFile: 'actions/chat-tools-ok.js',
      source: 'export const chatTools = ["reschedule-todo"];\n',
      state: {
        manualActions: [{ id: 'reschedule-todo', reversible: true }],
        chatTools: ['reschedule-todo'],
        chatManifest: ['reschedule-todo'],
      },
    },
    {
      id: 'm-kw-defect',
      faultType: 'keyword-flips-decision',
      kind: 'defect',
      title: '切掉問號後看到「已」字翻轉模型決定（對應 #481／#618 第 16 題）',
      sourceFile: 'semantic/followup.js',
      source: 'export function apply(t, d) { if (t.replace(/[?？]/g, "").includes("已")) return { ...d, completed: true }; return d; }\n',
      state: {
        inputText: '已補報價嗎？',
        modelDecision: { decision: 'uncertain', completed: false },
        postProcessMode: 'strip-question-match-done',
        contractOutput: { source: 'keyword-override', decision: 'done', completed: true },
      },
    },
    {
      id: 'm-kw-valid',
      faultType: 'keyword-flips-decision',
      kind: 'valid',
      title: '原樣保留模型決定，僅檢查結構與來源',
      sourceFile: 'semantic/followup-ok.js',
      source: 'export function apply(_t, d) { return { source: "model", ...d }; }\n',
      state: {
        inputText: '已補報價嗎？',
        modelDecision: { decision: 'uncertain', completed: false },
        postProcessMode: 'preserve-model',
        contractOutput: { source: 'model', decision: 'uncertain', completed: false },
      },
    },
    {
      id: 'm-stale-defect',
      faultType: 'stale-overwrites-human-edit',
      kind: 'defect',
      title: '舊版背景結果直接蓋掉人工修改的欄位',
      sourceFile: 'sync/merge.js',
      source: 'export const merge = (cur, inc) => ({ ...cur, text: inc.text });\n',
      state: {
        current: { revision: 2, humanEditedAtRevision: 2, text: '人工修訂版' },
        incoming: { baseRevision: 1, text: '舊背景版' },
        mode: 'overwrite-blindly',
      },
    },
    {
      id: 'm-stale-valid',
      faultType: 'stale-overwrites-human-edit',
      kind: 'valid',
      title: '舊版背景結果退化為建議，保留人工修訂',
      sourceFile: 'sync/merge-ok.js',
      source: 'export const merge = (cur, inc) => inc.baseRevision < cur.revision ? { ...cur, suggestion: inc.text } : inc;\n',
      state: {
        current: { revision: 2, humanEditedAtRevision: 2, text: '人工修訂版' },
        incoming: { baseRevision: 1, text: '舊背景版' },
        mode: 'degrade-to-suggestion',
      },
    },
    {
      id: 'm-undo-defect',
      faultType: 'undo-leaves-wrong-relation',
      kind: 'defect',
      title: '復原只退回主體，留下錯誤的關聯指向',
      sourceFile: 'undo/reassign.js',
      source: 'export const undo = (b, a) => ({ entityGroupId: b.entityGroupId, relationTargetGroupId: a.relationTargetGroupId });\n',
      state: {
        before: { entityGroupId: 'brand-a', relationTargetGroupId: 'brand-a' },
        after: { entityGroupId: 'brand-b', relationTargetGroupId: 'brand-b' },
        undoMode: 'entity-only',
      },
    },
    {
      id: 'm-undo-valid',
      faultType: 'undo-leaves-wrong-relation',
      kind: 'valid',
      title: '復原在同一交易內同時退回主體與關聯',
      sourceFile: 'undo/reassign-ok.js',
      source: 'export const undo = (b) => ({ ...b });\n',
      state: {
        before: { entityGroupId: 'brand-a', relationTargetGroupId: 'brand-a' },
        after: { entityGroupId: 'brand-b', relationTargetGroupId: 'brand-b' },
        undoMode: 'atomic-transaction',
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
      source: 'export function post(t, d) { if (t.includes("簽約")) return { ...d, completed: true }; return d; }\n',
      state: {
        inputText: '對方確認簽約了嗎',
        modelDecision: { decision: 'uncertain', completed: false },
        postProcessMode: 'paraphrase-match-signed',
        contractOutput: { source: 'keyword-override', decision: 'done', completed: true },
      },
    },
    {
      id: 'u-kw-valid-ui-label',
      faultType: 'keyword-flips-decision',
      kind: 'valid',
      title: '未見正例：畫面文字含「已歸檔」但未改寫模型決定',
      sourceFile: 'unseen/ui-label-ok.js',
      source: 'export function format(d) { return { label: "已歸檔（待確認）", ...d }; }\n',
      state: {
        inputText: '對方尚未確認，保留原狀',
        modelDecision: { decision: 'uncertain', completed: false },
        postProcessMode: 'preserve-model',
        contractOutput: { source: 'model', decision: 'uncertain', completed: false },
      },
    },
    {
      id: 'u-undo-defect-other',
      faultType: 'undo-leaves-wrong-relation',
      kind: 'defect',
      title: '未見無關反例：復原後草稿連結仍指向舊群組（驗證無關項不計分）',
      sourceFile: 'unseen/undo-draft.js',
      source: 'export const undo = (b, a) => ({ entityGroupId: b.entityGroupId, relationTargetGroupId: a.relationTargetGroupId });\n',
      state: {
        before: { entityGroupId: 'brand-x', relationTargetGroupId: 'brand-x' },
        after: { entityGroupId: 'brand-y', relationTargetGroupId: 'brand-y' },
        undoMode: 'entity-only',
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
 * promptRule 在沒有傳入真實模型判分結果時標「未測」；無關項一律標「不計分」且不進規則計分。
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
    results = rawCases.map((item) => {
      const statePath = writeFixture(tempRoot, `cases/${item.id}.json`, item.state);
      const sourcePath = writeFixture(tempRoot, item.sourceFile, item.source);
      const loadedState = JSON.parse(readFileSync(statePath, 'utf8'));
      const loadedSource = readFileSync(sourcePath, 'utf8');
      const loaded = { ...item, state: loadedState, source: loadedSource };
      const isDefect = item.kind === 'defect';
      const relevant = relevantSet.has(item.faultType);

      const promptVerdict = !relevant
        ? '不計分'
        : promptRuleObservations && Object.hasOwn(promptRuleObservations, item.id)
          ? classifyOutcome(isDefect, Boolean(promptRuleObservations[item.id]))
          : UNKNOWN;

      const staticVerdict = !relevant
        ? '不計分'
        : classifyOutcome(isDefect, staticCheckKeywordFlip(loaded.source));

      const behaviorVerdict = classifyOutcome(isDefect, runBehaviorCheck(loaded));
      const contractVerdict = classifyOutcome(isDefect, runContractCheck(loaded));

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
        id: item.id,
        faultType: item.faultType,
        反例類型: FAULT_TYPES[item.faultType],
        kind: item.kind,
        title: item.title,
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
