/**
 * 极简事件总线：核心层对外只暴露事件，不依赖任何 UI。
 */
export class EventBus {
  #handlers = new Map();

  on(event, handler) {
    if (!this.#handlers.has(event)) this.#handlers.set(event, new Set());
    this.#handlers.get(event).add(handler);
    return () => this.off(event, handler);
  }

  off(event, handler) {
    this.#handlers.get(event)?.delete(handler);
  }

  emit(event, payload) {
    const set = this.#handlers.get(event);
    if (!set) return;
    for (const handler of set) {
      try {
        handler(payload);
      } catch (err) {
        // 单个订阅者异常不应影响通信主流程
        console.error(`[EventBus] 处理 ${event} 事件失败`, err);
      }
    }
  }

  clear() {
    this.#handlers.clear();
  }
}
