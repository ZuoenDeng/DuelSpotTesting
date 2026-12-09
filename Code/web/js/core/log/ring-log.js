/**
 * 环形缓冲日志：固定容量，供“通信日志”页展示。
 * 条目结构：{ at: Date, dir: 'tx'|'rx'|'err'|'info', text: string, hex?: string, rttMs?: number }
 */
export class RingLog {
  #items = [];
  #capacity;
  #listeners = new Set();
  #resets = new Set();

  constructor(capacity = 500) {
    this.#capacity = capacity;
  }

  get items() {
    return this.#items.slice();
  }

  append(entry) {
    const item = { at: entry.at ?? new Date(), ...entry };
    this.#items.push(item);
    if (this.#items.length > this.#capacity) this.#items.shift();
    for (const listener of this.#listeners) listener(item);
    return item;
  }

  clear() {
    this.#items = [];
    this.#notifyReset();
  }

  subscribe(listener) {
    this.#listeners.add(listener);
    return () => this.#listeners.delete(listener);
  }

  onReset(listener) {
    this.#resets.add(listener);
    return () => this.#resets.delete(listener);
  }

  #notifyReset() {
    for (const listener of this.#resets) listener();
  }
}
