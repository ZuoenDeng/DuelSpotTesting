/**
 * 极简 DOM 辅助（不引入任何框架，方便后续原样翻到 Compose）。
 */
export const $ = (selector, root = document) => root.querySelector(selector);
export const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector));

export function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props ?? {})) {
    if (value === null || value === undefined || value === false) continue;
    if (key === 'class') node.className = value;
    else if (key === 'text') node.textContent = value;
    else if (key === 'html') node.innerHTML = value;
    else if (key === 'dataset') Object.assign(node.dataset, value);
    else if (key.startsWith('on') && typeof value === 'function') node.addEventListener(key.slice(2).toLowerCase(), value);
    else node.setAttribute(key, value === true ? '' : String(value));
  }
  for (const child of children.flat(Infinity)) {
    if (child === null || child === undefined || child === false) continue;
    node.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return node;
}

export function clear(node) {
  while (node && node.firstChild) node.removeChild(node.firstChild);
}

export function setText(node, text) {
  if (!node) return;
  const next = String(text ?? '');
  if (node.textContent !== next) node.textContent = next;
}

export function setClass(node, className, enabled) {
  if (node) node.classList.toggle(className, !!enabled);
}

export function setDisabled(node, disabled) {
  if (node) node.disabled = !!disabled;
}

/** 只在用户没在输入时写回 input / select 的值 */
export function syncInput(node, value) {
  if (!node || node === document.activeElement) return;
  const next = String(value ?? '');
  if (node.value !== next) node.value = next;
}

export function formatClock(date = new Date()) {
  const p = (n) => String(n).padStart(2, '0');
  return `${p(date.getHours())}:${p(date.getMinutes())}:${p(date.getSeconds())}`;
}

export function formatDateTime(date = new Date()) {
  const p = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${p(date.getMonth() + 1)}-${p(date.getDate())} ` +
    `${p(date.getHours())}:${p(date.getMinutes())}:${p(date.getSeconds())}`;
}

export function pad0(value, width) {
  return String(value).padStart(width, '0');
}
