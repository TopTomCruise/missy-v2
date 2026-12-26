#!/usr/bin/env node
/**
 * 票 #434 幫我盯著真模型評測：全虛構 24 句，一次只送一個請求，開跑前記下
 * x-openkodo-credits-remaining-micros，用掉四分之一就停；遇到 429 立刻停，不重試。
 *
 * 用法（金鑰僅經環境變數傳入）：OPENKODO_API_KEY=... node cloud/scripts/watchEval.mjs
 */
import { readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const FIXTURE_PATH = resolve(HERE, "fixtures", "watch-eval.json");

function expandDate(text, now = new Date()) {
  const today = new Date(`${new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(now)}T00:00:00Z`);
  const after = (days) => new Date(today.getTime() + days * 86_400_000).toISOString().slice(0, 10);
  const isoWeekday = today.getUTCDay() === 0 ? 7 : today.getUTCDay();
  const fri = (5 - isoWeekday + 7) % 7;
  return text
    .replaceAll("{週五}", after(fri === 0 ? 7 : fri))
    .replace(/\{([+-]\d+)\}/g, (_m, d) => after(Number(d)))
    .replaceAll("{下週三}", after(7 - isoWeekday + 3));
}

const KIND_NAME = { 1: "QUIET_DAYS", 2: "AT_TIME", 3: "MAIL_REPLY", 4: "MEETING_CHANGED" };

function checkCase(item, answer, now) {
  const exp = item.expect;
  const problems = [];
  if (exp.action === "none") {
    if (answer.actions.length > 0) problems.push(`不該有動作，但收到 ${answer.actions.map((a) => a.action).join(",")}`);
  } else {
    const found = answer.actions.find((a) => a.action === exp.action);
    if (!found) {
      problems.push(`缺少動作 ${exp.action}（收到 [${answer.actions.map((a) => a.action).join(",")}]）`);
    } else {
      const brandId = "brandId" in found.brand ? found.brand.brandId : "";
      if (exp.brandId && brandId !== exp.brandId) problems.push(`brandId=${brandId}，預期 ${exp.brandId}`);
      if (exp.kind && KIND_NAME[found.kind] !== exp.kind) problems.push(`kind=${KIND_NAME[found.kind]}，預期 ${exp.kind}`);
      if (exp.quietDays !== undefined && found.quietDays !== exp.quietDays) problems.push(`quietDays=${found.quietDays}，預期 ${exp.quietDays}`);
      if (exp.targetDate !== undefined) {
        const want = expandDate(exp.targetDate, now);
        if (found.targetDate !== want) problems.push(`targetDate=${found.targetDate}，預期 ${want}`);
      }
      if (exp.timeOfDay !== undefined && found.timeOfDay !== exp.timeOfDay) problems.push(`timeOfDay=${found.timeOfDay}，預期 ${exp.timeOfDay}`);
      if (exp.fallbackFromMail === true && !found.fallbackFromMail) problems.push("fallbackFromMail 應為 true");
      if (exp.movedToMorning === true && !found.movedToMorning) problems.push("movedToMorning 應為 true");
    }
  }
  if (exp.minCards !== undefined && answer.cards.length < exp.minCards) {
    problems.push(`cards=${answer.cards.length}，預期至少 ${exp.minCards}`);
  }
  if (exp.cannot === true && !/盯不了|做不到|不能|沒辦法|無法|不支援/.test(answer.reply)) {
    problems.push(`未直說盯不了：${answer.reply}`);
  }
  if (exp.ask === true && (answer.reply.match(/[？?]/g) ?? []).length !== 1) {
    problems.push(`應只問 1 個問題：${answer.reply}`);
  }
  if (exp.mentionsAny && !exp.mentionsAny.some((w) => answer.reply.includes(w))) {
    problems.push(`回話未提到 [${exp.mentionsAny.join("/")}]：${answer.reply}`);
  }
  return problems;
}

async function main() {
  const apiKey = process.env.OPENKODO_API_KEY ?? "";
  if (!apiKey) {
    console.error("缺少環境變數 OPENKODO_API_KEY");
    process.exit(2);
  }
  const { createServer } = await import("vite");
  const CLOUD_ROOT = resolve(HERE, "..");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { answerChat } = await server.ssrLoadModule("/src/chatLoop.ts");

    const fixture = JSON.parse(await readFile(FIXTURE_PATH, "utf8"));
    const spec = whitelistedSpecs().find((c) => c.kind === "llm");
    if (!spec) throw new Error("缺少 llm endpoint");

    let startCredits = null;
    let lastCredits = null;
    let stoppedReason = null;

    // 包一層單線 fetch：紀錄剩餘額度標頭，遇 429 立刻停、用掉四分之一立刻停。
    const guardedFetch = async (url, init) => {
      const res = await fetch(url, init);
      const hdr = res.headers.get("x-openkodo-credits-remaining-micros");
      if (hdr !== null) {
        const value = Number(hdr);
        if (Number.isFinite(value)) {
          if (startCredits === null) startCredits = value;
          lastCredits = value;
        }
      }
      if (res.status === 429) {
        stoppedReason = "HTTP 429 立刻停止，不重試";
      }
      return res;
    };

    const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey, fetch: guardedFetch });
    const now = new Date();
    const expandedWatches = fixture.watches.map((w) => ({
      ...w,
      summary: expandDate(w.summary, now),
      expiresOn: expandDate(w.expiresOn, now),
    }));

    const results = [];
    for (const item of fixture.cases) {
      if (stoppedReason) break;
      if (startCredits !== null && lastCredits !== null && startCredits - lastCredits >= startCredits / 4) {
        stoppedReason = `已用掉四分之一額度（start=${startCredits}, now=${lastCredits}）`;
        break;
      }
      const lookups = {
        todos: async () => [],
        brands: async () => fixture.brands.map((b) => ({ brandId: b.brandId, name: b.displayName, stage: 1, lastContact: "" })),
        deals: async () => [],
        contacts: async () => [],
        records: async (refs) =>
          refs.map((r) => {
            if (r.kind === "watch") {
              const w = expandedWatches.find((x) => x.watchId === r.id);
              return w ? { kind: "watch", id: w.watchId, name: w.summary, brandIds: [w.brandId], brandNames: [w.brandName], dealId: w.dealId, dealName: w.dealName, draftId: "", due: w.expiresOn, done: false } : null;
            }
            return null;
          }),
        history: async () => [],
        watches: async (brandId) => (brandId ? expandedWatches.filter((w) => w.brandId === brandId) : expandedWatches),
      };
      const res = await answerChat({
        llm,
        workspaceId: "ws_eval_watch",
        context: {
          turns: [{ role: "user", text: item.text }],
          brands: fixture.brands,
          now,
          gmailConnected: item.gmail,
        },
        lookups,
      });
      if (!res.ok) {
        results.push({ id: item.id, category: item.category, ok: false, problems: [`呼叫失敗: ${res.failure}`] });
        console.log(`FAIL ${item.id} (${item.category}): ${res.failure}`);
        if (stoppedReason) break;
        continue;
      }
      const problems = checkCase(item, res.value, now);
      const ok = problems.length === 0;
      results.push({
        id: item.id,
        category: item.category,
        ok,
        text: item.text,
        reply: res.value.reply,
        actions: res.value.actions,
        cards: res.value.cards.length,
        problems,
      });
      console.log(`${ok ? "PASS" : "FAIL"} ${item.id} (${item.category}) ${ok ? "" : problems.join("；")}`);
    }

    const passed = results.filter((r) => r.ok).length;
    console.log(`\n總計：${passed}/${results.length} 通過${stoppedReason ? `（提早停止：${stoppedReason}）` : ""}`);
    if (startCredits !== null) console.log(`credits: start=${startCredits} last=${lastCredits} spent=${startCredits - lastCredits}`);
    const outIdx = process.argv.indexOf("--out");
    if (outIdx >= 0 && process.argv[outIdx + 1]) {
      await writeFile(process.argv[outIdx + 1], JSON.stringify({ passed, total: results.length, stoppedReason, startCredits, lastCredits, results }, null, 2));
    }
  } finally {
    await server.close();
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
