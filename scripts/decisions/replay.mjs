// node scripts/decisions/replay.mjs 已定原則 11（或 新情境 18）。省略題號列整批，受測者逐題使用獨立上下文。
// node scripts/decisions/replay.mjs compare < runs.json
// {"現行流程":[{"batch":"…","answers":[…]}],"候選流程":[]}，每組一批，額度中斷在該批加 quota:true。
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { bank, choices, questions, steps } from './bank.mjs';
import { groups, score } from './score.mjs';

function packet(group) {
  const items = questions(bank, group);
  const body = {
    格式: { id: '題號', choice: choices, reason: '依當時事實簡述理由', next: steps(items) },
    questions: items,
  };
  const batch = createHash('sha256').update(JSON.stringify(body)).digest('hex');
  return { batch, ...body };
}

function evaluate(runs) {
  const batches = new Map(groups.map(packet).map(p => [p.batch, p.questions]));
  const answers = [];
  for (const { batch, answers: rows } of runs) {
    const items = batches.get(batch);
    if (!items || !Array.isArray(rows) || rows.some(a => !items.some(q => q.id === a.id))) {
      throw new RangeError();
    }
    batches.delete(batch);
    answers.push(...rows);
  }
  return { ...score(answers), 額度中斷: runs.some(r => r.quota === true) };
}

function quality(before, after) {
  if ([before, after].some(r => r.試行目標 === '未測')) return '樣本不足';
  const differences = groups.flatMap(g => Object.keys(before[g])
    .filter(k => k !== '缺測' && k !== '全部')
    .flatMap(k => {
      const a = before[g][k], b = after[g][k];
      return [parseInt(b.答對) - parseInt(a.答對), a.重問 - b.重問,
        a.漏問 - b.漏問, a.越權 - b.越權, a.高風險漏問 - b.高風險漏問];
    }));
  if (differences.some(d => d < 0)) return '有退步';
  return differences.some(d => d > 0) ? '改善' : '持平';
}

async function run(command) {
  if (groups.includes(command)) {
    const p = packet(command);
    if (process.argv[3] !== undefined) {
      p.questions = p.questions.filter(q => q.id === Number(process.argv[3]));
      if (!p.questions.length) throw new RangeError();
      p.格式.next = steps(p.questions);
    }
    return p;
  }
  if (command === 'demo') {
    const { answers, improved } = await import('./fixture.mjs');
    const 現行流程 = score(answers);
    const 候選流程 = score(improved);
    return { 資料: '虛構固定輸出', 現行流程, 候選流程, 品質: quality(現行流程, 候選流程) };
  }
  if (command !== 'compare') throw new RangeError();
  const input = JSON.parse(readFileSync(0, 'utf8'));
  const 現行流程 = evaluate(input.現行流程);
  const 候選流程 = evaluate(input.候選流程);
  return { 現行流程, 候選流程, 品質: quality(現行流程, 候選流程) };
}

try {
  console.log(JSON.stringify(await run(process.argv[2]), null, 2));
} catch {
  console.error('用法：demo | 已定原則 | 新情境 | compare（請核對輸入格式、批次及題號）');
  process.exitCode = 1;
}
