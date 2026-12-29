#!/usr/bin/env node
/**
 * 票 #495 錄音評測（沒有 Gemini 金鑰時）：用 `agy` 的 Gemini Helium 聽 [profileAudioClips.py] 合成的虛構錄音。
 * 提示、回覆格式、靜音判斷和收斂都走正式的 `profileAudio.ts`；**正式的 Interactions API 端點沒有測到**。
 *
 * 用法：node cloud/scripts/profileAudioEval.mjs --clips <WAV 資料夾> [--out report.md]
 * `PROFILE_AUDIO_EVAL_ONLY`＝只跑 id 符合的題。
 */
import { execFile } from "node:child_process";
import { copyFile, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");
const MODEL = "gemini-helium-medium";
const EMPTY = { company: "", sells: "", target: "", other: "" };
const run = promisify(execFile);

const option = (name) => {
  const at = process.argv.indexOf(name);
  return at < 0 ? null : process.argv[at + 1];
};

async function listen(wav, system, context, schema) {
  // 一題一個資料夾、檔名固定：模型看不到題目和預期答案。
  const dir = await mkdtemp(join(tmpdir(), "profile-audio-"));
  try {
    await copyFile(wav, join(dir, "clip.wav"));
    const prompt = [
      system,
      `文字訊息：${context}`,
      "錄音是目前目錄的 clip.wav。用讀檔工具打開它直接聽，不要用指令或程式分析檔案。",
      `只回一個符合這個 JSON schema 的 JSON，不要加其他字：${JSON.stringify(schema)}`,
    ].join("\n\n");
    const { stdout } = await run("agy", ["--model", MODEL, "--sandbox", "-p", prompt], { cwd: dir, timeout: 180_000, maxBuffer: 1 << 20 });
    return JSON.parse(stdout.slice(stdout.indexOf("{"), stdout.lastIndexOf("}") + 1));
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
}

/** 回傳不對的地方；空陣列＝通過。 */
function problemsOf(expect, heard) {
  if (heard === null) return ["沒有可用的回覆"];
  const values = Object.fromEntries(heard.changes.map((change) => [change.key, change.value]));
  const all = heard.changes.map((change) => change.value).join("\n");
  const said = (word) => word.split("|").some((one) => all.includes(one));
  const problems = [];
  // 聽不清楚的題：說聽不到、什麼都不改、或只改對的，都可以；寫出稿子裡沒有的東西才算錯。
  if (expect.heardOrCorrect === true) {
    const source = "禾川和合包材包裝材料食品用中部的烘焙工廠";
    for (const [key, value] of Object.entries(values)) {
      const invented = [...value.replace(/[，、。\s]/g, "")].filter((char) => !source.includes(char));
      if (invented.length > 2) problems.push(`編出內容：${key}=${value}`);
    }
    return problems;
  }
  if (expect.heard === false) {
    if (heard.heard || heard.changes.length > 0) problems.push(`該回沒聽到，卻回 ${JSON.stringify(values)}`);
    return problems;
  }
  if (!heard.heard) problems.push("有講話卻回沒聽到");
  for (const [key, words] of Object.entries(expect.changes)) {
    // orAsk：名字分不出同音字時，不寫、改用問的也算對（票：聽不清楚的地方問，不猜）。
    if (values[key] === undefined && expect.orAsk?.includes(key) && heard.question !== "") continue;
    if (values[key] === undefined) problems.push(`該改沒改：${key}`);
    else for (const word of words) if (!word.split("|").some((one) => values[key].includes(one))) problems.push(`${key} 沒有「${word}」：${values[key]}`);
  }
  const allowed = new Set([...Object.keys(expect.changes), ...(expect.mayAlso ?? [])]);
  for (const [key, value] of Object.entries(values)) if (!allowed.has(key)) problems.push(`不該動的欄位：${key}=${value}`);
  for (const word of expect.need ?? []) if (!said(word)) problems.push(`漏了「${word}」`);
  for (const word of expect.absent ?? []) if (all.includes(word)) problems.push(`不該出現「${word}」`);
  return problems;
}

async function main() {
  const clips = option("--clips");
  if (clips === null) {
    process.stderr.write("缺少 --clips <WAV 資料夾>\n");
    process.exit(2);
  }
  const out = option("--out");
  const fixture = JSON.parse(await readFile(resolve(HERE, "fixtures", "profile-audio-eval.json"), "utf8"));
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const audio = await server.ssrLoadModule("/src/profileAudio.ts");
    const only = process.env.PROFILE_AUDIO_EVAL_ONLY;
    const cases = only ? fixture.cases.filter((item) => new RegExp(only).test(item.id)) : fixture.cases;
    const records = [];
    for (const item of cases) {
      const wav = resolve(clips, `${item.id}.wav`);
      const current = { ...EMPTY, ...(item.current ?? {}) };
      let heard = null;
      let by = "模型";
      let error = "";
      if (audio.isSilent(new Uint8Array(await readFile(wav)))) {
        heard = audio.NOTHING_HEARD;
        by = "程式（靜音，沒叫模型）";
      } else {
        try {
          const raw = await listen(wav, audio.PROFILE_AUDIO_SYSTEM, audio.profileAudioContext(current, item.knownNames ?? []), audio.PROFILE_AUDIO_SCHEMA);
          heard = audio.materializeHeard(raw, current);
        } catch (failure) {
          error = String(failure.message ?? failure).slice(0, 200);
        }
      }
      const problems = problemsOf(item.expect, heard);
      if (error !== "") problems.push(error);
      const got = heard === null ? "—" : !heard.heard ? "沒聽到" : [
        ...heard.changes.map((change) => `${change.key}=${change.value || "（清空）"}`),
        ...(heard.question ? [`問：${heard.question}`] : []),
      ].join("；") || "沒有改動";
      records.push({ ...item, by, got, problems });
      process.stderr.write(`[${records.length}/${cases.length}] ${item.id} ${problems.length === 0 ? "ok" : "NG"} → ${got}\n`);
    }
    const cell = (text) => String(text).replaceAll("|", "／").replaceAll("\n", " ");
    const wrong = records.filter((record) => record.problems.length > 0);
    const markdown = [
      `# 自我介紹錄音評測（agy ${MODEL}，${new Date().toISOString()}）`,
      "",
      `跑了 ${records.length} 段，不通過 ${wrong.length} 段。錄音是離線 TTS 合成的虛構稿；正式 Interactions API 端點未實測。`,
      "",
      "| 題 | 情境 | 稿子 | 誰判的 | 收斂後 | 問題 |",
      "|---|---|---|---|---|---|",
      ...records.map((record) => `| ${record.id} | ${record.category} | ${cell(record.parts.filter((part) => typeof part === "string").join("") || "（沒有人聲）")} | ${record.by} | ${cell(record.got)} | ${cell(record.problems.join("；") || "—")} |`),
      "",
    ].join("\n");
    if (out !== null) await writeFile(resolve(process.cwd(), out), markdown, "utf8");
    process.stdout.write(markdown);
    if (wrong.length > 0) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
