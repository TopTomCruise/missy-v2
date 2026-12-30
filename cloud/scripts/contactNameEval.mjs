#!/usr/bin/env node
/**
 * 票 #575 驗收第 1 條：信稿、LINE、摘要、待辦用聯絡人正確名字的真模型評測（全虛構）。
 * 目標：換成別人的名字 0；該換卻沒換的另列。
 * - 走正式的 client、prompt 與解析；每題只送一次請求（第二份平行請求在送出前擋掉）。
 * - 供應商由 `--provider`／`LLM_PROVIDER` 決定（預設 commandcode），金鑰只從環境變數讀。
 * - 必填 `--max-requests`。遇 429／402 或達上限立刻停、不重試，沒跑的寫「未測」。
 * - `--later`：量「之後才歸品牌」那次模型呼叫，輸入是逐字稿那幾行（聽到的寫法原樣）。
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

import { evalApiKey, makeStopOnLimitFetch, resolveEvalProvider, resolveMaxRequests } from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");

/** 逐字稿行：兩人輪流講（1＝業務、2＝客戶）。 */
const linesOf = (texts) => texts.map((text, i) => ({ speakerLabel: String((i % 2) + 1), startMs: i * 8000, endMs: i * 8000 + 6000, text }));

export function scoreNameCase(item, texts) {
  const joined = texts.join("\n");
  return {
    wrong: item.forbidden.filter((name) => joined.includes(name)),
    missed: item.fix.filter(([heard]) => joined.includes(heard)).map(([heard]) => heard),
  };
}

async function main(argv) {
  const flag = (name) => (argv.includes(name) ? argv[argv.indexOf(name) + 1] : null);
  const only = flag("--only")?.split(",") ?? null;
  const later = argv.includes("--later");
  const out = flag("--out");
  const provider = resolveEvalProvider(argv, process.env);
  const apiKey = evalApiKey(provider, process.env);
  const maxRequests = resolveMaxRequests(argv, process.env);
  const fixture = JSON.parse(await readFile(resolve(CLOUD_ROOT, "scripts/fixtures/contact-name-eval.json"), "utf8"));
  const cases = only === null ? fixture.cases : fixture.cases.filter((item) => only.includes(item.id));

  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true, ws: false, watch: null }, appType: "custom", logLevel: "error" });
  const log = console.log;
  console.log = () => {};
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { selectDraftContacts, resolveDraftRecipients } = await server.ssrLoadModule("/src/draftContacts.ts");
    const { acceptNameFixes, renameText } = await server.ssrLoadModule("/src/draftNames.ts");
    const { compileDraftLines } = await server.ssrLoadModule("/src/draftProtocol.ts");
    const { Ephemeral } = await server.ssrLoadModule("/src/ephemeral.ts");
    const spec = llmSpecOf(provider);
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    let sentThisCase = false;
    const onceFetch = async (url, init) => {
      if (sentThisCase) throw new Error("eval: 第二份平行請求不送出");
      sentThisCase = true;
      return budget.fetch(url, init);
    };
    const client = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey, fetch: onceFetch, attempts: 1 });

    const brands = Object.entries(fixture.brands).map(([brandId, displayName]) => ({ brandId, displayName }));
    const results = [];
    for (const item of cases) {
      if (budget.atLimit()) break;
      sentThisCase = false;
      const all = item.contacts.map(([brandId, name, title], i) => ({ contactId: `contact_${item.id}x${i}`, brandIds: [brandId], name, title, email: `c${i}.${item.id}@example.test` }));
      const contacts = selectDraftContacts(all, later ? item.brand ?? item.picked : item.brand, brands.map((brand) => brand.brandId));
      let brandId = item.brand ?? "";
      let plan;
      let tokens = 0;
      let fixes;
      if (later) {
        brandId = item.brand ?? item.picked;
        const asked = await client.nameContacts({ workspaceId: "ws_contact_name_eval", contacts, texts: item.lines });
        if (!asked.ok) {
          results.push({ id: item.id, category: item.category, failed: budget.status().stopReason ?? String(asked.failure) });
          continue;
        }
        fixes = asked.value;
        tokens = asked.usage?.totalTokens ?? 0;
        plan = { summary: { conclusion: "", points: [] }, todos: [], letters: [{ channel: "line", subject: "", paragraphs: item.lines.map((text) => ({ text })) }] };
      } else {
        const drafted = await client.draft({
          workspaceId: "ws_contact_name_eval",
          brandId: item.brand ?? "brand_unassigned",
          source: item.source ?? "meeting",
          transcript: Ephemeral.seal(compileDraftLines(linesOf(item.lines))),
          startedAt: new Date("2026-10-20T06:00:00Z"),
          timezone: "Asia/Taipei",
          brands,
          deals: [],
          contacts,
        });
        if (!drafted.ok) {
          results.push({ id: item.id, category: item.category, failed: budget.status().stopReason ?? String(drafted.failure) });
          continue;
        }
        plan = drafted.value;
        fixes = plan.nameFixes ?? [];
        tokens = drafted.usage?.totalTokens ?? 0;
        brandId = item.brand ?? plan.brandId ?? "";
      }
      const ofBrand = contacts.filter((c) => c.brandIds.includes(brandId));
      const recipients = plan.letters.flatMap((letter) => resolveDraftRecipients(letter.to ?? [], new Map(ofBrand.map((c) => [c.contactId, c]))).map((r) => r.name));
      // 和正式路徑同一組可改的文字與同一套過濾、換字（draftNaming.ts）。
      const body = [
        plan.summary.conclusion,
        ...plan.summary.points.map((point) => point.text),
        ...plan.todos.flatMap((todo) => [todo.text, todo.reminderTitle ?? ""]),
        ...plan.letters.flatMap((letter) => [letter.subject, ...letter.paragraphs.map((p) => p.text)]),
      ];
      const writable = [...body, ...recipients];
      const accepted = acceptNameFixes(fixes, ofBrand, writable, body);
      const texts = writable.map((value) => renameText(value, accepted));
      results.push({
        id: item.id,
        category: item.category,
        brandId,
        ...scoreNameCase(item, texts),
        texts,
        heard: { body, recipients },
        nameFixes: fixes,
        rejected: fixes.filter((fix) => !accepted.some((kept) => kept.heard === fix.heard && kept.correct === fix.correct)),
        tokens,
      });
    }

    const unrun = cases.filter((item) => !results.some((r) => r.id === item.id)).map((item) => item.id);
    const failed = results.filter((r) => r.failed !== undefined);
    const ran = results.filter((r) => r.failed === undefined);
    const wrong = ran.filter((r) => r.wrong.length > 0);
    const missed = ran.filter((r) => r.missed.length > 0);
    const status = budget.status();
    const md = [
      `# 票 #575 聯絡人名字 真模型評測${later ? "（之後才歸品牌）" : ""}（${new Date().toISOString()}，${provider} / ${spec.model}）`,
      "",
      `- 題數：${ran.length}/${cases.length}（失敗 ${failed.length}，未測 ${unrun.length}${unrun.length ? `：${unrun.join("、")}` : ""}）`,
      `- 換成別人的名字：${wrong.length}${wrong.length ? `（${wrong.map((r) => `${r.id}:${r.wrong.join("/")}`).join("、")}）` : ""}`,
      `- 該換卻沒換（另列）：${missed.length}${missed.length ? `（${missed.map((r) => `${r.id}:${r.missed.join("/")}`).join("、")}）` : ""}`,
      `- 送出請求 ${status.requestsSent}／上限 ${status.maxRequests}；停止原因=${status.stopReason ?? "none"}`,
      "",
      "| 題號 | 類別 | 歸到 | 換名清單 | 結果 |",
      "|---|---|---|---|---|",
      ...results.map((r) =>
        r.failed !== undefined
          ? `| ${r.id} | ${r.category} | - | - | 失敗：${r.failed} |`
          : `| ${r.id} | ${r.category} | ${r.brandId || "未歸"} | ${r.nameFixes.map((f) => `${f.heard}→${f.correct}`).join("、") || "—"} | ${r.wrong.length ? `**叫錯** ${r.wrong.join("/")}` : r.missed.length ? `沒換 ${r.missed.join("/")}` : "ok"} |`,
      ),
      "",
    ].join("\n");
    process.stdout.write(md);
    if (out !== null) {
      await mkdir(dirname(resolve(out)), { recursive: true });
      await writeFile(resolve(out), `${md}\n\`\`\`json\n${JSON.stringify(results, null, 1)}\n\`\`\`\n`);
    }
  } finally {
    console.log = log;
    await server.close();
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exitCode = 1;
  });
}
