import { del, get, patch, query } from '../api.js';
import * as ui from '../ui.js';
import * as exportCard from '../export-card.js';
import { openValidationPanel } from '../validation-panel.js';
import { openExportCompare } from '../export-record-compare.js';
import { openExportRowCompare } from '../export-compare.js';
import { openExportVerticalDrawer } from '../export-rows.js';
import { fieldBadges } from '../field-badges.js';
import { openRowSearchHelp } from '../export-row-search.js';
import { bindTagEditor, predefinedTags, tagEditorHtml } from '../tag-editor.js';
import {
  bindValueShapeHover, hideValuePopover, matchesValueFilter, valueModeLabel, valueModeOptionsHtml,
} from '../value-shape.js';
import { parseQuery, QUERY_HELP } from '../query.js';

/*
 * Export console: dock (recent records) -> record panel (every stored record) -> sidebar (the rows of
 * the selected record) -> main area (the fields of the selected row).
 *
 * A record is a CSV file on disk, so the rows come from the row browser endpoint in windows: the
 * sidebar appends one window at a time, orders them by the product key when asked to, and its search
 * box sends the expression to the server, which answers with the language the batch console speaks.
 * Nothing here changes the data of a record, so the page is read-only; only the tags are editable,
 * because they are console metadata.
 */

const PREFS_KEY = 'pm.exportConsole';
const DOCK_LIMIT = 14;
const PANEL_SIZE = 20;
const ROW_WINDOW = 50;

const state = {
  panel: {
    open: false, favoritesOpen: false, side: 'left', width: 380, q: '', product: '',
    tags: [], tagMode: 'ANY', tagOpen: false, sort: 'created_desc', page: 1, items: [], total: 0,
    totalPages: 0, dock: [], facets: [], favorites: [], searchOpen: false, filterOpen: false,
  },
  record: { id: null, item: null, schema: null, loading: false },
  rows: {
    q: '', size: ROW_WINDOW, sort: 'row', filter: 'all', items: [], total: 0, matched: 0,
    headers: [], loading: false,
  },
  detail: {
    rowNo: null,
    /** Field table filters; they survive row changes so the same slice stays on screen. */
    col: { header: '', value: '', formula: '', type: '', shape: '', error: false },
    /** Sort of the field table: column key plus {@code 1} / {@code -1}, empty for file order. */
    sort: { key: null, dir: 0 },
  },
};

/** Products of the tenant, grouped by base product for the filter of the record panel. */
let PRODUCTS = [];
/** Product schemas by id, so the field detail does not load the same schema twice. */
const SCHEMAS = new Map();
/** Every value type of the tenant, the options of the field table type filter. */
let VALUE_TYPES = null;

const debounce = (fn, delay = 300) => ui.debounce(fn, delay);

// ------------------------------------------------------------------ preferences

function loadPrefs() {
  try {
    const stored = JSON.parse(window.localStorage.getItem(PREFS_KEY) || '{}');
    const panel = state.panel;
    panel.side = stored.side === 'right' ? 'right' : 'left';
    panel.width = Math.max(300, Math.min(680, Number(stored.width) || 380));
    panel.open = Boolean(stored.open);
    if (['row', 'key_asc', 'key_desc'].includes(stored.rowSort)) {
      state.rows.sort = stored.rowSort;
    }
    if (['all', 'formula', 'error'].includes(stored.rowFilter)) {
      state.rows.filter = stored.rowFilter;
    }
    if (typeof stored.recordId === 'string') {
      state.record.id = stored.recordId;
    }
  } catch (ignored) {
    // storage may be disabled; the defaults are fine
  }
}

function savePrefs() {
  try {
    window.localStorage.setItem(PREFS_KEY, JSON.stringify({
      side: state.panel.side,
      width: state.panel.width,
      open: state.panel.open,
      rowSort: state.rows.sort,
      rowFilter: state.rows.filter,
      recordId: state.record.id,
    }));
  } catch (ignored) {
    // ignore a full or disabled storage
  }
}

function applySide() {
  // the class lives on <html>: the theme switcher rewrites body.className wholesale
  document.documentElement.classList.toggle('batch-side-right', state.panel.side === 'right');
}

function applyPanelWidth() {
  document.documentElement.style.setProperty('--batch-w', `${state.panel.width}px`);
}

// ------------------------------------------------------------------ records

/** Query of the record panel; the console bar search, the chips and the filters write into it. */
function recordQuery(extra = {}) {
  const p = state.panel;
  return query({
    q: p.q,
    product: p.product,
    tags: p.tags.join(','),
    tagMode: p.tags.length ? p.tagMode : '',
    sort: p.sort,
    page: p.page,
    size: PANEL_SIZE,
    ...extra,
  });
}

async function loadDock() {
  try {
    state.panel.dock = (await get(`/api/exports${query({
      page: 1, size: DOCK_LIMIT, sort: 'created_desc',
    })}`)).items;
  } catch (error) {
    ui.showError(error);
    state.panel.dock = [];
  }
  renderDock();
}

async function loadFacets() {
  try {
    const result = await get(`/api/exports/tags${query({
      q: state.panel.q, product: state.panel.product,
    })}`);
    state.panel.facets = result.items || [];
  } catch (error) {
    state.panel.facets = [];
  }
}

async function loadRecords() {
  try {
    const result = await get(`/api/exports${recordQuery()}`);
    state.panel.items = result.items;
    state.panel.total = result.total;
    state.panel.totalPages = result.totalPages;
  } catch (error) {
    ui.showError(error);
    state.panel.items = [];
    state.panel.total = 0;
    state.panel.totalPages = 0;
  }
  await loadFacets();
  renderList();
  renderTagMenu();
  renderDock();
  renderChips();
}

/** Loads one record with its product schema, then the first window of its rows. */
async function selectRecord(recordId) {
  if (!recordId) {
    return;
  }
  exportCard.hide();
  state.record.id = recordId;
  state.record.loading = true;
  state.rows = {
    q: '', size: state.rows.size, sort: state.rows.sort, filter: state.rows.filter,
    items: [], total: 0, matched: 0, headers: [], loading: false,
  };
  state.detail.rowNo = null;
  state.detail.col = { header: '', value: '', formula: '', type: '', shape: '', error: false };
  state.detail.sort = { key: null, dir: 0 };
  const filters = ui.byId('detailFilters');
  if (filters) {
    filters.dataset.recordId = '';
  }
  renderDock();
  renderPanel();
  renderSidebar();
  renderDetail();
  try {
    const item = await get(`/api/exports/${encodeURIComponent(recordId)}`);
    state.record.item = item;
    state.record.schema = item.productId ? await loadSchema(item.productId) : null;
  } catch (error) {
    state.record.item = null;
    state.record.schema = null;
    if (error.status === 404) {
      // the remembered record was deleted meanwhile: fall back to the newest one, silently
      state.record.id = null;
      savePrefs();
      const fallback = state.panel.dock[0] || state.panel.items[0];
      if (fallback) {
        await selectRecord(fallback.id);
        return;
      }
    } else {
      ui.showError(error);
    }
    renderDetail();
    savePrefs();
    return;
  } finally {
    state.record.loading = false;
  }
  savePrefs();
  await loadRows(true);
}

/** Product schema of a record; the field key and the value type of every column come from it. */
async function loadSchema(productId) {
  if (SCHEMAS.has(productId)) {
    return SCHEMAS.get(productId);
  }
  try {
    const schema = await get(`/api/products/${encodeURIComponent(productId)}`);
    SCHEMAS.set(productId, schema);
    return schema;
  } catch (error) {
    return null;
  }
}

// ------------------------------------------------------------------ rows

/**
 * Loads one window of the rows of the selected record.
 *
 * @param reset {@code true} to reload from the first row, {@code false} to append the next window
 */
async function loadRows(reset = true) {
  const rows = state.rows;
  if (!state.record.id) {
    rows.items = [];
    rows.total = 0;
    rows.matched = 0;
    rows.headers = [];
    renderSidebar();
    renderDetail();
    return;
  }
  if (rows.loading) {
    return;
  }
  rows.loading = true;
  try {
    const from = reset ? 0 : rows.items.length;
    const page = await get(`/api/exports/${encodeURIComponent(state.record.id)}/rows`
      + query({ q: rows.q, from, size: rows.size, sort: rows.sort, filter: rows.filter }));
    rows.headers = page.headers;
    rows.items = reset ? page.rows : rows.items.concat(page.rows);
    rows.total = page.total;
    rows.matched = page.matched;
    if (reset) {
      const keep = rows.items.some((row) => row.rowNo === state.detail.rowNo);
      state.detail.rowNo = keep && state.detail.rowNo
        ? state.detail.rowNo
        : (rows.items.length ? rows.items[0].rowNo : null);
    }
  } catch (error) {
    ui.showError(error);
    if (reset) {
      rows.items = [];
      rows.total = 0;
      rows.matched = 0;
      rows.headers = [];
      state.detail.rowNo = null;
    }
  } finally {
    rows.loading = false;
  }
  renderSidebar();
  renderDetail();
}

/** The selected row of the loaded window, {@code null} when it is not there. */
function currentRow() {
  if (state.detail.rowNo === null) {
    return null;
  }
  return state.rows.items.find((row) => row.rowNo === state.detail.rowNo) || null;
}

/** Moves the row selection; loads the next window when the end of the loaded one is reached. */
async function moveRow(delta) {
  const items = state.rows.items;
  if (!items.length) {
    return;
  }
  const index = items.findIndex((row) => row.rowNo === state.detail.rowNo);
  const target = index + delta;
  if (target < 0) {
    return;
  }
  if (target >= items.length) {
    if (items.length < state.rows.matched) {
      await loadRows(false);
      const grown = state.rows.items;
      const next = Math.min(index + delta, grown.length - 1);
      if (next >= 0) {
        state.detail.rowNo = grown[next].rowNo;
        renderSidebar();
        renderDetail();
      }
    }
    return;
  }
  state.detail.rowNo = items[target].rowNo;
  renderSidebar();
  renderDetail();
}

// ------------------------------------------------------------------ dock

/** Month and day of a stored timestamp, shown on the dock square. */
function stampParts(value) {
  const stamp = String(value || '');
  return { month: stamp.slice(5, 7), day: stamp.slice(8, 10) };
}

function renderDock() {
  const dock = ui.byId('exportDock');
  if (!dock) {
    return;
  }
  const chips = state.panel.dock.map((item) => {
    const active = item.id === state.record.id;
    const { month, day } = stampParts(item.createdAt);
    const label = `${item.fileName} · ${item.productName || '—'} · ${item.rowCount} 行 · ${item.createdAt}`
      + '（悬停预览 · 单击在侧栏列出该记录的数据行）';
    const marks = [];
    if (item.recalcWorkbook && item.recalcWorkbook.exists) {
      marks.push('ƒ');
    }
    if (item.options && item.options.formulaErrorCount) {
      marks.push('!');
    }
    return `<span class="bd-slot">
      <button class="bd-chip${active ? ' active' : ''}" data-record="${ui.escapeHtml(item.id)}"
              title="${ui.escapeHtml(label)}" aria-label="${ui.escapeHtml(label)}">
        <span class="bd-mm">${ui.escapeHtml(month)}</span><span class="bd-dd">${ui.escapeHtml(day)}</span>
      </button>
      ${marks.length ? `<span class="bd-badge" aria-hidden="true">${marks.join('')}</span>` : ''}
    </span>`;
  });
  dock.innerHTML = `
    <button class="bd-btn${state.panel.open ? ' on' : ''}" id="dockToggle"
            title="导出记录（B）" aria-label="导出记录">☰</button>
    <button class="bd-btn${state.panel.favoritesOpen ? ' on' : ''}" id="dockFavorites"
            title="收藏夹（F）" aria-label="收藏夹">★</button>
    <div class="bd-sep"></div>
    <div class="bd-recent">${chips.join('') || '<span class="bd-empty">没有导出记录</span>'}</div>
    <div class="bd-sep"></div>
    <button class="bd-btn" id="dockFlip" title="停靠到${state.panel.side === 'left' ? '右' : '左'}侧"
            aria-label="切换停靠侧">⇄</button>
    <button class="bd-btn" id="dockRefresh" title="刷新导出记录" aria-label="刷新">↻</button>`;
  dock.querySelectorAll('button[data-record]').forEach((button) => {
    // hovering previews the record, a single click lists its rows in the sidebar
    button.addEventListener('mouseenter', () => {
      exportCard.cancelScheduledHide();
      exportCard.scheduleShow(200, () => {
        const item = findRecord(button.dataset.record);
        if (item) {
          exportCard.show(button, item, {
            mode: 'hover',
            side: state.panel.side === 'left' ? 'left' : 'right',
            onOpen: selectRecord,
          });
        }
      });
    });
    button.addEventListener('mouseleave', () => {
      exportCard.cancelScheduledShow();
      exportCard.scheduleHide();
    });
    button.addEventListener('click', () => selectRecord(button.dataset.record));
  });
  ui.byId('dockToggle').addEventListener('click', () => togglePanel());
  ui.byId('dockFavorites').addEventListener('click', () => toggleFavorites());
  ui.byId('dockFlip').addEventListener('click', flipSide);
  ui.byId('dockRefresh').addEventListener('click', refreshAll);
}

/** Record of the loaded page, of the dock or the selected one, {@code null} when it is none. */
function findRecord(recordId) {
  return state.panel.items.find((item) => item.id === recordId)
    || state.panel.dock.find((item) => item.id === recordId)
    || (state.record.item && state.record.item.id === recordId ? state.record.item : null);
}

function flipSide() {
  state.panel.side = state.panel.side === 'left' ? 'right' : 'left';
  applySide();
  savePrefs();
  renderDock();
  ui.toast(`已停靠到${state.panel.side === 'left' ? '左' : '右'}侧`, 'ok');
}

// ------------------------------------------------------------------ record panel

function togglePanel(force) {
  state.panel.open = force === undefined ? !state.panel.open : force;
  if (state.panel.open) {
    state.panel.favoritesOpen = false;
  }
  savePrefs();
  renderPanel();
  renderFavorites();
  renderDock();
  if (state.panel.open) {
    loadRecords();
  }
}

/** Opens the favorites drawer; the two drawers never share the screen. */
function toggleFavorites(force) {
  state.panel.favoritesOpen = force === undefined ? !state.panel.favoritesOpen : force;
  if (state.panel.favoritesOpen) {
    state.panel.open = false;
    loadFavorites().then(renderFavorites);
  }
  renderPanel();
  renderDock();
  renderFavorites();
}

async function loadFavorites() {
  try {
    state.panel.favorites = (await get(`/api/exports${query({
      favorite: 'true', page: 1, size: 50, sort: 'created_desc',
    })}`)).items;
  } catch (error) {
    ui.showError(error);
    state.panel.favorites = [];
  }
}

/** Drawer listing the starred records, with the same entries as the record panel. */
function renderFavorites() {
  const panel = ui.byId('exportFavorites');
  if (!panel) {
    return;
  }
  panel.hidden = !state.panel.favoritesOpen;
  if (!state.panel.favoritesOpen) {
    panel.innerHTML = '';
    return;
  }
  panel.innerHTML = `
    <div class="bp-head">
      <span class="bp-title">收藏夹</span>
      <span class="bp-count">${state.panel.favorites.length}</span>
      <span class="bp-head-right">
        <button class="bp-icon" id="favClose" title="关闭（Esc）" aria-label="关闭">✕</button>
      </span>
    </div>
    <div class="bp-hint">单击查看记录详情 · 双击在侧栏列出行</div>
    <div class="bp-list">${state.panel.favorites.map(recordItemHtml).join('')
      || '<div class="bp-empty">还没有收藏的导出记录：在列表里点 ☆</div>'}</div>`;
  ui.byId('favClose').addEventListener('click', () => toggleFavorites(false));
  bindListItems(panel);
}

/** Stars or unstars one record and repaints both lists. */
async function toggleFavorite(recordId) {
  const item = findRecord(recordId);
  if (!item) {
    return;
  }
  try {
    const result = await patch(`/api/exports/${encodeURIComponent(recordId)}/favorite`, {
      favorite: !item.favorite,
    });
    item.favorite = Boolean(result.favorite);
    ui.toast(result.favorite ? '已收藏' : '已取消收藏', 'ok');
    await loadRecords();
    await loadDock();
    if (state.panel.favoritesOpen) {
      renderFavorites();
    }
  } catch (error) {
    ui.showError(error);
  }
}

/** Chips of one record, in the order the panel shows them. */
function itemTags(item) {
  const scopeLabel = item.scopeType === 'BATCH' ? '整批' : '非整批';
  const scope = item.batchId
    ? `<a class="bp-fixed" href="/batches/${encodeURIComponent(item.batchId)}"
         title="${scopeLabel}导出 · 所属批次 ${ui.escapeHtml(item.batchId)}">${scopeLabel}</a>`
    : `<span class="bp-fixed" title="${scopeLabel}导出（按所选记录导出，未关联单个批次）">${scopeLabel}</span>`;
  const chips = [scope];
  if (item.productGroupName) {
    chips.push(`<span class="bp-fixed" title="产品组">${ui.escapeHtml(item.productGroupName)}</span>`);
  }
  if (item.baseProductName) {
    chips.push(`<span class="bp-fixed" title="基产品">${ui.escapeHtml(item.baseProductName)}</span>`);
  }
  if (item.productName) {
    chips.push(`<span class="bp-fixed" title="产品">${ui.escapeHtml(item.productName)}</span>`);
  }
  (item.tags || []).forEach((tag) => {
    // a custom tag is one more chip of the same row, not a different kind of badge
    chips.push(`<span class="bp-fixed" data-tag="${ui.escapeHtml(tag)}" title="标签">${
      ui.escapeHtml(tag)}</span>`);
  });
  chips.push(`<span class="bp-count" title="数据行数">${item.rowCount} 行</span>`);
  chips.push(`<span class="bp-count" title="文件大小">${ui.bytes(item.fileSize)}</span>`);
  return chips.join('');
}

/** One record of the panel: name, optional note, export time, then the chips of the record. */
function recordItemHtml(item) {
  const active = item.id === state.record.id;
  const name = item.name || item.fileName || item.id;
  const errorCount = Number((item.options && item.options.formulaErrorCount) || 0);
  const note = item.note
    ? `<div class="bp-note" title="${ui.escapeHtml(item.note)}">${
      ui.escapeHtml(item.note.split('\n')[0])}</div>`
    : '';
  return `
    <div class="bp-item${active ? ' active' : ''}" data-record-item="${ui.escapeHtml(item.id)}"
         title="单击查看记录详情 · 双击在侧栏列出数据行">
      <div class="bp-item-head">
        <button class="bp-open" data-detail="${ui.escapeHtml(item.id)}"
                title="${ui.escapeHtml(`${name}\n文件：${item.fileName || '—'}\n单击查看记录详情 · 双击在侧栏列出该记录的数据行`)}">${
  ui.escapeHtml(name)}</button>
        <div class="bp-actions">
          <button class="bp-act${item.favorite ? ' on' : ''}" data-favorite="${ui.escapeHtml(item.id)}"
                  title="${item.favorite ? '取消收藏' : '收藏'}">${item.favorite ? '★' : '☆'}</button>
          <button class="bp-act" data-tags="${ui.escapeHtml(item.id)}"
                  title="编辑导出记录（名称 / 批次名称 / 备注 / 标签）">✎</button>
          ${item.fileExists
    ? ui.iconLink('download', item.downloadUrl, '下载 CSV 文件', 'bp-act')
    : '<span class="bp-act" aria-disabled="true" title="文件已不在磁盘上">×</span>'}
          <button class="bp-act danger" data-delete="${ui.escapeHtml(item.id)}"
                  title="删除导出记录（连同存档的 CSV、重算工作簿与公式清单）">${ui.icon('trash', 13)}</button>
        </div>
      </div>
      ${note}
      <div class="bp-meta">
        <span class="mono" title="导出时间">${ui.escapeHtml(item.createdAt)}</span>
        ${errorCount ? `<span class="bp-tag warn" title="公式重算失败 ${errorCount} 个单元格">错误 ${errorCount}</span>` : ''}
      </div>
      <div class="bp-tags">${itemTags(item)}</div>
    </div>`;
}

/** Product picker grouped by base product, the way the catalog is organised. */
function productOptions() {
  const groups = new Map();
  PRODUCTS.forEach((product) => {
    const key = product.baseProductName || '';
    if (!groups.has(key)) {
      groups.set(key, []);
    }
    groups.get(key).push(product);
  });
  const none = `<option value=""${state.panel.product ? '' : ' selected'}>全部产品</option>`;
  const blocks = [...groups.entries()]
    .sort((left, right) => left[0].localeCompare(right[0], 'zh'))
    .map(([base, products]) => {
      const options = products
        .sort((left, right) => left.name.localeCompare(right.name, 'zh'))
        .map((product) => `<option value="${ui.escapeHtml(product.name)}"${
          product.name === state.panel.product ? ' selected' : ''}>${ui.escapeHtml(product.name)}</option>`)
        .join('');
      return base ? `<optgroup label="${ui.escapeHtml(base)}">${options}</optgroup>` : options;
    })
    .join('');
  return none + blocks;
}

/** Tag picker: a multi-select menu with the AND / OR switch, like the batch console. */
function tagFilterLabel(p) {
  if (!p.tags.length) {
    return '全部标签';
  }
  const mode = p.tagMode === 'ALL' ? '且' : '或';
  if (p.tags.length === 1) {
    return `标签：${p.tags[0]}`;
  }
  return `标签：${p.tags[0]} +${p.tags.length - 1}（${mode}）`;
}

/**
 * Items of the tag menu: the AND / OR switch on top, then one checkbox per tag facet.
 *
 * <p>A selected tag the facets no longer offer still gets an item, so a filter can never show a
 * value the user cannot see or clear.
 */
function tagFilterMenu() {
  const p = state.panel;
  const chosen = new Set(p.tags);
  const items = p.facets.slice();
  chosen.forEach((tag) => {
    if (!items.some((item) => item.value === tag)) {
      items.push({ value: tag, count: null });
    }
  });
  const head = `<div class="bp-taghead">
      <span class="bp-taghead-label">多标签</span>
      <div class="bp-tagmode" role="group" aria-label="标签匹配方式">
        <button type="button" data-tagmode="ANY" class="${p.tagMode === 'ANY' ? 'on' : ''}"
                title="命中任一标签">或</button>
        <button type="button" data-tagmode="ALL" class="${p.tagMode === 'ALL' ? 'on' : ''}"
                title="命中全部标签">且</button>
      </div>
    </div>`;
  if (!items.length) {
    return `${head}<div class="bp-tagempty muted">没有可用的标签</div>`;
  }
  return head + items.map((item) => `
    <label class="bp-tagitem">
      <input type="checkbox" data-tag="${ui.escapeHtml(item.value)}"${chosen.has(item.value) ? ' checked' : ''}>
      <span>${ui.escapeHtml(item.value)}</span>
      ${item.count === null ? '' : `<span class="muted">(${item.count})</span>`}
    </label>`).join('')
    + (chosen.size ? '<button type="button" class="bp-tagclear" id="bpTagClear">清除标签筛选</button>' : '');
}

function renderPanel() {
  const p = state.panel;
  const panel = ui.byId('exportPanel');
  if (!panel) {
    return;
  }
  panel.hidden = !p.open;
  if (!p.open) {
    panel.innerHTML = '';
    return;
  }
  const rows = p.items.map(recordItemHtml).join('');
  panel.innerHTML = `
    <div class="bp-head">
      <span class="bp-title">导出记录</span>
      <span class="bp-count" id="bpCount">${p.total}</span>
      <span class="bp-head-right">
        <button class="bp-icon" id="bpFlip" title="停靠到${p.side === 'left' ? '右' : '左'}侧"
                aria-label="切换停靠侧">⇄</button>
        <button class="bp-icon" id="bpClose" title="关闭（Esc）" aria-label="关闭">✕</button>
      </span>
    </div>
    <div class="bp-resize" id="bpResize" title="拖动调整宽度"></div>
    <div class="bp-controls bp-folds">
      <div class="bp-fold${p.searchOpen ? '' : ' closed'}" id="bpSearchFold">
        <div class="bp-fold-head" role="button" tabindex="0"
             aria-expanded="${p.searchOpen ? 'true' : 'false'}"
             title="${p.searchOpen ? '收起搜索' : '展开搜索'}">
          <span class="bp-fold-label">搜索</span>
          <span class="bp-fold-toggle" aria-hidden="true">${p.searchOpen ? '▾' : '▸'}</span>
        </div>
        <div class="bp-fold-body bp-search">
          <input type="search" id="bpSearch" autocomplete="off"
                 placeholder="搜索名称 / 文件名 / 产品 / 备注 / 标签…"
                 title="支持 name: file: product: note: tag: id: batch: 等限定词，点「语法」查看"
                 value="${ui.escapeHtml(p.q)}">
          <button type="button" class="df-help" id="bpSearchHelp" title="搜索语法说明">语法</button>
        </div>
      </div>
      <div class="bp-fold${p.filterOpen ? '' : ' closed'}" id="bpFilterFold">
        <div class="bp-fold-head" role="button" tabindex="0"
             aria-expanded="${p.filterOpen ? 'true' : 'false'}"
             title="${p.filterOpen ? '收起筛选' : '展开筛选'}">
          <span class="bp-fold-label">筛选</span>
          <span class="bp-fold-toggle" aria-hidden="true">${p.filterOpen ? '▾' : '▸'}</span>
        </div>
        <div class="bp-fold-body bp-filter-body">
          <div class="bp-row">
            <select id="bpProduct" aria-label="产品">${productOptions()}</select>
            <select id="bpSort" class="bp-sort" aria-label="排序">
              <option value="created_desc"${p.sort === 'created_desc' ? ' selected' : ''}>导出时间 ↓</option>
              <option value="created_asc"${p.sort === 'created_asc' ? ' selected' : ''}>导出时间 ↑</option>
              <option value="rows_desc"${p.sort === 'rows_desc' ? ' selected' : ''}>行数 ↓</option>
              <option value="rows_asc"${p.sort === 'rows_asc' ? ' selected' : ''}>行数 ↑</option>
              <option value="size_desc"${p.sort === 'size_desc' ? ' selected' : ''}>文件大小 ↓</option>
              <option value="size_asc"${p.sort === 'size_asc' ? ' selected' : ''}>文件大小 ↑</option>
            </select>
          </div>
          <div class="bp-row">
            <div class="bp-tagfilter" id="bpTagFilter">
              <button type="button" class="bp-tagbtn" id="bpTagBtn" aria-haspopup="true"
                      aria-expanded="${p.tagOpen ? 'true' : 'false'}"
                      title="标签筛选（可多选，可切换「或 / 且」）">${ui.escapeHtml(tagFilterLabel(p))}</button>
              <div class="bp-tagmenu" id="bpTagMenu"${p.tagOpen ? '' : ' hidden'}>${tagFilterMenu()}</div>
            </div>
          </div>
        </div>
      </div>
    </div>
    <div class="bp-list" id="bpList">${rows || '<div class="bp-empty">没有匹配的导出记录</div>'}</div>
    <div class="bp-foot"><div class="pagination" id="bpPager"></div></div>`;

  ui.byId('bpClose').addEventListener('click', () => togglePanel(false));
  ui.byId('bpFlip').addEventListener('click', flipSide);
  bindPanelResize(panel);
  bindFold('bpSearchFold', 'searchOpen');
  bindFold('bpFilterFold', 'filterOpen');

  const search = panel.querySelector('#bpSearch');
  search.addEventListener('input', debounce(() => {
    p.q = (search.value || '').trim();
    p.page = 1;
    const bar = ui.byId('recordSearch');
    if (bar) {
      bar.value = p.q;
    }
    loadRecords();
    renderChips();
  }));
  panel.querySelector('#bpSearchHelp').addEventListener('click', showSearchHelp);
  panel.querySelector('#bpProduct').addEventListener('change', (event) => {
    p.product = event.target.value;
    p.page = 1;
    loadRecords();
    renderChips();
  });
  panel.querySelector('#bpSort').addEventListener('change', (event) => {
    p.sort = event.target.value;
    p.page = 1;
    loadRecords();
  });
  // the tag picker is repainted whenever the facets change, so its handler is a property
  bindTagFilter(panel);
  bindListItems(panel);
}

/**
 * Wires the multi-select tag menu: the open / close button, the AND / OR switch and the checkboxes.
 *
 * <p>The panel is rebuilt on every reload, so the open state lives in the panel state and is restored
 * by {@link renderPanel}; closing here only hides the menu.
 */
function bindTagFilter(panel) {
  const p = state.panel;
  const button = panel.querySelector('#bpTagBtn');
  const menu = panel.querySelector('#bpTagMenu');
  if (!button || !menu) {
    return;
  }
  const reload = () => {
    p.page = 1;
    loadRecords();
    renderChips();
  };
  button.addEventListener('click', (event) => {
    event.stopPropagation();
    p.tagOpen = !p.tagOpen;
    menu.hidden = !p.tagOpen;
    button.setAttribute('aria-expanded', p.tagOpen ? 'true' : 'false');
  });
  menu.addEventListener('click', (event) => event.stopPropagation());
  bindTagMenuItems(menu);
}

/** Binds the switches and checkboxes of the tag menu; called again whenever its content is rebuilt. */
function bindTagMenuItems(menu) {
  const p = state.panel;
  const reload = () => {
    p.page = 1;
    loadRecords();
    renderChips();
  };
  menu.querySelectorAll('button[data-tagmode]').forEach((switchButton) => {
    switchButton.addEventListener('click', () => {
      p.tagMode = switchButton.dataset.tagmode;
      p.tagOpen = true;
      reload();
    });
  });
  menu.querySelectorAll('input[data-tag]').forEach((checkbox) => {
    checkbox.addEventListener('change', () => {
      const tag = checkbox.dataset.tag;
      p.tags = checkbox.checked
        ? [...p.tags.filter((item) => item !== tag), tag]
        : p.tags.filter((item) => item !== tag);
      p.tagOpen = true;
      reload();
    });
  });
  const clear = menu.querySelector('#bpTagClear');
  if (clear) {
    clear.addEventListener('click', () => {
      p.tags = [];
      p.tagOpen = true;
      reload();
    });
  }
}

/** Closes the tag menu when the click lands outside it; registered once with the other dismissals. */
function closeTagFilterOnOutsideClick(event) {
  const p = state.panel;
  if (!p.tagOpen) {
    return;
  }
  const target = event.target;
  if (target instanceof Element && target.closest('#bpTagFilter')) {
    return;
  }
  p.tagOpen = false;
  const menu = ui.byId('bpTagMenu');
  const button = ui.byId('bpTagBtn');
  if (menu) {
    menu.hidden = true;
  }
  if (button) {
    button.setAttribute('aria-expanded', 'false');
  }
}

/**
 * Repaints only the record list and its pager.
 *
 * <p>Searching and filtering repaint this part instead of the whole panel, so the search box keeps the
 * caret and the open dropdowns keep their state.
 */
function renderList() {
  const list = ui.byId('bpList');
  if (!list) {
    return;
  }
  list.innerHTML = state.panel.items.map(recordItemHtml).join('')
    || '<div class="bp-empty">没有匹配的导出记录</div>';
  // the header count is the size of the current filter, not of the last full panel render
  const count = ui.byId('bpCount');
  if (count) {
    count.textContent = String(state.panel.total);
  }
  bindListItems(list);
  ui.renderPager('bpPager', state.panel.page, state.panel.totalPages, state.panel.total, (page) => {
    state.panel.page = page;
    loadRecords();
  });
}

/** Opening a record's card, browsing it and editing its tags. */
function bindListItems(root) {
  root.querySelectorAll('button[data-detail]').forEach((button) => {
    button.addEventListener('click', () => {
      const record = findRecord(button.dataset.detail);
      if (record) {
        exportCard.show(button, record, {
          side: state.panel.side === 'left' ? 'left' : 'right',
          onOpen: selectRecord,
        });
      }
    });
    button.addEventListener('dblclick', () => selectRecord(button.dataset.detail));
  });
  root.querySelectorAll('[data-record-item]').forEach((item) => {
    // the whole card is the hit area of the detail card; its own buttons keep their meaning
    const ownControl = (event) => event.target.closest(
      '.bp-act, a, button[data-detail], button[data-tags], button[data-favorite]');
    item.addEventListener('click', (event) => {
      if (ownControl(event)) {
        return;
      }
      const record = findRecord(item.dataset.recordItem);
      if (record) {
        exportCard.show(item, record, {
          side: state.panel.side === 'left' ? 'left' : 'right',
          onOpen: selectRecord,
        });
      }
    });
    item.addEventListener('dblclick', (event) => {
      if (ownControl(event)) {
        return;
      }
      selectRecord(item.dataset.recordItem);
    });
  });
  root.querySelectorAll('button[data-tags]').forEach((button) => {
    button.addEventListener('click', () => openRecordEditor(button.dataset.tags));
  });
  root.querySelectorAll('button[data-favorite]').forEach((button) => {
    button.addEventListener('click', () => toggleFavorite(button.dataset.favorite));
  });
  root.querySelectorAll('button[data-delete]').forEach((button) => {
    button.addEventListener('click', () => deleteRecord(button.dataset.delete));
  });
}

/**
 * Deletes one record together with the files it kept: the stored CSV, the recalculated workbook and
 * the formula side file. The batch, its cases and the upload behind it belong to the import and stay.
 */
async function deleteRecord(recordId) {
  const item = findRecord(recordId);
  const label = (item && (item.name || item.fileName)) || recordId;
  if (!window.confirm(`删除导出记录「${label}」？\n存档的 CSV、重算工作簿与公式清单会一并删除，无法恢复。`)) {
    return;
  }
  try {
    await del(`/api/exports/${encodeURIComponent(recordId)}`);
    ui.toast('导出记录已删除', 'ok');
    exportCard.hide();
    if (state.record.id === recordId) {
      // the browsed record is gone: drop the selection, the next record is picked once the lists reload
      state.record.id = null;
      state.record.item = null;
      state.record.schema = null;
      state.rows = {
        q: '', size: state.rows.size, sort: state.rows.sort, filter: state.rows.filter,
        items: [], total: 0, matched: 0, headers: [], loading: false,
      };
      state.detail.rowNo = null;
      savePrefs();
      renderSidebar();
      renderDetail();
    }
    await loadRecords();
    await loadDock();
    if (state.panel.favoritesOpen) {
      renderFavorites();
    }
    if (!state.record.id) {
      const next = state.panel.dock[0] || state.panel.items[0];
      if (next) {
        await selectRecord(next.id);
      }
    }
  } catch (error) {
    ui.showError(error);
  }
}

/** Repaints the tag menu (its counts depend on the facets) without rebuilding the whole panel. */
function renderTagMenu() {
  const button = ui.byId('bpTagBtn');
  const menu = ui.byId('bpTagMenu');
  if (button) {
    button.textContent = tagFilterLabel(state.panel);
  }
  if (menu) {
    menu.innerHTML = tagFilterMenu();
    menu.hidden = !state.panel.tagOpen;
    bindTagMenuItems(menu);
  }
}

/** Collapsible block of the panel (search / filter); the state survives a repaint. */
function bindFold(foldId, key) {
  const head = ui.byId(foldId).querySelector('.bp-fold-head');
  const toggle = () => {
    state.panel[key] = !state.panel[key];
    renderPanel();
  };
  head.addEventListener('click', toggle);
  head.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      toggle();
    }
  });
}

/** Drags the panel's inner edge to change its width. */
function bindPanelResize(panel) {
  const grip = panel.querySelector('.bp-resize');
  if (!grip) {
    return;
  }
  grip.addEventListener('mousedown', (event) => {
    event.preventDefault();
    const startX = event.clientX;
    const startWidth = panel.getBoundingClientRect().width;
    const sign = state.panel.side === 'left' ? 1 : -1;
    grip.classList.add('active');
    const onMove = (moveEvent) => {
      state.panel.width = Math.max(300,
        Math.min(680, Math.round(startWidth + (moveEvent.clientX - startX) * sign)));
      applyPanelWidth();
    };
    const onUp = () => {
      grip.classList.remove('active');
      document.removeEventListener('mousemove', onMove);
      document.removeEventListener('mouseup', onUp);
      savePrefs();
    };
    document.addEventListener('mousemove', onMove);
    document.addEventListener('mouseup', onUp);
  });
}

/**
 * Dialog that edits one record: the name of its source batch, the record note and its tags.
 *
 * <p>The batch name belongs to the batch, not to the record, so it is saved through the batch
 * endpoint (a name already taken inside the task is rejected there); the note is the record's own
 * remark. Both are console metadata, the stored CSV is never touched.
 */
async function openRecordEditor(recordId) {
  const item = findRecord(recordId);
  if (!item) {
    return;
  }
  // the floating detail card would keep showing the values this dialog is about to change
  exportCard.hide();
  const presets = await predefinedTags();
  const batch = item.batchId ? await get(`/api/batches/${encodeURIComponent(item.batchId)}`)
    .catch(() => null) : null;
  const modal = ui.openModal('编辑导出记录', `
    <div class="be-field">
      <label class="be-label" for="recName">记录名称</label>
      <input id="recName" type="text" maxlength="256" value="${ui.escapeHtml(item.name || item.fileName || '')}"
        placeholder="列表里显示的名称，默认是导出的文件名">
      <p class="muted mono-sm">文件：${ui.escapeHtml(item.fileName || '—')}</p>
    </div>
    <div class="be-field">
      <label class="be-label" for="recBatchName">批次名称</label>
      <input id="recBatchName" type="text" maxlength="256" value="${ui.escapeHtml((batch && batch.name) || '')}"
        placeholder="例如：IRS 回归批次"${batch ? '' : ' disabled'}>
      <p class="muted">${batch
    ? '改的是来源批次的名称，批次浏览、导出记录等处会一起更新'
    : '该记录没有关联批次，无法修改批次名称'}</p>
    </div>
    <div class="be-field">
      <label class="be-label" for="recNote">备注</label>
      <textarea id="recNote" rows="3" maxlength="2000"
        placeholder="记录本次导出的用途、注意事项，可多行">${ui.escapeHtml(item.note || '')}</textarea>
    </div>
    <div class="be-field">
      <label class="be-label" for="metaTagInput">标签</label>
      ${tagEditorHtml(presets)}
      <p class="muted">标签用于导出浏览里的分组与筛选，最多 10 个。</p>
    </div>`, `
    <button class="tool-btn" data-act="cancel">取消</button>
    <button class="tool-btn primary" data-act="save">保存</button>`);
  const tags = bindTagEditor(modal.root, item.tags || [], presets);
  modal.root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  modal.root.querySelector('[data-act="save"]').addEventListener('click', async () => {
    const recordName = modal.root.querySelector('#recName').value.trim();
    const name = modal.root.querySelector('#recBatchName').value.trim();
    const note = modal.root.querySelector('#recNote').value;
    if (batch && !name) {
      ui.toast('批次名称不能为空', 'bad');
      modal.root.querySelector('#recBatchName').focus();
      return;
    }
    try {
      // a blank record name restores the default, which the server fills from the file name
      if (recordName !== (item.name || '')) {
        await patch(`/api/exports/${encodeURIComponent(recordId)}/name`, { name: recordName });
      }
      if (batch && name !== (batch.name || '')) {
        await patch(`/api/batches/${encodeURIComponent(item.batchId)}/name`, { name });
      }
      if (note !== (item.note || '')) {
        await patch(`/api/exports/${encodeURIComponent(recordId)}/note`, { note });
      }
      const before = JSON.stringify(item.tags || []);
      if (JSON.stringify(tags) !== before) {
        await patch(`/api/exports/${encodeURIComponent(recordId)}/tags`, { tags });
      }
      modal.close();
      ui.toast('导出记录已更新', 'ok');
      await loadRecords();
      await loadDock();
      if (state.panel.favoritesOpen) {
        renderFavorites();
      }
      if (state.record.item && state.record.item.id === recordId) {
        state.record.item = await get(`/api/exports/${encodeURIComponent(recordId)}`);
        renderDetail();
      }
    } catch (error) {
      ui.showError(error);
    }
  });
}

/** Filter chips of the console bar: the record search, the product and the tag filter. */
function renderChips() {
  const p = state.panel;
  const chips = [];
  if (p.q) {
    chips.push({ key: 'q', label: `搜索：${p.q}` });
  }
  if (p.product) {
    chips.push({ key: 'product', label: `产品：${p.product}` });
  }
  if (p.tags.length) {
    // one chip for the whole selection, so the mode is part of the label and a single ✕ clears it
    chips.push({
      key: 'tags',
      label: `标签：${p.tags.join('、')}（${p.tagMode === 'ALL' ? '且' : '或'}）`,
    });
  }
  const host = ui.byId('filterChips');
  if (!host) {
    return;
  }
  host.innerHTML = chips.map((chip) => `<span class="bp-chip" data-clear="${ui.escapeHtml(chip.key)}">${
    ui.escapeHtml(chip.label)}<span class="bp-chip-x">✕</span></span>`).join('')
    + (chips.length > 1 ? '<button type="button" class="filter-clear-all" id="chipClearAll">清除全部</button>' : '');
  host.querySelectorAll('[data-clear]').forEach((chip) => {
    chip.addEventListener('click', () => {
      const key = chip.dataset.clear;
      if (key === 'q') {
        p.q = '';
        const input = ui.byId('recordSearch');
        if (input) {
          input.value = '';
        }
      } else if (key === 'product') {
        p.product = '';
      } else {
        p.tags = [];
        p.tagOpen = false;
      }
      p.page = 1;
      loadRecords();
      renderChips();
    });
  });
  const clearAll = ui.byId('chipClearAll');
  if (clearAll) {
    clearAll.addEventListener('click', () => {
      p.q = '';
      p.product = '';
      p.tags = [];
      p.tagOpen = false;
      p.page = 1;
      const input = ui.byId('recordSearch');
      if (input) {
        input.value = '';
      }
      loadRecords();
      renderChips();
    });
  }
}

// ------------------------------------------------------------------ sidebar (rows)

/** Short preview of a row: its first non-empty cell. */
function rowPreview(row) {
  const text = (row.cells || []).find((cell) => cell && String(cell).trim() !== '') || '';
  return text.length > 26 ? `${text.slice(0, 26)}…` : text;
}

function renderSidebar() {
  const rows = state.rows;
  if (!ui.byId('rowList')) {
    return;
  }
  const nav = ui.byId('rowNav');
  nav.innerHTML = `
    <button class="side-btn" id="rowPrev" title="上一行（K）" aria-label="上一行">↑</button>
    <button class="side-btn" id="rowNext" title="下一行（J）" aria-label="下一行">↓</button>
    <button class="side-btn" id="rowValidateAll"
            title="批量校验：按产品字段的校验规则检查这份导出的全部行"
            aria-label="批量校验"${state.record.item ? '' : ' disabled'}>${ui.icon('validate', 14)}</button>
    <button class="side-btn" id="rowCompareAll"
            title="批量对比：把这份导出记录与另一条记录逐行对比"
            aria-label="批量对比"${state.record.item ? '' : ' disabled'}>${ui.icon('diff', 14)}</button>`;
  ui.byId('rowPrev').addEventListener('click', () => moveRow(-1));
  ui.byId('rowNext').addEventListener('click', () => moveRow(1));
  ui.byId('rowValidateAll').addEventListener('click', () => {
    const item = state.record.item;
    if (!item) {
      return;
    }
    openValidationPanel(`/api/exports/${encodeURIComponent(item.id)}/validation`, {
      title: '导出记录字段值校验',
      subtitle: `导出 ${item.fileName} · ${item.rowCount} 行`,
    });
  });
  ui.byId('rowCompareAll').addEventListener('click', () => {
    const item = state.record.item;
    if (item) {
      openExportCompare(item);
    }
  });

  ui.setHtml('rowCount', String(rows.matched));

  const items = rows.items.map((row) => {
    const active = row.rowNo === state.detail.rowNo;
    const preview = rowPreview(row);
    return `
      <button class="cs-item${active ? ' active' : ''}" data-rowno="${row.rowNo}">
        <span class="cs-id mono">#${row.rowNo}</span>
        ${preview ? `<span class="cs-key mono" title="${ui.escapeHtml(preview)}">${ui.escapeHtml(preview)}</span>` : ''}
      </button>`;
  });
  ui.setHtml('rowList', items.join('') || `<div class="cs-empty">${state.record.item
    ? (rows.q || rows.filter !== 'all' ? '没有匹配的行' : '该记录没有数据行')
    : '在上方 dock 或导出记录面板里选择一条记录'}</div>`);
  ui.byId('rowList').querySelectorAll('button[data-rowno]').forEach((button) => {
    button.addEventListener('click', () => {
      state.detail.rowNo = Number(button.dataset.rowno);
      renderSidebar();
      renderDetail();
    });
  });
  const activeItem = ui.byId('rowList').querySelector('.cs-item.active');
  if (activeItem) {
    // keyboard navigation walks the list, so the selected row has to stay on screen
    activeItem.scrollIntoView({ block: 'nearest' });
  }

  const foot = ui.byId('rowFoot');
  const more = rows.items.length < rows.matched;
  foot.className = more ? 'side-foot' : 'side-foot muted';
  foot.innerHTML = rows.items.length
    ? `<span>已加载 ${rows.items.length} / ${rows.matched}</span>`
      + (more ? '<button class="tool-btn small" id="rowMore">加载更多</button>' : '')
    : '';
  const moreBtn = ui.byId('rowMore');
  if (moreBtn) {
    moreBtn.addEventListener('click', () => loadRows(false));
  }
}

// ------------------------------------------------------------------ main area

/** Field of the product behind one column, {@code null} for a column the product does not declare. */
function fieldOfColumn(header) {
  const schema = state.record.schema;
  if (!schema || !Array.isArray(schema.fields)) {
    return null;
  }
  const name = String(header || '').trim().toLowerCase();
  return schema.fields.find((field) => String(field.header || '').trim().toLowerCase() === name) || null;
}

/** Formula errors of the record, keyed by data row and lower case column header. */
function formulaErrorMap(item) {
  const map = new Map();
  const list = (item && item.options && item.options.formulaErrors) || [];
  for (const error of list) {
    const row = Number(error.exportRow);
    const header = String(error.header || error.fieldKey || '').trim().toLowerCase();
    if (!Number.isFinite(row) || row <= 0 || !header) {
      continue;
    }
    if (!map.has(row)) {
      map.set(row, new Map());
    }
    map.get(row).set(header, error);
  }
  return map;
}

/**
 * Value of the product key of one row: the column the product marked as unique, empty when the record
 * has no such column (a file exported from a product without a key field) or the cell is blank.
 */
function keyValueOf(row) {
  const schema = state.record.schema;
  const fields = schema && Array.isArray(schema.fields) ? schema.fields : [];
  const key = fields.find((field) => field && field.keyField);
  if (!key) {
    return '';
  }
  const name = String(key.header || '').trim().toLowerCase();
  const column = state.rows.headers.findIndex(
    (header) => String(header || '').trim().toLowerCase() === name,
  );
  if (column < 0) {
    return '';
  }
  const cell = row.cells[column];
  return cell === undefined || cell === null ? '' : String(cell).trim();
}

/** One row of the field table: a column of the record's CSV with its product field, when known. */
function fieldRow(header, column, row, errors) {
  const field = fieldOfColumn(header);
  const value = row.cells[column] === undefined || row.cells[column] === null
    ? '' : String(row.cells[column]);
  const formulas = row.formulas || {};
  // the value type the definition picked for the field: a named one ("CLEAR_STATUS") or a system
  // code ("TEXT"); the column shows that name and the filter compares against it
  const valueType = field
    ? (field.valueTypeLabel && field.valueTypeLabel.trim() ? field.valueTypeLabel.trim() : (field.type || ''))
    : '';
  return {
    header: header || `列 ${column + 1}`,
    column,
    fieldKey: field ? field.key : '',
    isKey: Boolean(field && field.keyField),
    isBlank: Boolean(field && field.blankColumn),
    value,
    formula: formulas[String(header || '').trim().toLowerCase()] || '',
    type: valueType,
    typeLabel: valueType ? ui.typeLabel(valueType) : '',
    failure: errors.get(String(header || '').trim().toLowerCase()) || null,
  };
}

function fieldRows() {
  const row = currentRow();
  if (!row) {
    return [];
  }
  const errors = formulaErrorMap(state.record.item).get(row.rowNo) || new Map();
  return state.rows.headers.map((header, column) => fieldRow(header, column, row, errors));
}

/**
 * Loads every value type of the tenant once, so the type filter offers all of them and not only the
 * ones the selected record happens to use.
 */
async function loadValueTypes() {
  try {
    const options = await get('/api/meta/options');
    const items = (options && options.valueTypes && options.valueTypes.items) || [];
    VALUE_TYPES = items
      .filter((item) => item && item.label && item.enabled !== false)
      .map((item) => ({ value: item.label, label: ui.typeLabel(item.label) }));
    if (!VALUE_TYPES.length) {
      VALUE_TYPES = null;
    }
  } catch (error) {
    VALUE_TYPES = null;
  }
  const select = ui.byId('dfType');
  if (select) {
    const current = state.detail.col.type;
    const options = valueTypeOptions();
    select.innerHTML = `<option value="">全部类型</option>${options
      .map((option) => `<option value="${ui.escapeHtml(option.value)}">${ui.escapeHtml(option.label)}</option>`)
      .join('')}`;
    select.value = current && options.some((option) => option.value === current) ? current : '';
    state.detail.col.type = select.value;
  }
}

/** Options of the type filter: every value type of the tenant, present ones until they arrive. */
function valueTypeOptions() {
  if (VALUE_TYPES) {
    return VALUE_TYPES;
  }
  const seen = new Map();
  for (const row of fieldRows()) {
    if (row.type && !seen.has(row.type)) {
      seen.set(row.type, row.typeLabel);
    }
  }
  return [...seen.entries()].map(([value, label]) => ({ value, label }));
}

/**
 * Applies the four filters of the field table. The field box also matches the internal key of the
 * field, so typing a key still finds the column; the value box speaks the search language, which
 * makes {@code empty:}, {@code regex:} and the numeric comparisons available on a single cell.
 */
function visibleFieldRows() {
  const col = state.detail.col;
  const headerQuery = parseQuery(col.header);
  const valueQuery = parseQuery(col.value);
  const formulaQuery = parseQuery(col.formula);
  const rows = fieldRows().filter((row) => {
    if (!headerQuery.empty
      && !headerQuery.predicate(row.header)
      && !(headerQuery.plain && row.fieldKey && headerQuery.predicate(row.fieldKey))) {
      return false;
    }
    if (!valueQuery.empty && !valueQuery.predicate(row.value)) {
      return false;
    }
    if (!formulaQuery.empty && !formulaQuery.predicate(row.formula)) {
      return false;
    }
    if (col.type && row.type !== col.type) {
      return false;
    }
    if (col.shape && !matchesValueFilter(row.value, col.shape)) {
      return false;
    }
    if (col.error && !row.failure) {
      return false;
    }
    return true;
  });
  const { key, dir } = state.detail.sort;
  if (!key || !dir) {
    return rows;
  }
  const sortValue = { header: 'header', value: 'value', type: 'typeLabel' }[key];
  return rows.slice().sort((left, right) => String(left[sortValue] ?? '')
    .localeCompare(String(right[sortValue] ?? ''), ui.locale()) * dir);
}

/** Header of a sortable column: the arrow shows the direction the table is in right now. */
function sortHeader(key, label) {
  const sort = state.detail.sort;
  const active = sort.key === key;
  const arrow = active ? (sort.dir === 1 ? '↑' : '↓') : '⇅';
  return `<th class="th-sort${active ? ' sorted' : ''}" data-sort="${key}" tabindex="0">${label}<span class="sort-arrow">${arrow}</span></th>`;
}

/** Cycles a column through ascending, descending and unsorted, like the batch console. */
function sortFields(key) {
  const sort = state.detail.sort;
  if (sort.key !== key) {
    state.detail.sort = { key, dir: 1 };
  } else if (sort.dir === 1) {
    state.detail.sort = { key, dir: -1 };
  } else {
    state.detail.sort = { key: null, dir: 0 };
  }
  renderDetailBody();
}

function fieldFilterChips() {
  const col = state.detail.col;
  const chips = [];
  if (col.header) {
    chips.push({ key: 'header', label: `字段：${col.header}` });
  }
  if (col.value) {
    chips.push({ key: 'value', label: `值：${col.value}` });
  }
  if (col.formula) {
    chips.push({ key: 'formula', label: `公式：${col.formula}` });
  }
  if (col.type) {
    chips.push({ key: 'type', label: `类型：${ui.typeLabel(col.type)}` });
  }
  if (col.shape) {
    chips.push({ key: 'shape', label: `值形态：${valueModeLabel(col.shape)}` });
  }
  if (col.error) {
    chips.push({ key: 'error', label: '仅公式错误' });
  }
  const sort = state.detail.sort;
  if (sort.key && sort.dir) {
    const label = { header: '列名', value: '值', type: '类型' }[sort.key] || sort.key;
    chips.push({ key: 'sort', label: `排序：${label} ${sort.dir === 1 ? '↑' : '↓'}` });
  }
  return chips;
}

/** Clears every field filter and the sort; the count and the chips follow {@code renderFilterStatus}. */
function clearFieldFilters() {
  state.detail.col = { header: '', value: '', formula: '', type: '', shape: '', error: false };
  state.detail.sort = { key: null, dir: 0 };
  const filters = ui.byId('detailFilters');
  if (filters) {
    filters.dataset.recordId = '';
  }
  renderDetail();
}

function showFilterHelp() {
  const rows = QUERY_HELP
    .map(([syntax, description]) => `<tr><td><code>${ui.escapeHtml(syntax)}</code></td><td>${ui.escapeHtml(description)}</td></tr>`)
    .join('');
  ui.openModal('字段筛选语法', `
    <p class="muted">字段框按列名与字段 key 匹配；值框按单元格原文匹配，与批次浏览用的是同一套语法。</p>
    <table class="help-table"><tbody>${rows}</tbody></table>`, undefined, { wide: false });
}

/**
 * Builds the filter bar once per record: rebuilding it on every keystroke would drop the caret and
 * make typing in the boxes impossible.
 */
function renderFilterBar() {
  const filters = ui.byId('detailFilters');
  if (!filters) {
    return;
  }
  const col = state.detail.col;
  const recordId = state.record.id ? String(state.record.id) : '';
  if (filters.dataset.recordId === recordId && filters.querySelector('#dfHeader')) {
    renderFilterStatus(filters);
    return;
  }
  filters.dataset.recordId = recordId;
  filters.innerHTML = `
    <div class="df-row">
      <input type="search" id="dfHeader" placeholder="筛选字段"
             title="按列名或字段 key 匹配，支持 startswith: regex: length: 等，点「语法」查看"
             value="${ui.escapeHtml(col.header)}">
      <input type="search" id="dfValue" placeholder="筛选值"
             title="按单元格原文匹配，支持 empty: regex: >100 等，点「语法」查看"
             value="${ui.escapeHtml(col.value)}">
      <input type="search" id="dfFormula" placeholder="筛选重算公式"
             title="按导出前重算用的公式匹配，支持 contains: regex: empty: 等，点「语法」查看"
             value="${ui.escapeHtml(col.formula)}">
      <button class="df-help" id="dfHelp" type="button" title="筛选语法说明">语法</button>
      <select id="dfType" aria-label="值类型">
        <option value="">全部类型</option>
        ${valueTypeOptions().map((option) => `<option value="${ui.escapeHtml(option.value)}"${
  col.type === option.value ? ' selected' : ''}>${ui.escapeHtml(option.label)}</option>`).join('')}
      </select>
      <select id="dfShape" aria-label="按值形态筛选"
              title="按值的形态筛选字段，命中后把鼠标移到值上会弹出小浮层，画出命中形态的字符">
        ${valueModeOptionsHtml(col.shape)}
      </select>
      <button class="df-toggle${col.error ? ' on' : ''}" id="dfError" type="button"
              title="只看公式重算错误的单元格">⚠ 错误</button>
      <span class="df-count" id="dfCount"></span>
    </div>
    <div class="df-chips" id="dfChips"></div>`;

  const bindQuery = (id, key) => {
    filters.querySelector(id).addEventListener('input', debounce((event) => {
      state.detail.col[key] = event.target.value;
      renderDetailBody();
    }, 200));
  };
  bindQuery('#dfHeader', 'header');
  bindQuery('#dfValue', 'value');
  bindQuery('#dfFormula', 'formula');
  filters.querySelector('#dfType').addEventListener('change', (event) => {
    state.detail.col.type = event.target.value;
    renderDetailBody();
  });
  filters.querySelector('#dfShape').addEventListener('change', (event) => {
    state.detail.col.shape = event.target.value;
    renderDetailBody();
  });
  filters.querySelector('#dfError').addEventListener('click', () => {
    state.detail.col.error = !state.detail.col.error;
    filters.querySelector('#dfError').classList.toggle('on', state.detail.col.error);
    renderDetailBody();
  });
  filters.querySelector('#dfHelp').addEventListener('click', showFilterHelp);
  filters.querySelector('#dfChips').addEventListener('click', (event) => {
    const chip = event.target.closest('[data-col-clear]');
    if (!chip) {
      return;
    }
    const key = chip.dataset.colClear;
    if (key === 'error') {
      state.detail.col.error = false;
      filters.querySelector('#dfError').classList.remove('on');
    } else if (key === 'sort') {
      state.detail.sort = { key: null, dir: 0 };
    } else if (key === 'type') {
      state.detail.col.type = '';
      filters.querySelector('#dfType').value = '';
    } else if (key === 'shape') {
      state.detail.col.shape = '';
      filters.querySelector('#dfShape').value = '';
    } else {
      state.detail.col[key] = '';
      const input = filters.querySelector({
        header: '#dfHeader', value: '#dfValue', formula: '#dfFormula',
      }[key]);
      if (input) {
        input.value = '';
      }
    }
    renderDetailBody();
  });
  renderFilterStatus(filters);
}

/** Updates the chips and the match counter without touching the filter inputs themselves. */
function renderFilterStatus(filters) {
  const host = filters || ui.byId('detailFilters');
  if (!host) {
    return;
  }
  const chips = host.querySelector('#dfChips');
  const count = host.querySelector('#dfCount');
  if (chips) {
    const items = fieldFilterChips();
    const clearAll = items.length > 1
      ? '<button type="button" class="filter-clear-all" id="dfClearAll">清除全部</button>' : '';
    chips.innerHTML = items.map((chip) => `
      <span class="bp-chip" data-col-clear="${chip.key}">${ui.escapeHtml(chip.label)}<span class="bp-chip-x">✕</span></span>`).join('')
      + clearAll;
    const button = chips.querySelector('#dfClearAll');
    if (button) {
      button.addEventListener('click', clearFieldFilters);
    }
  }
  if (count) {
    count.textContent = `${visibleFieldRows().length} / ${fieldRows().length}`;
  }
}

function renderDetailBody() {
  const body = ui.byId('detailBody');
  if (!body) {
    return;
  }
  hideValuePopover();
  const item = state.record.item;
  const row = currentRow();
  if (!item) {
    body.innerHTML = `<div class="muted" style="padding:24px">${
      state.record.loading ? '正在读取导出记录…' : '在左侧选择一条导出记录，再从数据行里选一行查看字段明细。'}</div>`;
    renderFilterStatus();
    return;
  }
  if (!row) {
    body.innerHTML = `<div class="muted" style="padding:24px">${
      state.rows.q || state.rows.filter !== 'all' ? '没有匹配的数据行' : '该记录没有数据行'}</div>`;
    renderFilterStatus();
    return;
  }
  const rows = visibleFieldRows();
  const cells = rows.map((entry) => `<tr>
      <td class="mono">${ui.escapeHtml(entry.header)}${fieldBadges({
    keyField: entry.isKey, blankColumn: entry.isBlank })}${
    entry.failure ? `<span class="ft-badge is-err" title="${ui.escapeHtml(
      `公式重算错误：${entry.failure.error || '无法计算'}${entry.failure.formula ? `\n公式：${entry.failure.formula}` : ''}`)}">${
      ui.escapeHtml('公式错误')}</span>` : ''}</td>
      <td class="mono vval" title="${ui.escapeHtml(entry.value)}">${ui.escapeHtml(entry.value)}</td>
      <td class="mono exp-formula" title="${ui.escapeHtml(entry.formula)}">${
    entry.formula ? ui.escapeHtml(entry.formula) : '<span class="muted">—</span>'}</td>
      <td title="${ui.escapeHtml(entry.typeLabel ? `值类型：${entry.typeLabel}` : '')}">${
    entry.typeLabel ? ui.escapeHtml(entry.typeLabel) : '<span class="muted">—</span>'}</td>
    </tr>`).join('');
  body.innerHTML = `
    <div class="table-wrap">
      <table id="fieldTable">
        <thead><tr>
          ${sortHeader('header', '列名')}${sortHeader('value', '值')}<th>重算公式</th>${sortHeader('type', '类型')}
        </tr></thead>
        <tbody>${cells || '<tr><td colspan="4" class="empty">没有匹配的字段</td></tr>'}</tbody>
      </table>
    </div>`;
  body.querySelectorAll('#fieldTable th[data-sort]').forEach((header) => {
    header.addEventListener('click', () => sortFields(header.dataset.sort));
    header.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault();
        sortFields(header.dataset.sort);
      }
    });
  });
  // the table is rebuilt on every filter keystroke, so the widths are re-applied each time
  ui.enableColumnResize(body.querySelector('#fieldTable'), 'export-fields');
  bindValueShapeHover([...body.querySelectorAll('#fieldTable tbody .vval')],
    state.detail.col.shape, (cell) => cell.closest('tr').querySelector('td').textContent.trim());
  renderFilterStatus();
}

function renderDetailHead(head, row) {
  const item = state.record.item;
  const workbook = item.recalcWorkbook && item.recalcWorkbook.exists ? item.recalcWorkbook : null;
  // the row is identified by its product key; a record without one falls back to the row number
  const key = row ? keyValueOf(row) : '';
  head.innerHTML = `
    <div class="dh-main">
      <span class="dh-id mono" title="导出文件">${ui.escapeHtml(item.fileName)}</span>
      ${row ? (key
    ? `<span class="dh-key mono" title="主键">${ui.escapeHtml(key)}</span>`
    : `<span class="dh-key mono" title="当前数据行（该记录没有主键列）">#${row.rowNo}</span>`) : ''}
    </div>
    <div class="dh-actions">
      <span class="dh-nav nav-tight">
        <button class="tool-btn small" id="detailPrev" title="上一行（K）"${row ? '' : ' disabled'}>←</button>
        <span class="dh-index" title="${row ? `第 ${row.rowNo} 行 / 共 ${state.rows.total} 行` : '未选择行'}">${
  row ? row.rowNo : '—'}</span>
        <button class="tool-btn small" id="detailNext" title="下一行（J）"
                ${state.rows.items.length < state.rows.matched || (row && state.rows.items.some((entry) => entry.rowNo > row.rowNo)) ? '' : ' disabled'}>→</button>
      </span>
      ${item.batchId ? ui.iconLink('open-record', `/batches/${encodeURIComponent(item.batchId)}`, '导出记录批次（单击查看）') : ''}
      ${ui.iconButton('eye', '字段列表纵向查看：一行一个字段，可按值形态与字段类型筛选', '',
    `id="detailVertical"${row ? '' : ' disabled'}`)}
      ${ui.iconButton('shield-check', '校验该行的字段值', '', `id="detailValidateRow"${row ? '' : ' disabled'}`)}
      ${ui.iconButton('diff', '把该行与另一条导出记录或已导入用例逐列对比', '',
    `id="detailCompareRow"${row ? '' : ' disabled'}`)}
      ${workbook ? ui.iconLink('download-sheet', workbook.downloadUrl, `下载重算工作簿 ${workbook.fileName}`) : ''}
      ${item.fileExists ? ui.iconLink('download', item.downloadUrl, '下载 CSV 文件') : ''}
    </div>`;

  ui.byId('detailPrev').addEventListener('click', () => moveRow(-1));
  ui.byId('detailNext').addEventListener('click', () => moveRow(1));
  if (row) {
    ui.byId('detailVertical').addEventListener('click', () => {
      openExportVerticalDrawer(item, row.rowNo - 1);
    });
    ui.byId('detailValidateRow').addEventListener('click', () => {
      openValidationPanel(`/api/exports/${encodeURIComponent(item.id)}/validation?row=${row.rowNo}`, {
        title: '导出行字段值校验',
        subtitle: `导出 ${item.fileName} · 第 ${row.rowNo} 行`,
      });
    });
    ui.byId('detailCompareRow').addEventListener('click', () => openExportRowCompare(item, row.rowNo - 1));
  }
}

function renderDetail() {
  const head = ui.byId('detailHead');
  if (!state.record.item) {
    head.innerHTML = '';
    ui.byId('detailFilters').innerHTML = '';
    renderDetailBody();
    return;
  }
  renderDetailHead(head, currentRow());
  renderFilterBar();
  renderDetailBody();
}

// ------------------------------------------------------------------ help

function showHelp() {
  ui.openModal('导出浏览快捷键', `
    <table class="help-table"><tbody>
      <tr><td colspan="2" class="help-group">键盘</td></tr>
      <tr><td><kbd>/</kbd></td><td>聚焦数据行搜索框</td></tr>
      <tr><td><kbd>B</kbd></td><td>展开 / 收起导出记录面板</td></tr>
      <tr><td><kbd>F</kbd></td><td>展开 / 收起收藏夹</td></tr>
      <tr><td><kbd>J</kbd> / <kbd>K</kbd></td><td>下一行 / 上一行</td></tr>
      <tr><td><kbd>Esc</kbd></td><td>关闭面板</td></tr>
      <tr><td colspan="2" class="help-group">用法</td></tr>
      <tr><td><code>dock</code></td><td>贴边栏是最近的导出记录：悬停预览详情，单击在侧栏列出它的数据行</td></tr>
      <tr><td><code>收藏夹</code></td><td>★ 列出所有收藏的记录，面板里点 ☆ / ★ 收藏或取消</td></tr>
      <tr><td><code>记录面板</code></td><td>搜索、按基产品分组的筛选、标签筛选与排序；单击记录查看详情，双击列出行</td></tr>
      <tr><td><code>数据行</code></td><td>侧栏列出所选记录的数据行，可按主键升 / 降序，或只看含重算公式 / 公式错误的行；搜索框支持与批次用例列表相同的表达式，直接输入的词搜索主键</td></tr>
      <tr><td><code>主表</code></td><td>选中行的字段明细：列名（带主键 / 公式错误徽章）/ 值 / 重算公式 / 类型；纵向查看入口在右上角</td></tr>
    </tbody></table>`);
}

/** Syntax sheet of the record search: the scopes of the list API. */
function showSearchHelp() {
  ui.openModal('导出记录搜索语法', `
    <p class="muted">空格分隔多个条件即「同时满足」，条件前加 <code>!</code> 或
      <code>not:</code> 表示取反，含空格的值用双引号。不带限定词的词会搜索记录名称、文件名、产品、备注、标签、
      记录 ID 与批次 ID。</p>
    <table class="help-table"><tbody>
      <tr><td colspan="2" class="help-group">限定词</td></tr>
      <tr><td><code>name:</code></td><td>导出记录名称</td></tr>
      <tr><td><code>file:</code></td><td>导出文件名</td></tr>
      <tr><td><code>product:</code></td><td>产品名称</td></tr>
      <tr><td><code>note:</code></td><td>记录备注</td></tr>
      <tr><td><code>tag:</code></td><td>标签</td></tr>
      <tr><td><code>id:</code></td><td>导出记录 ID</td></tr>
      <tr><td><code>batch:</code></td><td>来源批次 ID</td></tr>
      <tr><td colspan="2" class="help-group">示例</td></tr>
      <tr><td><code>product:IRS</code></td><td>产品名含 IRS 的记录</td></tr>
      <tr><td><code>tag:regression !note:draft</code></td><td>带 regression 标签且备注不含 draft</td></tr>
      <tr><td><code>file:"2026-03" batch:79eb</code></td><td>文件名含 2026-03 且来自该批次</td></tr>
    </tbody></table>`);
}

function showRowHelp() {
  openRowSearchHelp();
}

// ------------------------------------------------------------------ wiring

async function refreshAll() {
  await loadRecords();
  await loadDock();
  if (state.record.id) {
    await selectRecord(state.record.id);
  }
}

/** Applies the shortcuts of the console; typing in a field never triggers them. */
function bindShortcuts() {
  document.addEventListener('keydown', (event) => {
    const tag = (event.target && event.target.tagName) || '';
    const typing = ['INPUT', 'TEXTAREA', 'SELECT'].includes(tag);
    if (event.key === 'Escape' && state.panel.open) {
      togglePanel(false);
      return;
    }
    if (typing) {
      return;
    }
    if (event.key === '/') {
      event.preventDefault();
      const input = ui.byId('rowSearch');
      if (input) {
        input.focus();
      }
    } else if (event.key === 'b' || event.key === 'B') {
      togglePanel();
    } else if (event.key === 'f' || event.key === 'F') {
      toggleFavorites();
    } else if (event.key === 'j' || event.key === 'J') {
      moveRow(1);
    } else if (event.key === 'k' || event.key === 'K') {
      moveRow(-1);
    }
  });
}

async function init() {
  await ui.initShell();
  exportCard.bindDismiss();
  loadPrefs();
  applySide();
  applyPanelWidth();

  try {
    PRODUCTS = await get('/api/products');
  } catch (error) {
    PRODUCTS = [];
  }
  await loadValueTypes();

  const search = ui.byId('recordSearch');
  const parameters = new URLSearchParams(window.location.search);
  state.panel.q = (parameters.get('q') || '').trim();
  search.value = state.panel.q;
  const requested = parameters.get('record');
  if (requested) {
    state.record.id = requested;
  }

  bindShortcuts();
  document.addEventListener('click', closeTagFilterOnOutsideClick);
  ui.byId('consoleHelpBtn').addEventListener('click', showHelp);
  ui.byId('recordSearchBtn').addEventListener('click', () => {
    state.panel.q = (search.value || '').trim();
    state.panel.page = 1;
    loadRecords();
    renderChips();
  });
  search.addEventListener('input', debounce((event) => {
    state.panel.q = (event.target.value || '').trim();
    state.panel.page = 1;
    loadRecords();
    renderChips();
  }));

  const rowSearch = ui.byId('rowSearch');
  rowSearch.addEventListener('input', debounce((event) => {
    state.rows.q = (event.target.value || '').trim();
    loadRows(true);
  }));
  ui.byId('rowSearchHelp').addEventListener('click', showRowHelp);
  const rowSort = ui.byId('rowSort');
  rowSort.value = state.rows.sort;
  rowSort.addEventListener('change', (event) => {
    state.rows.sort = event.target.value;
    savePrefs();
    loadRows(true);
  });
  const rowFilter = ui.byId('rowFilter');
  rowFilter.value = state.rows.filter;
  rowFilter.addEventListener('change', (event) => {
    state.rows.filter = event.target.value;
    savePrefs();
    loadRows(true);
  });

  await loadRecords();
  await loadDock();
  renderSidebar();
  renderDetail();

  const first = state.record.id
    ? state.record.id
    : ((state.panel.dock[0] && state.panel.dock[0].id)
      || (state.panel.items[0] && state.panel.items[0].id));
  if (first) {
    await selectRecord(first);
  }
}

init();
