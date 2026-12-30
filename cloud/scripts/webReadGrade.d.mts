export function gradeCase(
  expect: { readonly kind: string; readonly mustContain?: readonly string[]; readonly wrongGuess?: boolean },
  plan: { readonly reply?: string; readonly notes?: string; readonly actions: readonly { readonly action: string }[] } | null,
  uses: { readonly fetched: number; readonly use: string | null },
  stubbed: boolean,
): string[];
