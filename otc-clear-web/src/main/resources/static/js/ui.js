/** DOM helpers, icons, i18n, formatting, badges, modal, pagination and shell wiring shared by all pages. */
import { context, get } from './api.js';

export function escapeHtml(value) {
  if (value === null || value === undefined) {
    return '';
  }
  return String(value)
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;');
}

export function byId(id) {
  return document.getElementById(id);
}

export function on(id, event, handler) {
  const node = byId(id);
  if (node) {
    node.addEventListener(event, handler);
  }
}

export function setHtml(id, html) {
  const node = byId(id);
  if (node) {
    node.innerHTML = html;
  }
}

/**
 * Delays a call until the caller stops firing for {@code delay} milliseconds.
 *
 * <p>One implementation for every search box and filter: the pages used to carry eight copies with
 * different delays, so the same interaction felt different per page.
 */
export function debounce(fn, delay = 220) {
  let timer = 0;
  return function debounced(...args) {
    clearTimeout(timer);
    timer = setTimeout(() => fn.apply(this, args), delay);
  };
}

// --------------------------------------------------------------- request order

/**
 * Guards a load function against out-of-order responses.
 *
 * <p>Every call returns a token check: only the newest request may render, so switching filters or
 * batches quickly never shows the result of an older request.
 */
export function sequence() {
  let current = 0;
  return {
    next() {
      current += 1;
      const token = current;
      return () => token === current;
    },
  };
}

/**
 * Shows a loading placeholder in a table body or a plain container.
 *
 * <p>Without it the first paint of a slow list looks like an empty result, which reads as "no data".
 *
 * @param {string} id      container id
 * @param {number} columns column count when the container is a tbody
 */
export function markLoading(id, columns = 1) {
  const node = byId(id);
  if (!node) {
    return;
  }
  if (node.tagName === 'TBODY') {
    node.innerHTML = `<tr class="loading-row"><td colspan="${columns}">`
      + `<span class="spinner" aria-hidden="true"></span> ${escapeHtml('加载中…')}</td></tr>`;
    return;
  }
  node.innerHTML = `<div class="loading-row"><span class="spinner" aria-hidden="true"></span> ${
    escapeHtml('加载中…')}</div>`;
}

// ----------------------------------------------------------------------- i18n

const I18N_KEY = 'otc.i18n';
let messages = null;
let activeLocale = 'zh-CN';

/** Loads the message bundle of the active locale once per page. */
export async function loadMessages() {
  if (messages) {
    return messages;
  }
  try {
    const bundle = await get('/api/i18n');
    messages = bundle.messages || {};
    activeLocale = bundle.locale || 'zh-CN';
  } catch (error) {
    messages = {};
  }
  return messages;
}

export function locale() {
  return activeLocale;
}

/** Translates a key; `{0}`, `{1}` … placeholders are replaced by the extra arguments. */
export function t(key, ...args) {
  const raw = messages && messages[key] !== undefined ? messages[key] : key;
  if (!args.length) {
    return raw;
  }
  return raw.replace(/\{(\d+)\}/g, (match, index) => {
    const value = args[Number(index)];
    return value === undefined || value === null ? match : String(value);
  });
}

/** Applies `data-i18n`, `data-i18n-title` and `data-i18n-placeholder` inside the given root. */
export function applyI18n(root = document) {
  root.querySelectorAll('[data-i18n]').forEach((node) => {
    const text = t(node.dataset.i18n);
    if (text !== node.dataset.i18n) {
      node.textContent = text;
    }
  });
  root.querySelectorAll('[data-i18n-title]').forEach((node) => {
    node.title = t(node.dataset.i18nTitle);
  });
  root.querySelectorAll('[data-i18n-placeholder]').forEach((node) => {
    node.placeholder = t(node.dataset.i18nPlaceholder);
  });
}

const LANG_COOKIE = 'lang';
const LANG_LABELS = { 'zh-CN': 'zh-CN', 'zh-HK': 'zh-HK', en: 'en' };

/** Normalizes a locale tag to one of the three supported codes. */
export function normalizeLocale(value) {
  if (!value) {
    return 'zh-CN';
  }
  if (LANG_LABELS[value]) {
    return value;
  }
  const lower = String(value).toLowerCase();
  if (lower.startsWith('zh-hk') || lower.startsWith('zh_hk') || lower.startsWith('zh-hant')) {
    return 'zh-HK';
  }
  if (lower.startsWith('zh')) {
    return 'zh-CN';
  }
  return 'en';
}

export function setLocale(code) {
  const value = normalizeLocale(code);
  document.cookie = `${LANG_COOKIE}=${value}; path=/; max-age=31536000; samesite=lax`;
  window.location.reload();
}

// ---------------------------------------------------------------------- icons

/**
 * Chinese names of the value types a field row can carry, shared by the batch console and the case
 * drawer so a type is called the same thing everywhere.
 */
export const TYPE_LABELS = {
  TEXT: '文本',
  INTEGER: '整数',
  DECIMAL: '数值',
  DATE: '日期',
  TIME: '时间',
  DATETIME: '日期时间',
  TIMESTAMP: '秒/毫秒数',
  BOOLEAN: '布尔',
  ENUM: '枚举',
};

/**
 * Display name of a value type: the known ones get a Chinese name, anything else is shown as stored.
 *
 * @param {string} value value type code of a field, e.g. {@code TIMESTAMP}
 * @returns {string} label for the UI
 */
export function typeLabel(value) {
  if (!value) {
    return '';
  }
  return TYPE_LABELS[value] || value;
}

const ICONS = {
  plus: 'M8 3v10M3 8h10',
  edit: 'M2.5 13.5l.9-3.2 7-7 2.3 2.3-7 7-3.2.9zM10.2 3.6l2.2 2.2',
  trash: 'M3 4.5h10M6.4 4.5V2.9h3.2v1.6M4.6 4.5l.6 8.6h5.6l.6-8.6',
  up: 'M4.5 9.8L8 6.2l3.5 3.6',
  down: 'M4.5 6.2L8 9.8l3.5-3.6',
  search: 'M7 11.5a4.5 4.5 0 1 0 0-9 4.5 4.5 0 0 0 0 9zM10.4 10.4L13.6 13.6',
  sync: 'M13.2 8a5.2 5.2 0 1 1-1.6-3.7M13.2 2.4V5.2h-2.8',
  reset: 'M2.8 8a5.2 5.2 0 1 0 1.6-3.7M2.8 2.4V5.2h2.8',
  filter: 'M2.5 4h11M4.8 8h6.4M6.8 12h2.4',
  close: 'M4 4l8 8M12 4l-8 8',
  expand: 'M6 3.5L10.5 8L6 12.5',
  goto: 'M6.2 3.2h6.6v6.6M12.8 3.2L3.4 12.6',
  globe: 'M8 14A6 6 0 1 0 8 2a6 6 0 0 0 0 12zM2.4 6h11.2M2.4 10h11.2M8 2c1.7 1.8 2.6 3.8 2.6 6S9.7 12.2 8 14c-1.7-1.8-2.6-3.8-2.6-6S6.3 3.8 8 2z',
  layers: 'M8 2.2l5.4 2.8L8 7.8 2.6 5 8 2.2zM2.6 8L8 10.8 13.4 8M2.6 11L8 13.8l5.4-2.8',
  list: 'M5.5 4.2h8M5.5 8h8M5.5 11.8h8M2.6 4.2h.01M2.6 8h.01M2.6 11.8h.01',
  lock: 'M4.6 7.2V5.4a3.4 3.4 0 0 1 6.8 0v1.8M3.6 7.2h8.8v5.4a1 1 0 0 1-1 1H4.6a1 1 0 0 1-1-1V7.2z',
  unlock: 'M4.6 7.2V5.4a3.4 3.4 0 0 1 6.6-1.1M3.6 7.2h8.8v5.4a1 1 0 0 1-1 1H4.6a1 1 0 0 1-1-1V7.2z',
  grip: 'M6 3.6h.01M6 8h.01M6 12.4h.01M10 3.6h.01M10 8h.01M10 12.4h.01',
  upload: 'M8 10.6V2.8M4.9 5.9L8 2.8l3.1 3.1M2.8 10.4v1.4a1 1 0 0 0 1 1h8.4a1 1 0 0 0 1-1v-1.4',
  copy: 'M5.6 5.6h7.2v7.2H5.6zM3.2 10.4V3.2h7.2',
  eye: 'M1.8 8s2.4-4.1 6.2-4.1S14.2 8 14.2 8s-2.4 4.1-6.2 4.1S1.8 8 1.8 8zM8 9.8a1.8 1.8 0 1 0 0-3.6 1.8 1.8 0 0 0 0 3.6z',
  download: 'M8 2.6v7.4M4.9 6.9L8 10l3.1-3.1M2.8 12.4h10.4',
  check: 'M3.2 8.3l3.2 3.2 6.4-6.9',
  alert: 'M8 2.8l5.4 9.9H2.6L8 2.8zM8 6.4v2.4M8 10.6h.01',
  slash: 'M4.2 11.8l7.6-7.6',
  diff: 'M2.6 4.4h5.2v5.2H2.6zM8.2 6.4h5.2v5.2H8.2z',
  help: 'M8 14A6 6 0 1 0 8 2a6 6 0 0 0 0 12zM6.1 6.4a1.9 1.9 0 1 1 2.6 1.8c-.5.2-.7.5-.7 1v.3M8 11.5h.01',
  bolt: 'M8.9 1.9L3.9 8.6h3.3L7 14.1l5.1-6.9H8.7l.2-5.3z',
  // quick fields: a bolt over a plus, the "generate fields from the file" action
  'quick-field': 'M10.76 1.2L6.2 6.67H10.3L9.85 10.32L14.41 4.85H10.3ZM1 11.3h5.2M3.6 8.7v5.2',
  folder: 'M2.4 12.4V4.3a1 1 0 0 1 1-1h2.9l1.2 1.6h5.1a1 1 0 0 1 1 1v6.5a1 1 0 0 1-1 1H3.4a1 1 0 0 1-1-1z',
  file: 'M4.2 2.4h4.5l3.1 3.1v8.1H4.2zM8.7 2.4v3.2h3.1M6 8.6h4M6 11h2.6',
  table: 'M2.5 3.4h11v9.2h-11zM2.5 6.6h11M2.5 9.8h11M6.3 3.4v9.2',
  'to-end': 'M2.8 8h7.2M7.4 5.2L10.2 8l-2.8 2.8M12.8 3.2v9.6',
  // open a record in its own page: a sheet with an arrow leaving it
  'open-record': 'M9.2 2.6h4.2v4.2M13.4 2.6L8.1 7.9M11 9.4v3a1 1 0 0 1-1 1H3.6a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1h3.1',
  link: 'M6.2 9.8l3.6-3.6M6.9 4.6l1.2-1.2a2.7 2.7 0 0 1 3.8 3.8l-1.2 1.2M9.1 11.4l-1.2 1.2a2.7 2.7 0 0 1-3.8-3.8l1.2-1.2',
  validate: 'M5.6 3.4H4v10.2h8V3.4h-1.6M5.6 2.4h4.8v2H5.6zM6.2 8.9l1.6 1.6 2.6-3',
  // a stored snapshot: a lid over a box, used for the "loaded archive" indicator
  archive: 'M2.6 5.8h10.8v7.2a1 1 0 0 1-1 1H3.6a1 1 0 0 1-1-1V5.8zM2 2.6h12v3.2H2zM6.4 8.6h3.2',
  // a single case that passed validation: the shield says "checked", the tick says "passed"
  'shield-check': 'M8 2.3l4.5 1.7v3.4c0 2.9-1.9 5.1-4.5 6.2-2.6-1.1-4.5-3.3-4.5-6.2V4L8 2.3zM5.8 7.9l1.6 1.6 2.8-3.1',
  // key field: a bow with a toothed shaft, marks the column that identifies a row
  key: 'M5.5 5.4a2.6 2.6 0 1 0 0 5.2 2.6 2.6 0 0 0 0-5.2zM8.1 8h5.6M10.9 8v2M13.3 8v2',
  // transfer arrows of the custom column picker
  'arrow-right': 'M3.2 8h9.2M8.8 4.4L12.4 8l-3.6 3.6',
  'arrow-left': 'M12.8 8H3.6M7.2 4.4L3.6 8l3.6 3.6',
  // the workbook kept by a formula recalculation: a sheet with a download arrow leaving it
  'download-sheet': 'M4.4 2.6h4.2l2.6 2.6v3.2M8.6 2.6v2.8h2.6M6.2 8h3M6.2 10.2h1.8'
    + 'M11.6 8.8v3.6M9.9 10.7l1.7 1.7 1.7-1.7',
};

/** Returns an inline SVG icon that inherits the current text color. */
export function icon(name, size = 14) {
  const path = ICONS[name] || ICONS.list;
  return `<svg class="ico" width="${size}" height="${size}" viewBox="0 0 16 16" fill="none"
    stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"
    aria-hidden="true" focusable="false"><path d="${path}"/></svg>`;
}

/** Builds an icon-only button with a tooltip and an accessible name. */
export function iconButton(name, title, extraClass = '', attrs = '') {
  const label = escapeHtml(title);
  return `<button type="button" class="icon-btn ${extraClass}" title="${label}" aria-label="${label}" ${attrs}>${icon(name)}</button>`;
}

/** Builds an icon-only link with a tooltip and an accessible name. */
export function iconLink(name, href, title, extraClass = '', attrs = '') {
  const label = escapeHtml(title);
  return `<a class="icon-btn ${extraClass}" href="${escapeHtml(href)}" title="${label}" aria-label="${label}" ${attrs}>${icon(name)}</a>`;
}

// -------------------------------------------------------------------- statuses

const STATUS_KEYS = {
  PENDING: '待处理',
  RUNNING: '进行中',
  SUCCEEDED: '成功',
  PARTIAL: '部分成功',
  FAILED: '失败',
  DELETED: '已删除',
  DISPATCHED: '已派发',
  STOPPED: '已停止',
  UNKNOWN: '未知',
  IMPORTED: '已导入',
  DISCOVERED: '已发现',
  SKIPPED: '已跳过',
  COMPLETED: '已完成',
  ACTIVE: '有效',
  ENABLED: '启用',
  DISABLED: '停用',
};

export function statusLabel(status) {
  if (!status) {
    return '';
  }
  const key = `status.${status}`;
  const text = t(key);
  return text === key ? STATUS_KEYS[status] || status : text;
}

export function statusBadge(status) {
  return `<span class="badge ${statusTone(status)}">${escapeHtml(statusLabel(status))}</span>`;
}

/** Compact status indicator: only the state icon, the label lives in the tooltip. */
export function statusTag(status) {
  const label = escapeHtml(statusLabel(status));
  const tone = statusTone(status);
  const glyph = tone === 'pass' ? 'check' : tone === 'muted' ? 'slash' : 'alert';
  return `<span class="status-tag ${tone}" title="${label}" aria-label="${label}" role="img">${
    icon(glyph, 11)}</span>`;
}

/** Colour tone of one status, shared by the badges and the icon only indicators. */
export function statusTone(status) {
  return {
    SUCCEEDED: 'pass',
    PARTIAL: 'warn',
    FAILED: 'fail',
    DELETED: 'muted',
    RUNNING: 'info',
    PENDING: 'muted',
    DISPATCHED: 'info',
    STOPPED: 'warn',
    UNKNOWN: 'warn',
    IMPORTED: 'pass',
    DISCOVERED: 'info',
    SKIPPED: 'muted',
    COMPLETED: 'pass',
    ACTIVE: 'pass',
    ENABLED: 'pass',
    DISABLED: 'muted',
  }[status] || 'muted';
}

export function issueLevelBadge(level) {
  const tone = level === 'ERROR' ? 'fail' : level === 'WARN' ? 'warn' : 'info';
  return `<span class="badge ${tone}">${escapeHtml(level)}</span>`;
}

// ---------------------------------------------------------------------- toast

export function toast(message, type = 'info') {
  const host = byId('toastHost');
  if (!host) {
    return;
  }
  // callers use both error/ok and bad/warn; normalise so a failure never looks like a plain note
  const tone = type === 'bad' ? 'error' : type;
  const node = document.createElement('div');
  node.className = `toast ${tone}`;
  node.textContent = message;
  host.appendChild(node);
  setTimeout(() => node.remove(), tone === 'error' ? 7000 : 3500);
}

export function showError(error) {
  toast(error && error.message ? error.message : String(error), 'error');
}

export function bytes(size) {
  if (!size) {
    return '0 B';
  }
  const units = ['B', 'KB', 'MB', 'GB'];
  let value = size;
  let index = 0;
  while (value >= 1024 && index < units.length - 1) {
    value /= 1024;
    index += 1;
  }
  return `${value.toFixed(index === 0 ? 0 : 1)} ${units[index]}`;
}

/** Renders a pagination bar into the container. */
export function renderPager(containerId, page, totalPages, total, onGo) {
  const container = byId(containerId);
  if (!container) {
    return;
  }
  if (!totalPages || totalPages <= 1) {
    container.innerHTML = `<span class="pg-info">共 ${total} 条</span>`;
    return;
  }
  const buttons = [];
  const pushPage = (number) => {
    buttons.push(`<button class="pg ${number === page ? 'cur' : ''}" data-page="${number}">${number}</button>`);
  };
  buttons.push(`<button class="pg" data-page="${page - 1}" ${page <= 1 ? 'disabled' : ''}>‹</button>`);
  const windowStart = Math.max(1, page - 2);
  const windowEnd = Math.min(totalPages, windowStart + 4);
  if (windowStart > 1) {
    pushPage(1);
    if (windowStart > 2) {
      buttons.push('<span class="pg-info">…</span>');
    }
  }
  for (let number = windowStart; number <= windowEnd; number += 1) {
    pushPage(number);
  }
  if (windowEnd < totalPages) {
    if (windowEnd < totalPages - 1) {
      buttons.push('<span class="pg-info">…</span>');
    }
    pushPage(totalPages);
  }
  buttons.push(`<button class="pg" data-page="${page + 1}" ${page >= totalPages ? 'disabled' : ''}>›</button>`);
  buttons.push(`<span class="pg-info">共 ${total} 条</span>`);
  container.innerHTML = buttons.join('');
  container.querySelectorAll('button[data-page]').forEach((button) => {
    button.addEventListener('click', () => {
      const target = Number(button.dataset.page);
      if (target >= 1 && target <= totalPages && target !== page) {
        onGo(target);
      }
    });
  });
}

// ---------------------------------------------------------------------- modal

/** Opens a side drawer with the shared close behaviour (Esc, backdrop click, focus restore). */
export function openDrawer(options) {
  const host = byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  const wide = options.wide ? ' wide' : '';
  const tools = options.toolsHtml
    ? `<div class="drawer-tools v-toolbar">${options.toolsHtml}</div>` : '';
  const foot = options.footerHtml
    ? `<div class="drawer-foot row-actions">${options.footerHtml}</div>` : '';
  backdrop.innerHTML = `
    <div class="drawer${wide}" role="dialog" aria-modal="true" aria-labelledby="drawerTitle">
      <div class="drawer-head">
        <div>
          <h3 id="drawerTitle">${escapeHtml(options.title || '')}</h3>
          <div class="mono-sm drawer-subtitle">${escapeHtml(options.subtitle || '')}</div>
        </div>
        <div class="row-actions">
          <button class="modal-close" data-drawer-close aria-label="${escapeHtml(t('common.close'))}">×</button>
        </div>
      </div>
      ${tools}
      <div class="drawer-body">${options.bodyHtml || ''}</div>
      ${foot}
    </div>`;
  const previousFocus = document.activeElement;
  let closed = false;
  const close = () => {
    if (closed) {
      return;
    }
    closed = true;
    document.removeEventListener('keydown', onKey);
    backdrop.remove();
    if (options.onClose) {
      options.onClose();
    }
    if (previousFocus && document.contains(previousFocus)) {
      previousFocus.focus();
    }
  };
  const onKey = (event) => {
    if (event.key === 'Escape') {
      close();
    }
  };
  host.appendChild(backdrop);
  document.addEventListener('keydown', onKey);
  backdrop.querySelector('[data-drawer-close]').addEventListener('click', close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
    }
  });
  const body = backdrop.querySelector('.drawer-body');
  return {
    root: backdrop,
    body,
    tools: backdrop.querySelector('.drawer-tools'),
    foot: backdrop.querySelector('.drawer-foot'),
    setTitle(title, subtitle) {
      backdrop.querySelector('#drawerTitle').textContent = title || '';
      backdrop.querySelector('.drawer-subtitle').textContent = subtitle || '';
    },
    close,
  };
}

/** Open dialogs, last one on top; Escape only dismisses the topmost dialog. */
const modalStack = [];

/**
 * Renders the body of a help document so every page shows the same structure.
 *
 * <p>Text is escaped and backticks switch to inline code, e.g. {@code `$FIELD_VALUE_TYPE`}. A document
 * is {@code {intro, sections: [{title, paragraphs, bullets}], notesTitle, notes}}.
 *
 * @param doc help document, every field is optional
 * @returns HTML for the modal body
 */
export function helpDoc(doc = {}) {
  const inline = (text) => escapeHtml(text).replace(/`([^`]+)`/g, '<code>$1</code>');
  const paragraphs = (items) => (items || []).filter(Boolean)
    .map((text) => `<p>${inline(text)}</p>`).join('');
  const bullets = (items) => (items && items.length
    ? `<ul>${items.map((text) => `<li>${inline(text)}</li>`).join('')}</ul>` : '');
  const sections = (doc.sections || []).map((section) => `
      <section class="help-sec">
        <h4>${escapeHtml(section.title)}</h4>
        ${paragraphs(section.paragraphs)}${bullets(section.bullets)}
      </section>`).join('');
  const notes = doc.notes && doc.notes.length
    ? `<section class="help-sec help-notes">
        <h4>${escapeHtml(doc.notesTitle || t('common.notes'))}</h4>
        ${bullets(doc.notes)}
      </section>` : '';
  return `<div class="help-doc">${paragraphs(doc.intro ? [doc.intro] : [])}${sections}${notes}</div>`;
}

/** Elements that can take focus inside a dialog, in tab order. */
const FOCUSABLE = 'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), '
  + 'textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

/** Moves focus into the dialog and keeps Tab inside it while it is open. */
function trapFocus(backdrop, entry) {
  const focusables = () => Array.from(backdrop.querySelectorAll(FOCUSABLE))
    .filter((node) => node.offsetParent !== null);
  const first = focusables()[0];
  entry.previousFocus = document.activeElement;
  if (first) {
    first.focus();
  }
  entry.trap = (event) => {
    if (event.key !== 'Tab') {
      return;
    }
    const items = focusables();
    if (!items.length) {
      return;
    }
    const firstItem = items[0];
    const lastItem = items[items.length - 1];
    if (event.shiftKey && document.activeElement === firstItem) {
      event.preventDefault();
      lastItem.focus();
    } else if (!event.shiftKey && document.activeElement === lastItem) {
      event.preventDefault();
      firstItem.focus();
    }
  };
  document.addEventListener('keydown', entry.trap);
}

/**
 * Opens a modal and returns the dialog element.
 *
 * @param title      dialog title
 * @param bodyHtml   dialog body
 * @param footerHtml optional footer
 * @param options    {@code wide} widens the dialog, {@code compact} narrows it for a single short
 *                   question, {@code help} places a help button next to the close button: either
 *                   {@code {title, body}} or a function returning it, so a page can build the
 *                   document lazily
 */
export function openModal(title, bodyHtml, footerHtml = '', options = {}) {
  const host = byId('modalHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'modal-backdrop';
  const helpButton = options.help
    ? `<button type="button" class="modal-help" title="${escapeHtml(t('common.help'))}"
               aria-label="${escapeHtml(t('common.help'))}">${icon('help')}</button>`
    : '';
  backdrop.innerHTML = `
    <div class="modal${options.wide ? ' modal-wide' : ''}${options.compact ? ' modal-compact' : ''}"
         role="dialog" aria-modal="true"
         aria-labelledby="modalTitle${modalStack.length}">
      <div class="modal-head">
        <h3 id="modalTitle${modalStack.length}">${escapeHtml(title)}</h3>
        <div class="modal-head-actions">
          ${helpButton}
          <button class="modal-close" aria-label="${escapeHtml(t('common.close'))}">×</button>
        </div>
      </div>
      <div class="modal-body">${bodyHtml}</div>
      ${footerHtml ? `<div class="modal-foot">${footerHtml}</div>` : ''}
    </div>`;
  host.appendChild(backdrop);
  const entry = {};
  entry.close = () => {
    backdrop.remove();
    document.removeEventListener('keydown', onKey);
    document.removeEventListener('keydown', entry.trap);
    const index = modalStack.indexOf(entry);
    if (index >= 0) {
      modalStack.splice(index, 1);
    }
    // hand the focus back to whatever opened the dialog
    if (entry.previousFocus && document.contains(entry.previousFocus)) {
      entry.previousFocus.focus();
    }
  };
  const onKey = (event) => {
    if (event.key === 'Escape' && modalStack[modalStack.length - 1] === entry) {
      entry.close();
    }
  };
  modalStack.push(entry);
  document.addEventListener('keydown', onKey);
  const helpNode = backdrop.querySelector('.modal-help');
  if (helpNode) {
    helpNode.addEventListener('click', () => {
      const help = typeof options.help === 'function' ? options.help() : options.help;
      const helpModal = openModal(help.title, help.body,
        `<button class="tool-btn" data-act="dismiss">${escapeHtml(t('common.close'))}</button>`);
      helpModal.root.querySelector('[data-act="dismiss"]').addEventListener('click', helpModal.close);
    });
  }
  backdrop.querySelector('.modal-close').addEventListener('click', entry.close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      entry.close();
    }
  });
  applyI18n(backdrop);
  trapFocus(backdrop, entry);
  return { root: backdrop, close: entry.close };
}

// -------------------------------------------------------------- long text panel

let valuePanel = null;

/** The loaded-archive summary popover, one at a time. */
let archivePopover = null;

export function closeArchivePopover() {
  if (archivePopover) {
    archivePopover.remove();
    archivePopover = null;
  }
}

export function closeValuePanel() {
  if (valuePanel) {
    valuePanel.remove();
    valuePanel = null;
  }
}

/**
 * Opens the floating panel that shows the full text of a long cell; the panel is resizable and
 * offers a copy button.
 */
export function openValuePanel(anchor, text) {
  if (valuePanel && valuePanel.__anchor === anchor) {
    closeValuePanel();
    return;
  }
  closeValuePanel();
  const panel = document.createElement('div');
  panel.className = 'val-panel';
  panel.innerHTML = `<pre class="val-panel-pre"></pre>
    <button type="button" class="val-panel-copy" title="${escapeHtml(t('common.copy'))}"
      aria-label="${escapeHtml(t('common.copy'))}">${icon('copy')}</button>`;
  panel.querySelector('.val-panel-pre').textContent = text;
  document.body.appendChild(panel);

  const rect = anchor.getBoundingClientRect();
  const width = panel.offsetWidth;
  const height = panel.offsetHeight;
  let left = rect.left;
  let top = rect.bottom + 6;
  if (left + width > window.innerWidth - 8) {
    left = Math.max(8, window.innerWidth - width - 8);
  }
  if (top + height > window.innerHeight - 8) {
    top = Math.max(8, rect.top - height - 6);
  }
  panel.style.left = `${left}px`;
  panel.style.top = `${top}px`;
  panel.__anchor = anchor;

  panel.addEventListener('click', async (event) => {
    if (!event.target.closest('.val-panel-copy')) {
      return;
    }
    try {
      await navigator.clipboard.writeText(text);
      toast(t('common.copied'), 'ok');
    } catch (error) {
      showError(error);
    }
  });
  valuePanel = panel;
}

/**
 * Writes text to the clipboard and confirms it; the caller keeps its own fallback for a refusal.
 *
 * @param {string} text text to copy
 * @returns {Promise<boolean>} true when the clipboard accepted it
 */
export async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    toast(t('common.copied'), 'ok');
    return true;
  } catch (error) {
    toast(t('common.copyFailed'), 'warn');
    return false;
  }
}

/**
 * Wires the copy-on-click cells inside a container.
 *
 * <p>Such a cell shows a clipped identifier, so the full text lives in the data attribute and a
 * single click puts it on the clipboard instead of opening anything.
 */
export function bindCopyCells(container) {
  container.querySelectorAll('[data-copy-text]').forEach((node) => {
    node.addEventListener('click', (event) => {
      event.stopPropagation();
      copyText(node.getAttribute('data-copy-text') || node.textContent || '');
    });
  });
}

/**
 * One clickable summary chip of a comparison panel.
 *
 * <p>The chips stay `aria-pressed` buttons so the filter state is visible and reachable with the
 * keyboard; several of them combine into a union of the rows they cover. A chip whose counter is zero
 * is disabled, because selecting it would only hide every row.
 *
 * @param {string} filter filter name the panel matches against
 * @param {string} cls    tone class of the chip, e.g. {@code fail} or {@code muted}
 * @param {string} text   label including the counter
 * @param {number} count  counter deciding whether the chip can be used
 * @returns {string} chip markup
 */
export function compareChip(filter, cls, text, count) {
  return `<button type="button" class="chip cmp-filter ${cls}" data-filter="${filter}"
    aria-pressed="false" title="${escapeHtml(t('common.filterChipHint'))}"${
    count ? '' : ' disabled'}>${escapeHtml(text)}</button>`;
}

/** Renders a table cell that truncates long text and opens the floating panel on click. */
export function longTextCell(text, limit = 24) {
  if (text === null || text === undefined || text === '') {
    return '<span class="muted">—</span>';
  }
  const flat = String(text).replace(/\s+/g, ' ').trim();
  if (flat.length <= limit) {
    return `<span class="cell-text">${escapeHtml(flat)}</span>`;
  }
  return `<button type="button" class="cell-text long" data-long-expand="1"
    data-long-text="${escapeHtml(text)}" title="${escapeHtml(t('common.expand'))}">${escapeHtml(flat.slice(0, limit))}…</button>`;
}

/** Wires long-text buttons inside a container and closes the panel on outside clicks. */
export function bindLongText(container) {
  container.querySelectorAll('[data-long-expand]').forEach((button) => {
    button.addEventListener('click', (event) => {
      event.stopPropagation();
      openValuePanel(button, button.getAttribute('data-long-text') || '');
    });
  });
}

/**
 * Renders a preview cell that stays on a single line: a value wider than the cell ends with an
 * ellipsis, and a value that carried line breaks gets a "…" marker. Clicking such a cell opens the
 * floating text panel, the same one the long remark cells of the other tables use.
 *
 * @param {string} text cell value as the file holds it
 * @param {string} hint optional tooltip (issue message, stray space warning) shown on the cell
 * @param {string} className optional extra class on the clip cell, for example a font style
 * @returns {string} cell markup
 */
export function clipCell(text, hint = '', className = '') {
  const raw = String(text ?? '');
  const single = raw.replace(/\s+/g, ' ').trim();
  // the full text travels in its own attribute so a tooltip can show something else
  return `<span class="clip-cell${className ? ` ${className}` : ''}" title="${escapeHtml(hint || raw)}"`
    + ` data-clip-full="${escapeHtml(raw)}">`
    + `<span class="clip-text">${escapeHtml(single)}</span>`
    + '<span class="clip-more">…</span></span>';
}

/**
 * Makes the cells built by {@link clipCell} open the floating panel when they really hide something.
 *
 * @param {Element|null} scope container holding the table
 * @returns {number} number of cells that hide part of their text
 */
export function bindClipCells(scope) {
  if (!scope) {
    return 0;
  }
  let clipped = 0;
  scope.querySelectorAll('.clip-cell').forEach((cell) => {
    const text = cell.querySelector('.clip-text');
    if (!text) {
      return;
    }
    const raw = cell.getAttribute('data-clip-full') ?? cell.getAttribute('title') ?? '';
    const multiline = /[\r\n]/.test(raw);
    const overflow = text.scrollWidth > text.clientWidth + 1;
    if (!multiline && !overflow) {
      return;
    }
    clipped += 1;
    cell.classList.add('truncated');
    // the ellipsis is drawn by the browser when the text is too wide, so the marker is for line breaks
    if (multiline && !overflow) {
      cell.querySelector('.clip-more')?.classList.add('marked');
    }
    cell.addEventListener('click', (event) => {
      event.stopPropagation();
      openValuePanel(cell, raw);
    });
  });
  return clipped;
}

document.addEventListener('click', (event) => {
  if (valuePanel && !event.target.closest('.val-panel') && !event.target.closest('[data-long-expand]')) {
    closeValuePanel();
  }
});

document.addEventListener('click', (event) => {
  // the triggers open the popover themselves, so a click on them must not close it right away
  if (archivePopover && !event.target.closest('.arch-pop')
    && !event.target.closest('#ctxArchive') && !event.target.closest('#archiveLoadedName')) {
    closeArchivePopover();
  }
});

document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') {
    closeArchivePopover();
  }
});

// ---------------------------------------------------------------------- theme

const THEME_KEY = 'otc.theme';

/** Theme ids of {@code theme.css}, in the order the selector lists them. */
export const THEMES = ['light', 'theme-dark', 'theme-warm', 'theme-forest', 'theme-midnight',
  'theme-ocean', 'theme-graphite', 'theme-violet', 'theme-sunset', 'theme-neon', 'theme-aurora'];

/**
 * Keeps only a theme the stylesheet knows.
 *
 * @param {string} value    candidate id, for example from the configuration or localStorage
 * @param {string} fallback id used when the candidate is unknown
 * @returns {string} a valid theme id
 */
export function normalizeTheme(value, fallback = 'light') {
  return THEMES.includes(value) ? value : fallback;
}

/** Default theme of the deployment, rendered into the page head from {@code app.ui.default-theme}. */
function configuredTheme() {
  const meta = document.querySelector('meta[name="app-theme"]');
  return normalizeTheme(meta ? meta.getAttribute('content') : '', 'light');
}

/** Applies the stored theme, or the configured default when the visitor never picked one. */
export function applyStoredTheme() {
  const stored = normalizeTheme(localStorage.getItem(THEME_KEY) || '', configuredTheme());
  document.body.className = stored === 'light' ? '' : stored;
  const select = byId('themeSelect');
  if (select) {
    select.value = stored;
    fitTopSelect(select);
    select.addEventListener('change', () => {
      const value = select.value;
      localStorage.setItem(THEME_KEY, value);
      document.body.className = value === 'light' ? '' : value;
      fitTopSelect(select);
    });
  }
}

/**
 * Narrows a native select to its current value.
 *
 * <p>A select sizes itself to its longest option, which made the language picker as wide as the
 * longest translation. The top bar prefers a snug control, so the width is measured from the label
 * that is actually shown and the open list still offers every option.
 *
 * @param {HTMLSelectElement|null} select select of the top bar
 */
export function fitTopSelect(select) {
  if (!select || !select.options.length) {
    return;
  }
  const option = select.options[select.selectedIndex];
  if (!option) {
    return;
  }
  const style = getComputedStyle(select);
  const probe = document.createElement('span');
  probe.style.cssText = 'position:absolute;visibility:hidden;white-space:nowrap;left:-9999px;top:0';
  probe.style.font = style.font;
  probe.textContent = option.textContent;
  document.body.appendChild(probe);
  const text = Math.ceil(probe.getBoundingClientRect().width);
  probe.remove();
  // border-box: horizontal padding + border + the native arrow + a little slack
  const chrome = Math.ceil(parseFloat(style.paddingLeft) + parseFloat(style.paddingRight)
    + parseFloat(style.borderLeftWidth) + parseFloat(style.borderRightWidth)) + 24;
  select.style.width = `${text + chrome}px`;
}

/** Reflects the active locale in the language selector and reloads on change. */
export function applyLanguageSelector() {
  document.documentElement.lang = normalizeLocale(activeLocale);
  const select = byId('langSelect');
  if (!select) {
    return;
  }
  select.value = normalizeLocale(activeLocale);
  fitTopSelect(select);
  select.addEventListener('change', () => setLocale(select.value));
}

/** Keeps `--topbar-h` in sync so sticky panels sit right below the banner. */
function trackTopbarHeight() {
  const topbar = document.querySelector('.topbar');
  if (!topbar) {
    return;
  }
  const apply = () => {
    const height = Math.round(topbar.getBoundingClientRect().height);
    document.documentElement.style.setProperty('--topbar-h', `${height}px`);
  };
  apply();
  if (typeof ResizeObserver !== 'undefined') {
    new ResizeObserver(apply).observe(topbar);
  } else {
    window.addEventListener('resize', apply);
  }
}

/** Wires the top bar with runtime context. */
export async function initShell() {
  await loadMessages();
  applyStoredTheme();
  applyLanguageSelector();
  applyI18n(document);
  trackTopbarHeight();
  try {
    const ctx = await context();
    const badge = byId('ctxBadge');
    if (badge) {
      if (ctx.showTenant === false) {
        // the deployment keeps the tenant private, so the badge never appears
        badge.remove();
      } else {
        badge.textContent = ctx.mode === 'TENANT'
          ? t('shell.mode.tenant', ctx.tenantId) : t('shell.mode.single');
      }
    }
    const sub = byId('ctxSub');
    if (sub) {
      sub.textContent = `v${ctx.version} · ${t('app.subtitle')}`;
    }
    bindArchiveBadge(ctx.loadedArchive);
    return ctx;
  } catch (error) {
    showError(error);
    return null;
  }
}

/**
 * Shows which archive the current data came from and opens its brief details on click.
 *
 * <p>The badge is part of the shared top bar, so every page reports the same source of truth; the
 * full detail page stays on the archive screen.
 *
 * @param {object|null} manifest manifest of the loaded archive, `null` when the data is not from one
 */
export function bindArchiveBadge(manifest) {
  const badge = byId('ctxArchive');
  if (!badge) {
    return;
  }
  if (!manifest) {
    badge.remove();
    return;
  }
  badge.hidden = false;
  badge.title = t('shell.archiveHint', manifest.name);
  badge.setAttribute('aria-label', t('shell.archiveHint', manifest.name));
  badge.innerHTML = `${icon('archive', 12)}<span class="archive-badge-label"></span>`;
  badge.querySelector('.archive-badge-label').textContent = manifest.name || manifest.id;
  badge.addEventListener('click', (event) => openArchiveBrief(manifest, event));
}

/**
 * Opens the compact archive summary as a popover at the pointer, the same way the long-text panel
 * works: it follows the click, closes on a click elsewhere or on {@code Esc}, and carries no footer.
 *
 * @param {object} manifest manifest of the archive
 * @param {MouseEvent|{x:number,y:number}} [anchor] click that opened it; defaults to the viewport centre
 */
export function openArchiveBrief(manifest, anchor) {
  if (!manifest) {
    return;
  }
  const same = archivePopover && archivePopover.dataset.archive === manifest.id;
  closeArchivePopover();
  if (same) {
    return;
  }
  const kept = manifest.keepDefinition ? t('archives.brief.keptDefinition')
    : manifest.keepMetadata ? t('archives.brief.keptMetadata') : t('archives.brief.keptNone');
  const versions = `${t('archives.brief.dataShort')} ${manifest.dataVersion ?? '—'}`
    + ` · ${t('archives.brief.schemaShort')} ${manifest.schemaVersion || '—'}`
    + ` · ${t('archives.brief.appShort')} ${manifest.appVersion || '—'}`;
  const size = Number(manifest.dumpBytes || 0) + Number(manifest.fileBytes || 0);
  const description = (manifest.description || '').trim();
  const popover = document.createElement('div');
  popover.className = 'arch-pop';
  popover.dataset.archive = manifest.id;
  popover.innerHTML = `<div class="arch-pop-head">${icon('archive', 12)}<span></span></div>
    <dl class="arch-pop-rows">
      <dt>${escapeHtml(t('archives.field.createdAt'))}</dt>
      <dd>${escapeHtml(manifest.createdAtText || manifest.createdAt || '')}</dd>
      <dt>${escapeHtml(t('archives.field.id'))}</dt>
      <dd class="mono arch-pop-id" title="${escapeHtml(manifest.id || '')}">${
    escapeHtml(manifest.id || '')}</dd>
      <dt>${escapeHtml(t('archives.brief.versions'))}</dt>
      <dd>${escapeHtml(versions)}</dd>
      <dt>${escapeHtml(t('archives.field.total'))}</dt>
      <dd>${escapeHtml(bytes(size))}</dd>
      <dt>${escapeHtml(t('archives.brief.kept'))}</dt>
      <dd>${escapeHtml(kept)}</dd>
    </dl>
    ${description ? `<div class="arch-pop-desc">${escapeHtml(description)}</div>` : ''}`;
  popover.querySelector('.arch-pop-head span').textContent = manifest.name || manifest.id;
  document.body.appendChild(popover);
  archivePopover = popover;

  const rect = popover.getBoundingClientRect();
  const target = anchor && anchor.currentTarget && anchor.currentTarget.getBoundingClientRect
    ? anchor.currentTarget : null;
  let point;
  if (anchor && (anchor.clientX || anchor.clientY)) {
    point = { x: anchor.clientX, y: anchor.clientY };
  } else if (target) {
    // keyboard activation carries no pointer position, so the popover hangs under the trigger
    const box = target.getBoundingClientRect();
    point = { x: box.left + box.width / 2, y: box.bottom };
  } else {
    point = { x: window.innerWidth / 2 - rect.width / 2, y: 96 };
  }
  let left = point.x + 12;
  let top = point.y + 14;
  if (left + rect.width > window.innerWidth - 8) {
    left = Math.max(8, point.x - rect.width - 12);
  }
  if (top + rect.height > window.innerHeight - 8) {
    top = Math.max(8, point.y - rect.height - 12);
  }
  popover.style.left = `${Math.round(left)}px`;
  popover.style.top = `${Math.round(top)}px`;
}

export function cell(value, fallback = '—') {
  const text = value === null || value === undefined || value === '' ? fallback : value;
  return `<span class="${text === fallback ? 'muted' : ''}">${escapeHtml(text)}</span>`;
}

export function shortId(value, length = 8) {
  if (!value) {
    return '';
  }
  return value.length > length ? `${value.slice(0, length)}…` : value;
}

const COLUMN_WIDTH_KEY = 'otc.colwidths';

function storedColumnWidths(key) {
  try {
    return JSON.parse(localStorage.getItem(`${COLUMN_WIDTH_KEY}:${key}`) || '{}') || {};
  } catch (error) {
    return {};
  }
}

function storeColumnWidths(key, widths) {
  try {
    localStorage.setItem(`${COLUMN_WIDTH_KEY}:${key}`, JSON.stringify(widths));
  } catch (error) {
    // a full quota only costs the remembered widths
  }
}

/**
 * Adds a drag handle to every header cell so columns can be resized.
 *
 * <p>Widths are remembered per table key, header cells marked {@code data-no-resize} (the action
 * column) stay fixed. The call is idempotent and safe to repeat after a re-render: header cells that
 * already carry a grip keep it (their width is what the user dragged), freshly rendered ones get the
 * stored width and a new grip, so a table rebuilt on every keystroke still resizes.
 */
export function enableColumnResize(table, key) {
  if (!table) {
    return;
  }
  table.dataset.resizeReady = 'true';
  table.classList.add('resizable');
  const headers = [...table.querySelectorAll('thead th')];
  const stored = storedColumnWidths(key);
  headers.forEach((th, index) => {
    if (th.dataset.noResize === 'true') {
      return;
    }
    const saved = stored[index];
    if (saved) {
      th.style.width = `${saved}px`;
      th.style.minWidth = `${saved}px`;
    }
    if (th.querySelector(':scope > .col-grip')) {
      return;
    }
    const grip = document.createElement('span');
    grip.className = 'col-grip';
    // a sortable header would toggle its sort on the click that ends a resize
    grip.addEventListener('click', (event) => event.stopPropagation());
    grip.addEventListener('mousedown', (event) => {
      event.preventDefault();
      event.stopPropagation();
      const startX = event.clientX;
      const startWidth = th.getBoundingClientRect().width;
      grip.classList.add('active');
      const onMove = (moveEvent) => {
        const width = Math.max(48, Math.round(startWidth + moveEvent.clientX - startX));
        th.style.width = `${width}px`;
        th.style.minWidth = `${width}px`;
      };
      const onUp = () => {
        grip.classList.remove('active');
        document.removeEventListener('mousemove', onMove);
        document.removeEventListener('mouseup', onUp);
        const widths = storedColumnWidths(key);
        widths[index] = Math.round(th.getBoundingClientRect().width);
        storeColumnWidths(key, widths);
      };
      document.addEventListener('mousemove', onMove);
      document.addEventListener('mouseup', onUp);
    });
    th.appendChild(grip);
  });
}

/** Flashes a row or list item to draw attention after a jump. */
export function flashElement(element) {
  if (!element) {
    return;
  }
  element.classList.remove('item-flash', 'row-flash');
  void element.offsetWidth;
  element.classList.add(element.tagName === 'TR' ? 'row-flash' : 'item-flash');
  element.scrollIntoView({ block: 'center', behavior: 'smooth' });
}

/** Highlights every case-insensitive occurrence of {@code query} in an already escaped string. */
export function highlight(escapedText, query) {
  const text = String(escapedText ?? '');
  const needle = (query || '').trim();
  if (!needle) {
    return text;
  }
  const lower = text.toLowerCase();
  const q = needle.toLowerCase();
  let out = '';
  let index = 0;
  while (index < text.length) {
    const found = lower.indexOf(q, index);
    if (found === -1) {
      out += text.slice(index);
      break;
    }
    out += `${text.slice(index, found)}<mark>${text.slice(found, found + q.length)}</mark>`;
    index = found + q.length;
  }
  return out;
}
