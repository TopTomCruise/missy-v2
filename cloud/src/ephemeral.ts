/**
 * `Ephemeral<T>`：只能在同一段程式執行內用掉的值（原始音訊、完整逐字稿、上游回應）。
 *
 * 為什麼要有這個型別：雲端唯一允許永久保存的是契約裡的結構化狀態；原音與逐字稿正文
 * 一旦被寫進 SQLite 或日誌就無法回收。這裡用三層防線把它擋在儲存邊界外：
 * 1. 型別：私有欄位讓 `Ephemeral` 成為名目型別，`string`／物件都不能冒充，只能 `use()`；
 * 2. 序列化：`toJSON()` 直接拋錯，`JSON.stringify` 不會把正文寫出去；
 * 3. 結構化複製：Durable Object RPC 會把它複製成空物件，正文自然過不去。
 */
export class EphemeralLeakError extends Error {
  constructor(operation: string) {
    super(`禁止把 Ephemeral 值序列化或跨邊界傳遞（${operation}）`);
    this.name = "EphemeralLeakError";
  }
}

export class Ephemeral<T> {
  readonly #value: T;

  private constructor(value: T) {
    this.#value = value;
  }

  static seal<T>(value: T): Ephemeral<T> {
    return new Ephemeral(value);
  }

  /** 唯一出口；呼叫端直接把它交給供應商 client，不保留引用。 */
  use<R>(consumer: (value: T) => R): R {
    return consumer(this.#value);
  }

  toJSON(): never {
    throw new EphemeralLeakError("toJSON");
  }
}
