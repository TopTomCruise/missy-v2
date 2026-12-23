// SQLite 列的嚴格讀法：欄位型別不對就丟錯，不默默轉型。
import type { JsonValue } from "@bufbuild/protobuf";

type Row = Record<string, unknown>;

export function num(row: unknown, key: string): number {
  const value = (row as Row)[key];
  if (typeof value !== "number") throw new Error(`SQLite 欄位 ${key} 不是整數`);
  return value;
}

export function text(row: unknown, key: string): string {
  const value = (row as Row)[key];
  if (typeof value !== "string") throw new Error(`SQLite 欄位 ${key} 不是字串`);
  return value;
}

export function maybeNum(row: unknown, key: string): number | null {
  const value = (row as Row)[key];
  return typeof value === "number" ? value : null;
}

export function maybeText(row: unknown, key: string): string | null {
  const value = (row as Row)[key];
  return typeof value === "string" ? value : null;
}

export function jsonArray(raw: string): JsonValue[] {
  const parsed = JSON.parse(raw) as JsonValue;
  if (!Array.isArray(parsed)) throw new Error("SQLite 欄位不是 JSON 陣列");
  return parsed;
}
