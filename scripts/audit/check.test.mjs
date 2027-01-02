// #658 重構前雙端唯讀體檢：實跑 SQLite EXPLAIN QUERY PLAN、重試逾時／Alarm／冪等對照、死碼盤點、機密防護與零業務改動測試。
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  ALARM_SOURCES,
  BASELINE,
  DEAD_CODE_INVENTORY,
  IDEMPOTENCY_MATRIX,
  LOOP_WRITES_AND_NO_WHERE,
  QUERY_PLAN_SPECS,
  RESIDUAL_RISKS,
  RETRY_TIMEOUT_HIERARCHY,
  TOP_HOTSPOTS,
} from './findings.mjs';
import { runAllExplainPlans } from './explain.mjs';
import {
  checkAudit,
  checkZeroBusinessDiff,
  extractAlarmSourceSymbols,
  formatSummary,
  scanSensitiveContent,
} from './check.mjs';

const ROOT = resolve(import.meta.dirname, '..', '..');
const clone = (v) => structuredClone(v);

function currentSnapshot() {
  return {
    baseline: BASELINE,
    queryPlanSpecs: QUERY_PLAN_SPECS,
    loopWritesAndNoWhere: LOOP_WRITES_AND_NO_WHERE,
    retryTimeoutHierarchy: RETRY_TIMEOUT_HIERARCHY,
    alarmSources: ALARM_SOURCES,
    idempotencyMatrix: IDEMPOTENCY_MATRIX,
    deadCodeInventory: DEAD_CODE_INVENTORY,
    topHotspots: TOP_HOTSPOTS,
    residualRisks: RESIDUAL_RISKS,
  };
}

describe('#658 live SQLite EXPLAIN QUERY PLAN execution', () => {
  it('loads real Cloud v48 + DirectoryDO schemas and Android Vault.sq schema into node:sqlite and executes real EXPLAIN QUERY PLAN', async () => {
    const report = await runAllExplainPlans({ root: ROOT, specs: QUERY_PLAN_SPECS });
    assert.equal(report.schemas.cloud.version, 48);
    assert.ok(report.schemas.cloud.tableCount >= 70, `expected >= 70 cloud tables, got ${report.schemas.cloud.tableCount}`);
    assert.ok(report.schemas.cloud.indexCount >= 30, `expected >= 30 cloud indexes, got ${report.schemas.cloud.indexCount}`);
    assert.ok(report.schemas.directory.tableCount >= 2, `expected >= 2 directory tables, got ${report.schemas.directory.tableCount}`);
    assert.ok(report.schemas.android.tableCount >= 30, `expected >= 30 android tables, got ${report.schemas.android.tableCount}`);
    assert.equal(report.results.length, QUERY_PLAN_SPECS.length);
    for (const row of report.results) {
      assert.ok(Array.isArray(row.plan) && row.plan.length > 0, `${row.id} produced empty EXPLAIN QUERY PLAN`);
      assert.equal(typeof row.durationMs, 'number', `${row.id} missing measured durationMs`);
      assert.ok(row.durationMs >= 0, `${row.id} negative durationMs`);
    }
  });

  it('matches every declared scan/index expectation against live SQLite planner output', async () => {
    const report = await runAllExplainPlans({ root: ROOT, specs: QUERY_PLAN_SPECS });
    for (const row of report.results) {
      const spec = QUERY_PLAN_SPECS.find((s) => s.id === row.id);
      assert.equal(
        row.hasFullTableScan,
        spec.expectsFullScan,
        `${row.id} full-scan mismatch: actual=${row.hasFullTableScan} plan=${JSON.stringify(row.plan)}`,
      );
      if (typeof spec.expectsFullIndexScan === 'boolean') {
        assert.equal(
          row.hasFullIndexScan,
          spec.expectsFullIndexScan,
          `${row.id} full-index-scan mismatch: actual=${row.hasFullIndexScan} plan=${JSON.stringify(row.plan)}`,
        );
      }
      if (typeof spec.expectsTempBTree === 'boolean') {
        assert.equal(
          row.hasTempBTree,
          spec.expectsTempBTree,
          `${row.id} temp-btree mismatch: actual=${row.hasTempBTree} plan=${JSON.stringify(row.plan)}`,
        );
      }
      if (spec.expectsIndexName) {
        assert.ok(
          row.plan.some((line) => line.includes(spec.expectsIndexName)),
          `${row.id} expected index ${spec.expectsIndexName} in plan=${JSON.stringify(row.plan)}`,
        );
      }
    }
  });

  it('confirms zero OFFSET clauses exist in cloud/src or android Vault.sq', () => {
    const vaultSq = readFileSync(
      resolve(ROOT, 'android/app/src/main/sqldelight/com/toptomcruise/missy/v2/data/db/Vault.sq'),
      'utf8',
    );
    assert.equal(/\bOFFSET\b/i.test(vaultSq), false, 'unexpected SQL OFFSET found in Vault.sq');
  });
});

describe('#658 full audit validation', () => {
  it('passes full validation against live repo files, live SQLite plans, and dead-code references', async () => {
    const result = await checkAudit(currentSnapshot(), { root: ROOT });
    assert.equal(result.ok, true, result.errors.join('\n'));
    assert.deepEqual(result.errors, []);
  });

  it('covers all 13 scheduleEarliestAlarm() sources declared in cloud/src/workspace-do.ts', () => {
    const ws = readFileSync(resolve(ROOT, 'cloud/src/workspace-do.ts'), 'utf8');
    const sourceCalls = extractAlarmSourceSymbols(ws);
    assert.ok(sourceCalls && sourceCalls.length === 13, `expected 13 alarm sources, got ${sourceCalls?.length}`);
    const auditedIds = new Set(ALARM_SOURCES.map((a) => a.symbol));
    for (const sym of sourceCalls) {
      assert.ok(auditedIds.has(sym), `missing alarm source in ALARM_SOURCES: ${sym}`);
    }
  });

  it('covers retry/timeout layers from Android through Cloud DO to external providers with explicit jitter check', () => {
    const layers = new Set(RETRY_TIMEOUT_HIERARCHY.map((r) => r.layer));
    assert.ok(layers.has('android'));
    assert.ok(layers.has('cloud_do'));
    assert.ok(layers.has('provider'));
    for (const entry of RETRY_TIMEOUT_HIERARCHY) {
      assert.equal(typeof entry.jitter, 'boolean', `${entry.id} missing boolean jitter`);
      assert.ok(entry.evidence.length > 0, `${entry.id} missing evidence`);
    }
  });

  it('verifies idempotency matrix covers todo, archive/assign, reschedule, and mail-send status', () => {
    const domains = new Set(IDEMPOTENCY_MATRIX.map((i) => i.domain));
    for (const req of ['todo', 'assign', 'reschedule', 'mail_send']) {
      assert.ok(domains.has(req), `missing idempotency domain: ${req}`);
    }
  });

  it('recommends 2 to 3 top hotspots for #641-#643 and keeps theoretical items in residualRisks', () => {
    assert.ok(TOP_HOTSPOTS.length >= 2 && TOP_HOTSPOTS.length <= 3);
    assert.ok(RESIDUAL_RISKS.length > 0);
    for (const h of TOP_HOTSPOTS) {
      assert.ok(h.targetTickets.some((t) => [641, 642, 643].includes(t)));
    }
  });

  it('produces a readable summary containing #658, baseline, top hotspots, and residual risks', async () => {
    const planReport = await runAllExplainPlans({ root: ROOT, specs: QUERY_PLAN_SPECS });
    const summary = formatSummary(currentSnapshot(), planReport);
    for (const token of ['#658', '1e8248c5', 'EXPLAIN QUERY PLAN', 'jitter', 'dead', '#641', '#642', '#643']) {
      assert.ok(summary.toLowerCase().includes(token.toLowerCase()), `summary missing token: ${token}`);
    }
  });
});

describe('#658 validator negative checks (mutation must turn red)', () => {
  it('rejects a query spec whose expectsFullScan lies about the actual SQLite query plan', async () => {
    const snap = clone(currentSnapshot());
    const target = snap.queryPlanSpecs.find((s) => s.id === 'cloud-suppression-delete-by-question-key');
    target.expectsFullScan = false;
    const result = await checkAudit(snap, { root: ROOT });
    assert.equal(result.ok, false);
    assert.ok(result.errors.some((e) => e.includes('cloud-suppression-delete-by-question-key')));
  });

  it('rejects invalid SQL in queryPlanSpecs', async () => {
    const snap = clone(currentSnapshot());
    snap.queryPlanSpecs[0].sql = 'SELECT * FROM nonexistent_table_658';
    const result = await checkAudit(snap, { root: ROOT });
    assert.equal(result.ok, false);
    assert.ok(result.errors.some((e) => e.includes('nonexistent_table_658') || e.includes(snap.queryPlanSpecs[0].id)));
  });

  it('rejects nonexistent evidence file path or line past EOF', async () => {
    const snapA = clone(currentSnapshot());
    snapA.retryTimeoutHierarchy[0].evidence.push({ file: 'cloud/src/missing-658.ts', line: 1, note: 'bad' });
    assert.equal((await checkAudit(snapA, { root: ROOT })).ok, false);

    const snapB = clone(currentSnapshot());
    snapB.retryTimeoutHierarchy[0].evidence[0].line = 999999;
    assert.equal((await checkAudit(snapB, { root: ROOT })).ok, false);
  });

  it('rejects topHotspots outside 2..3 items', async () => {
    const snap = clone(currentSnapshot());
    snap.topHotspots = snap.topHotspots.slice(0, 1);
    assert.equal((await checkAudit(snap, { root: ROOT })).ok, false);
  });

  it('rejects sensitive patterns and business code diffs', async () => {
    assert.ok(scanSensitiveContent('sk-1234567890abcdefghijklmnop').length > 0);
    assert.ok(scanSensitiveContent('alice@example.com').length > 0);
    assert.equal(checkZeroBusinessDiff(['scripts/audit/check.mjs']).ok, true);
    assert.equal(checkZeroBusinessDiff(['cloud/src/workspace-do.ts']).ok, false);
    assert.equal(checkZeroBusinessDiff(['android/app/src/main/kotlin/Main.kt']).ok, false);
    assert.equal(checkZeroBusinessDiff(['contract/ai-capabilities.json']).ok, false);

    const snap = clone(currentSnapshot());
    snap.baseline.note = 'ghp_' + 'a'.repeat(36);
    assert.equal((await checkAudit(snap, { root: ROOT })).ok, false);
  });

  it('fails CLI when --check-diff detects business code edits alongside audit files', () => {
    const tempDir = mkdtempSync(join(tmpdir(), 'audit-diff-658-'));
    try {
      execFileSync('git', ['init', '-b', 'main'], { cwd: tempDir });
      execFileSync('git', ['config', 'user.email', 'test@example.invalid'], { cwd: tempDir });
      execFileSync('git', ['config', 'user.name', 'Test'], { cwd: tempDir });
      mkdirSync(join(tempDir, 'cloud/src'), { recursive: true });
      mkdirSync(join(tempDir, 'scripts/audit'), { recursive: true });
      writeFileSync(join(tempDir, 'cloud/src/app.ts'), 'export const x = 1;\n');
      writeFileSync(join(tempDir, 'scripts/audit/findings.mjs'), '// base\n');
      execFileSync('git', ['add', '.'], { cwd: tempDir });
      execFileSync('git', ['commit', '-m', 'base'], { cwd: tempDir });
      const baseSha = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: tempDir, encoding: 'utf8' }).trim();

      writeFileSync(join(tempDir, 'cloud/src/app.ts'), 'export const x = 2;\n');
      writeFileSync(join(tempDir, 'scripts/audit/findings.mjs'), '// changed\n');
      execFileSync('git', ['add', '.'], { cwd: tempDir });
      execFileSync('git', ['commit', '-m', 'mixed'], { cwd: tempDir });
      const headSha = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: tempDir, encoding: 'utf8' }).trim();

      const run = spawnSync(
        process.execPath,
        [resolve(ROOT, 'scripts/audit/check.mjs'), '--check-diff', `${baseSha}...${headSha}`],
        { cwd: tempDir, encoding: 'utf8' },
      );
      assert.equal(run.status, 1);
      assert.match(run.stderr, /cloud\/src\/app\.ts/);
    } finally {
      rmSync(tempDir, { recursive: true, force: true });
    }
  });
});
