/**
 * 票 #433：什麼時候讀信。平常靠手機門鈴（#453）；固定時段只是補漏：
 * 早報前、中午、傍晚（台北）。台北沒有日光節約時間，固定位移就夠。
 */
const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const TAIPEI_OFFSET = 8 * HOUR;

/** 早報前那一次；只有它看不在圈子裡的寄件人。早報 06:30 整理。 */
const EARLY = 6 * HOUR;
const SLOTS = [EARLY, 12 * HOUR, 18 * HOUR] as const;

/** 那一次連不上時多久再試、最多再試幾次；之後等下一個時段。 */
export const MAIL_RETRY_MS = 10 * 60_000;
export const MAIL_RETRIES = 2;

/** 寄件備份一封讀失敗這麼多次後，別的信與通知不再等它（它自己照樣重試）。 */
export const SENT_BLOCKING_ATTEMPTS = 3;
const MAX_SENT_RETRY_MS = 6 * HOUR;

/** 寄件備份一封再次讀失敗後隔多久重試：10、10、20、40 分鐘…最長 6 小時（別人最多等它 20 分鐘）。 */
export const sentRetryMs = (failedBefore: number): number =>
  Math.min(MAIL_RETRY_MS * 2 ** Math.max(0, failedBefore - 1), MAX_SENT_RETRY_MS);

const taipeiMidnight = (nowMs: number): number => Math.floor((nowMs + TAIPEI_OFFSET) / DAY) * DAY - TAIPEI_OFFSET;

/** 現在之後的下一個固定時段。 */
export function nextMailSlot(nowMs: number): number {
  const today = taipeiMidnight(nowMs);
  const later = SLOTS.find((slot) => today + slot > nowMs);
  return later === undefined ? today + DAY + EARLY : today + later;
}

/** 最近一次「早報前」的時刻：上次看所有寄件人在這之前，這次就要再看一次。 */
export function lastEarlySlot(nowMs: number): number {
  const today = taipeiMidnight(nowMs) + EARLY;
  return today <= nowMs ? today : today - DAY;
}

/** 早報前那次是不是該看所有寄件人（含陌生人）。 */
export function isEarlyDue(earlyCursorMs: number, nowMs: number): boolean {
  return earlyCursorMs < lastEarlySlot(nowMs);
}
