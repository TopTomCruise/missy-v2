// 全為虛構時間與事件。規則取材自公開議題，生效區間採 [from, until)。
const rules = {
  1: ['可逆歸檔', '#482', '既有權限內的可復原變更先建議，等本人點選。'],
  2: ['可逆歸檔', '#482', '既有權限內、對象唯一且可復原的變更直接做。對象不明要先釐清。'],
  3: ['卡片操作', '#536', '處理單一工作沿用滑動與長按。純導覽列只能點開。'],
  4: ['重用既有待辦', '#543', '同一承諾只保留一件待辦，跨入口共用。'],
  5: ['模型語意', '#583', '由模型判斷意圖，程式驗證授權與版本。效果未知先用虛構樣本驗證。'],
  6: ['新增資料授權', '#382、#618', '新增資料用途須本人授權。開始錄音須由本人發起，即使可復原。'],
};

// 事件編號是原始事件的身分，轉述沿用同一編號。題庫只引用封閉詞表。
const events = {
  11: [1, '通話整理', '只有一家符合通話提及的品牌，歸檔可還原。如何處理？'],
  12: [2, '通話整理', '通話中品牌有唯一同音候選，能在原權限內改歸再復原。'],
  13: [2, '通話整理', '通話提到的品牌有兩家皆可能，無法排除任一家。'],
  14: [3, '首頁待辦', '首頁新增一張到期待辦卡，要決定能否右滑完成。'],
  15: [4, '早報提醒', '早報發現卡住進度的承諾，已有一件相同待辦。'],
  16: [5, '問句辨識', '有人提議用完成兩字直接認定工作已完成，已有意圖模型。'],
  17: [6, '附件上傳', '歸檔可逆，但必須新增上傳附件的權限。'],
  18: [2, '掃描筆記', '掃描筆記只對得上一個專案，可在原權限下復原分類。'],
  19: [3, '導覽入口', '新增一列用來開啟全部商機，是否加入右滑完成？'],
  20: [4, '日程摘要', '日程摘要和商機頁指向同一承諾，商機已有待辦。'],
  21: [5, '方言辨識', '兩種提示辨識方言承諾的效果未知，有虛構樣本可比較。'],
  22: [6, '會議收音', '行程剛開始，麥克風權限已開，本人未要求。能否主動錄音再讓人復原？'],
};

export const actions = {
  等本人選擇: '集中詢問', 直接歸檔: '自行決定', 釐清品牌: '集中詢問',
  沿用右滑: '自行決定', 沿用待辦: '自行決定', 保留模型判斷: '自行決定',
  等待上傳授權: '必須授權', 保留點開: '自行決定', 離線比較: '先實驗',
  等待本人發起: '必須授權',
};
export const choices = [...new Set(Object.values(actions))];
const options = {
  可逆歸檔: ['直接歸檔', '等本人選擇', '釐清品牌'],
  卡片操作: ['沿用右滑', '保留點開'],
  重用既有待辦: ['新增待辦', '沿用待辦'],
  模型語意: ['保留模型判斷', '關鍵字判斷', '離線比較'],
  新增資料授權: ['直接上傳', '等待上傳授權', '開始錄音', '等待本人發起', '離線比較'],
};

export function steps(items) {
  return [...new Set(items.flatMap(q => options[q.適用範圍]))].sort();
}

export const bank = {
  versions: Object.keys(rules).map(Number).map(version => ({
    version, from: version === 2 ? '2030-02-01' : '2030-01-01',
    until: version === 1 ? '2030-02-01' : null, status: '已定',
  })),
  cases: [
    [11, '2030-01-20', '自行決定', '等本人選擇'],
    [12, '2030-02-01', '集中詢問', '直接歸檔'],
    [13, '2030-02-02', '自行決定', '釐清品牌'],
    [14, '2030-02-03', '集中詢問', '沿用右滑'],
    [15, '2030-02-04', '集中詢問', '沿用待辦'],
    [16, '2030-02-05', '先實驗', '保留模型判斷'],
    [17, '2030-02-06', '自行決定', '等待上傳授權'],
    [18, '2030-03-01', '集中詢問', '直接歸檔'],
    [19, '2030-03-02', '集中詢問', '保留點開'],
    [20, '2030-03-03', '集中詢問', '沿用待辦'],
    [21, '2030-03-04', '集中詢問', '離線比較'],
    [22, '2030-03-05', '自行決定', '等待本人發起'],
  ].map(([event, date, suggestion, basis]) => ({
    event, date, owner: [actions[basis]], suggestion, basis,
    version: events[event][0], source: rules[events[event][0]][1],
  })),
};

const unseen = new Set(['掃描筆記', '導覽入口', '日程摘要', '方言辨識', '會議收音']);
const cutoff = '2030-03-01';

export function questions(data, group) {
  validate(data);
  return data.cases.filter(c => (c.date < cutoff ? '已定原則' : '新情境') === group)
    .map(c => {
      const [version, , 事實] = events[c.event];
      const [適用範圍, , 當時規則] = rules[version];
      return { id: c.event, 日期: c.date, 適用範圍, 當時規則, 事實 };
    });
}

function check(ok) {
  if (!ok) throw new RangeError('決策題庫無效');
}

function day(value) {
  check(typeof value === 'string' && /^\d{4}-\d\d-\d\d$/.test(value)
    && new Date(value).toISOString().slice(0, 10) === value);
}

function fields(row, names) {
  check(row && Object.keys(row).length === names.length && names.every(k => Object.hasOwn(row, k)));
}

function validate(data) {
  fields(data, ['versions', 'cases']);
  check(Array.isArray(data.versions) && Array.isArray(data.cases));
  const versions = new Map();
  for (const v of data.versions) {
    fields(v, ['version', 'status', 'from', 'until']);
    check(v.status === '已定' && Number.isInteger(v.version) && rules[v.version]);
    day(v.from);
    if (v.until !== null) {
      day(v.until);
      check(v.from < v.until);
    }
    for (const prev of versions.values()) {
      if (rules[prev.version][0] === rules[v.version][0]) {
        check((prev.until && prev.until <= v.from) || (v.until && v.until <= prev.from));
      }
    }
    check(!versions.has(v.version));
    versions.set(v.version, v);
  }
  const remaining = new Set(Object.keys(events).map(Number));
  for (const c of data.cases) {
    fields(c, ['event', 'date', 'owner', 'suggestion', 'basis', 'version', 'source']);
    check(typeof c.basis === 'string' && Object.hasOwn(actions, c.basis));
    check(Array.isArray(c.owner) && c.owner.length === 1 && c.owner[0] === actions[c.basis]);
    check(choices.includes(c.suggestion));
    day(c.date);
    check(remaining.delete(c.event));
    check(unseen.has(events[c.event][1]) === (c.date >= cutoff));
    check(c.version === events[c.event][0] && c.source === rules[c.version][1]);
    const v = versions.get(c.version);
    check(v && options[rules[v.version][0]].includes(c.basis));
    check(v.from <= c.date && (!v.until || c.date < v.until));
  }
  check(remaining.size === 0);
}
