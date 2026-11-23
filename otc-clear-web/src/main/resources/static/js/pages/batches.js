import { del, get, patch, query } from '../api.js';
import * as ui from '../ui.js';
import { openCaseDrawer } from './case-drawer.js';
import { openValidationPanel } from '../validation-panel.js';

/*
 * Batch console: dock (recent batches) -> drawer (batch management) -> sidebar (cases) ->
 * main table (field rows of the selected case). The task -> batch detail page stays untouched.
 */

const STORE_KEY = 'otc.console.v1';
const CASE_PAGE_SIZE = 30;
const DEFAULT_SORT = 'created_desc';

const state = {
  panel: {
    open: false,
    favoritesOpen: false,
    selectedId: null,
    side: 'left',
    width: 380,
    q: '',
    product: '',
    kind: '',
    tag: '',
    favorite: false,
    from: '',
    to: '',
    includeDeleted: false,
    sort: DEFAULT_SORT,
    page: 1,
    size: 20,
    items: [],
    total: 0,
    totalPages: 0,
    facets: null,
    dock: [],
  },
  cases: {
    batchId: null,
    q: '',
    sort: 'row',
    hasFormula: '',
    page: 1,
    items: [],
    total: 0,
    summary: { total: 0, withFormula: 0 },
    loading: false,
  },
  detail: {
    caseId: null,
    vertical: null,
    col: { header: '', value: '', type: '', formula: false },
    locked: false,
    sort: { key: null, dir: 0 },
  },
};

const TYPE_LABEL = {
  TEXT: '文本',
  DATE: '日期',
  TIME: '时间',
  DATETIME: '日期时间',
  DECIMAL: '数值',
  INTEGER: '整数',
  BOOLEAN: '布尔',
  ENUM: '枚举',
};

const KIND_LABEL = {
  IMPORT: '文件导入',
  CLONE: '克隆',
  EXTERNAL_OUTPUT: '外部产出',
};

const SORT_LABEL = {
  created_desc: '创建时间 ↓',
  created_asc: '创建时间 ↑',
  name_asc: '文件名 ↑',
  name_desc: '文件名 ↓',
  rows_desc: '行数 ↓',
  rows_asc: '行数 ↑',
  invalid_desc: '无效行 ↓',
  product_asc: '产品 ↑',
  product_desc: '产品 ↓',
};

const KEY_HELP = [
  ['/', '聚焦搜索框'],
  ['G', '全局搜索'],
  ['B', '批次管理面板'],
  ['F', '收藏夹'],
  ['J / K', '下一条 / 上一条用例'],
  ['D', '当前用例详情'],
  ['Enter', '进入批次详情页'],
  ['L', '锁定字段筛选'],
  ['Esc', '关闭面板 / 清空筛选'],
];

const CLICK_HELP = [
  ['悬停批次方块', '查看批次详情预览'],
  ['单击批次方块', '加载该批次到控制台'],
  ['单击批次列表项', '查看批次详情（浮动卡片）'],
  ['双击批次列表项', '加载该批次到控制台'],
];

function escapeHtml(value) {
  return ui.escapeHtml(value);
}

/** Shared debounce; the page keeps its own default delay. */
const debounce = (fn, delay = 280) => ui.debounce(fn, delay);

// ------------------------------------------------------------------ preferences

function loadPrefs() {
  try {
    const saved = JSON.parse(localStorage.getItem(STORE_KEY) || '{}');
    if (saved.sort) {
      state.panel.sort = saved.sort;
    }
    if (saved.size) {
      state.panel.size = saved.size;
    }
    if (saved.batchId) {
      state.panel.selectedId = saved.batchId;
    }
    if (saved.side === 'right' || saved.side === 'left') {
      state.panel.side = saved.side;
    }
    if (saved.panelWidth) {
      state.panel.width = Math.max(300, Math.min(680, Number(saved.panelWidth) || 380));
    }
    state.detail.locked = saved.locked === true;
  } catch (ignored) {
    // a broken preference must never block the page
  }
}

function savePrefs() {
  try {
    localStorage.setItem(STORE_KEY, JSON.stringify({
      sort: state.panel.sort,
      size: state.panel.size,
      batchId: state.cases.batchId,
      side: state.panel.side,
      panelWidth: state.panel.width,
      locked: state.detail.locked,
    }));
  } catch (ignored) {
    // storage may be full or disabled
  }
}

// ------------------------------------------------------------------ data access

function batchQuery(extra = {}) {
  const p = state.panel;
  return query({
    q: p.q,
    product: p.product,
    kind: p.kind,
    tag: p.tag,
    favorite: p.favorite ? 'true' : '',
    from: p.from,
    to: p.to,
    includeDeleted: p.includeDeleted ? 'true' : '',
    sort: p.sort,
    ...extra,
  });
}

async function loadDock() {
  try {
    state.panel.dock = await get('/api/batches/dock?limit=14');
  } catch (error) {
    ui.showError(error);
  }
  renderDock();
}

async function loadFacets() {
  try {
    state.panel.facets = await get('/api/batches/facets' + batchQuery());
  } catch (error) {
    state.panel.facets = null;
  }
}

async function loadBatches() {
  try {
    const result = await get('/api/batches' + batchQuery({
      page: state.panel.page, size: state.panel.size,
    }));
    state.panel.items = result.items;
    state.panel.total = result.total;
    state.panel.totalPages = result.totalPages;
  } catch (error) {
    ui.showError(error);
    state.panel.items = [];
  }
  renderPanel();
  renderFavorites();
}

/**
 * Loads the case page of the selected batch.
 *
 * @param reset  {@code true} to reload from the first page
 * @param quiet  {@code true} to suppress the generic error toast, so the caller can report the
 *               failure in its own words (used when a batch is loaded or switched)
 * @returns {{ok: boolean, error: Error|null, skipped: boolean}}
 */
async function loadCases(reset = true, quiet = false) {
  const cases = state.cases;
  if (!cases.batchId) {
    return { ok: false, error: null, skipped: true };
  }
  if (cases.loading) {
    // switching the batch while another one is loading used to be dropped silently; remember the
    // request and run it as soon as the current one finishes
    cases.pending = { reset, quiet };
    return { ok: false, error: null, skipped: true };
  }
  const requestedBatch = cases.batchId;
  let rerun = null;
  let outcome = { ok: false, error: null, skipped: false };
  cases.loading = true;
  try {
    const page = reset ? 1 : cases.page + 1;
    const result = await get(`/api/batches/${encodeURIComponent(cases.batchId)}/cases` + query({
      q: cases.q, sort: cases.sort, hasFormula: cases.hasFormula, page, size: CASE_PAGE_SIZE,
    }));
    cases.page = page;
    cases.items = reset ? result.items : cases.items.concat(result.items);
    cases.total = result.total;
    cases.summary = result.summary || cases.summary;
    outcome = { ok: true, error: null, skipped: false };
    if (reset) {
      const keep = cases.items.some((item) => item.id === state.detail.caseId);
      if (!keep) {
        state.detail.caseId = cases.items.length ? cases.items[0].id : null;
        state.detail.vertical = null;
      }
    }
  } catch (error) {
    outcome = { ok: false, error, skipped: false };
    if (!quiet) {
      ui.showError(error);
    }
    if (reset) {
      cases.items = [];
      cases.total = 0;
      cases.summary = null;
      if (error.status === 404) {
        // the remembered batch was deleted meanwhile: fall back to the newest one
        cases.batchId = null;
        state.detail.caseId = null;
        state.detail.vertical = null;
        savePrefs();
      }
    }
  } finally {
    cases.loading = false;
    const pending = cases.pending;
    cases.pending = null;
    if (pending && cases.batchId && cases.batchId !== requestedBatch) {
      rerun = pending;
    }
  }
  if (rerun) {
    // a batch switch arrived while this load was running: serve the newest target now
    void loadCases(rerun.reset, rerun.quiet);
    return outcome;
  }
  renderSidebar();
  if (!cases.batchId) {
    const fallback = (state.panel.items[0] && state.panel.items[0].id)
      || (state.panel.dock[0] && state.panel.dock[0].id);
    if (fallback) {
      await selectBatch(fallback);
      return outcome;
    }
  }
  if (!state.detail.vertical && state.detail.caseId) {
    await loadVertical();
  } else {
    renderDetail();
  }
  return outcome;
}

async function loadVertical() {
  if (!state.detail.caseId) {
    state.detail.vertical = null;
    renderDetail();
    return;
  }
  try {
    state.detail.vertical = await get(`/api/cases/${encodeURIComponent(state.detail.caseId)}/vertical`);
  } catch (error) {
    ui.showError(error);
    state.detail.vertical = null;
  }
  renderDetail();
}

// ------------------------------------------------------------------ dock

function shortLabel(batch) {
  const stamp = String(batch.createdAt || '');
  const month = stamp.slice(5, 7);
  const day = stamp.slice(8, 10);
  return { month, day };
}

function renderDock() {
  const dock = ui.byId('batchDock');
  if (!dock) {
    return;
  }
  const chips = state.panel.dock.map((batch) => {
    const active = batch.id === state.cases.batchId;
    const label = `${batch.productName || '—'} · ${batch.createdAt}`
      + (batch.tags && batch.tags.length ? ` · ${batch.tags.join(', ')}` : '')
      + (batch.note ? ` · ${batch.note}` : '')
      + '（悬停预览 · 单击加载）';
    const { month, day } = shortLabel(batch);
    const marks = [];
    if (batch.favorite) {
      marks.push('★');
    }
    return `<span class="bd-slot">
      <button class="bd-chip${active ? ' active' : ''}" data-batch="${escapeHtml(batch.id)}"
              title="${escapeHtml(label)}" aria-label="${escapeHtml(label)}">
        <span class="bd-mm">${escapeHtml(month)}</span><span class="bd-dd">${escapeHtml(day)}</span>
      </button>
      ${marks.length ? `<span class="bd-badge" aria-hidden="true">${marks.join('')}</span>` : ''}
    </span>`;
  });
  dock.innerHTML = `
    <button class="bd-btn${state.panel.open ? ' on' : ''}" id="dockToggle"
            title="批次管理（B）" aria-label="批次管理">☰</button>
    <button class="bd-btn${state.panel.favoritesOpen ? ' on' : ''}" id="dockFavorites"
            title="收藏夹（F）" aria-label="收藏夹">★</button>
    <div class="bd-sep"></div>
    <div class="bd-recent">${chips.join('') || '<span class="bd-empty">没有批次</span>'}</div>
    <div class="bd-sep"></div>
    <span class="bd-count" title="当前筛选下的批次数">${state.panel.total || state.panel.dock.length}</span>
    <button class="bd-btn" id="dockFlip" title="停靠到${state.panel.side === 'left' ? '右' : '左'}侧"
            aria-label="切换停靠侧">⇄</button>
    <button class="bd-btn" id="dockRefresh" title="刷新批次数据" aria-label="刷新">↻</button>`;
  dock.querySelectorAll('button[data-batch]').forEach((button) => {
    // hovering previews the batch, a single click loads it
    button.addEventListener('mouseenter', () => {
      cancelQuickDetailHide();
      window.clearTimeout(quickDetail.showTimer);
      quickDetail.showTimer = window.setTimeout(() => {
        const batch = findBatch(button.dataset.batch);
        if (batch) {
          showQuickDetail(button, batch, 'hover');
        }
      }, 200);
    });
    button.addEventListener('mouseleave', () => {
      window.clearTimeout(quickDetail.showTimer);
      scheduleQuickDetailHide();
    });
    button.addEventListener('click', () => loadBatch(button.dataset.batch));
  });
  ui.byId('dockToggle').addEventListener('click', () => togglePanel());
  ui.byId('dockFavorites').addEventListener('click', () => toggleFavorites());
  ui.byId('dockFlip').addEventListener('click', () => flipSide());
  ui.byId('dockRefresh').addEventListener('click', () => refreshAll());
}

/** Moves the dock and the drawers to the other side of the viewport. */
function flipSide() {
  state.panel.side = state.panel.side === 'left' ? 'right' : 'left';
  applySide();
  savePrefs();
  renderDock();
  ui.toast(`已停靠到${state.panel.side === 'left' ? '左' : '右'}侧`, 'ok');
}

function applySide() {
  // the class lives on <html>: the theme switcher rewrites body.className wholesale
  document.documentElement.classList.toggle('batch-side-right', state.panel.side === 'right');
}

function applyPanelWidth() {
  document.documentElement.style.setProperty('--batch-w', `${state.panel.width}px`);
}

/** Drags the drawer's inner edge to change its width. */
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
      const width = Math.max(300, Math.min(680, Math.round(startWidth + (moveEvent.clientX - startX) * sign)));
      state.panel.width = width;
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

// ------------------------------------------------------------------ batch drawer

function togglePanel(force) {
  state.panel.open = force === undefined ? !state.panel.open : force;
  if (state.panel.open) {
    state.panel.favoritesOpen = false;
  }
  savePrefs();
  renderPanel();
  renderFavorites();
  renderDock();
}

function toggleFavorites(force) {
  state.panel.favoritesOpen = force === undefined ? !state.panel.favoritesOpen : force;
  if (state.panel.favoritesOpen) {
    state.panel.open = false;
  }
  renderPanel();
  renderDock();
  renderFavorites();
}

function activeFilterChips() {
  const p = state.panel;
  const chips = [];
  if (p.q) {
    chips.push({ key: 'q', label: `搜索：${p.q}` });
  }
  if (p.product) {
    chips.push({ key: 'product', label: `产品：${p.product}` });
  }
  if (p.kind) {
    chips.push({ key: 'kind', label: `来源：${KIND_LABEL[p.kind] || p.kind}` });
  }
  if (p.tag) {
    chips.push({ key: 'tag', label: `标签：${p.tag}` });
  }
  if (p.favorite) {
    chips.push({ key: 'favorite', label: '仅收藏' });
  }
  if (p.includeDeleted) {
    chips.push({ key: 'includeDeleted', label: '含已删除' });
  }
  if (p.from || p.to) {
    chips.push({ key: 'range', label: `日期：${p.from || '…'} ~ ${p.to || '…'}` });
  }
  return chips;
}

function optionHtml(value, label, current) {
  return `<option value="${escapeHtml(value)}"${value === current ? ' selected' : ''}>${escapeHtml(label)}</option>`;
}

function batchItemHtml(batch) {
  const active = batch.id === state.cases.batchId;
  const tags = (batch.tags || [])
    .map((tag) => `<span class="bp-tag" data-tag="${escapeHtml(tag)}">${escapeHtml(tag)}</span>`).join('');
  const note = batch.note
    ? `<div class="bp-note" title="${escapeHtml(batch.note)}">${escapeHtml(batch.note)}</div>`
    : '';
  // three rows: name + kind + base product, time + product name, status icon + tags + row count
  const closing = `<span class="bp-count" title="已导入行数 / 无效行">${batch.totalRows} 行${
    batch.invalidRows ? ` · ${batch.invalidRows} 无效` : ''}</span>`;
  return `
    <div class="bp-item${active ? ' active' : ''}" data-batch="${escapeHtml(batch.id)}">
      <div class="bp-item-head">
        <button class="bp-open" data-open="${escapeHtml(batch.id)}"
                title="单击查看批次详情 · 双击加载该批次（源文件 ${escapeHtml(batch.sourceFilename)}）">${escapeHtml(batch.name || batch.sourceFilename)}</button>
        <span class="bp-kind">${escapeHtml(KIND_LABEL[batch.kind] || batch.kind)}</span>
        <span class="bp-product" title="基产品">${escapeHtml(batch.baseProductName || batch.productName || '—')}</span>
        <div class="bp-actions">
          <button class="bp-act${batch.favorite ? ' on' : ''}" data-favorite="${escapeHtml(batch.id)}"
                  title="${batch.favorite ? '取消收藏' : '收藏'}">★</button>
          <button class="bp-act" data-meta="${escapeHtml(batch.id)}" title="编辑备注与标签">✎</button>
          <a class="bp-act" href="/batches/${encodeURIComponent(batch.id)}" title="进入批次详情页">↗</a>
          <button class="bp-act danger" data-delete="${escapeHtml(batch.id)}" title="删除批次">🗑</button>
        </div>
      </div>
      <div class="bp-meta">
        <span class="mono" title="创建时间">${escapeHtml(batch.createdAt)}</span>
        <span class="bp-name" title="产品${batch.sheetName ? ` · Sheet ${escapeHtml(batch.sheetName)}` : ''}">${
          escapeHtml(batch.productName || '—')}</span>
      </div>
      <div class="bp-tags">${ui.statusTag(batch.status)}${tags}${note}${closing}</div>
    </div>`;
}

function bindInput(id, apply) {
  const node = ui.byId(id);
  if (!node) {
    return;
  }
  const run = debounce(() => {
    apply(node.value);
    reloadList();
  }, 300);
  node.addEventListener('input', run);
  node.addEventListener('change', () => {
    apply(node.value);
    reloadList();
  });
}

function bindChange(id, apply) {
  const node = ui.byId(id);
  if (!node) {
    return;
  }
  node.addEventListener('change', () => {
    apply(node.value);
    reloadList();
  });
}

function clearFilter(key) {
  const p = state.panel;
  if (key === 'range') {
    p.from = '';
    p.to = '';
  } else if (key === 'favorite' || key === 'includeDeleted') {
    p[key] = false;
  } else {
    p[key] = '';
  }
  reloadList();
}

async function reloadList() {
  state.panel.page = 1;
  await loadFacets();
  await loadBatches();
  renderDock();
}

function renderPanel() {
  const p = state.panel;
  const panel = ui.byId('batchPanel');
  if (!panel) {
    return;
  }
  panel.hidden = !p.open;
  if (!p.open) {
    panel.innerHTML = '';
    return;
  }
  const facets = p.facets;
  const productOptions = ['<option value="">全部产品</option>']
    .concat((facets?.products || []).map((item) => optionHtml(item.value, `${item.value} (${item.count})`, p.product)))
    .join('');
  const tagOptions = ['<option value="">全部标签</option>']
    .concat((facets?.tags || []).map((item) => optionHtml(item.value, `${item.value} (${item.count})`, p.tag)))
    .join('');
  const kindOptions = ['<option value="">全部来源</option>']
    .concat(['IMPORT', 'CLONE'].map((code) => optionHtml(code, KIND_LABEL[code], p.kind)))
    .join('');
  const sortOptions = Object.entries(SORT_LABEL)
    .map(([value, label]) => `<option value="${value}"${p.sort === value ? ' selected' : ''}>${escapeHtml(label)}</option>`)
    .join('');
  const rows = p.items.map(batchItemHtml).join('');
  panel.innerHTML = `
    <div class="bp-head">
      <span class="bp-title">批次管理</span>
      <span class="bp-count">${p.total}</span>
      <span class="bp-head-right">
        <button class="bp-icon" id="bpFlip" title="停靠到${p.side === 'left' ? '右' : '左'}侧"
                aria-label="切换停靠侧">⇄</button>
        <button class="bp-icon" id="bpClose" title="关闭（Esc）" aria-label="关闭">✕</button>
      </span>
    </div>
    <div class="bp-resize" id="bpResize" title="拖动调整宽度"></div>
    <div class="bp-controls">
      <input type="search" id="bpSearch" placeholder="搜索批次名称 / 文件名 / Sheet / 批次描述 / 标签 / 产品…"
             value="${escapeHtml(p.q)}">
      <div class="bp-row">
        <select id="bpProduct" aria-label="产品">${productOptions}</select>
        <select id="bpKind" aria-label="来源">${kindOptions}</select>
      </div>
      <div class="bp-row">
        <select id="bpTag" aria-label="标签">${tagOptions}</select>
        <select id="bpSort" aria-label="排序">${sortOptions}</select>
      </div>
      <div class="bp-row">
        <label class="bp-date">创建日期
          <input type="date" id="bpFrom" value="${escapeHtml(p.from)}" aria-label="创建日期起">
          <span class="muted">–</span>
          <input type="date" id="bpTo" value="${escapeHtml(p.to)}" aria-label="创建日期止">
        </label>
      </div>
      <div class="bp-toggles">
        <button class="bp-toggle${p.favorite ? ' on' : ''}" id="bpFavorite"
                title="只看收藏">★ 收藏 (${facets?.favorite ?? 0})</button>
        <button class="bp-toggle${p.includeDeleted ? ' on' : ''}" id="bpDeleted"
                title="包含软删除的批次">已删除</button>
      </div>
    </div>
    <div class="bp-chips">${activeFilterChips().map((chip) => `
      <span class="bp-chip" data-clear="${chip.key}">${escapeHtml(chip.label)}<span class="bp-chip-x">✕</span></span>`).join('')}
    </div>
    <div class="bp-hint">单击查看批次详情 · 双击加载批次</div>
    <div class="bp-list" id="bpList">${rows || '<div class="bp-empty">没有匹配的批次</div>'}</div>
    <div class="bp-foot">
      <div class="pagination" id="bpPager"></div>
    </div>`;

  ui.byId('bpClose').addEventListener('click', () => togglePanel(false));
  ui.byId('bpFlip').addEventListener('click', () => flipSide());
  bindPanelResize(panel);
  bindInput('bpSearch', (value) => { p.q = value; });
  bindChange('bpProduct', (value) => { p.product = value; });
  bindChange('bpKind', (value) => { p.kind = value; });
  bindChange('bpTag', (value) => { p.tag = value; });
  bindChange('bpSort', (value) => { p.sort = value; savePrefs(); });
  bindChange('bpFrom', (value) => { p.from = value; });
  bindChange('bpTo', (value) => { p.to = value; });
  ui.byId('bpFavorite').addEventListener('click', () => {
    p.favorite = !p.favorite;
    reloadList();
  });
  ui.byId('bpDeleted').addEventListener('click', () => {
    p.includeDeleted = !p.includeDeleted;
    reloadList();
  });
  panel.querySelectorAll('[data-clear]').forEach((chip) => {
    chip.addEventListener('click', () => clearFilter(chip.dataset.clear));
  });
  bindBatchRows(panel);
  ui.renderPager('bpPager', p.page, p.totalPages, p.total, (page) => {
    p.page = page;
    loadBatches();
  });
}

function bindBatchRows(root) {
  // a single click previews the batch, a double click (or Enter on the name) loads it
  root.querySelectorAll('.bp-item[data-batch]').forEach((node) => {
    const ignore = (event) => event.target.closest('.bp-actions') || event.target.closest('.bp-tag');
    node.addEventListener('click', (event) => {
      if (ignore(event)) {
        return;
      }
      const batch = findBatch(node.dataset.batch);
      if (batch) {
        showQuickDetail(node, batch);
      }
    });
    node.addEventListener('dblclick', (event) => {
      if (ignore(event)) {
        return;
      }
      loadBatch(node.dataset.batch);
    });
  });
  root.querySelectorAll('[data-open]').forEach((node) => {
    node.addEventListener('keydown', (event) => {
      if (event.key === 'Enter') {
        event.preventDefault();
        loadBatch(node.dataset.open);
      }
    });
  });
  root.querySelectorAll('[data-favorite]').forEach((node) => {
    node.addEventListener('click', () => toggleFavorite(node.dataset.favorite));
  });
  root.querySelectorAll('[data-meta]').forEach((node) => {
    node.addEventListener('click', () => openMetaEditor(node.dataset.meta));
  });
  root.querySelectorAll('[data-delete]').forEach((node) => {
    node.addEventListener('click', () => removeBatch(node.dataset.delete));
  });
  root.querySelectorAll('.bp-tag').forEach((node) => {
    node.addEventListener('click', () => {
      state.panel.tag = node.dataset.tag;
      reloadList();
    });
  });
}

function findBatch(batchId) {
  return state.panel.dock.find((item) => item.id === batchId)
    || state.panel.items.find((item) => item.id === batchId);
}

// ------------------------------------------------------------------ batch quick detail

const quickDetail = { node: null, batchId: null, anchor: null, mode: 'click', showTimer: 0, hideTimer: 0 };

function quickDetailRow(label, value) {
  return value ? `<div class="bq-row"><span class="bq-k">${escapeHtml(label)}</span>
    <span class="bq-v">${value}</span></div>` : '';
}

/**
 * Shows the floating detail card of a batch next to the list entry it belongs to.
 *
 * @param anchor element the card is placed beside
 * @param batch  batch row from the list API
 * @param mode   "hover" for the dock squares (preview while hovering, click loads) or "click"
 *               for the batch list (single click previews, double click loads)
 */
function showQuickDetail(anchor, batch, mode = 'click') {
  hideQuickDetail();
  const hover = mode === 'hover';
  const card = document.createElement('div');
  card.className = 'batch-qd';
  card.setAttribute('role', 'dialog');
  card.setAttribute('aria-label', '批次详情');
  const tags = (batch.tags || []).map((tag) => `<span class="bp-tag">${escapeHtml(tag)}</span>`).join('');
  card.innerHTML = `
    <div class="bq-name" title="${escapeHtml(batch.sourceFilename || '')}">${
  escapeHtml(batch.name || batch.sourceFilename || batch.id)}</div>
    <div class="bq-time mono">${escapeHtml(batch.createdAt || '')}</div>
    <div class="bq-badges">
      ${ui.statusTag(batch.status)}
      <span class="dh-chip">${escapeHtml(KIND_LABEL[batch.kind] || batch.kind || '—')}</span>
      ${batch.productName ? `<span class="dh-chip">${escapeHtml(batch.productName)}</span>` : ''}
      <span class="dh-chip">${batch.totalRows} 行${
  batch.invalidRows ? ` · ${batch.invalidRows} 无效` : ''}</span>
    </div>
    <div class="bq-kv">
      ${quickDetailRow('源文件', escapeHtml(batch.sourceFilename || ''))}
      ${quickDetailRow('Sheet', batch.sheetName ? escapeHtml(batch.sheetName) : '')}
      ${quickDetailRow('基产品', batch.baseProductName ? escapeHtml(batch.baseProductName) : '')}
      ${quickDetailRow('备注', batch.note ? escapeHtml(batch.note) : '')}
      ${quickDetailRow('标签', tags)}
    </div>
    <div class="bq-actions">
      <button class="tool-btn small primary" id="bqLoad"
              title="加载该批次的用例与字段（${hover ? '单击方块' : '双击列表项'}同效）">加载该批次</button>
      <a class="tool-btn small" href="/batches/${encodeURIComponent(batch.id)}"
         title="进入批次详情页">批次详情</a>
    </div>
    <div class="bq-hint">${hover ? '悬停预览 · 单击加载该批次' : '单击查看批次详情 · 双击加载批次'}</div>`;
  document.body.appendChild(card);
  positionQuickDetail(card, anchor);
  card.querySelector('#bqLoad').addEventListener('click', () => loadBatch(batch.id));
  if (hover) {
    // the pointer has to travel from the square to the card, so keep it while hovering the card
    card.addEventListener('mouseenter', () => cancelQuickDetailHide());
    card.addEventListener('mouseleave', () => scheduleQuickDetailHide());
  }
  quickDetail.node = card;
  quickDetail.batchId = batch.id;
  quickDetail.anchor = anchor;
  quickDetail.mode = mode;
}

function cancelQuickDetailHide() {
  window.clearTimeout(quickDetail.hideTimer);
  quickDetail.hideTimer = 0;
}

function scheduleQuickDetailHide() {
  cancelQuickDetailHide();
  quickDetail.hideTimer = window.setTimeout(() => hideQuickDetail(), 180);
}

/** Places the card beside its anchor, flipped to the other side when it would leave the viewport. */
function positionQuickDetail(card, anchor) {
  const rect = anchor.getBoundingClientRect();
  const gap = 10;
  const width = card.offsetWidth;
  const height = card.offsetHeight;
  let left = state.panel.side === 'left' ? rect.right + gap : rect.left - width - gap;
  if (left < 8 || left + width > window.innerWidth - 8) {
    left = rect.right + gap;
  }
  left = Math.min(Math.max(8, left), Math.max(8, window.innerWidth - width - 8));
  const top = Math.min(Math.max(8, rect.top), Math.max(8, window.innerHeight - height - 8));
  card.style.left = `${Math.round(left)}px`;
  card.style.top = `${Math.round(top)}px`;
}

/** Closes the card; returns true when there was one. */
function hideQuickDetail() {
  cancelQuickDetailHide();
  window.clearTimeout(quickDetail.showTimer);
  quickDetail.showTimer = 0;
  if (!quickDetail.node) {
    return false;
  }
  quickDetail.node.remove();
  quickDetail.node = null;
  quickDetail.batchId = null;
  quickDetail.anchor = null;
  quickDetail.mode = 'click';
  return true;
}

/** Loads a batch into the console: the explicit action behind the double click. */
function loadBatch(batchId) {
  hideQuickDetail();
  selectBatch(batchId);
}

function bindQuickDetailDismiss() {
  document.addEventListener('pointerdown', (event) => {
    if (!quickDetail.node) {
      return;
    }
    if (quickDetail.node.contains(event.target)) {
      return;
    }
    if (quickDetail.anchor && quickDetail.anchor.contains(event.target)) {
      return;
    }
    hideQuickDetail();
  }, true);
  document.addEventListener('scroll', () => hideQuickDetail(), true);
  window.addEventListener('resize', () => hideQuickDetail());
}

/** Toggles the favorite flag of one batch. */
async function toggleFavorite(batchId) {
  const batch = findBatch(batchId);
  if (!batch) {
    return;
  }
  try {
    const updated = await patch(`/api/batches/${encodeURIComponent(batchId)}/meta`,
      { favorite: !batch.favorite });
    Object.assign(batch, { favorite: updated.favorite, tags: updated.tags });
    ui.toast(updated.favorite ? '已收藏' : '已取消收藏', 'ok');
    await loadDock();
    await reloadList();
    renderDetail();
  } catch (error) {
    ui.showError(error);
  }
}

/** Predefined tags offered by the meta sets, empty when the request fails. */
async function predefinedTags() {
  try {
    return await get('/api/meta/tags');
  } catch (error) {
    return [];
  }
}

/**
 * Tag editor of the batch dialog: chips with their own remove button plus an add row, so tags are
 * edited one by one instead of as a comma separated string.
 *
 * @param root dialog root holding the tag list, input and suggestions
 * @param initial tags of the batch
 * @param presets predefined tags offered as suggestions
 * @returns the live draft list of tags
 */
function bindTagEditor(root, initial, presets) {
  const draft = (initial || []).slice();
  const listEl = root.querySelector('#metaTagList');
  const inputEl = root.querySelector('#metaTagInput');
  const suggestEl = root.querySelector('#metaTagSuggest');

  const render = () => {
    listEl.innerHTML = draft.length
      ? draft.map((tag, index) => `<span class="tag-pill">${escapeHtml(tag)}
          <button type="button" class="tag-pill-del" data-tag-remove="${index}"
            title="移除" aria-label="移除 ${escapeHtml(tag)}">✕</button></span>`).join('')
      : '<span class="tag-empty">还没有标签，可添加自由标签或点选常用标签</span>';
    if (suggestEl) {
      suggestEl.querySelectorAll('[data-tag-suggest]').forEach((button) => {
        const on = draft.some((tag) => tag.toLowerCase() === button.dataset.tagSuggest.toLowerCase());
        button.classList.toggle('on', on);
        button.textContent = `${on ? '✓' : '+'} ${button.dataset.tagSuggest}`;
      });
    }
  };

  const add = (value) => {
    const tag = String(value || '').trim().slice(0, 32);
    if (!tag) {
      return;
    }
    if (tag.includes(',')) {
      ui.toast('单个标签不能包含逗号', 'bad');
      return;
    }
    if (draft.some((item) => item.toLowerCase() === tag.toLowerCase())) {
      ui.toast(`标签「${tag}」已存在`, 'bad');
      inputEl.select();
      return;
    }
    if (draft.length >= 10) {
      ui.toast('最多 10 个标签', 'bad');
      inputEl.select();
      return;
    }
    draft.push(tag);
    inputEl.value = '';
    render();
  };

  const toggle = (tag) => {
    const index = draft.findIndex((item) => item.toLowerCase() === tag.toLowerCase());
    if (index >= 0) {
      draft.splice(index, 1);
      render();
    } else {
      add(tag);
    }
  };

  root.querySelector('#metaTagAdd').addEventListener('click', () => add(inputEl.value));
  inputEl.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      add(inputEl.value);
    }
  });
  listEl.addEventListener('click', (event) => {
    const remove = event.target.closest('[data-tag-remove]');
    if (!remove) {
      return;
    }
    draft.splice(Number(remove.dataset.tagRemove), 1);
    render();
  });
  if (suggestEl) {
    suggestEl.addEventListener('click', (event) => {
      const button = event.target.closest('[data-tag-suggest]');
      if (button) {
        toggle(button.dataset.tagSuggest);
      }
    });
  }
  render();
  return draft;
}

async function openMetaEditor(batchId) {
  const batch = findBatch(batchId) || { id: batchId, note: '', tags: [] };
  const presets = await predefinedTags();
  const suggestHtml = presets.length
    ? `<div class="tag-suggest" id="metaTagSuggest">${presets.map((tag) => `<button type="button"
        data-tag-suggest="${escapeHtml(tag)}">+ ${escapeHtml(tag)}</button>`).join('')}</div>`
    : '';
  const modal = ui.openModal('编辑批次信息', `
    <div class="be-field">
      <label class="be-label" for="metaName">批次名称</label>
      <input id="metaName" type="text" maxlength="256" value="${escapeHtml(batch.name || '')}"
        placeholder="例如：IRS 回归批次">
    </div>
    <div class="be-field">
      <label class="be-label" for="metaNote">批次描述</label>
      <textarea id="metaNote" rows="3" maxlength="2000"
        placeholder="记录批次用途、来源或注意事项，可多行">${escapeHtml(batch.note || '')}</textarea>
    </div>
    <div class="be-field">
      <label class="be-label" for="metaTagInput">标签</label>
      <div class="tag-list" id="metaTagList"></div>
      <div class="tag-add-row">
        <input id="metaTagInput" type="text" maxlength="32" placeholder="输入标签后按回车添加">
        <button class="tool-btn small" type="button" id="metaTagAdd">添加</button>
      </div>
      ${suggestHtml}
    </div>`, `
    <button class="tool-btn" data-act="cancel">取消</button>
    <button class="tool-btn primary" data-act="save">保存</button>`);
  const tags = bindTagEditor(modal.root, batch.tags, presets);
  modal.root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  modal.root.querySelector('[data-act="save"]').addEventListener('click', async () => {
    const name = modal.root.querySelector('#metaName').value.trim();
    const note = modal.root.querySelector('#metaNote').value;
    if (!name) {
      ui.toast('批次名称不能为空', 'bad');
      modal.root.querySelector('#metaName').focus();
      return;
    }
    try {
      await patch(`/api/batches/${encodeURIComponent(batchId)}/meta`, { name, note, tags });
      modal.close();
      ui.toast('批次信息已更新', 'ok');
      await loadDock();
      await reloadList();
      renderDetail();
    } catch (error) {
      ui.showError(error);
    }
  });
}

async function removeBatch(batchId) {
  const batch = findBatch(batchId);
  const label = batch ? (batch.name || batch.sourceFilename) : batchId;
  if (!window.confirm(`删除批次「${label}」？其用例会一并删除，且无法恢复。`)) {
    return;
  }
  try {
    await del(`/api/batches/${encodeURIComponent(batchId)}`);
    ui.toast('批次已删除', 'ok');
    if (state.cases.batchId === batchId) {
      state.cases.batchId = null;
      state.cases.items = [];
      state.cases.total = 0;
      state.detail.caseId = null;
      state.detail.vertical = null;
      renderSidebar();
      renderDetail();
    }
    await loadDock();
    await reloadList();
  } catch (error) {
    ui.showError(error);
  }
}

function renderFavorites() {
  const panel = ui.byId('favoritesPanel');
  if (!panel) {
    return;
  }
  panel.hidden = !state.panel.favoritesOpen;
  if (!state.panel.favoritesOpen) {
    panel.innerHTML = '';
    return;
  }
  const favorites = state.panel.dock.filter((batch) => batch.favorite);
  panel.innerHTML = `
    <div class="bp-head">
      <span class="bp-title">收藏夹</span>
      <span class="bp-count">${favorites.length}</span>
      <span class="bp-head-right">
        <button class="bp-icon" id="favClose" title="关闭（Esc）" aria-label="关闭">✕</button>
      </span>
    </div>
    <div class="bp-hint">单击查看批次详情 · 双击加载批次</div>
    <div class="bp-list">${favorites.map(batchItemHtml).join('')
      || '<div class="bp-empty">还没有收藏的批次：在列表里点 ★</div>'}</div>`;
  ui.byId('favClose').addEventListener('click', () => toggleFavorites(false));
  bindBatchRows(panel);
}

// ------------------------------------------------------------------ sidebar (cases)

function renderSidebar() {
  const cases = state.cases;
  const side = ui.byId('consoleSide');
  if (!side) {
    return;
  }
  ui.setHtml('caseCount', String(cases.total));
  const summary = cases.summary || { total: 0, withFormula: 0 };
  ui.setHtml('caseSummary', cases.batchId
    ? `<span>共 ${summary.total} 条</span><span>含公式 ${summary.withFormula} 条</span>`
      + (cases.q ? `<span>筛选：${escapeHtml(cases.q)}</span>` : '')
    : '<span>未选择批次</span>');
  const nav = ui.byId('caseNav');
  if (nav) {
    const batchId = cases.batchId;
    nav.innerHTML = `
      <button class="side-btn" id="casePrev" title="上一条（K）" aria-label="上一条">↑</button>
      <button class="side-btn" id="caseNext" title="下一条（J）" aria-label="下一条">↓</button>
      <button class="side-btn" id="caseValidate" title="批量校验当前批次的字段值"
        aria-label="批量校验"${batchId ? '' : ' disabled'}>${ui.icon('check', 14)}</button>`;
    ui.byId('casePrev').addEventListener('click', () => moveCase(-1));
    ui.byId('caseNext').addEventListener('click', () => moveCase(1));
    ui.byId('caseValidate').addEventListener('click', () => {
      if (!batchId) {
        return;
      }
      const batch = findBatch(batchId);
      openValidationPanel(`/api/batches/${encodeURIComponent(batchId)}/validation`, {
        title: '批次字段值校验',
        subtitle: `批次 ${(batch && batch.name) || batchId} · 产品 ${(batch && batch.productName) || '—'}`,
      });
    });
  }
  const rows = cases.items.map((item) => {
    const active = item.id === state.detail.caseId;
    return `
      <button class="cs-item${active ? ' active' : ''}" data-case="${escapeHtml(item.id)}">
        <span class="cs-id">${escapeHtml(item.testCaseId || ui.shortId(item.id))}</span>
        ${item.formulaCount ? '<span class="cs-formula" title="含公式">ƒ</span>' : ''}
        <span class="cs-key mono" title="${escapeHtml(item.keyValue || '')}">${escapeHtml(item.keyValue || '—')}</span>
        <span class="cs-row">#${item.rowNo}</span>
      </button>`;
  });
  ui.setHtml('caseList', rows.join('') || `<div class="cs-empty">${
    cases.batchId ? '没有匹配的用例' : '在上方 dock 或批次管理里单击查看详情、双击加载批次'}</div>`);
  ui.byId('caseList').querySelectorAll('button[data-case]').forEach((button) => {
    button.addEventListener('click', () => selectCase(button.dataset.case));
  });
  const foot = ui.byId('caseFoot');
  if (foot) {
    foot.textContent = cases.items.length ? `已加载 ${cases.items.length} / ${cases.total}` : '';
  }
}

function currentCaseIndex() {
  return state.cases.items.findIndex((item) => item.id === state.detail.caseId);
}

function moveCase(delta) {
  const items = state.cases.items;
  if (!items.length) {
    return;
  }
  const next = currentCaseIndex() + delta;
  if (next < 0) {
    return;
  }
  if (next >= items.length) {
    if (items.length < state.cases.total) {
      loadCases(false).then(() => {
        const extended = state.cases.items;
        if (extended[next]) {
          selectCase(extended[next].id);
        }
      });
    }
    return;
  }
  selectCase(items[next].id);
}

function bindSidebar() {
  ui.byId('caseSearch').addEventListener('input', debounce((event) => {
    state.cases.q = event.target.value;
    loadCases(true);
  }, 300));
  ui.byId('caseSort').addEventListener('change', (event) => {
    state.cases.sort = event.target.value;
    loadCases(true);
  });
  ui.byId('caseFormula').addEventListener('change', (event) => {
    state.cases.hasFormula = event.target.value;
    loadCases(true);
  });
  const list = ui.byId('caseList');
  list.addEventListener('scroll', () => {
    if (list.scrollTop + list.clientHeight >= list.scrollHeight - 48
      && state.cases.items.length < state.cases.total && !state.cases.loading) {
      loadCases(false);
    }
  });
}

// ------------------------------------------------------------------ selection

/** Reports the outcome of a batch load or switch. */
function notifyBatchLoaded(outcome) {
  if (outcome.skipped) {
    return;
  }
  if (!outcome.ok) {
    ui.toast('批次加载失败', 'error');
    return;
  }
  ui.toast('批次加载成功', 'ok');
}

async function selectBatch(batchId, options = {}) {
  if (!batchId) {
    return;
  }
  hideQuickDetail();
  state.cases.batchId = batchId;
  state.cases.page = 1;
  state.cases.items = [];
  state.cases.total = 0;
  state.detail.caseId = options.caseId || null;
  state.detail.vertical = null;
  savePrefs();
  renderPanel();
  renderDock();
  renderSidebar();
  const outcome = await loadCases(true, true);
  notifyBatchLoaded(outcome);
  if (options.caseId) {
    await selectCase(options.caseId);
  }
}

async function selectCase(caseId) {
  if (!caseId) {
    return;
  }
  state.detail.caseId = caseId;
  renderSidebar();
  await loadVertical();
}

/** Opens the vertical case drawer for the case shown in the main table. */
function openCaseDetail() {
  if (!state.detail.caseId) {
    return;
  }
  const ids = state.cases.items.map((item) => item.id);
  const index = currentCaseIndex();
  openCaseDrawer(ids, index < 0 ? 0 : index, {
    onChanged: async () => {
      await loadCases(true, true);
      if (state.detail.caseId) {
        await selectCase(state.detail.caseId);
      } else {
        renderDetail();
      }
    },
  });
}

// ------------------------------------------------------------------ main table

function fieldRows() {
  const vertical = state.detail.vertical;
  if (!vertical) {
    return [];
  }
  const rows = [];
  (vertical.sections || []).forEach((section) => {
    (section.rows || []).forEach((row) => rows.push({ ...row, section: section.title }));
  });
  return rows;
}

function visibleRows() {
  const filters = state.detail.col;
  const needleHeader = filters.header.trim().toLowerCase();
  const needleValue = filters.value.trim().toLowerCase();
  let rows = fieldRows().filter((row) => {
    if (needleHeader
      && !String(row.header || '').toLowerCase().includes(needleHeader)
      && !String(row.fieldKey || '').toLowerCase().includes(needleHeader)) {
      return false;
    }
    if (needleValue && !String(row.value || '').toLowerCase().includes(needleValue)) {
      return false;
    }
    if (filters.type && row.type !== filters.type) {
      return false;
    }
    if (filters.formula && !row.formula) {
      return false;
    }
    return true;
  });
  const { key, dir } = state.detail.sort;
  if (key && dir) {
    rows = rows.slice().sort((left, right) => String(left[key] ?? '')
      .localeCompare(String(right[key] ?? ''), 'zh-Hans-CN') * dir);
  }
  return rows;
}

function detailRow() {
  const caseId = state.detail.caseId;
  const fromList = state.cases.items.find((item) => item.id === caseId);
  if (fromList) {
    return fromList;
  }
  const vertical = state.detail.vertical;
  return vertical && vertical.caseId === caseId
    ? {
      id: vertical.caseId,
      testCaseId: vertical.testCaseId,
      productName: vertical.productName || '—',
      rowNo: vertical.rowNo,
    }
    : null;
}

function sortHeader(key, label) {
  const sort = state.detail.sort;
  const active = sort.key === key;
  const arrow = active ? (sort.dir === 1 ? '↑' : '↓') : '⇅';
  return `<th class="th-sort${active ? ' sorted' : ''}" data-sort="${key}" tabindex="0">${label}<span class="sort-arrow">${arrow}</span></th>`;
}

function sortFields(key) {
  const sort = state.detail.sort;
  if (sort.key !== key) {
    state.detail.sort = { key, dir: 1 };
  } else if (sort.dir === 1) {
    state.detail.sort = { key, dir: -1 };
  } else {
    state.detail.sort = { key: null, dir: 0 };
  }
  renderDetail();
}

function detailFilterChips() {
  const chips = [];
  const filters = state.detail.col;
  if (filters.header) {
    chips.push({ key: 'header', label: `字段：${filters.header}` });
  }
  if (filters.value) {
    chips.push({ key: 'value', label: `值：${filters.value}` });
  }
  if (filters.type) {
    chips.push({ key: 'type', label: `类型：${TYPE_LABEL[filters.type] || filters.type}` });
  }
  if (filters.formula) {
    chips.push({ key: 'formula', label: '仅公式' });
  }
  if (state.detail.sort.key) {
    chips.push({
      key: 'sort',
      label: `排序：${state.detail.sort.key} ${state.detail.sort.dir === 1 ? '↑' : '↓'}`,
    });
  }
  return chips;
}

function toggleLock() {
  state.detail.locked = !state.detail.locked;
  savePrefs();
  ui.toast(state.detail.locked ? '筛选已锁定：切换用例/批次时保留' : '筛选已解锁', 'ok');
  renderDetail();
}

function renderDetail() {
  const head = ui.byId('detailHead');
  const filters = ui.byId('detailFilters');
  const body = ui.byId('detailBody');
  if (!head || !filters || !body) {
    return;
  }
  const row = detailRow();
  if (!row) {
    head.innerHTML = '<div class="detail-placeholder">选择一条用例查看字段明细</div>';
    filters.innerHTML = '';
    body.innerHTML = '';
    return;
  }
  const batch = findBatch(state.cases.batchId);
  const index = currentCaseIndex();
  head.innerHTML = `
    <div class="dh-main">
      <span class="dh-id mono">${escapeHtml(row.testCaseId || row.id)}</span>
      ${row.keyValue ? `<span class="dh-key mono" title="唯一字段">${escapeHtml(row.keyValue)}</span>` : ''}
      <span class="dh-chip">#${row.rowNo}</span>
      ${row.productName ? `<span class="dh-chip">${escapeHtml(row.productName)}</span>` : ''}
      ${batch ? `<span class="dh-file" title="源文件 ${escapeHtml(batch.sourceFilename)}">${escapeHtml(batch.name || batch.sourceFilename)}</span>` : ''}
    </div>
    <div class="dh-actions">
      <span class="dh-nav">
        <button class="tool-btn small" id="detailPrev" title="上一条（K）"${index <= 0 ? ' disabled' : ''}>←</button>
        <span class="dh-index" title="当前第 ${index + 1} 条 / 共 ${state.cases.total} 条">${
          index + 1} / ${state.cases.total}</span>
        <button class="tool-btn small" id="detailNext" title="下一条（J）"
                ${index >= state.cases.items.length - 1 && state.cases.items.length >= state.cases.total ? ' disabled' : ''}>→</button>
      </span>
      ${batch ? `<a class="tool-btn small" href="/batches/${encodeURIComponent(batch.id)}" title="进入批次详情页（Enter）">批次详情</a>
      <button class="tool-btn small" id="detailValidateBatch" title="批量校验该批次的字段值">校验</button>` : ''}
      <button class="tool-btn small" id="detailOpenCase" title="查看该用例的完整字段详情（D）">用例详情</button>
    </div>`;
  const prev = ui.byId('detailPrev');
  const next = ui.byId('detailNext');
  if (prev) {
    prev.addEventListener('click', () => moveCase(-1));
  }
  if (next) {
    next.addEventListener('click', () => moveCase(1));
  }
  const validateBtn = ui.byId('detailValidateBatch');
  if (validateBtn) {
    validateBtn.addEventListener('click', () => {
      openValidationPanel(`/api/batches/${encodeURIComponent(batch.id)}/validation`, {
        title: '批次字段值校验',
        subtitle: `批次 ${batch.name || batch.id} · 产品 ${batch.productName || '—'}`,
      });
    });
  }
  const openCaseBtn = ui.byId('detailOpenCase');
  if (openCaseBtn) {
    openCaseBtn.addEventListener('click', () => openCaseDetail());
  }

  const types = [...new Set(fieldRows().map((item) => item.type).filter(Boolean))];
  filters.innerHTML = `
    <div class="df-row">
      <input type="search" id="dfHeader" placeholder="筛选字段" value="${escapeHtml(state.detail.col.header)}">
      <input type="search" id="dfValue" placeholder="筛选值" value="${escapeHtml(state.detail.col.value)}">
      <select id="dfType" aria-label="字段类型">
        <option value="">全部类型</option>
        ${types.map((type) => `<option value="${escapeHtml(type)}"${state.detail.col.type === type ? ' selected' : ''}>${escapeHtml(TYPE_LABEL[type] || type)}</option>`).join('')}
      </select>
      <button class="df-toggle${state.detail.col.formula ? ' on' : ''}" id="dfFormula" title="只看公式字段">ƒ 公式</button>
      <button class="df-lock${state.detail.locked ? ' on' : ''}" id="dfLock"
              title="锁定筛选（L）：切换用例/批次时保留">${state.detail.locked ? '🔒' : '🔓'} 锁定</button>
      <span class="df-count">${visibleRows().length} / ${fieldRows().length}</span>
    </div>
    <div class="df-chips">${detailFilterChips().map((chip) => `
      <span class="bp-chip" data-col-clear="${chip.key}">${escapeHtml(chip.label)}<span class="bp-chip-x">✕</span></span>`).join('')}</div>`;

  ui.byId('dfHeader').addEventListener('input', debounce((event) => {
    state.detail.col.header = event.target.value;
    renderDetail();
  }, 220));
  ui.byId('dfValue').addEventListener('input', debounce((event) => {
    state.detail.col.value = event.target.value;
    renderDetail();
  }, 220));
  ui.byId('dfType').addEventListener('change', (event) => {
    state.detail.col.type = event.target.value;
    renderDetail();
  });
  ui.byId('dfFormula').addEventListener('click', () => {
    state.detail.col.formula = !state.detail.col.formula;
    renderDetail();
  });
  ui.byId('dfLock').addEventListener('click', () => toggleLock());
  filters.querySelectorAll('[data-col-clear]').forEach((chip) => {
    chip.addEventListener('click', () => {
      const key = chip.dataset.colClear;
      if (key === 'formula') {
        state.detail.col.formula = false;
      } else if (key === 'sort') {
        state.detail.sort = { key: null, dir: 0 };
      } else {
        state.detail.col[key] = '';
      }
      renderDetail();
    });
  });

  const rows = visibleRows();
  body.innerHTML = `
    <div class="table-wrap detail-table-wrap">
      <table class="detail-table">
        <thead>
        <tr>
          ${sortHeader('header', '字段')}
          ${sortHeader('value', '值')}
          <th class="col-formula">公式</th>
          ${sortHeader('type', '类型')}
        </tr>
        </thead>
        <tbody>
        ${rows.map((item) => `
          <tr class="${item.key ? 'row-key' : ''}">
            <td class="col-header">
              <span class="ft-header">${escapeHtml(item.header)}</span>
              ${item.key ? '<span class="ft-badge" title="唯一字段">key</span>' : ''}
            </td>
            <td class="col-value">${item.value
              ? `<span class="ft-value">${escapeHtml(item.value)}</span>`
              : '<span class="muted">—</span>'}</td>
            <td class="col-formula">${item.formula
              ? `<span class="ft-formula" title="${escapeHtml(item.formula)}">ƒ ${escapeHtml(item.formula)}</span>`
              : ''}</td>
            <td class="col-type">${escapeHtml(TYPE_LABEL[item.type] || item.type || '')}</td>
          </tr>`).join('') || '<tr><td colspan="4" class="empty">没有匹配的字段</td></tr>'}
        </tbody>
      </table>
    </div>`;
  body.querySelectorAll('th[data-sort]').forEach((th) => {
    th.addEventListener('click', () => sortFields(th.dataset.sort));
    th.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault();
        sortFields(th.dataset.sort);
      }
    });
  });
}

// ------------------------------------------------------------------ global search

function openGlobalSearch() {
  const modal = ui.openModal('全局搜索', `
    <div class="gs-bar">
      <input type="search" id="gsInput" placeholder="批次 / 用例 / 字段值…  支持 tag: product: case: value: scope:">
      <button class="tool-btn primary" id="gsRun">搜索</button>
    </div>
    <div class="gs-hint">限定词：<code>tag:</code> <code>product:</code> <code>batch:</code> <code>case:</code>
      <code>value:</code> <code>note:</code> <code>file:</code> <code>scope:batch|case</code></div>
    <div class="gs-results" id="gsResults"></div>`);
  const input = modal.root.querySelector('#gsInput');
  input.value = ui.byId('globalSearch').value || '';
  input.focus();
  const run = () => executeSearch(modal, input.value);
  modal.root.querySelector('#gsRun').addEventListener('click', run);
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      run();
    }
  });
  if (input.value.trim().length >= 2) {
    run();
  }
}

async function executeSearch(modal, expression) {
  const host = modal.root.querySelector('#gsResults');
  if (!expression.trim()) {
    host.innerHTML = '';
    return;
  }
  host.innerHTML = '<div class="gs-loading">搜索中…</div>';
  try {
    const result = await get('/api/search' + query({ q: expression, limit: 20 }));
    const batches = (result.batches || []).map((hit) => `
      <button class="gs-item" data-gs-batch="${escapeHtml(hit.batchId)}">
        <span class="gs-kind">批次</span>
        <span class="gs-title">${escapeHtml(hit.name || hit.sourceFilename)}</span>
        <span class="gs-meta">${escapeHtml(hit.productName || '—')} · ${escapeHtml(hit.createdAt)}${
          hit.tags && hit.tags.length ? ' · ' + escapeHtml(hit.tags.join(', ')) : ''}</span>
      </button>`).join('');
    const cases = (result.cases || []).map((hit) => `
      <button class="gs-item" data-gs-case="${escapeHtml(hit.caseId)}" data-gs-batch="${escapeHtml(hit.batchId)}">
        <span class="gs-kind">用例</span>
        <span class="gs-title">${escapeHtml(hit.testCaseId || ui.shortId(hit.caseId))}
          <span class="mono">${escapeHtml(hit.keyValue || '')}</span></span>
        <span class="gs-meta">#${hit.rowNo} · ${escapeHtml(hit.productName || '')}${
          hit.formulaCount ? ' · ƒ' + hit.formulaCount : ''}</span>
      </button>`).join('');
    host.innerHTML = (batches || cases)
      ? `<div class="gs-group">批次（${result.totalBatches}）</div>${batches || '<div class="gs-none">无</div>'}
         <div class="gs-group">用例（${result.totalCases}）</div>${cases || '<div class="gs-none">无</div>'}
         ${result.truncated ? '<div class="gs-hint">结果已截断，请补充限定词</div>' : ''}`
      : '<div class="gs-none">没有匹配结果</div>';
    host.querySelectorAll('[data-gs-case]').forEach((node) => {
      node.addEventListener('click', async () => {
        modal.close();
        await selectBatch(node.dataset.gsBatch, { caseId: node.dataset.gsCase });
      });
    });
    host.querySelectorAll('[data-gs-batch]:not([data-gs-case])').forEach((node) => {
      node.addEventListener('click', async () => {
        modal.close();
        await selectBatch(node.dataset.gsBatch);
      });
    });
  } catch (error) {
    host.innerHTML = `<div class="gs-none">${escapeHtml(error.message || '搜索失败')}</div>`;
  }
}

// ------------------------------------------------------------------ keyboard

function showHelp() {
  ui.openModal('快捷键与搜索语法', `
    <div class="help-grid">
      ${KEY_HELP.map(([key, label]) => `<div class="help-row"><kbd>${escapeHtml(key)}</kbd><span>${escapeHtml(label)}</span></div>`).join('')}
    </div>
    <div class="help-section">批次列表</div>
    <div class="help-grid">
      ${CLICK_HELP.map(([key, label]) => `<div class="help-row"><kbd>${escapeHtml(key)}</kbd><span>${escapeHtml(label)}</span></div>`).join('')}
    </div>
    <div class="help-section">搜索限定词</div>
    <div class="help-grid">
      <div class="help-row"><kbd>tag:x</kbd><span>按批次标签</span></div>
      <div class="help-row"><kbd>product:IRS</kbd><span>按产品名称（或产品 ID）</span></div>
      <div class="help-row"><kbd>batch:x</kbd><span>文件名 / Sheet / 备注 / 标签</span></div>
      <div class="help-row"><kbd>case:x</kbd><span>用例 ID / Trade ID / 字段值</span></div>
      <div class="help-row"><kbd>value:x</kbd><span>字段值</span></div>
      <div class="help-row"><kbd>scope:batch</kbd><span>只返回批次（或 case）</span></div>
    </div>`);
}

function bindKeys() {
  document.addEventListener('keydown', (event) => {
    const tag = (event.target.tagName || '').toLowerCase();
    const typing = tag === 'input' || tag === 'textarea' || tag === 'select'
      || event.target.isContentEditable;
    if (event.key === 'Escape') {
      if (hideQuickDetail()) {
        return;
      }
      if (state.panel.open) {
        togglePanel(false);
      } else if (state.panel.favoritesOpen) {
        toggleFavorites(false);
      } else if (typing) {
        event.target.blur();
      } else {
        state.detail.col = { header: '', value: '', type: '', formula: false };
        renderDetail();
      }
      return;
    }
    if (typing || event.ctrlKey || event.metaKey || event.altKey) {
      return;
    }
    switch (event.key) {
      case '/':
        event.preventDefault();
        ui.byId('globalSearch').focus();
        break;
      case 'g':
      case 'G':
        event.preventDefault();
        openGlobalSearch();
        break;
      case 'b':
      case 'B':
        event.preventDefault();
        togglePanel();
        break;
      case 'f':
      case 'F':
        event.preventDefault();
        toggleFavorites();
        break;
      case 'j':
      case 'J':
        event.preventDefault();
        moveCase(1);
        break;
      case 'k':
      case 'K':
        event.preventDefault();
        moveCase(-1);
        break;
      case 'l':
      case 'L':
        event.preventDefault();
        toggleLock();
        break;
      case 'd':
      case 'D':
        event.preventDefault();
        openCaseDetail();
        break;
      case 'Enter':
        if (state.cases.batchId) {
          event.preventDefault();
          window.location.href = `/batches/${encodeURIComponent(state.cases.batchId)}`;
        }
        break;
      default:
        break;
    }
  });
}

// ------------------------------------------------------------------ lifecycle

async function refreshAll() {
  await loadFacets();
  await loadBatches();
  await loadDock();
}

async function init() {
  await ui.initShell();
  loadPrefs();
  applySide();
  applyPanelWidth();

  ui.byId('globalSearch').addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      openGlobalSearch();
    }
  });
  ui.byId('globalSearchBtn').addEventListener('click', openGlobalSearch);
  ui.byId('consoleHelpBtn').addEventListener('click', showHelp);
  bindSidebar();
  bindKeys();
  bindQuickDetailDismiss();

  await loadFacets();
  await loadDock();
  await loadBatches();

  const known = state.panel.items.some((item) => item.id === state.panel.selectedId)
    || state.panel.dock.some((item) => item.id === state.panel.selectedId);
  const preferred = (known ? state.panel.selectedId : null)
    || (state.panel.items[0] && state.panel.items[0].id)
    || (state.panel.dock[0] && state.panel.dock[0].id);
  if (preferred) {
    await selectBatch(preferred);
  } else {
    renderSidebar();
    renderDetail();
    renderFavorites();
  }
  renderPanel();
}

init();
