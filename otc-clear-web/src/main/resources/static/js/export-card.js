import * as ui from './ui.js';

/**
 * Floating detail card of one export record, used by the export browser.
 *
 * <p>The card mirrors the batch card of the batch console: the dock squares preview a record on hover
 * and a click on a record of the panel opens the same card. It is read-only; the actions it offers are
 * the downloads and the link back to the record list page.
 */

const card = { node: null, recordId: null, anchor: null, showTimer: 0, hideTimer: 0, bound: false };

const SCOPE_LABEL = { BATCH: '整批', SELECTION: '非整批' };

/** Options of the record, as one compact line; the console head no longer repeats them. */
function optionsText(options) {
  const parts = [];
  if (options.delimiter) {
    parts.push(`分隔符 ${options.delimiter === '\t' ? 'TAB' : options.delimiter}`);
  }
  if (options.lineEnding) {
    parts.push(options.lineEnding);
  }
  if (options.bom) {
    parts.push('BOM');
  }
  if (options.quoteAll) {
    parts.push('全引号');
  }
  const scopes = {
    ALL: '全部列', MANAGED: '仅管理列', NONE: '不含管理列', BUSINESS: '仅业务字段', CUSTOM: '自定义列',
  };
  if (options.managedColumns && scopes[options.managedColumns]) {
    parts.push(scopes[options.managedColumns]);
  }
  if (options.includeHeader === false) {
    parts.push('无表头');
  }
  return parts.length ? parts.join(' · ') : '';
}

function detailRow(label, value) {
  return value ? `<div class="bq-row"><span class="bq-k">${ui.escapeHtml(label)}</span>
    <span class="bq-v">${value}</span></div>` : '';
}

/** Whether a card is on screen. */
export function isOpen() {
  return Boolean(card.node);
}

/** Id of the record on screen, null when there is none. */
export function openRecordId() {
  return card.recordId;
}

export function cancelScheduledShow() {
  window.clearTimeout(card.showTimer);
  card.showTimer = 0;
}

export function scheduleShow(delay, show) {
  cancelScheduledShow();
  card.showTimer = window.setTimeout(show, delay);
}

export function cancelScheduledHide() {
  window.clearTimeout(card.hideTimer);
  card.hideTimer = 0;
}

export function scheduleHide() {
  cancelScheduledHide();
  card.hideTimer = window.setTimeout(() => hide(), 180);
}

/**
 * Shows the card beside the element it belongs to.
 *
 * @param {Element} anchor  element the card is placed next to
 * @param {object}  item    export record of {@code GET /api/exports} or {@code .../{id}}
 * @param {object}  options {@code mode} ("click" or "hover"), {@code side} ("left" / "right"),
 *                          {@code onOpen} to offer a "browse this record" action, {@code hint}
 */
export function show(anchor, item, options = {}) {
  hide();
  const mode = options.mode || 'click';
  const hover = mode === 'hover';
  const node = document.createElement('div');
  node.className = 'batch-qd';
  node.setAttribute('role', 'dialog');
  node.setAttribute('aria-label', '导出记录详情');
  const workbook = item.recalcWorkbook && item.recalcWorkbook.exists ? item.recalcWorkbook : null;
  const errorCount = Number((item.options && item.options.formulaErrorCount) || 0);
  // a custom tag is a chip of the badge row like scope and product, not a different badge
  const tags = (item.tags || []).map((tag) => `<span class="dh-chip">${ui.escapeHtml(tag)}</span>`).join('');
  const open = options.onOpen
    ? `<button class="tool-btn small primary" id="eqOpen"
              title="在控制台里列出该记录的数据行">加载该批次</button>`
    : '';
  const hint = options.hint || (hover ? '悬停预览 · 单击在侧栏列出数据行'
    : '单击查看记录详情 · 点击别处关闭');
  node.innerHTML = `
    <div class="bq-name" title="${ui.escapeHtml(item.name || item.fileName || '')}">${
  ui.escapeHtml(item.name || item.fileName || item.id)}</div>
    <div class="bq-time mono">${ui.escapeHtml(item.createdAt || '')}</div>
    <div class="bq-badges">
      <span class="dh-chip">${ui.escapeHtml(SCOPE_LABEL[item.scopeType] || item.scopeType || '—')}</span>
      ${item.productName ? `<span class="dh-chip">${ui.escapeHtml(item.productName)}</span>` : ''}
      ${tags}
      <span class="dh-chip">${item.rowCount} 行 · ${ui.bytes(item.fileSize)}</span>
      ${errorCount ? `<span class="dh-chip warn" title="公式重算失败 ${errorCount} 个单元格">错误 ${errorCount}</span>` : ''}
    </div>
    <div class="bq-kv">
      ${detailRow('记录 ID', `<a class="mono" href="/exports?focus=${encodeURIComponent(item.id)}"
         title="在导出管理里定位这条记录">${ui.escapeHtml(item.id)}</a>`)}
      ${detailRow('产品组', item.productGroupName ? ui.escapeHtml(item.productGroupName) : '')}
      ${detailRow('基产品', item.baseProductName ? ui.escapeHtml(item.baseProductName) : '')}
      ${detailRow('批次 ID', item.batchId
    ? `<a class="mono" href="/batches/${encodeURIComponent(item.batchId)}">${ui.escapeHtml(item.batchId)}</a>`
    : '')}
      ${detailRow('导出选项', ui.escapeHtml(optionsText(item.options || {})))}
      ${detailRow('文件状态', item.fileExists ? '已存档' : '<span class="muted">文件已不在磁盘上</span>')}
    </div>
    <div class="bq-actions">
      ${open}
      ${item.fileExists
    ? `<a class="tool-btn small" href="${ui.escapeHtml(item.downloadUrl)}" title="下载 CSV 文件">下载 CSV</a>`
    : ''}
      ${workbook
    ? `<a class="tool-btn small" href="${ui.escapeHtml(workbook.downloadUrl)}" title="下载重算工作簿">下载重算工作簿</a>`
    : ''}
    </div>
    <div class="bq-hint">${ui.escapeHtml(hint)}</div>`;
  document.body.appendChild(node);
  position(node, anchor, options.side);
  if (options.onOpen) {
    node.querySelector('#eqOpen').addEventListener('click', () => {
      hide();
      options.onOpen(item.id);
    });
  }
  if (hover) {
    // the pointer has to travel from the square to the card, so keep it while hovering the card
    node.addEventListener('mouseenter', () => cancelScheduledHide());
    node.addEventListener('mouseleave', () => scheduleHide());
  }
  card.node = node;
  card.recordId = item.id;
  card.anchor = anchor;
  return node;
}

/** Places the card beside its anchor, flipped to the other side when it would leave the viewport. */
function position(node, anchor, side) {
  const rect = anchor.getBoundingClientRect();
  const gap = 10;
  const width = node.offsetWidth;
  const height = node.offsetHeight;
  let left = side === 'left' ? rect.right + gap : rect.left - width - gap;
  if (left < 8 || left + width > window.innerWidth - 8) {
    left = rect.right + gap;
  }
  left = Math.min(Math.max(8, left), Math.max(8, window.innerWidth - width - 8));
  const top = Math.min(Math.max(8, rect.top), Math.max(8, window.innerHeight - height - 8));
  node.style.left = `${Math.round(left)}px`;
  node.style.top = `${Math.round(top)}px`;
}

/** Closes the card; returns true when there was one. */
export function hide() {
  cancelScheduledShow();
  cancelScheduledHide();
  if (!card.node) {
    return false;
  }
  card.node.remove();
  card.node = null;
  card.recordId = null;
  card.anchor = null;
  return true;
}

/** Closes the card on an outside click, a scroll or a resize; safe to call more than once. */
export function bindDismiss() {
  if (card.bound) {
    return;
  }
  card.bound = true;
  document.addEventListener('pointerdown', (event) => {
    if (!card.node) {
      return;
    }
    if (card.node.contains(event.target)) {
      return;
    }
    if (card.anchor && card.anchor.contains(event.target)) {
      return;
    }
    hide();
  }, true);
  document.addEventListener('scroll', () => hide(), true);
  window.addEventListener('resize', () => hide());
}
