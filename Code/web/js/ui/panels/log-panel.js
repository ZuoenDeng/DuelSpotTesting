/**
 * 日志页：通信原始帧。现场排障时最关键的一页。
 */
import { el, clear, $, setText } from '../dom.js';
import { toHex } from '../../core/utils.js';

const DIR_TEXT = { tx: 'TX', rx: 'RX', err: 'ERR', info: 'INF' };

export class LogPanel {
  #actions;
  #log;
  #refs = {};
  #paused = false;
  #filter = 'all';

  constructor({ actions, log }) {
    this.#actions = actions;
    this.#log = log;
  }

  mount(container) {
    clear(container);
    container.append(
      el('div', { class: 'log-toolbar' },
        el('button', { class: 'btn-sm ghost', id: 'btnLogPause', type: 'button', onclick: () => this.#togglePause() }, '暂停'),
        el('button', { class: 'btn-sm ghost', id: 'btnLogClear', type: 'button', onclick: () => this.#actions.clearLogs() }, '清空'),
        el('button', { class: 'btn-sm ghost', id: 'btnLogCopy', type: 'button', onclick: () => this.#copy() }, '复制'),
        el('span', { class: 'spacer' }),
        el('select', { class: 'btn-sm', id: 'logFilter', style: 'height:32px', onchange: (e) => { this.#filter = e.target.value; this.#renderAll(); } },
          el('option', { value: 'all' }, '全部'),
          el('option', { value: 'tx' }, '仅发送'),
          el('option', { value: 'rx' }, '仅接收'),
          el('option', { value: 'err' }, '仅错误'),
        ),
      ),
      el('div', { class: 'log-list', id: 'logList' }),
    );

    this.#refs = {
      list: $('#logList', container),
      pause: $('#btnLogPause', container),
      filter: $('#logFilter', container),
    };

    this.#log.subscribe((entry) => {
      if (this.#paused) return;
      if (!this.#match(entry)) return;
      this.#appendEntry(entry);
    });
    this.#log.onReset(() => this.#renderAll());
    this.#renderAll();
  }

  #match(entry) {
    if (this.#filter === 'all') return true;
    if (this.#filter === 'err') return entry.dir === 'err';
    return entry.dir === this.#filter;
  }

  #togglePause() {
    this.#paused = !this.#paused;
    setText(this.#refs.pause, this.#paused ? '继续' : '暂停');
    if (!this.#paused) this.#renderAll();
  }

  #renderAll() {
    if (!this.#refs.list) return;
    clear(this.#refs.list);
    const entries = this.#log.items.filter((entry) => this.#match(entry));
    if (entries.length === 0) {
      this.#refs.list.append(el('div', { class: 'log-empty' }, '暂无通信记录。连接后这里的每一帧收发都会显示。'));
      return;
    }
    for (const entry of entries) this.#appendEntry(entry);
  }

  #appendEntry(entry) {
    const list = this.#refs.list;
    if (!list) return;
    if (list.querySelector('.log-empty')) clear(list);
    const time = entry.at instanceof Date
      ? `${String(entry.at.getHours()).padStart(2, '0')}:${String(entry.at.getMinutes()).padStart(2, '0')}:${String(entry.at.getSeconds()).padStart(2, '0')}.${String(entry.at.getMilliseconds()).padStart(3, '0')}`
      : '';
    const line = el('div', { class: `log-line ${entry.dir}` },
      el('span', { class: 't' }, time),
      el('span', { class: 'd' }, DIR_TEXT[entry.dir] ?? '?'),
      entry.hex ? el('span', { class: 'hex' }, entry.hex) : null,
      el('span', { class: 'note' }, entry.note ?? ''),
    );
    list.append(line);
    list.scrollTop = list.scrollHeight;
  }

  async #copy() {
    const entries = this.#log.items.filter((entry) => this.#match(entry));
    const text = entries.map((entry) => {
      const hex = entry.hex ? ` ${entry.hex}` : '';
      return `${entry.dir.toUpperCase()}${hex} ${entry.note ?? ''}`;
    }).join('\n');
    try {
      await navigator.clipboard.writeText(text || toHex(new Uint8Array()));
      this.#actions.toast('日志已复制到剪贴板');
    } catch {
      this.#actions.toast('复制失败：浏览器未授予剪贴板权限');
    }
  }
}
