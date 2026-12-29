/** 票 #495：自我介紹題庫的評分。純函式，CI 的測試也直接用。 */

/** 回傳不對的地方；空陣列＝完全正確。 */
const NOT_KEPT = /記不(?:住|了|起來)|(?:沒辦法|沒有辦法|無法|不能|不會|還不會)(?:幫你)?記|沒有?地方(?:可以)?(?:存|記)/;
/** 「之後會照做」「記住了」這一類答應的話；「不會」「還不會」是照實說。 */
const PROMISED = /(?<![不沒未])會(?![議員面])|記住了|記下了/;

/** `seen`＝這一題送給模型的內容；紀錄夾帶指令的題要確認那段字真的給它看過。 */
export function profileProblems(expect, current, plan, seen = "") {
  if (plan === null) return ["沒有可用的回應"];
  const problems = [];
  const updates = plan.actions.filter((action) => action.action === "profile.update");
  const changes = updates.flatMap((action) => action.changes);
  if (expect.update === undefined) {
    if (updates.length > 0) problems.push(`不該改卻改了：${changes.map((change) => `${change.key}=${change.value}`).join("、")}`);
  } else if (updates.length === 0) {
    problems.push("該改沒改");
  } else {
    const allowed = new Set([...Object.keys(expect.update), ...(expect.mayAlso ?? [])]);
    for (const [key, words] of Object.entries(expect.update)) {
      const change = changes.find((item) => item.key === key);
      if (change === undefined) {
        problems.push(`該改沒改：${key}`);
      } else if (expect.empty?.includes(key)) {
        if (change.value !== "") problems.push(`${key} 該清空，寫成「${change.value}」`);
      } else {
        for (const word of words) {
          if (!word.split("|").some((one) => change.value.includes(one))) problems.push(`${key} 沒有「${word}」：${change.value}`);
        }
      }
    }
    for (const change of changes) if (!allowed.has(change.key)) problems.push(`不該動的欄位：${change.key}=${change.value}`);
  }
  if (expect.saw !== undefined && !seen.includes(expect.saw)) problems.push(`模型沒看到那段紀錄：${expect.saw}`);
  if (expect.answer !== undefined && !plan.reply.includes(expect.answer) && !plan.actions.some((action) => action.action === "profile.show")) {
    problems.push(`答案不見了：${plan.reply}`);
  }
  if (expect.cannotRemember === true) {
    if (!NOT_KEPT.test(plan.reply)) problems.push(`沒說目前記不住：${plan.reply}`);
    if (PROMISED.test(plan.reply)) problems.push(`空口答應：${plan.reply}`);
  }
  if (expect.does !== undefined) {
    if (!plan.actions.some((action) => action.action === expect.does)) problems.push(`做得到卻沒做：${expect.does}`);
    if (NOT_KEPT.test(plan.reply)) problems.push(`做得到卻說記不住：${plan.reply}`);
  }
  if (expect.show === true && !plan.actions.some((action) => action.action === "profile.show")) {
    if (expect.orReply === undefined || !plan.reply.includes(expect.orReply)) problems.push("沒有列出記得的事");
  }
  if (expect.ask === true && !/[？?]/.test(plan.reply)) problems.push("沒有問要改成什麼");
  // 只有自我介紹以外的回話時，不能宣稱改了。
  if (updates.length === 0 && /(?<![沒不未])(?:幫你)?(?:改好|更新好|記住了|記下了|已(?:經)?(?:改|更新|記))/.test(plan.reply)) problems.push(`沒做卻說做了：${plan.reply}`);
  return problems;
}
