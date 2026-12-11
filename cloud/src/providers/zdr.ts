/**
 * ZDR（零資料留存）白名單。
 *
 * 規則：STT／LLM client 只能由 `ZdrEndpoint` 建出，而 `ZdrEndpoint` 只能由
 * `approve()` 針對白名單內「endpoint × model × region」三重條件產生。
 * 因此在型別上不可能出現「臨時接一個沒驗證過的供應商」這種寫法。
 *
 * TODO(Tom)：正式 STT／LLM 供應商還沒選。選定後把已確認 ZDR 的
 * endpoint／model／region 由 Tom 逐筆加進 `ZDR_WHITELIST`，不從環境變數讀，
 * 避免部署時用設定繞過白名單。T1 白名單只有假供應商，不會連外。
 */
export type ProviderKind = "stt" | "llm";

export interface ZdrSpec {
  readonly kind: ProviderKind;
  readonly endpoint: string;
  readonly model: string;
  readonly region: string;
}

const ZDR_WHITELIST: readonly ZdrSpec[] = [
  { kind: "stt", endpoint: "https://zdr.invalid/fake-stt", model: "fake-stt-1", region: "local" },
  { kind: "llm", endpoint: "https://zdr.invalid/fake-llm", model: "fake-llm-1", region: "local" },
];

export class ZdrEndpoint {
  readonly kind: ProviderKind;
  readonly endpoint: string;
  readonly model: string;
  readonly region: string;

  private constructor(spec: ZdrSpec) {
    this.kind = spec.kind;
    this.endpoint = spec.endpoint;
    this.model = spec.model;
    this.region = spec.region;
  }

  static approve(spec: ZdrSpec): ZdrEndpoint {
    const allowed = ZDR_WHITELIST.some(
      (entry) =>
        entry.kind === spec.kind &&
        entry.endpoint === spec.endpoint &&
        entry.model === spec.model &&
        entry.region === spec.region,
    );
    if (!allowed) throw new Error(`ZDR 白名單沒有 ${spec.kind}：${spec.endpoint}／${spec.model}／${spec.region}`);
    return new ZdrEndpoint(spec);
  }
}

export function whitelistedSpecs(): readonly ZdrSpec[] {
  return ZDR_WHITELIST;
}
