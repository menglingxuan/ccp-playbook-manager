import * as ui from './ui.js';
import { fieldBadges } from './field-badges.js';

/**
 * Searchable column picker used by the batch comparison.
 *
 * <p>The rows of two batches can be paired by a column of each product, so the dialog needs one picker
 * per side. The field search lives inside the dropdown: clicking the trigger opens a panel holding the
 * search box and the option list. A chosen column stays selected while the search hides it, so typing
 * never changes the comparison silently.
 *
 * @param {Element} host element that receives the markup
 * @param {{label?: string, placeholder?: string, emptyText?: string}} options
 * @returns {{setFields: (fields: Array<object>) => void, value: () => string, label: (key: string) => string, focus: () => void, reset: () => void}}
 */
export function createColumnPicker(host, options = {}) {
  const {
    label = '列',
    placeholder = '搜索列名…',
    emptyText = '先选择对比批次',
  } = options;
  host.innerHTML = `
    <div class="cmp-col">
      <div class="cmp-col-head">
        <span class="cmp-col-label">${ui.escapeHtml(label)}</span>
        <span class="cmp-col-count"></span>
      </div>
      <div class="combo">
        <button type="button" class="combo-trigger" aria-haspopup="listbox" aria-expanded="false" disabled>
          <span class="combo-value"></span>
          ${ui.icon('down', 12)}
        </button>
        <div class="combo-panel" hidden>
          <input class="picker-input combo-search" type="search" autocomplete="off" spellcheck="false"
                 placeholder="${ui.escapeHtml(placeholder)}" aria-label="${ui.escapeHtml(placeholder)}">
          <div class="picker-list combo-list" role="listbox"></div>
        </div>
      </div>
    </div>`;
  const trigger = host.querySelector('.combo-trigger');
  const triggerValue = host.querySelector('.combo-value');
  const panel = host.querySelector('.combo-panel');
  const search = host.querySelector('.combo-search');
  const list = host.querySelector('.combo-list');
  const count = host.querySelector('.cmp-col-count');

  let fields = [];
  let chosen = '';
  let visible = [];
  let active = -1;

  const fieldOf = (key) => fields.find((field) => field.key === key) || null;
  const matches = (field, needle) => (field.header || '').toLowerCase().includes(needle)
    || (field.key || '').toLowerCase().includes(needle);

  const renderTrigger = () => {
    const current = fieldOf(chosen);
    triggerValue.textContent = current ? current.header : (fields.length ? '请选择列…' : emptyText);
    trigger.classList.toggle('placeholder', !current);
    trigger.disabled = !fields.length;
  };

  const renderList = () => {
    const needle = search.value.trim().toLowerCase();
    const filtered = needle ? fields.filter((field) => matches(field, needle)) : [...fields];
    const current = fieldOf(chosen);
    // the current choice stays in the list even while the search hides it
    if (current && !filtered.includes(current)) {
      filtered.unshift(current);
    }
    visible = filtered;
    if (active >= visible.length) {
      active = -1;
    }
    count.textContent = fields.length ? `${visible.length} / ${fields.length}` : '';
    list.innerHTML = visible.length
      ? `<div class="picker-group">${needle ? `匹配 ${visible.length} 列` : `共 ${fields.length} 列`}</div>`
        + visible.map((field, index) => `
          <div class="picker-option ${index === active ? 'active' : ''}${
            current && current.key === field.key ? ' picked' : ''}"
               role="option" data-index="${index}" data-key="${ui.escapeHtml(field.key)}"
               title="${ui.escapeHtml(field.key)}">
            <span class="picker-option-label">${ui.escapeHtml(field.header)}${fieldBadges(field)}</span>
          </div>`).join('')
      : `<div class="picker-empty">${fields.length ? '没有匹配的列' : emptyText}</div>`;
  };

  /** Places the panel under the trigger, or above it when the dialog leaves no room below. */
  const positionPanel = () => {
    const rect = trigger.getBoundingClientRect();
    panel.style.width = `${rect.width}px`;
    panel.style.left = `${Math.max(8, Math.min(rect.left, window.innerWidth - rect.width - 8))}px`;
    // the dialog scrolls, so the panel is fixed to the viewport instead of the trigger box
    const height = panel.offsetHeight;
    const below = window.innerHeight - rect.bottom;
    panel.style.top = below < height + 12 && rect.top > height + 12
      ? `${rect.top - height - 4}px`
      : `${rect.bottom + 4}px`;
  };

  const openPanel = () => {
    if (!fields.length) {
      return;
    }
    panel.hidden = false;
    trigger.setAttribute('aria-expanded', 'true');
    search.value = '';
    active = -1;
    renderList();
    positionPanel();
    window.addEventListener('scroll', positionPanel, true);
    window.addEventListener('resize', positionPanel);
    search.focus();
  };

  const closePanel = () => {
    if (panel.hidden) {
      return;
    }
    panel.hidden = true;
    trigger.setAttribute('aria-expanded', 'false');
    window.removeEventListener('scroll', positionPanel, true);
    window.removeEventListener('resize', positionPanel);
  };

  const pick = (key) => {
    chosen = key;
    renderTrigger();
    closePanel();
    trigger.focus();
  };

  trigger.addEventListener('click', () => {
    if (panel.hidden) {
      openPanel();
    } else {
      closePanel();
    }
  });
  trigger.addEventListener('keydown', (event) => {
    if (event.key === 'ArrowDown' && panel.hidden) {
      event.preventDefault();
      openPanel();
    }
  });
  search.addEventListener('input', () => {
    active = -1;
    renderList();
    positionPanel();
  });
  search.addEventListener('keydown', (event) => {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      if (!visible.length) {
        return;
      }
      event.preventDefault();
      const step = event.key === 'ArrowDown' ? 1 : -1;
      active = (active + step + visible.length) % visible.length;
      renderList();
      const node = list.querySelector(`[data-index="${active}"]`);
      if (node) {
        node.scrollIntoView({ block: 'nearest' });
      }
    } else if (event.key === 'Enter') {
      event.preventDefault();
      if (active >= 0 && visible[active]) {
        pick(visible[active].key);
      }
    } else if (event.key === 'Escape') {
      // the dialog closes on Escape too, so only the panel closes here
      event.stopPropagation();
      closePanel();
      trigger.focus();
    }
  });
  list.addEventListener('click', (event) => {
    const node = event.target.closest('[data-key]');
    if (node) {
      pick(node.dataset.key);
    }
  });
  const onDocumentClick = (event) => {
    if (!host.isConnected) {
      document.removeEventListener('mousedown', onDocumentClick);
      return;
    }
    if (!panel.hidden && !host.contains(event.target)) {
      closePanel();
    }
  };
  document.addEventListener('mousedown', onDocumentClick);

  renderTrigger();
  renderList();

  return {
    setFields(next) {
      fields = (next || []).map((field) => ({
        key: field.key,
        header: field.header || field.key,
      }));
      // a column the new side does not declare cannot stay selected
      if (chosen && !fieldOf(chosen)) {
        chosen = '';
      }
      closePanel();
      renderTrigger();
      renderList();
    },
    value: () => chosen,
    label(key) {
      const field = fieldOf(key);
      return field ? field.header : key;
    },
    focus() {
      openPanel();
      if (panel.hidden) {
        trigger.focus();
      }
    },
    reset() {
      chosen = '';
      closePanel();
      renderTrigger();
      renderList();
    },
  };
}
