/**
 * 参数页：按参数号读取（第一步只读），并给出手册参数目录。
 * 写参数与“保存/复位/故障复位”等动作在后续步骤接入。
 */
import { el, clear, $, setText, setDisabled } from '../dom.js';
import { PARAM_CATALOG } from '../../driver/cl257r-registers.js';

export class ParamPanel {
  #actions;
  #toast;
  #refs = {};
  #values = new Map();
  #search = '';
  #rows = new Map();

  constructor({ actions, toast }) {
    this.#actions = actions;
    this.#toast = toast;
  }

  mount(container) {
    clear(container);
    container.append(
      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '按参数号读取'),
        el('div', { class: 'btn-row' },
          el('input', {
            id: 'paramQuery', class: 'btn-sm', style: 'height:32px;width:150px;padding:0 10px;font-family:inherit',
            placeholder: 'P0B-12 或 0x0B12', value: 'P0B-07',
          }),
          el('button', { class: 'btn-sm primary', id: 'btnParamRead', type: 'button', onclick: () => this.#readQuery() }, '读取'),
        ),
        el('div', { class: 'hint-text', id: 'paramResult', style: 'margin-top:8px' }, '支持 P0B-12 / 0B-12 / 0x0B12 三种写法；32 位参数自动读两个字。'),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '手册参数目录'),
        el('div', { class: 'btn-row', style: 'margin-bottom:8px' },
          el('input', {
            id: 'paramSearch', class: 'btn-sm', style: 'height:32px;width:100%;padding:0 10px;font-family:inherit',
            placeholder: '搜索参数号 / 名称，例如 位置、P10',
            oninput: (event) => { this.#search = event.target.value.trim().toLowerCase(); this.#renderTable(); },
          }),
        ),
        el('div', { id: 'paramTable' }),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'hint-text' },
          el('div', {}, '读参数不会改变驱动器状态；', el('b', {}, '写参数、保存参数（P0D-02）、故障复位（P0D-03）、位置清零（P0D-04）'), ' 将在第二步随运动控制一起开放，并加二次确认。'),
        ),
      ),
    );

    this.#refs = {
      query: $('#paramQuery', container),
      result: $('#paramResult', container),
      table: $('#paramTable', container),
    };
    this.#renderTable();
  }

  async #readQuery() {
    const text = this.#refs.query?.value?.trim();
    if (!text) return;
    const result = await this.#actions.readParam(text);
    if (!result) return;
    setText(this.#refs.result,
      `${result.code}（${result.addrText}，${result.width} 位）= ${result.value}` +
      (result.unit ? ` ${result.unit}` : '') +
      (result.name ? `　${result.name}` : ''));
  }

  #renderTable() {
    const container = this.#refs.table;
    if (!container) return;
    clear(container);
    this.#rows.clear();

    const rows = PARAM_CATALOG.filter((item) => {
      if (!this.#search) return true;
      return item.code.toLowerCase().includes(this.#search) || item.name.toLowerCase().includes(this.#search);
    });

    if (rows.length === 0) {
      container.append(el('div', { class: 'hint-text' }, '没有匹配的参数。'));
      return;
    }

    const table = el('table', { class: 'mini-table' },
      el('colgroup', {},
        el('col', { style: 'width:64px' }),
        el('col', {}),
        el('col', { style: 'width:64px' }),
        el('col', { style: 'width:88px' }),
        el('col', { style: 'width:40px' }),
      ),
      el('thead', {}, el('tr', {},
        el('th', {}, '参数号'),
        el('th', {}, '名称'),
        el('th', {}, '地址'),
        el('th', { style: 'text-align:right' }, '当前值'),
        el('th', {}, ''),
      )),
    );
    const tbody = el('tbody');
    for (const item of rows) {
      const valueCell = el('td', { class: 'num' }, this.#values.get(item.code) ?? '—');
      const row = el('tr', {},
        el('td', {}, item.code),
        el('td', {}, `${item.name}${item.access === 'RO' ? '（只读）' : ''}`),
        el('td', {}, `0x${item.addr.toString(16).toUpperCase().padStart(4, '0')}`),
        valueCell,
        el('td', {}, el('button', {
          class: 'btn-sm ghost', type: 'button', style: 'height:26px;padding:0 8px;font-size:11px',
          onclick: async () => {
            const result = await this.#actions.readParam(item.code);
            if (!result) return;
            this.#values.set(item.code, `${result.value}${item.unit ? ` ${item.unit}` : ''}`);
            valueCell.textContent = `${result.value}${item.unit ? ` ${item.unit}` : ''}`;
          },
        }, '读')),
      );
      this.#rows.set(item.code, { row, valueCell, item });
      tbody.append(row);
    }
    table.append(tbody);
    container.append(table);
  }
}
