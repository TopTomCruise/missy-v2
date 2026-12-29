#!/usr/bin/env node
/**
 * 會後草稿評測：吃一份「逐字稿行＋會議時間」JSON，跑一次真的 OpenKodo，
 * 印出耗時、用量、各區塊數量與被丟掉的原因。
 *
 * 這個檔案刻意直接載入正式路徑的 `draftProtocol.ts`：prompt、行號查表、
 * 逐項解析與 production 是同一份程式，不在評測腳本裡另外複製。
 * 它讀推進清單（JSON）與契約產生碼，所以跟 `dealUpdateEval.mjs` 一樣經 vite 載入。
 *
 * 用法：
 *   OPENKODO_API_KEY=... node cloud/scripts/draftEval.mjs meeting.json [--show] [--source phone_call]
 * meeting.json 可帶 remembered_terms（已記住的詞，只帶詞本身）讓模型不要重複建議。
 * 也可帶 contacts（票 #294：contact_id、brand_ids、name、title、email）、brand_id（手機指定的品牌）
 * 與 expect_to_emails（會後 email 收件人查表後應該有哪些 Email；空陣列＝一個都不該有）。
 *
 * 金鑰只從環境變數讀，不寫入任何輸出。worker 不應執行這支腳本，也不應讀取金鑰。
 */
import { readFile } from "node:fs/promises";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";

import {
  evalApiKey,
  evalRequestHeaders,
  evalStopReasonFromError,
  isEvalStopReason,
  makeStopOnLimitFetch,
  OPENKODO_CREDITS_HEADER,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const server = await createServer({
  root: fileURLToPath(new URL("..", import.meta.url)),
  configFile: false,
  server: { middlewareMode: true, ws: false, watch: null },
  appType: "custom",
  logLevel: "error",
});
const { resolveDraftRecipients, selectDraftContacts } = await server.ssrLoadModule("/src/draftContacts.ts");
const {
  buildDraftUserMessage,
  draftSystemPrompt,
  compileDraftLines,
  estimateDraftTokens,
  materializeDraftPlanWithDiagnostics,
} = await server.ssrLoadModule("/src/draftProtocol.ts");
const { llmSpecOf } = await server.ssrLoadModule("/src/providers/zdr.ts");

const IDLE_TIMEOUT_MS = 30_000;
const TOTAL_TIMEOUT_MS = 240_000;
const ATTEMPTS = 2;

const SOURCE_KINDS = ["unspecified", "meeting", "phone_call", "line_call", "imported_audio"];

function usage() {
  process.stderr.write(
    "用法：node cloud/scripts/draftEval.mjs <meeting.json> [--show] [--no-facts] [--source <kind>]\n" +
      "meeting.json 可帶 brands 與 deals（含 facts）做「第二場會議讀同一案」評測；--no-facts 拿掉事實當對照組。\n",
  );
}

function asObject(value) {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value : null;
}

function asNumber(value) {
  const number = typeof value === "string" ? Number(value) : value;
  return typeof number === "number" && Number.isFinite(number) ? number : null;
}

function readTranscript(document) {
  const root = asObject(document);
  if (root === null) throw new Error("輸入必須是 JSON 物件");
  const rawLines = root["transcript"];
  if (!Array.isArray(rawLines)) throw new Error("缺少 transcript 陣列");
  const lines = rawLines.map((raw, index) => {
    const line = asObject(raw);
    if (line === null) throw new Error(`transcript[${index}] 不是物件`);
    const startMs = asNumber(line["start_ms"] ?? line["startMs"]);
    const endMs = asNumber(line["end_ms"] ?? line["endMs"]);
    const text = typeof line["text"] === "string" ? line["text"] : "";
    if (startMs === null || endMs === null) throw new Error(`transcript[${index}] 缺少時間碼`);
    return {
      speakerLabel: typeof line["speaker_label"] === "string" ? line["speaker_label"] : (line["speakerLabel"] ?? ""),
      startMs,
      endMs,
      text,
    };
  });
  const startedAtRaw = root["started_at"] ?? root["startedAt"];
  const startedAt = typeof startedAtRaw === "string" ? new Date(startedAtRaw) : null;
  if (startedAt === null || !Number.isFinite(startedAt.getTime())) throw new Error("缺少合法的 started_at");
  const timezone = typeof root["timezone"] === "string" && root["timezone"].length > 0 ? root["timezone"] : "Asia/Taipei";
  return {
    lines: compileDraftLines(lines),
    startedAt,
    timezone,
    ...readBrands(root),
    ...readDeals(root),
    ...readRememberedTerms(root),
    ...readContacts(root),
  };
}

function readContacts(root) {
  const raw = root["contacts"] ?? [];
  if (!Array.isArray(raw)) throw new Error("contacts 必須是陣列");
  const expected = root["expect_to_emails"];
  if (expected !== undefined && !Array.isArray(expected)) throw new Error("expect_to_emails 必須是陣列");
  return {
    requestedBrandId: typeof root["brand_id"] === "string" ? root["brand_id"] : null,
    expectToEmails: expected ?? null,
    contacts: raw.map((item, index) => {
      const contact = asObject(item);
      const contactId = contact?.["contact_id"];
      const brandIds = contact?.["brand_ids"];
      if (typeof contactId !== "string" || !Array.isArray(brandIds)) {
        throw new Error(`contacts[${index}] 需要 contact_id 與 brand_ids`);
      }
      return {
        contactId,
        brandIds,
        name: contact["name"] ?? "",
        email: contact["email"] ?? "",
        title: contact["title"] ?? "",
      };
    }),
  };
}

/** 和正式路徑同一步：只用最後定下那個品牌的聯絡人查表。 */
function resolvedLetters(plan, contacts, brandId) {
  const ofBrand = new Map(
    contacts.filter((contact) => contact.brandIds.includes(brandId)).map((contact) => [contact.contactId, contact]),
  );
  return plan.letters.map((letter) => ({
    channel: letter.channel,
    model_to: letter.to ?? [],
    to: resolveDraftRecipients(letter.to ?? [], ofBrand),
    cc: resolveDraftRecipients(letter.cc ?? [], ofBrand),
    bcc: resolveDraftRecipients(letter.bcc ?? [], ofBrand),
  }));
}

function readRememberedTerms(root) {
  const raw = root["remembered_terms"] ?? root["rememberedTerms"];
  if (raw === undefined) return { rememberedTerms: [] };
  if (!Array.isArray(raw) || raw.some((term) => typeof term !== "string")) {
    throw new Error("remembered_terms 必須是字串陣列");
  }
  return {
    rememberedTerms: raw.map((term) => term.trim()).filter((term) => term.length > 0).slice(0, 200),
  };
}

function readBrands(root) {
  const raw = root["brands"];
  if (raw === undefined) return { brands: [] };
  if (!Array.isArray(raw)) throw new Error("brands 必須是陣列");
  return {
    brands: raw.map((item, index) => {
      const brand = asObject(item);
      const brandId = brand === null ? null : (brand["brand_id"] ?? brand["brandId"]);
      const displayName = brand === null ? null : (brand["display_name"] ?? brand["displayName"]);
      if (typeof brandId !== "string" || typeof displayName !== "string") {
        throw new Error(`brands[${index}] 需要 brand_id 與 display_name`);
      }
      return { brandId, displayName };
    }),
  };
}

/**
 * 案子與它目前的事實（票 #59）：只吃正式 prompt 會用到的欄位；狀態只認已確認與客戶希望，
 * 打錯就報錯，不能讓一次評測默默跑在不是你要測的資料上。
 */
function readDeals(root) {
  const raw = root["deals"];
  if (raw === undefined) return { deals: [] };
  if (!Array.isArray(raw)) throw new Error("deals 必須是陣列");
  return {
    deals: raw.map((item, index) => {
      const deal = asObject(item);
      const dealId = deal === null ? null : (deal["deal_id"] ?? deal["dealId"]);
      const brandId = deal === null ? null : (deal["brand_id"] ?? deal["brandId"]);
      const shortName = deal === null ? null : (deal["short_name"] ?? deal["shortName"]);
      if (typeof dealId !== "string" || typeof brandId !== "string" || typeof shortName !== "string") {
        throw new Error(`deals[${index}] 需要 deal_id、brand_id 與 short_name`);
      }
      const rawFacts = deal["facts"];
      if (rawFacts !== undefined && !Array.isArray(rawFacts)) throw new Error(`deals[${index}].facts 必須是陣列`);
      const facts = (rawFacts ?? []).map((entry, factIndex) => {
        const fact = asObject(entry);
        const text = fact === null ? null : fact["text"];
        const state = fact === null ? null : fact["state"];
        if (typeof text !== "string" || (state !== "confirmed" && state !== "customer_hope")) {
          throw new Error(`deals[${index}].facts[${factIndex}] 需要 text 與 state（confirmed／customer_hope）`);
        }
        return { text, state };
      });
      return { dealId, brandId, shortName, facts };
    }),
  };
}

function usageOf(value) {
  const usage = asObject(value);
  if (usage === null) return null;
  const prompt = asNumber(usage["prompt_tokens"]) ?? 0;
  const completion = asNumber(usage["completion_tokens"]) ?? 0;
  const total = asNumber(usage["total_tokens"]) ?? prompt + completion;
  return { prompt_tokens: prompt, completion_tokens: completion, total_tokens: total };
}

/** 一次串流；和 production 相同的事件格式與雙逾時，但評測只需要內容與用量。 */
async function streamOnce(spec, provider, apiKey, system, user, budget) {
  const controller = new AbortController();
  let idleTimer;
  let totalTimer;
  const armIdle = () => {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => controller.abort(), IDLE_TIMEOUT_MS);
  };
  armIdle();
  totalTimer = setTimeout(() => controller.abort(), TOTAL_TIMEOUT_MS);
  try {
    const headers = await evalRequestHeaders(provider, apiKey, user.slice(0, 128));
    const response = await budget.fetch(`${spec.endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers,
      body: JSON.stringify({
        model: spec.model,
        messages: [
          { role: "system", content: system },
          { role: "user", content: user },
        ],
        response_format: { type: "json_object" },
        temperature: 0,
        reasoning_effort: "high",
        stream: true,
        ...(provider === "openkodo" ? { stream_options: { include_usage: true } } : {}),
      }),
      redirect: "manual",
      signal: controller.signal,
    });
    const creditsHeader = response.headers.get(OPENKODO_CREDITS_HEADER);
    const creditsRemaining = creditsHeader !== null && /^\d+$/.test(creditsHeader.trim()) ? creditsHeader.trim() : null;
    if (response.status === 429 || response.status === 402) {
      await response.body?.cancel();
      return { ok: false, failure: response.status === 402 ? "quota_exhausted_402" : "rate_limited_429", status: response.status, creditsRemaining };
    }
    if (response.status === 400 || response.status === 422) {
      await response.body?.cancel();
      return { ok: false, failure: "input_rejected", status: response.status, creditsRemaining };
    }
    if (!response.ok || response.body === null) {
      await response.body?.cancel();
      return { ok: false, failure: "upstream", status: response.status, creditsRemaining };
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    let content = "";
    let usage = null;
    let done = false;
    const consume = (event) => {
      const payload = event
        .split("\n")
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.slice(5).replace(/^ /, ""))
        .join("\n")
        .trim();
      if (payload.length === 0) return;
      if (payload === "[DONE]") {
        done = true;
        return;
      }
      const chunk = asObject(JSON.parse(payload));
      if (chunk === null) throw new Error("串流事件不是物件");
      usage = usageOf(chunk["usage"]) ?? usage;
      const choices = Array.isArray(chunk["choices"]) ? chunk["choices"] : [];
      const first = asObject(choices[0]);
      const delta = first === null ? null : asObject(first["delta"]);
      const message = first === null ? null : asObject(first["message"]);
      const text = delta?.["content"] ?? message?.["content"];
      if (typeof text === "string") content += text;
    };
    const feed = (text) => {
      buffer += text.replace(/\r\n/g, "\n");
      let boundary = buffer.indexOf("\n\n");
      while (boundary >= 0) {
        const event = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        consume(event);
        if (done) return;
        boundary = buffer.indexOf("\n\n");
      }
    };
    while (!done) {
      const chunk = await reader.read();
      if (chunk.done) break;
      armIdle();
      feed(decoder.decode(chunk.value, { stream: true }));
    }
    if (!done) {
      feed(decoder.decode());
      if (buffer.trim().length > 0) consume(buffer);
    }
    await reader.cancel();
    return content.trim().length === 0
      ? { ok: false, failure: "empty", creditsRemaining }
      : { ok: true, content, usage, creditsRemaining };
  } catch (error) {
    const stopReason = evalStopReasonFromError(error);
    if (stopReason !== null) return { ok: false, failure: stopReason, creditsRemaining: null };
    return { ok: false, failure: controller.signal.aborted ? "timeout" : "network", detail: String(error) };
  } finally {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    if (totalTimer !== undefined) clearTimeout(totalTimer);
  }
}

async function probeCredits(spec, provider, apiKey, budget) {
  if (provider === "commandcode") return { ok: true, status: 200, creditsRemaining: null, failure: null };
  if (budget.atLimit()) {
    return { ok: false, status: 0, creditsRemaining: null, failure: budget.effectiveStopReason() };
  }
  let response;
  try {
    response = await budget.fetch(`${spec.endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers: { authorization: `Bearer ${apiKey}`, "content-type": "application/json" },
      redirect: "manual",
      body: JSON.stringify({
        model: spec.model,
        messages: [{ role: "user", content: "只回 OK" }],
        max_tokens: 1,
        temperature: 0,
        reasoning_effort: "low",
        stream: false,
      }),
    });
  } catch (error) {
    const stopReason = evalStopReasonFromError(error);
    if (stopReason !== null) return { ok: false, status: 0, creditsRemaining: null, failure: stopReason };
    throw error;
  }
  const header = response.headers.get(OPENKODO_CREDITS_HEADER);
  const creditsRemaining = header !== null && /^\d+$/.test(header.trim()) ? header.trim() : null;
  await response.body?.cancel().catch(() => undefined);
  const failure = response.status === 402 ? "quota_exhausted_402" : response.status === 429 ? "rate_limited_429" : null;
  return { ok: failure === null, status: response.status, creditsRemaining, failure };
}

async function main() {
  const args = process.argv.slice(2);
  const valueFlags = new Set(["--source", "--provider", "--max-requests"]);
  const file = args.find((arg, index) => !arg.startsWith("--") && !valueFlags.has(args[index - 1]));
  const show = args.includes("--show");
  const dropFacts = args.includes("--no-facts");
  const sourceIndex = args.indexOf("--source");
  const source = sourceIndex < 0 ? "unspecified" : args[sourceIndex + 1];
  if (!args.includes("--probe") && (file === undefined || !SOURCE_KINDS.includes(source))) {
    usage();
    process.exit(2);
  }
  let provider;
  let apiKey;
  let maxRequests;
  try {
    provider = resolveEvalProvider(args, process.env);
    apiKey = evalApiKey(provider, process.env);
    maxRequests = resolveMaxRequests(args, process.env);
  } catch (error) {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exit(2);
  }
  const spec = llmSpecOf(provider);
  const budget = makeStopOnLimitFetch({ provider, maxRequests });
  if (args.includes("--probe")) {
    const probe = await probeCredits(spec, provider, apiKey, budget);
    process.stdout.write(`${JSON.stringify({ ...probe, requests_sent: budget.status().requestsSent, stop_reason: budget.effectiveStopReason() })}\n`);
    if (!probe.ok) process.exitCode = 1;
    return;
  }
  if (file === undefined || !SOURCE_KINDS.includes(source)) {
    usage();
    process.exit(2);
  }

  const document = JSON.parse(await readFile(file, "utf8"));
  const meetingInput = readTranscript(document);
  const { lines, startedAt, timezone, rememberedTerms } = meetingInput;
  const brands = meetingInput.brands ?? [];
  const deals = (meetingInput.deals ?? []).map((deal) => ({ ...deal, facts: dropFacts ? [] : deal.facts }));
  const factCount = deals.reduce((sum, deal) => sum + deal.facts.length, 0);
  const meeting = { startedAt, timezone };
  const { requestedBrandId, expectToEmails } = meetingInput;
  const contacts = selectDraftContacts(
    meetingInput.contacts,
    requestedBrandId,
    brands.map((brand) => brand.brandId),
  );
  const user = buildDraftUserMessage(lines, meeting, deals, brands, source, rememberedTerms, contacts);
  const started = performance.now();
  let last = null;
  for (let attempt = 1; attempt <= ATTEMPTS; attempt++) {
    if (budget.atLimit()) {
      if (last === null) last = { ok: false, failure: budget.effectiveStopReason() ?? "request_limit_reached", creditsRemaining: null };
      break;
    }
    last = await streamOnce(spec, provider, apiKey, draftSystemPrompt(source), user, budget);
    if (!last.ok && (last.failure === "input_rejected" || isEvalStopReason(last.failure))) break;
    if (budget.status().stopReason !== null) break;
    if (last.ok) break;
  }
  const elapsedMs = Math.round(performance.now() - started);
  if (last === null || !last.ok) {
    process.stdout.write(
      `${JSON.stringify({
        ok: false,
        elapsed_ms: elapsedMs,
        failure: last === null ? "unknown" : last.failure,
        credits_remaining_micros: last?.creditsRemaining ?? null,
        requests_sent: budget.status().requestsSent,
        stop_reason: budget.status().stopReason ?? (isEvalStopReason(last?.failure) ? last.failure : null),
        source,
        deal_count: deals.length,
        deal_fact_count: factCount,
        prompt_chars: user.length,
        reserved_tokens: estimateDraftTokens(lines, meeting, deals, brands, source, rememberedTerms, contacts),
      })}\n`,
    );
    process.exitCode = 1;
    return;
  }
  let parsed;
  try {
    parsed = JSON.parse(last.content);
  } catch {
    process.stdout.write(`${JSON.stringify({ ok: false, elapsed_ms: elapsedMs, failure: "invalid_json", credits_remaining_micros: last.creditsRemaining ?? null })}\n`);
    process.exitCode = 1;
    return;
  }
  const result = materializeDraftPlanWithDiagnostics(parsed, lines, timezone, rememberedTerms);
  if (result.plan === null) {
    process.stdout.write(
      `${JSON.stringify({
        ok: false,
        elapsed_ms: elapsedMs,
        failure: "no_usable_content",
        credits_remaining_micros: last.creditsRemaining ?? null,
        dropped: result.dropped,
        usage: last.usage,
      })}\n`,
    );
    process.exitCode = 1;
    return;
  }
  const plan = result.plan;
  const brandId = requestedBrandId ?? plan.brandId ?? "";
  const letters = resolvedLetters(plan, contacts, brandId);
  const email = letters.find((letter) => letter.channel === "email");
  const toEmails = (email?.to ?? []).map((recipient) => recipient.email).filter((value) => value.length > 0);
  const output = {
    ok: true,
    elapsed_ms: elapsedMs,
    usage: last.usage,
    credits_remaining_micros: last.creditsRemaining ?? null,
    source,
    deal_count: deals.length,
    deal_fact_count: factCount,
    prompt_chars: user.length,
    reserved_tokens: estimateDraftTokens(lines, meeting, deals, brands, source, rememberedTerms, contacts),
    counts: {
      points: plan.summary.points.length,
      todos: plan.todos.length,
      letters: plan.letters.length,
      pending: plan.pending.length,
      evidence: plan.evidence.length,
      terminology_suggestions: plan.terminologySuggestions.length,
    },
    contact_count: contacts.length,
    brand_id: brandId,
    recipients: letters,
    ...(expectToEmails === null
      ? {}
      : { to_emails_ok: JSON.stringify([...toEmails].sort()) === JSON.stringify([...expectToEmails].sort()) }),
    dropped: result.dropped,
    ...(show ? { plan } : {}),
  };
  process.stdout.write(`${JSON.stringify(output, null, 2)}\n`);
}

main()
  .catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exitCode = 1;
  })
  .finally(() => server.close());
