/** 回執內文裡的實體 id：純回執在頂層，DealMutationResult 包在 receipt 裡，追蹤回執在 watchId 或 watch.brandId。 */
export function receiptEntityId(receiptJson: string): string | null {
  try {
    const root = JSON.parse(receiptJson) as Record<string, unknown>;
    const inner = root["receipt"];
    const holder = typeof inner === "object" && inner !== null ? (inner as Record<string, unknown>) : root;
    const mutation = holder["mutation"];
    if (typeof mutation === "object" && mutation !== null) {
      const entityId = (mutation as Record<string, unknown>)["entityId"];
      if (typeof entityId === "string") return entityId;
    }
    if (typeof root["watchId"] === "string") return root["watchId"];
    const watch = root["watch"];
    if (typeof watch === "object" && watch !== null && typeof (watch as Record<string, unknown>)["brandId"] === "string") {
      return (watch as Record<string, unknown>)["brandId"] as string;
    }
    return null;
  } catch {
    return null;
  }
}
