/**
 * 右侧通信抽屉：容器 + 页签切换。
 * 抽屉内的四个面板由 app.js 组装并注入，互不依赖。
 */
import { $, $$ } from './dom.js';

export class Drawer {
  #root;
  #mask;
  #tabs;
  #panes;
  #onClose;

  constructor({ root, mask, onClose }) {
    this.#root = root;
    this.#mask = mask;
    this.#onClose = onClose;
  }

  mount() {
    this.#tabs = $$('.tab', this.#root);
    this.#panes = $$('.pane', this.#root);
    for (const tab of this.#tabs) {
      tab.addEventListener('click', () => this.setTab(tab.dataset.tab));
    }
    $('#drawerClose', this.#root)?.addEventListener('click', () => this.close());
    this.#mask?.addEventListener('click', () => this.close());
    window.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && this.isOpen) this.close();
    });
  }

  get isOpen() {
    return !this.#root.hidden;
  }

  open(tab = 'connection') {
    this.#root.hidden = false;
    if (this.#mask) this.#mask.hidden = false;
    this.setTab(tab);
  }

  close() {
    this.#root.hidden = true;
    if (this.#mask) this.#mask.hidden = true;
    this.#onClose?.();
  }

  toggle(tab = 'connection') {
    if (this.isOpen) this.close();
    else this.open(tab);
  }

  setTab(tab) {
    for (const node of this.#tabs) node.classList.toggle('active', node.dataset.tab === tab);
    for (const node of this.#panes) node.classList.toggle('active', node.dataset.pane === tab);
    if (tab === 'log' || tab === 'monitor' || tab === 'param') this.openIfClosedQuietly(tab);
  }

  openIfClosedQuietly(tab) {
    if (this.#root.hidden) this.open(tab);
  }
}
