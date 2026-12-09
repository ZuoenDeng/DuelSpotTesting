/**
 * 轻量状态仓库（对应安卓端的 ViewModel + StateFlow）。
 * 面板只读状态、只通过 controller 改状态，避免状态分散。
 */
export class StateStore {
  #state;
  #listeners = new Set();

  constructor(initialState) {
    this.#state = initialState;
  }

  get() {
    return this.#state;
  }

  /** 一层深合并：conn/connection 这类子对象只覆盖传入的字段 */
  patch(patch) {
    const next = { ...this.#state };
    for (const [key, value] of Object.entries(patch)) {
      const current = next[key];
      if (value && typeof value === 'object' && !Array.isArray(value) && current && typeof current === 'object' && !Array.isArray(current)) {
        next[key] = { ...current, ...value };
      } else {
        next[key] = value;
      }
    }
    this.#state = next;
    for (const listener of this.#listeners) listener(next);
  }

  subscribe(listener) {
    this.#listeners.add(listener);
    listener(this.#state);
    return () => this.#listeners.delete(listener);
  }
}
