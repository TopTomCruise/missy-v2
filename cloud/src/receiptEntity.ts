/** 回執內文裡的實體 id：純回執在頂層，DealMutationResult 包在 receipt 裡。 */
export function receiptEntityId(receiptJson: string): string | null {
  try {
    const root = JSON.parse(receiptJson) as Record<string, unknown>;
    const inner = root["receipt"];
    const holder = typeof inner === "object" && inner !== null ? (inner as Record<string, unknown>) : root;
    const mutation = holder["mutation"];
    if (typeof mutation !== "object" || mutation === null) return null;
    const entityId = (mutation as Record<string, unknown>)["entityId"];
    return typeof entityId === "string" ? entityId : null;
  } catch {
    return null;
  }
}
