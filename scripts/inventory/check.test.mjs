// #640 重構前只讀資產盤點：結構、證據完整性、#598/#620 串接、機密防護與零業務改動測試。
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  BASELINE,
  CAPABILITY_PREFIX_COVERAGE,
  DOMAIN_PATHS,
  JOURNEY_PLANS,
  ANTI_EXAMPLES,
  PORTABLE_CANDIDATES,
  SOURCES,
  buildPreflightState,
} from './assets.mjs';
import {
  REQUIRED_DOMAINS,
  REQUIRED_JOURNEYS,
  checkInventory,
  checkZeroBusinessDiff,
  formatSummary,
  scanSensitiveContent,
} from './check.mjs';
import { checkPreflight } from '../preflight/check.mjs';
import { STAGE_ORDER } from '../selector/stages.mjs';

const ROOT = resolve(import.meta.dirname, '..', '..');

const clone = (value) => structuredClone(value);

function currentSnapshot() {
  return {
    baseline: BASELINE,
    sources: SOURCES,
    domainPaths: DOMAIN_PATHS,
    journeyPlans: JOURNEY_PLANS,
    portableCandidates: PORTABLE_CANDIDATES,
    antiExamples: ANTI_EXAMPLES,
    capabilityPrefixCoverage: CAPABILITY_PREFIX_COVERAGE,
  };
}

describe('#640 read-only inventory snapshot', () => {
  it('passes full validation against live repo files, #282 capability table, #283 budgets, and #620 stages', () => {
    const result = checkInventory(currentSnapshot(), { root: ROOT });
    assert.equal(result.ok, true, result.errors.join('\n'));
    assert.deepEqual(result.errors, []);
  });

  it('covers all 8 required domains with entry, read/write, receipt, undo, status, disposition, and reuse ladder', () => {
    const domainIds = DOMAIN_PATHS.map((d) => d.id).sort();
    assert.deepEqual(domainIds, [...REQUIRED_DOMAINS].sort());
    for (const domain of DOMAIN_PATHS) {
      assert.ok(domain.entryPoints.length > 0, `${domain.id} missing entryPoints`);
      assert.ok(domain.readWritePath.length > 0, `${domain.id} missing readWritePath`);
      assert.ok(domain.receiptPath.length > 0, `${domain.id} missing receiptPath`);
      assert.ok(domain.undoPath.length > 0, `${domain.id} missing undoPath`);
      assert.ok(domain.evidence.length > 0, `${domain.id} missing evidence`);
      assert.ok(domain.reuseComparison.length >= 5, `${domain.id} must compare all 5 reuse rungs`);
    }
  });

  it('separates Pi core from Pi full app and Twenty MIT shared utils from AGPLv3/Enterprise core', () => {
    const ids = new Set(SOURCES.map((s) => s.id));
    for (const required of [
      'v2',
      'v0',
      'pi_core',
      'pi_full_app',
      'hermes',
      'comp_ai_crm',
      'gbrain',
      'twenty_shared',
      'twenty_core',
    ]) {
      assert.ok(ids.has(required), `missing source: ${required}`);
    }
    const piCore = SOURCES.find((s) => s.id === 'pi_core');
    const piFull = SOURCES.find((s) => s.id === 'pi_full_app');
    assert.equal(piCore.disposition, 'retain');
    assert.equal(piFull.disposition, 'retire');
    const twentyShared = SOURCES.find((s) => s.id === 'twenty_shared');
    const twentyCore = SOURCES.find((s) => s.id === 'twenty_core');
    assert.equal(twentyShared.license, 'MIT');
    assert.match(twentyCore.license, /AGPL/);
  });

  it('covers every action prefix in contract/ai-capabilities.json without inventing nonexistent actions', () => {
    const cap = JSON.parse(readFileSync(resolve(ROOT, 'contract/ai-capabilities.json'), 'utf8'));
    const validActions = new Set(cap.actions.map((a) => a.action));
    const prefixes = new Set(cap.actions.map((a) => a.action.split('.')[0]));
    for (const prefix of prefixes) {
      assert.ok(
        Object.hasOwn(CAPABILITY_PREFIX_COVERAGE, prefix),
        `unmapped #282 action prefix: ${prefix}`,
      );
    }
    for (const domain of DOMAIN_PATHS) {
      for (const action of domain.capabilityActions) {
        assert.ok(validActions.has(action), `${domain.id} references unknown #282 action: ${action}`);
      }
    }
  });

  it('covers #625, #588, #521 with Stage 3 refactor order, valid #620 stage IDs, and doNotTouch lists', () => {
    const ids = JOURNEY_PLANS.map((j) => j.ticketId).sort((a, b) => a - b);
    assert.deepEqual(ids, [...REQUIRED_JOURNEYS].sort((a, b) => a - b));
    const validStages = new Set(STAGE_ORDER.map((s) => s.id));
    for (const plan of JOURNEY_PLANS) {
      assert.ok(plan.refactorOrder.length > 0, `#${plan.ticketId} missing refactorOrder`);
      assert.ok(plan.doNotTouch.length > 0, `#${plan.ticketId} missing doNotTouch`);
      assert.ok(plan.frontendStateAudit.length > 0, `#${plan.ticketId} missing frontendStateAudit`);
      assert.ok(plan.backendResponsibilityAudit.length > 0, `#${plan.ticketId} missing backendResponsibilityAudit`);
      assert.ok(plan.codeBudgetAudit.length > 0, `#${plan.ticketId} missing codeBudgetAudit`);
      for (const step of plan.refactorOrder) {
        assert.ok(validStages.has(step.stageId), `#${plan.ticketId} invalid stageId: ${step.stageId}`);
      }
    }
  });

  it('feeds real inventory directly into #598 checkPreflight (portable allowed, single-tenant Comp AI CRM blocked)', () => {
    const preflightState = buildPreflightState();

    // Portable candidate: Pi core is already in V2 (use_v2 allowed, build_custom blocked).
    const piReuse = checkPreflight(
      {
        id: 'inv-pi-core-use',
        kind: 'feature',
        area: 'agent',
        topic: 'agent-loop',
        reuse: {
          capability: 'agent-loop',
          plannedAction: 'use_v2',
          selectedCandidateId: 'cap-v2-pi-core',
          checkedV2: true,
          checkedIssues: true,
          checkedCandidates: true,
        },
      },
      preflightState,
    );
    assert.equal(piReuse.allowed, true);
    assert.equal(piReuse.reuseAction, 'use_v2');

    // Portable candidate: Twenty compute-diff-between-objects allows port_with_tests with tests.
    const twentyPort = checkPreflight(
      {
        id: 'inv-twenty-diff-port',
        kind: 'feature',
        area: 'sync',
        topic: 'list-diff',
        reuse: {
          capability: 'object-list-diff',
          plannedAction: 'port_with_tests',
          selectedCandidateId: 'twenty-compute-diff-between-objects',
          includeTests: true,
          checkedV2: true,
          checkedIssues: true,
          checkedCandidates: true,
          evidence: { version: '63e2e948' },
        },
      },
      preflightState,
    );
    assert.equal(twentyPort.allowed, true, twentyPort.reasons.join('; '));

    // Anti-example: Comp AI CRM is single-tenant and MUST be blocked from direct_reuse / port_with_tests.
    const crmDirect = checkPreflight(
      {
        id: 'inv-comp-ai-crm-blocked',
        kind: 'feature',
        area: 'crm',
        topic: 'deal-contact-sync',
        reuse: {
          capability: 'crm-core',
          plannedAction: 'direct_reuse',
          selectedCandidateId: 'comp-ai-crm-core',
          checkedV2: true,
          checkedIssues: true,
          checkedCandidates: true,
          evidence: { version: 'c9473b82' },
        },
      },
      preflightState,
    );
    assert.equal(crmDirect.allowed, false);
    assert.ok(crmDirect.violations.includes('SINGLE_TENANT_CONFLICT'));

    // Anti-example: Comp AI CRM may only be used as borrow_design with explicit rejection reason.
    const crmBorrow = checkPreflight(
      {
        id: 'inv-comp-ai-crm-borrow',
        kind: 'feature',
        area: 'automation',
        topic: 'two-lane-dispatch',
        reuse: {
          capability: 'crm-core',
          plannedAction: 'borrow_design',
          checkedV2: true,
          checkedIssues: true,
          checkedCandidates: true,
          rejectionReasons: {
            'comp-ai-crm-core': '單租戶 WORKSPACE_ID="workspace" 且依賴 Postgres pg_advisory_xact_lock 與 eve，只借雙通道調度設計',
          },
        },
      },
      preflightState,
    );
    assert.equal(crmBorrow.allowed, true, crmBorrow.reasons.join('; '));
  });

  it('produces a concise summary containing all 8 domains, 3 journeys, portable candidate, and anti-example', () => {
    const summary = formatSummary(currentSnapshot());
    for (const token of ['#640', '5014bb56', '#625', '#588', '#521', 'todo', 'brand', 'deal', 'contact', 'meeting', 'draft', 'knowledge', 'automation', 'twenty', 'comp_ai_crm']) {
      assert.ok(summary.includes(token), `summary missing token: ${token}`);
    }
  });
});

describe('#640 validator negative checks (mutation must turn red)', () => {
  it('rejects a verified source missing license, version, or sourceUrl', () => {
    const snap = clone(currentSnapshot());
    snap.sources.find((s) => s.id === 'pi_core').license = '';
    const result = checkInventory(snap, { root: ROOT });
    assert.equal(result.ok, false);
    assert.ok(result.errors.some((e) => e.includes('pi_core') && e.includes('license')));
  });

  it('rejects an unverified source that claims direct_reuse or port_with_tests', () => {
    const snap = clone(currentSnapshot());
    const target = snap.sources.find((s) => s.id === 'hermes');
    target.verified = false;
    target.recommendedAction = 'port_with_tests';
    const result = checkInventory(snap, { root: ROOT });
    assert.equal(result.ok, false);
    assert.ok(result.errors.some((e) => e.includes('hermes') && e.includes('未驗證')));
  });

  it('rejects missing domain from the required 8 domains', () => {
    const snap = clone(currentSnapshot());
    snap.domainPaths = snap.domainPaths.filter((d) => d.id !== 'knowledge');
    const result = checkInventory(snap, { root: ROOT });
    assert.equal(result.ok, false);
    assert.ok(result.errors.some((e) => e.includes('knowledge')));
  });

  it('rejects missing journey from #625, #588, #521', () => {
    const snap = clone(currentSnapshot());
    snap.journeyPlans = snap.journeyPlans.filter((j) => j.ticketId !== 521);
    const result = checkInventory(snap, { root: ROOT });
    assert.equal(result.ok, false);
    assert.ok(result.errors.some((e) => e.includes('521')));
  });

  it('rejects nonexistent local evidence file path', () => {
    const snap = clone(currentSnapshot());
    snap.domainPaths[0].evidence.push({ file: 'cloud/src/does-not-exist-640.ts', line: 1, note: 'fake' });
    const result = checkInventory(snap, { root: ROOT });
    assert.equal(result.ok, false);
    assert.ok(result.errors.some((e) => e.includes('does-not-exist-640.ts')));
  });

  it('rejects empty portableCandidates or empty antiExamples', () => {
    const snapA = clone(currentSnapshot());
    snapA.portableCandidates = [];
    assert.equal(checkInventory(snapA, { root: ROOT }).ok, false);

    const snapB = clone(currentSnapshot());
    snapB.antiExamples = [];
    assert.equal(checkInventory(snapB, { root: ROOT }).ok, false);
  });

  it('flags sensitive patterns (API keys, emails, Taiwan phone numbers, private key headers)', () => {
    assert.ok(scanSensitiveContent('const k = "sk-1234567890abcdefghij";').length > 0);
    assert.ok(scanSensitiveContent('contact alice.wang@example.com').length > 0);
    assert.ok(scanSensitiveContent('call 0912-345-678 now').length > 0);
    assert.ok(scanSensitiveContent('-----BEGIN PRIVATE KEY-----').length > 0);
    assert.deepEqual(scanSensitiveContent('5014bb56 MIT cloud/src/workspace-do.ts:3118'), []);
  });

  it('rejects diffs that touch cloud/src, android/app/src/main, or contract/', () => {
    assert.equal(checkZeroBusinessDiff(['scripts/inventory/assets.mjs', '.github/workflows/check-docs.yml']).ok, true);
    const bad = checkZeroBusinessDiff(['scripts/inventory/assets.mjs', 'cloud/src/workspace-do.ts']);
    assert.equal(bad.ok, false);
    assert.deepEqual(bad.violations, ['cloud/src/workspace-do.ts']);
    assert.equal(checkZeroBusinessDiff(['android/app/src/main/kotlin/Main.kt']).ok, false);
    assert.equal(checkZeroBusinessDiff(['contract/ai-capabilities.json']).ok, false);
  });

  // Reviewer Round 1 red tests (#657):
  it('allows reusing implemented #282 actions like todo.changeDue and blocks reinventing them', () => {
    const check = (plannedAction) =>
      checkPreflight(
        {
          id: `due-${plannedAction}`,
          kind: 'feature',
          area: 'todo',
          topic: 'due',
          reuse: {
            capability: 'todo.changeDue',
            plannedAction,
            checkedV2: true,
            checkedIssues: true,
            checkedCandidates: true,
          },
        },
        buildPreflightState(),
      ).allowed;
    assert.deepEqual([check('use_v2'), check('build_custom')], [true, false]);

    // Planned (not yet implemented) #282 action must NOT appear in v2Capabilities as use_v2.
    const plannedCheck = checkPreflight(
      {
        id: 'stage-use-v2',
        kind: 'feature',
        area: 'deal',
        topic: 'stage',
        reuse: {
          capability: 'deal.changeStage',
          plannedAction: 'use_v2',
          checkedV2: true,
          checkedIssues: true,
          checkedCandidates: true,
        },
      },
      buildPreflightState(),
    );
    assert.equal(plannedCheck.allowed, false);
  });

  it('requires every verified source to list test evidence', () => {
    assert.deepEqual(
      SOURCES.filter((s) => s.verified === true && (!Array.isArray(s.tests) || s.tests.length === 0)).map((s) => s.id),
      [],
    );
  });

  it('fails CLI when --check-diff detects business code edits alongside inventory files', () => {
    const tempDir = mkdtempSync(join(tmpdir(), 'inv-diff-640-'));
    try {
      execFileSync('git', ['init', '-b', 'main'], { cwd: tempDir });
      execFileSync('git', ['config', 'user.email', 'test@example.invalid'], { cwd: tempDir });
      execFileSync('git', ['config', 'user.name', 'Test'], { cwd: tempDir });
      mkdirSync(join(tempDir, 'cloud/src'), { recursive: true });
      mkdirSync(join(tempDir, 'scripts/inventory'), { recursive: true });
      writeFileSync(join(tempDir, 'cloud/src/app.ts'), 'export const a = 1;\n');
      writeFileSync(join(tempDir, 'scripts/inventory/assets.mjs'), '// base\n');
      execFileSync('git', ['add', '.'], { cwd: tempDir });
      execFileSync('git', ['commit', '-m', 'base'], { cwd: tempDir });
      const baseSha = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: tempDir, encoding: 'utf8' }).trim();

      writeFileSync(join(tempDir, 'cloud/src/app.ts'), 'export const a = 2;\n');
      writeFileSync(join(tempDir, 'scripts/inventory/assets.mjs'), '// updated\n');
      execFileSync('git', ['add', '.'], { cwd: tempDir });
      execFileSync('git', ['commit', '-m', 'mixed'], { cwd: tempDir });
      const headSha = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: tempDir, encoding: 'utf8' }).trim();

      const run = spawnSync(
        process.execPath,
        [resolve(ROOT, 'scripts/inventory/check.mjs'), '--check-diff', `${baseSha}...${headSha}`],
        { cwd: tempDir, encoding: 'utf8' },
      );
      assert.equal(run.status, 1);
      assert.match(run.stderr, /cloud\/src\/app\.ts/);
    } finally {
      rmSync(tempDir, { recursive: true, force: true });
    }
  });

  for (const [name, mutate] of [
    ['rejects missing source verified boolean', (s) => delete s.sources.find((x) => x.id === 'twenty_shared').verified],
    ['rejects missing journey evidence', (s) => delete s.journeyPlans[0].evidence],
    ['rejects evidence line beyond EOF', (s) => { s.domainPaths[0].evidence[0].line = 999999; }],
    ['rejects wrong codeBudget283 headroom math', (s) => { s.baseline.codeBudget283.topPinched[0].headroom = 900; }],
    [
      'rejects portableCandidate whose backing source is unverified',
      (s) =>
        Object.assign(s.sources.find((x) => x.id === 'twenty_shared'), {
          verified: false,
          unverifiedReason: '未跑測試',
          recommendedAction: 'borrow_design',
        }),
    ],
    ['rejects ghp_ token pattern in snapshot content', (s) => { s.baseline.note = 'ghp_' + 'x'.repeat(36); }],
  ]) {
    it(name, () => {
      const snap = clone(currentSnapshot());
      mutate(snap);
      assert.equal(checkInventory(snap, { root: ROOT }).ok, false);
    });
  }
});
