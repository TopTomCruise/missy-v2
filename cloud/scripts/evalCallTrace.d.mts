export interface CallRecord {
  readonly call: number;
  readonly status: number | null;
  readonly ending: string;
  readonly [key: string]: unknown;
}

export function makeCallTracer(options: {
  readonly baseFetch: (url: string, init?: RequestInit) => Promise<Response>;
  readonly secrets: readonly string[];
  readonly inspect?: (content: string) => Record<string, unknown>;
  readonly now?: () => number;
}): {
  readonly fetch: (url: string, init?: RequestInit) => Promise<Response>;
  drain(): CallRecord[];
};
