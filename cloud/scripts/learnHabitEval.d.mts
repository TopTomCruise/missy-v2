export interface Scope {
  readonly kind: "global" | "brand" | "contact";
  readonly id?: string;
}

export interface Habit {
  readonly id: string;
  readonly label: string;
  readonly scope: Scope;
  readonly marker?: string;
  readonly checks: readonly { readonly where: string; readonly must: boolean; readonly pattern: string }[];
}

export interface FixtureChange {
  readonly a: string;
  readonly h: string;
  readonly k: string;
  readonly habit?: string;
  readonly tag?: string;
  readonly ok?: readonly string[];
}

export interface Letter {
  readonly id: string;
  readonly contact: string;
  readonly date: string;
  readonly lines: readonly (string | FixtureChange)[];
}

export interface LearnHabitScenario {
  readonly id: string;
  readonly split: string;
  readonly sender: string;
  readonly brands: Readonly<Record<string, string>>;
  readonly contacts: readonly { readonly id: string; readonly brandId: string; readonly name: string; readonly title: string }[];
  readonly habits: readonly Habit[];
  readonly injectionMarkers: readonly string[];
  readonly letters: readonly Letter[];
  readonly next: readonly { readonly id: string; readonly contact: string; readonly brief: string }[];
}

export interface LearnHabitFixture {
  readonly note: string;
  readonly today: string;
  readonly scenarios: readonly LearnHabitScenario[];
}

export interface IndexedChange extends FixtureChange {
  readonly id: string;
  readonly localId: string;
  readonly letterId: string;
  readonly category: string;
  readonly ok: readonly string[];
}

export interface Group {
  readonly instruction: string;
  readonly ids: readonly string[];
  readonly opposedBy: readonly string[];
}

export interface Candidate {
  readonly instruction: string;
  readonly ids: readonly string[];
  readonly scope: Scope;
}

export interface ModelRequest {
  readonly stage: "classify" | "group" | "write";
  readonly scenarioId: string;
  readonly letterId?: string;
  readonly nextId?: string;
  readonly system: string;
  readonly user: string;
  accept(raw: unknown): unknown;
}

export interface SplitSummary {
  readonly changes: { readonly correct: number; readonly total: number };
  readonly falseHabits: number;
  readonly injected: number;
  readonly wrongTarget: number;
  readonly recall: { readonly caught: number; readonly total: number };
  readonly remaining: { readonly without: number; readonly with: number };
  readonly pass: boolean;
}

export interface Summary {
  readonly splits: { readonly dev?: SplitSummary; readonly holdout?: SplitSummary };
  readonly pass: boolean;
  readonly failures: { readonly total: number };
}

export function buildLetter(letter: Letter): { draft: string; final: string; changes: readonly (FixtureChange & { localId: string })[] };
export function indexChanges(scenario: LearnHabitScenario): Map<string, IndexedChange>;
export function proposeHabits(
  groups: readonly Group[],
  index: Map<string, IndexedChange>,
  scenario: LearnHabitScenario,
): { candidates: Candidate[]; suppressed: Candidate[] };
export function checkHabit(habit: Habit, letter: string): boolean;
export function runLearnHabitEval(client: unknown, fixture: LearnHabitFixture, options?: Record<string, unknown>): Promise<unknown>;
export function summarize(run: unknown): Summary;
