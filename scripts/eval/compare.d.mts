export const UNKNOWN: "未測";

export interface CompareBatch {
  readonly id: string;
  readonly cases: readonly { readonly id: string; readonly expect: "act" | "skip" }[];
}

export interface CompareRunResult {
  readonly id: string;
  readonly did: "act" | "skip" | "error" | null | undefined;
  readonly latencyMs?: number | undefined;
  readonly calls?: number | undefined;
  readonly costUsd?: number | string | undefined;
}

export interface CompareRun {
  readonly batchId: string;
  readonly label?: string;
  readonly version?: string;
  readonly quotaInterrupted?: boolean;
  readonly results: readonly CompareRunResult[];
}

export interface CompareSummary {
  readonly label: string;
  readonly version: string;
  readonly tested: number;
  readonly missing: number;
  readonly 答對: string;
  readonly 誤做: number | "未測";
  readonly 漏做: number | "未測";
  readonly 延遲毫秒: number | "未測";
  readonly 呼叫量: number | "未測";
  readonly 成本美元: number | "未測";
}

export interface CompareReport {
  readonly batchId: string;
  readonly baseline: CompareSummary;
  readonly candidate: CompareSummary;
  readonly 品質退步: { readonly 有退步: boolean; readonly 原因: readonly string[] };
  readonly 樣本不足: {
    readonly 不足: boolean;
    readonly 預期題數: number;
    readonly 門檻: number;
    readonly 實測共同題數: number;
    readonly baseline缺測: number;
    readonly candidate缺測: number;
  };
  readonly 額度中斷: { readonly 中斷: boolean; readonly baseline: boolean; readonly candidate: boolean };
  readonly 成本比較: "更便宜" | "更貴" | "持平" | "未測";
  readonly 可選候選: boolean;
  readonly 選型判定: "可採納" | "拒收" | "保留現行" | "未指定";
  readonly 拒收原因: readonly string[];
}

export function compareVersions(options: {
  readonly batch: CompareBatch;
  readonly baseline: CompareRun;
  readonly candidate: CompareRun;
  readonly minSamples?: number;
  readonly selected?: "baseline" | "candidate";
  readonly basis?: string;
}): CompareReport;
