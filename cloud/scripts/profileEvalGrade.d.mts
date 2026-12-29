export {};
export function profileProblems(
  expect: Record<string, unknown>,
  current: { company: string; sells: string; target: string; other: string },
  plan: { reply: string; actions: readonly { action: string; changes?: readonly { key: string; value: string }[] }[] } | null,
  seen?: string,
): string[];
