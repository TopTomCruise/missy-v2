// 商機的寫入端點（預期成交日、推進清單）共用的回執與交易介面。
import type { MutationRef } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import type { DealId } from "./ids";
import type { SqlExecutor } from "./migrations";

/** Durable Object 提供的回執與交易；寫入模組不碰它的私有狀態。 */
export interface DealWriteHost<Operation extends string> {
  readonly sql: SqlExecutor;
  replay(operation: Operation, mutation: MutationRef): string | null;
  save(operation: Operation, mutation: MutationRef, json: string): string;
  receipt(mutation: MutationRef, applied: boolean, revision: number): string;
  dealExists(dealId: DealId): boolean;
  transaction(run: () => string): string;
}
