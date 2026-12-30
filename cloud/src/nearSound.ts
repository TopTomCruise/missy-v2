/**
 * 票 #575：兩個字唸起來像不像，像到語音辨識會寫錯的程度。
 * 不看聲調；只差常見的混淆音也算。多音字有一種讀音相近就算；查不到讀音就不算。
 */
import { pinyin } from "pinyin-pro";

const CONFUSED_INITIALS = new Set(["zh z", "ch c", "sh s", "n l", "f h", "r l"]);
/** 前後鼻音：`an/ang`、`en/eng`、`in/ing`（含 `ian/iang`、`uan/uang`）。 */
const FRONT_NASAL = /(?:an|en|in)$/;

function readings(char: string): string[] {
  return pinyin(char, { multiple: true, toneType: "none", type: "array" }).filter((reading) => reading !== char && /^[a-zü]+$/.test(reading));
}

function split(syllable: string): [initial: string, final: string] {
  const initial = /^(?:zh|ch|sh|[bpmfdtnlgkhjqxrzcsyw])/.exec(syllable)?.[0] ?? "";
  return [initial, syllable.slice(initial.length)];
}

function nearSyllable(left: string, right: string): boolean {
  const [leftInitial, leftFinal] = split(left);
  const [rightInitial, rightFinal] = split(right);
  const initials =
    leftInitial === rightInitial ||
    CONFUSED_INITIALS.has(`${leftInitial} ${rightInitial}`) ||
    CONFUSED_INITIALS.has(`${rightInitial} ${leftInitial}`);
  const finals =
    leftFinal === rightFinal ||
    (FRONT_NASAL.test(leftFinal) && rightFinal === `${leftFinal}g`) ||
    (FRONT_NASAL.test(rightFinal) && leftFinal === `${rightFinal}g`);
  return initials && finals;
}

export function nearSound(left: string, right: string): boolean {
  if (left === right) return true;
  const others = readings(right);
  return readings(left).some((reading) => others.some((other) => nearSyllable(reading, other)));
}
