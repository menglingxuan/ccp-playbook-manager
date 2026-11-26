import * as ui from './ui.js';

/**
 * Floating detail card of one batch, shared by the batch console and the export records list.
 *
 * <p>The card is read-only: it shows the batch name, time, status, product and the meta it carries
 * and links to the batch detail page. The batch console also offers to load the batch into the
 * console, which is why the load action is passed in instead of being built here.
 */

/** Batch source kinds; the console uses the same labels for its filters. */
export const KIND_LABEL = {
  IMPORT: '文件导入',
  CLONE: '克隆',
  EXTERNAL_OUTPUT: '外部产出',
};

const card = { node: null, batchId: null, anchor: null, mode: 'click', showTimer: 0, hideTimer: 0, bound: false };

function detailRow(label, value) {
  return value ? `<div class="bq-row"><span class="bq-k">${ui.escapeHtml(label)}</span>
    <span class="bq-v">${value}</span></div>` : '';
}

/** Whether a card is on screen. */
export function isOpen() {
  return Boolean(card.node);
}

/** Batch id of the open card, null when there is none. */
export function openBatchId() {
  return card.batchId;
}

/** Cancels a planned show, e.g. the pointer left the dock square before the delay elapsed. */
export function cancelScheduledShow() {
  window.clearTimeout(card.showTimer);
  card.showTimer = 0;
}

/** Plans a show after {@code delay} ms, replacing a planned one. */
export function scheduleShow(delay, show) {
  cancelScheduledShow();
  card.showTimer = window.setTimeout(show, delay);
}

/** Keeps the card while the pointer travels from the anchor to it. */
export function cancelScheduledHide() {
  window.clearTimeout(card.hideTimer);
  card.hideTimer = 0;
}

/** Hides the card after a short delay, so moving onto the card itself keeps it open. */
export function scheduleHide() {
  cancelScheduledHide();
  card.hideTimer = window.setTimeout(() => hide(), 180);
}

/**
 * Shows the card beside the element it belongs to.
 *
 * @param anchor  element the card is placed next to
 * @param batch   batch row from the list API ({@code GET /api/batches} or {@code .../{id}})
 * @param options {@code mode} ("click" or "hover"), {@code side} ("left" / "right" preferred side),
 *                {@code onLoad} to offer a "load this batch" action, {@code hint} to override the
 *                footer text
 */
export function show(anchor, batch, options = {}) {
  hide();
  const mode = options.mode || 'click';
  const hover = mode === 'hover';
  const node = document.createElement('div');
  node.className = 'batch-qd';
  node.setAttribute('role', 'dialog');
  node.setAttribute('aria-label', '批次详情');
  const tags = (batch.tags || []).map((tag) => `<span class="bp-tag">${ui.escapeHtml(tag)}</span>`).join('');
  const load = options.onLoad
    ? `<button class="tool-btn small primary" id="bqLoad"
              title="加载该批次的用例与字段（${hover ? '单击方块' : '双击列表项'}同效）">加载该批次</button>`
    : '';
  const hint = options.hint || (hover ? '悬停预览 · 单击加载该批次'
    : options.onLoad ? '单击查看批次详情 · 双击加载批次' : '单击查看批次详情 · 点击别处关闭');
  node.innerHTML = `
    <div class="bq-name" title="${ui.escapeHtml(batch.sourceFilename || '')}">${
  ui.escapeHtml(batch.name || batch.sourceFilename || batch.id)}</div>
    <div class="bq-time mono">${ui.escapeHtml(batch.createdAt || '')}</div>
    <div class="bq-badges">
      ${ui.statusTag(batch.status)}
      <span class="dh-chip">${ui.escapeHtml(KIND_LABEL[batch.kind] || batch.kind || '—')}</span>
      ${batch.productName ? `<span class="dh-chip">${ui.escapeHtml(batch.productName)}</span>` : ''}
      <span class="dh-chip">${batch.totalRows} 行${
  batch.invalidRows ? ` · ${batch.invalidRows} 无效` : ''}</span>
    </div>
    <div class="bq-kv">
      ${detailRow('源文件', ui.escapeHtml(batch.sourceFilename || ''))}
      ${detailRow('Sheet', batch.sheetName ? ui.escapeHtml(batch.sheetName) : '')}
      ${detailRow('产品组', batch.productGroupName ? ui.escapeHtml(batch.productGroupName) : '')}
      ${detailRow('基产品', batch.baseProductName ? ui.escapeHtml(batch.baseProductName) : '')}
      ${detailRow('批次描述', batch.note ? ui.escapeHtml(batch.note) : '')}
      ${detailRow('标签', tags)}
    </div>
    <div class="bq-actions">
      ${load}
      <a class="tool-btn small" href="/batches/${encodeURIComponent(batch.id)}"
         title="进入批次详情页">批次详情</a>
    </div>
    <div class="bq-hint">${ui.escapeHtml(hint)}</div>`;
  document.body.appendChild(node);
  position(node, anchor, options.side);
  if (options.onLoad) {
    node.querySelector('#bqLoad').addEventListener('click', () => options.onLoad(batch.id));
  }
  if (hover) {
    // the pointer has to travel from the square to the card, so keep it while hovering the card
    node.addEventListener('mouseenter', () => cancelScheduledHide());
    node.addEventListener('mouseleave', () => scheduleHide());
  }
  card.node = node;
  card.batchId = batch.id;
  card.anchor = anchor;
  card.mode = mode;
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
  card.batchId = null;
  card.anchor = null;
  card.mode = 'click';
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
