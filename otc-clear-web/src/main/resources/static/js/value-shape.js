import * as ui from './ui.js';
import {
  FULLWIDTH_CHARS, INVISIBLE_CHARS, PUNCT_CHARS, VALUE_MODES, VALUE_MODE_LABEL, matchesValueFilter,
} from './value-shape-rules.js';

/*
 * Value shapes: the "按值形态" filter of the field lists, shared by the vertical case drawer and the
 * field detail table of the batch console. Both pages show the same select and the same hover
 * popover; the match rules live in value-shape-rules.js so the search parser can share them too.
 */

export { VALUE_MODES, VALUE_MODE_LABEL, matchesValueFilter };

/** Display name of a shape code, or the code itself when it is unknown. */
export function valueModeLabel(mode) {
  return VALUE_MODE_LABEL[mode] || mode;
}

/** Options of the shape select, placeholder included; {@code current} is preselected. */
export function valueModeOptionsHtml(current = '') {
  return ['<option value="">全部值</option>']
    .concat(VALUE_MODES.map(([code, label]) => `<option value="${code}"${
      code === current ? ' selected' : ''}>${ui.escapeHtml(label)}</option>`))
    .join('');
}

/** Visible stand-in for a whitespace character the active filter wants to expose. */
const SPACE_GLYPH = {
  ' ': '·',
  '\t': '→',
  '\n': '¶',
  '\r': '¶',
  '\u00a0': '·',
  '\u3000': '□',
};

/** Tooltip of a whitespace glyph: the character name and its code point. */
function spaceTitle(ch) {
  const code = `U+${ch.codePointAt(0).toString(16).toUpperCase().padStart(4, '0')}`;
  const name = {
    ' ': '空格', '\t': '制表符', '\n': '换行', '\r': '回车', '\u00a0': '不换行空格',
    '\u3000': '全角空格',
  }[ch] || '空白';
  return `${name} ${code}`;
}

/** Name of an invisible character, shown in its tooltip. */
function invisibleName(code) {
  if (code <= 0x1f) {
    return '控制字符';
  }
  if (code === 0x7f) {
    return '删除符';
  }
  if (code >= 0x7f && code <= 0x9f) {
    return '控制字符';
  }
  if (code === 0x200b) {
    return '零宽空格';
  }
  if (code === 0x200c) {
    return '零宽非连接符';
  }
  if (code === 0x200d) {
    return '零宽连接符';
  }
  if (code >= 0x200e && code <= 0x200f) {
    return '书写方向标记';
  }
  if (code === 0x2028 || code === 0x2029) {
    return '行分隔符';
  }
  if (code === 0xfeff) {
    return '字节顺序标记';
  }
  return '不可见字符';
}

/**
 * Renders one value for the hover popover, making the characters the active filter targets visible.
 *
 * <p>This is display only: the stored text keeps its spaces, control characters and full width forms.
 * Without a filter the cell is plain escaped text. An empty value has nothing to mark, so the
 * popover states its length instead of staying blank.
 *
 * @param {string} value cell text as stored
 * @param {string} mode active value filter
 * @returns {string} HTML of the value inside the popover
 */
export function valueHtml(value, mode) {
  const text = String(value ?? '');
  if (!mode) {
    return ui.escapeHtml(text);
  }
  if (!text) {
    return '<span class="vis-empty">∅ 空字符串（长度 0）</span>';
  }
  const chars = Array.from(text);
  const allWhitespace = mode === 'blank';
  const edges = mode === 'trim';
  const tab = mode === 'tab';
  const newline = mode === 'newline';
  const invisible = mode === 'invisible';
  const punct = mode === 'punct';
  const wide = mode === 'fullwidth';
  // the body of a trimmed value: everything outside it is a leading or trailing blank
  let from = 0;
  let to = chars.length - 1;
  if (edges) {
    while (from <= to && /\s/.test(chars[from])) {
      from += 1;
    }
    while (to >= from && /\s/.test(chars[to])) {
      to -= 1;
    }
  }
  return chars.map((ch, index) => {
    const edgeBlank = edges && (index < from || index > to);
    if (edgeBlank || (allWhitespace && /\s/.test(ch))
      || (tab && ch === '\t') || (newline && (ch === '\n' || ch === '\r'))) {
      return `<span class="vis-space" title="${ui.escapeHtml(spaceTitle(ch))}">${
        SPACE_GLYPH[ch] || '·'}</span>`;
    }
    if (invisible && INVISIBLE_CHARS.test(ch)) {
      const code = ch.codePointAt(0);
      const hex = code.toString(16).toUpperCase().padStart(4, '0');
      return `<span class="vis-char" title="${ui.escapeHtml(`${invisibleName(code)} U+${hex}`)}">U+${
        hex}</span>`;
    }
    if (punct && PUNCT_CHARS.test(ch)) {
      return `<span class="vis-punct">${ui.escapeHtml(ch)}</span>`;
    }
    if (wide && FULLWIDTH_CHARS.test(ch)) {
      return `<span class="vis-wide">${ui.escapeHtml(ch)}</span>`;
    }
    return ui.escapeHtml(ch);
  }).join('');
}

/** The open value popover, or null; one at a time because it always points at the hovered cell. */
let popover = null;

/** Closes the value popover; pages call this when their rows are rebuilt or scroll away. */
export function hideValuePopover() {
  if (popover) {
    popover.remove();
    popover = null;
  }
}

/**
 * Opens the popover that draws the characters the active shape filter targets.
 *
 * <p>The cell itself keeps the stored text, so the marks never hide or move the real value: they
 * live in a small panel under the cell. An empty value has nothing to mark, but the popover still
 * answers the hover with its length.
 *
 * @param {Element} cell hovered cell, its text content is the stored value
 * @param {string} mode active shape filter
 * @param {string} header field name shown in the popover title
 */
function showValuePopover(cell, mode, header) {
  const text = cell.textContent;
  // only these two shapes can hit an empty value, every other filter leaves nothing to show
  if (!text && mode !== 'empty' && mode !== 'blank') {
    hideValuePopover();
    return;
  }
  hideValuePopover();
  const box = document.createElement('div');
  box.className = 'vval-pop';
  box.innerHTML = `<div class="vval-pop-head">${
    ui.escapeHtml(`${header ? `${header} · ` : ''}${valueModeLabel(mode)}`)}</div>
    <div class="vval-pop-body">${valueHtml(text, mode)}</div>`;
  document.body.appendChild(box);
  const rect = cell.getBoundingClientRect();
  const left = Math.max(8, Math.min(rect.left, window.innerWidth - box.offsetWidth - 8));
  const below = rect.bottom + 6;
  const top = below + box.offsetHeight > window.innerHeight - 8
    ? Math.max(8, rect.top - box.offsetHeight - 6) : below;
  box.style.left = `${left}px`;
  box.style.top = `${top}px`;
  popover = box;
}

/**
 * Makes the cells of a field list open the shape popover on hover.
 *
 * <p>The cells get the {@code popable} class, which also draws the {@code ∅} mark of an empty value
 * so a filtered list never shows an unclickable blank.
 *
 * @param {Element[]} cells value cells of the rendered rows
 * @param {string} mode active shape filter; without one no cell is bound
 * @param {function(Element): string} [headerOf] field name of a cell, for the popover title
 */
export function bindValueShapeHover(cells, mode, headerOf) {
  hideValuePopover();
  if (!mode) {
    return;
  }
  cells.forEach((cell) => {
    cell.classList.add('popable');
    cell.addEventListener('mouseenter', () => {
      showValuePopover(cell, mode, headerOf ? headerOf(cell) : '');
    });
    cell.addEventListener('mouseleave', hideValuePopover);
  });
}
