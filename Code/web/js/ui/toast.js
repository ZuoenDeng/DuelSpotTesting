/**
 * 轻提示（toast），替代 alert，避免打断操作。
 */
export class Toast {
  #el;
  #timer = null;

  constructor(element) {
    this.#el = element;
  }

  show(message, { duration = 2200 } = {}) {
    if (!this.#el) return;
    this.#el.textContent = message;
    this.#el.classList.add('show');
    clearTimeout(this.#timer);
    this.#timer = setTimeout(() => this.#el.classList.remove('show'), duration);
  }
}
