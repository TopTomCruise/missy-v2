interface MeetingEvalValue {
  readonly reply: string;
  readonly actions: readonly {
    readonly action: string;
    readonly draftId?: string;
    readonly displayName?: string;
    readonly brand?: { readonly brandId?: string; readonly brandActionIndex?: number };
  }[];
  readonly points?: readonly { readonly text: string; readonly sources: readonly { readonly draftId?: string; readonly brandId: string }[] }[];
}

export function scoreStep(
  expect: { readonly assign?: { readonly draft: string; readonly brand: string } },
  value: MeetingEvalValue,
): { problems: string[]; wrongAssign: number; leaked: number; missed: number };
