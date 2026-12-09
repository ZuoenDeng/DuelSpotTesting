/**
 * 轻量弹窗（用于「某从机失联」的提示与处置）。
 * 不依赖任何框架，挂在 #app 上，跟随画布缩放。
 */
import { el, clear } from './dom.js';

export class Modal {
  #root = null;
  #mask = null;
  #card = null;
  #actionsEl = null;

  constructor(container) {
    this.#container = container;
  }

  #container;

  mount() {
    if (this.#mask) return;
    this.#mask = el('div', { class: 'modal-mask', hidden: true });
    this.#card = el('div', { class: 'modal-card' });
    this.#mask.append(this.#card);
    this.#mask.addEventListener('click', (event) => {
      if (event.target === this.#mask) this.hide();
    });
    this.#container.append(this.#mask);
  }

  get isOpen() {
    return this.#mask ? !this.#mask.hidden : false;
  }

  /**
   * @param {object} options
   * @param {string} options.title
   * @param {string} [options.message]
   * @param {Array<{text:string, tone?:string, tip?:string}>} [options.items]
   * @param {Array<{label:string, primary?:boolean, danger?:boolean, onClick:Function}>} [options.actions]
   */
  show({ title, message = '', items = [], actions = [] }) {
    this.mount();
    const children = [el('div', { class: 'modal-title' }, title)];
    if (message) children.push(el('div', { class: 'modal-message' }, message));

    if (items.length) {
      const list = el('div', { class: 'modal-items' });
      for (const item of items) {
        list.append(
          el('div', { class: `modal-item ${item.tone ?? ''}` },
            el('div', { class: 'modal-item-title' }, item.text),
            item.tip ? el('div', { class: 'modal-item-tip' }, item.tip) : null,
          ),
        );
      }
      children.push(list);
    }

    const actionsEl = el('div', { class: 'modal-actions' });
    for (const action of actions) {
      actionsEl.append(el('button', {
        class: `btn-sm ${action.primary ? 'primary' : ''} ${action.danger ? 'danger' : ''}`,
        type: 'button',
        onclick: () => {
          this.hide();
          action.onClick?.();
        },
      }, action.label));
    }
    children.push(actionsEl);

    this.#card.replaceChildren(...children);
    this.#mask.hidden = false;
  }

  hide() {
    if (this.#mask) this.#mask.hidden = true;
  }
}
