// 第一階段合成／去識別固定歷史案例（票 #620），不包含私人對話、客戶資料、內部設定與憑據。
import { STAGE_ORDER } from './stages.mjs';

export function historicalScenario() {
  return {
    scopeSnapshot: {
      version: 'history-v2.14',
      snapshotAt: '2027-01-02T00:00:00Z',
      stages: STAGE_ORDER,
      items: [
        { id: 498, title: '首次開啟導覽（去識別案例）', stageId: 'stage-5-agent-collab', capabilityIds: ['cap-onboarding'] },
        { id: 527, title: '對話讀檔多 PR（去識別案例）', stageId: 'stage-5-agent-collab', capabilityIds: ['cap-chat-files'] },
        { id: 574, title: '換機後待辦可見（等試用）', stageId: 'stage-6-persona-memory', capabilityIds: ['cap-reinstall-todos'] },
        { id: 576, title: '多商機歸屬（等試用）', stageId: 'stage-6-persona-memory', capabilityIds: ['cap-multi-deal'] },
        { id: 583, title: '方案 B 追蹤總票（待排）', stageId: 'stage-1-factory', isTrackingOnly: true },
      ],
      scopeChanges: { added: [], cancelled: [] },
    },
    liveState: {
      asOf: '2027-01-02T09:00:00Z',
      date: '2027-01-02',
      latestVersion: 'v2.14.0',
      requiredApprover: 'owner',
      passedJourneys: [],
      tickets: [
        {
          id: 498,
          issueState: 'OPEN',
          acceptance: 'unverified',
          prs: [{ number: 615, state: 'MERGED', ciStatus: 'passed', headCommit: 'a036717a' }],
          executor: null,
        },
        {
          id: 527,
          issueState: 'OPEN',
          acceptance: 'unverified',
          prs: [
            { number: 609, state: 'MERGED', ciStatus: 'passed', headCommit: '6f735ea8' },
            { number: 612, state: 'MERGED', ciStatus: 'passed', headCommit: '00efe3e0' },
            { number: 614, state: 'MERGED', ciStatus: 'passed', headCommit: '3c58200d' },
          ],
          executor: null,
        },
        {
          id: 574,
          issueState: 'OPEN',
          explicitHold: true,
          holdReason: '等換機試用結果',
          acceptance: 'unverified',
          prs: [],
          executor: null,
        },
        {
          id: 576,
          issueState: 'OPEN',
          explicitHold: true,
          holdReason: '等多商機歸屬試用結果',
          acceptance: 'unverified',
          prs: [],
          executor: null,
        },
        {
          id: 583,
          issueState: 'OPEN',
          explicitHold: true,
          holdReason: '僅開票待排，未授權開工',
          acceptance: 'unverified',
          prs: [],
          executor: null,
        },
      ],
      grants: [],
    },
  };
}

export function nineStageOrderScenario() {
  const items = [
    { id: 620, title: '唯讀選票工具', stageId: 'stage-1-factory', capabilityIds: ['cap-selector'] },
    { id: 640, title: '真實盤點（第二階段）', stageId: 'stage-2-inventory', capabilityIds: ['cap-inventory'] },
    { id: 641, title: '整併工作身分', stageId: 'stage-3-refactor', capabilityIds: ['cap-work-id'] },
    { id: 642, title: '共用業務操作', stageId: 'stage-3-refactor', capabilityIds: ['cap-shared-ops'] },
    { id: 643, title: '共用原生卡片與狀態', stageId: 'stage-3-refactor', capabilityIds: ['cap-shared-card'] },
    { id: 644, title: '跨端基準案例', stageId: 'stage-3-refactor', capabilityIds: ['cap-cross-end'] },
    { id: 623, title: '執行紀錄', stageId: 'stage-3-refactor', capabilityIds: ['cap-exec-log'] },
    { id: 624, title: '工具與授權', stageId: 'stage-3-refactor', capabilityIds: ['cap-tool-auth'] },
    { id: 625, title: '先追與待辦', stageId: 'stage-3-refactor', capabilityIds: ['cap-priority-todo'] },
    { id: 633, title: '跨入口一致性', stageId: 'stage-3-refactor', capabilityIds: ['cap-consistency'] },
    { id: 588, title: '人機對等復原', stageId: 'stage-3-refactor', capabilityIds: ['cap-undo'] },
    {
      id: 645,
      title: '接入第一個必要工具',
      stageId: 'stage-4-port-tools',
      capabilityIds: ['cap-first-tool'],
      requiredJourneys: ['journey-todo-undo', 'journey-rebind-consistent', 'journey-reschedule-sync'],
    },
    { id: 378, title: 'Agent 協作餘項', stageId: 'stage-5-agent-collab', capabilityIds: ['cap-agent-collab'] },
    { id: 626, title: '人格與偏好', stageId: 'stage-6-persona-memory', capabilityIds: ['cap-persona'] },
    { id: 531, title: '業務經驗與技能', stageId: 'stage-7-sales-skills', capabilityIds: ['cap-sales-skill'] },
    { id: 630, title: '連接器與自主工作', stageId: 'stage-8-connectors', capabilityIds: ['cap-connector'] },
    { id: 502, title: '業務九大階段與雙平台', stageId: 'stage-9-sales-platforms', capabilityIds: ['cap-sales-9'] },
  ];

  return {
    scopeSnapshot: {
      version: 'plan-622-2027-01-02',
      snapshotAt: '2027-01-02T06:08:53Z',
      stages: STAGE_ORDER,
      items,
      scopeChanges: { added: [], cancelled: [] },
    },
    liveState: {
      asOf: '2027-01-02T09:00:00Z',
      date: '2027-01-02',
      latestVersion: 'v2.14.0',
      requiredApprover: 'owner',
      passedJourneys: [],
      tickets: items.map((item) => ({
        id: item.id,
        issueState: 'OPEN',
        acceptance: 'unverified',
        prs: [],
        executor: null,
        authorization: {
          scope: 'dev-dispatch',
          target: `ticket-${item.id}`,
          action: 'implement',
          decisionId: `d${item.id}`,
          decisionVersion: 1,
          hardLimits: [],
        },
      })),
      // 新順序與實際授權分開：這批票目前皆未授權。
      grants: [],
    },
  };
}

export function crm639Scenario() {
  return {
    scopeSnapshot: {
      version: 'crm-639-demo-v1',
      snapshotAt: '2027-01-02T07:00:00Z',
      stages: STAGE_ORDER,
      items: [
        {
          id: 901,
          title: '非 CRM 工具候選（不適用 #639）',
          stageId: 'stage-1-factory',
          capabilityIds: ['cap-non-crm'],
          isCrmCandidate: false,
          crmEvaluationRef: 639,
        },
        {
          id: 902,
          title: 'CRM 候選（缺最新版證據）',
          stageId: 'stage-2-inventory',
          capabilityIds: ['cap-crm-sync'],
          isCrmCandidate: true,
          hasConcreteCrmGap: true,
          evidenceVersion: 'v2.12.0',
          reuseEvidence: {
            capability: 'crm-board',
            plannedAction: 'port_with_tests',
            selectedCandidateId: 'oss-crm-demo',
            includeTests: true,
            checkedV2: true,
            checkedIssues: true,
            checkedCandidates: true,
            evidence: { version: 'v2.12.0' },
          },
        },
      ],
      scopeChanges: { added: [], cancelled: [] },
    },
    liveState: {
      asOf: '2027-01-02T09:00:00Z',
      date: '2027-01-02',
      latestVersion: 'v2.14.0',
      requiredApprover: 'owner',
      passedJourneys: [],
      tickets: [901, 902].map((id) => ({
        id,
        issueState: 'OPEN',
        acceptance: 'unverified',
        prs: [],
        executor: null,
        authorization: {
          scope: 'dev-dispatch',
          target: `ticket-${id}`,
          action: 'implement',
          decisionId: `d${id}`,
          decisionVersion: 1,
          hardLimits: [],
        },
      })),
      grants: [901, 902].map((id) => ({
        id: `g${id}`,
        status: '有效',
        approvedBy: 'owner',
        scope: 'dev-dispatch',
        target: `ticket-${id}`,
        action: 'implement',
        from: '2027-01-01',
        until: '2027-02-01',
        decisionId: `d${id}`,
        decisionVersion: 1,
        hardLimits: [],
      })),
    },
    preflightState: {
      latestVersion: 'v2.14.0',
      issues: [],
      v2Capabilities: [],
      reuseCandidates: [
        {
          id: 'oss-crm-demo',
          source: 'oss',
          capability: 'crm-board',
          recommendedAction: 'port_with_tests',
          verified: false,
          tenantModel: 'multi_tenant',
          version: 'v2.12.0',
        },
      ],
    },
  };
}
