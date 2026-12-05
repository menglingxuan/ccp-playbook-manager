import { del, get, patch, query } from '../api.js';
import * as ui from '../ui.js';
import * as batchCard from '../batch-card.js';
import { parseQuery, QUERY_HELP } from '../query.js';
import { openCaseDrawer } from './case-drawer.js';
import { openCaseQueryHelp } from '../case-query-help.js';
import { openBatchQueryHelp } from '../batch-query-help.js';
import {
  bindValueShapeHover, hideValuePopover, matchesValueFilter, valueModeLabel, valueModeOptionsHtml,
} from '../value-shape.js';
import { openValidationPanel } from '../validation-panel.js';

/*
 * Batch console: dock (recent batches) -> drawer (batch management) -> sidebar (cases) ->
 * main table (field rows of the selected case). The task -> batch detail page stays untouched.
 */

const STORE_KEY = 'otc.console.v1';

/** Type names live in the shared UI module so the drawer and this page agree. */
const typeLabel = ui.typeLabel;
const CASE_PAGE_SIZE = 30;
const DEFAULT_SORT = 'created_desc';

const state = {
  /** Runtime context from the shell: products with the base product they derive from. */
  ctx: null,
  panel: {
    open: false,
    favoritesOpen: false,
    selectedId: null,
    side: 'left',
    width: 380,
    q: '',
    product: '',
    kind: '',
    /** Selected tag filter values, matched with the mode below. */
    tags: [],
    /** {@code ANY} keeps a batch carrying one of the tags, {@code ALL} only those carrying all. */
    tagMode: 'ANY',
    /** Whether the tag dropdown is open; kept so a reload does not close it. */
    tagOpen: false,
    /** Whether the search row and the filter block below it are expanded. */
    searchOpen: false,
    filterOpen: false,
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
    col: { header: '', value: '', formulaText: '', type: '', shape: '', formula: false },
    valueTypes: null,
    sort: { key: null, dir: 0 },
  },
};

const KIND_LABEL = batchCard.KIND_LABEL;

const SORT_LABEL = {
  created_desc: '创建时间 ↓',
  created_asc: '创建时间 ↑',
  rows_desc: '行数 ↓',
  rows_asc: '行数 ↑',
};

const KEY_HELP = [
  ['/', '聚焦搜索框'],
  ['G', '全局搜索'],
  ['B', '批次管理面板'],
  ['F', '收藏夹'],
  ['J / K', '下一条 / 上一条用例'],
  ['D', '当前用例详情'],
  ['Enter', '进入批次详情页'],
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
    // an older preference may name a sort the panel no longer offers
    if (saved.sort && SORT_LABEL[saved.sort]) {
      state.panel.sort = saved.sort;
    }
    if (typeof saved.searchOpen === 'boolean') {
      state.panel.searchOpen = saved.searchOpen;
    }
    if (typeof saved.filterOpen === 'boolean') {
      state.panel.filterOpen = saved.filterOpen;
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
  } catch (ignored) {
    // a broken preference must never block the page
  }
}

function savePrefs() {
  try {
    localStorage.setItem(STORE_KEY, JSON.stringify({
      sort: state.panel.sort,
      size: state.panel.size,
      searchOpen: state.panel.searchOpen,
      filterOpen: state.panel.filterOpen,
      batchId: state.cases.batchId,
      side: state.panel.side,
      panelWidth: state.panel.width,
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
    tags: p.tags.join(','),
    tagMode: p.tags.length ? p.tagMode : '',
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
      batchCard.cancelScheduledHide();
      batchCard.scheduleShow(200, () => {
        const batch = findBatch(button.dataset.batch);
        if (batch) {
          showQuickDetail(button, batch, 'hover');
        }
      });
    });
    button.addEventListener('mouseleave', () => {
      batchCard.cancelScheduledShow();
      batchCard.scheduleHide();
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
  if (p.tags.length) {
    chips.push({
      key: 'tags',
      label: `标签：${p.tags.join('、')}（${p.tagMode === 'ALL' ? '且' : '或'}）`,
    });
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

/** Summary shown on the tag filter button: the selection, or that nothing is filtered. */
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
 * Items of the tag dropdown: the AND / OR switch on top, then one checkbox per tag facet.
 *
 * <p>A selected tag that the facets no longer offer still gets an item, so a filter can never show
 * a value the user cannot see or clear.
 *
 * @param {Array<{value: string, count: number}>} facets tag facet of the console
 * @param {object} p panel state, for the current selection
 * @returns {string} switch and checkbox list markup
 */
function tagFilterMenu(facets, p) {
  const chosen = new Set(p.tags);
  const items = facets.slice();
  chosen.forEach((tag) => {
    if (!items.some((item) => item.value === tag)) {
      items.push({ value: tag, count: null });
    }
  });
  // the mode is always visible so the control can be found before a second tag is picked
  const mode = `<div class="bp-taghead">
      <span class="bp-taghead-label">多标签</span>
      <div class="bp-tagmode" role="group" aria-label="标签匹配方式">
        <button type="button" data-tagmode="ANY" class="${p.tagMode === 'ANY' ? 'on' : ''}"
                title="命中任一标签">或</button>
        <button type="button" data-tagmode="ALL" class="${p.tagMode === 'ALL' ? 'on' : ''}"
                title="命中全部标签">且</button>
      </div>
    </div>`;
  if (!items.length) {
    return `${mode}<div class="bp-tagempty muted">没有可用的标签</div>`;
  }
  return mode + items.map((item) => `
    <label class="bp-tagitem">
      <input type="checkbox" data-tag="${escapeHtml(item.value)}"${chosen.has(item.value) ? ' checked' : ''}>
      <span>${escapeHtml(item.value)}</span>
      ${item.count === null ? '' : `<span class="muted">(${item.count})</span>`}
    </label>`).join('')
    + (chosen.size ? '<button type="button" class="bp-tagclear" id="bpTagClear">清除标签筛选</button>' : '');
}

/**
 * Options of the product filter, grouped by the base product each product derives from.
 *
 * <p>The facets only carry product names, so the base product of a name comes from the runtime
 * context (the same data the import wizard groups its product dropdown with). A product without a
 * known base product stays a plain option at the end, so no batch becomes unreachable.
 *
 * @param {Array<{value: string, count: number}>} facets product facet of the console
 * @param {string} current selected product name
 * @returns {string} option and optgroup markup
 */
function productFilterOptions(facets, current) {
  const baseOf = new Map(((state.ctx && state.ctx.products) || [])
    .map((product) => [product.name, product.baseProductName || '']));
  const groups = new Map();
  (facets || []).forEach((item) => {
    const base = baseOf.get(item.value) || '';
    if (!groups.has(base)) {
      groups.set(base, []);
    }
    groups.get(base).push(item);
  });
  const compare = (left, right) => left.localeCompare(right, ui.locale());
  const order = [...groups.keys()].sort((left, right) => {
    // named groups first, alphabetical; a product without a base product stays a plain option
    if (!left || !right) {
      return (left ? 0 : 1) - (right ? 0 : 1);
    }
    return compare(left, right);
  });
  return ['<option value="">全部产品</option>'].concat(order.map((base) => {
    const options = groups.get(base).slice()
      .sort((left, right) => compare(left.value, right.value))
      .map((item) => optionHtml(item.value, `${item.value} (${item.count})`, current))
      .join('');
    return base ? `<optgroup label="${escapeHtml(base)}">${options}</optgroup>` : options;
  })).join('');
}

/**
 * One card of the batch list: the title and its buttons on the first row, the description on the
 * second row (only when the batch carries one), the creation time on the third row, then the status
 * chip followed by the fixed chips (kind, product group, base product, product) and finally the tags
 * the user typed. The row count closes the last row.
 */
function batchItemHtml(batch) {
  const active = batch.id === state.cases.batchId;
  const tags = (batch.tags || [])
    .map((tag) => `<span class="bp-tag" data-tag="${escapeHtml(tag)}">${escapeHtml(tag)}</span>`).join('');
  const fixed = [
    ['类型', KIND_LABEL[batch.kind] || batch.kind],
    ['产品组', batch.productGroupName],
    ['基产品', batch.baseProductName],
    ['产品', batch.productName],
  ]
    .filter(([, value]) => value)
    .map(([label, value]) => `<span class="bp-fixed" title="${label}">${escapeHtml(value)}</span>`)
    .join('');
  const note = batch.note
    ? `<div class="bp-note" title="${escapeHtml(batch.note)}">${escapeHtml(batch.note)}</div>`
    : '';
  const closing = `<span class="bp-count" title="已导入行数 / 无效行">${batch.totalRows} 行${
    batch.invalidRows ? ` · ${batch.invalidRows} 无效` : ''}</span>`;
  return `
    <div class="bp-item${active ? ' active' : ''}" data-batch="${escapeHtml(batch.id)}">
      <div class="bp-item-head">
        <button class="bp-open" data-open="${escapeHtml(batch.id)}"
                title="单击查看批次详情 · 双击加载该批次（源文件 ${escapeHtml(batch.sourceFilename)}）">${escapeHtml(batch.name || batch.sourceFilename)}</button>
        <div class="bp-actions">
          <button class="bp-act${batch.favorite ? ' on' : ''}" data-favorite="${escapeHtml(batch.id)}"
                  title="${batch.favorite ? '取消收藏' : '收藏'}">★</button>
          <button class="bp-act" data-meta="${escapeHtml(batch.id)}" title="编辑批次描述与标签">✎</button>
          <a class="bp-act" href="/batches/${encodeURIComponent(batch.id)}" title="进入批次详情页">↗</a>
          <button class="bp-act danger" data-delete="${escapeHtml(batch.id)}" title="删除批次">🗑</button>
        </div>
      </div>
      ${note}
      <div class="bp-meta">
        <span class="mono" title="创建时间">${escapeHtml(batch.createdAt)}</span>
      </div>
      <div class="bp-tags">${ui.statusTag(batch.status)}${fixed}${tags}${closing}</div>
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

/**
 * Makes one row of the panel collapsible: clicking the header (or pressing {@code Enter} /
 * {@code Space} on it) flips the body and the choice is remembered.
 *
 * @param {string} foldId id of the wrapper the {@code closed} class goes on
 * @param {string} toggleId id of the caret element, kept as the open/closed indicator
 * @param {string} key panel state field holding the open flag
 * @param {string} label row label used by the tooltip
 */
function bindFold(foldId, toggleId, key, label) {
  const fold = ui.byId(foldId);
  const toggle = ui.byId(toggleId);
  const head = fold?.querySelector('.bp-fold-head');
  if (!fold || !toggle || !head) {
    return;
  }
  const flip = () => {
    const open = fold.classList.toggle('closed') === false;
    state.panel[key] = open;
    toggle.textContent = open ? '▾' : '▸';
    head.setAttribute('aria-expanded', open ? 'true' : 'false');
    head.title = `${open ? '收起' : '展开'}${label}`;
    savePrefs();
  };
  head.addEventListener('click', (event) => {
    event.stopPropagation();
    flip();
  });
  head.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      // the page has global Enter / shortcut handlers, so the header keeps the key to itself
      event.preventDefault();
      event.stopPropagation();
      flip();
    }
  });
}

/**
 * Wires the tag dropdown: the button opens it, the checkboxes add or remove one tag, and a click
 * anywhere outside closes it without touching the selection.
 *
 * <p>The panel is rebuilt on every reload, so the open state lives in the panel state and is
 * restored by {@link renderPanel}; closing here only hides the menu.
 */
function bindTagFilter(panel) {
  const p = state.panel;
  const button = panel.querySelector('#bpTagBtn');
  const menu = panel.querySelector('#bpTagMenu');
  if (!button || !menu) {
    return;
  }
  button.addEventListener('click', (event) => {
    event.stopPropagation();
    p.tagOpen = !p.tagOpen;
    menu.hidden = !p.tagOpen;
    button.setAttribute('aria-expanded', p.tagOpen ? 'true' : 'false');
  });
  menu.addEventListener('click', (event) => event.stopPropagation());
  menu.querySelectorAll('button[data-tagmode]').forEach((switchButton) => {
    switchButton.addEventListener('click', () => {
      p.tagMode = switchButton.dataset.tagmode;
      p.tagOpen = true;
      reloadList();
    });
  });
  menu.querySelectorAll('input[data-tag]').forEach((checkbox) => {
    checkbox.addEventListener('change', () => {
      const tag = checkbox.dataset.tag;
      p.tags = checkbox.checked
        ? [...p.tags.filter((item) => item !== tag), tag]
        : p.tags.filter((item) => item !== tag);
      p.tagOpen = true;
      reloadList();
    });
  });
  const clear = menu.querySelector('#bpTagClear');
  if (clear) {
    clear.addEventListener('click', () => {
      p.tags = [];
      p.tagOpen = true;
      reloadList();
    });
  }
}

/**
 * Closes the tag dropdown when the click lands outside it. Registered once, because the panel is
 * rebuilt on every reload and a per render listener would pile up on the same element.
 *
 * @param {Event} event document click
 */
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

function clearFilter(key) {
  const p = state.panel;
  if (key === 'range') {
    p.from = '';
    p.to = '';
  } else if (key === 'tags') {
    p.tags = [];
    p.tagOpen = false;
  } else if (key === 'favorite' || key === 'includeDeleted') {
    p[key] = false;
  } else {
    p[key] = '';
  }
  reloadList();
}

/**
 * Drops every console filter at once: the chips of the panel are the only place that offers a
 * combined reset, so a user does not have to clear five controls one by one.
 */
function clearPanelFilters() {
  const p = state.panel;
  p.q = '';
  p.product = '';
  p.kind = '';
  p.tags = [];
  p.tagOpen = false;
  p.favorite = false;
  p.includeDeleted = false;
  p.from = '';
  p.to = '';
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
  const productOptions = productFilterOptions(facets?.products || [], p.product);
  const tagMenu = tagFilterMenu(facets?.tags || [], p);
  const kindOptions = ['<option value="">全部来源</option>']
    .concat(['IMPORT', 'CLONE'].map((code) => optionHtml(code, KIND_LABEL[code], p.kind)))
    .join('');
  const sortOptions = Object.entries(SORT_LABEL)
    .map(([value, label]) => `<option value="${value}"${p.sort === value ? ' selected' : ''}>${escapeHtml(label)}</option>`)
    .join('');
  const rows = p.items.map(batchItemHtml).join('');
  const chips = activeFilterChips();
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
    <div class="bp-controls bp-folds">
      <div class="bp-fold${p.searchOpen ? '' : ' closed'}" id="bpSearchFold">
        <div class="bp-fold-head" role="button" tabindex="0"
             aria-expanded="${p.searchOpen ? 'true' : 'false'}"
             title="${p.searchOpen ? '收起搜索' : '展开搜索'}">
          <span class="bp-fold-label">搜索</span>
          <span class="bp-fold-toggle" id="bpSearchToggle" aria-hidden="true">${p.searchOpen ? '▾' : '▸'}</span>
        </div>
        <div class="bp-fold-body bp-search">
          <input type="search" id="bpSearch" placeholder="搜索批次名称 / 文件名 / Sheet / 批次描述…"
                 title="支持 name: file: sheet: desc: 等限定词，点「语法」查看" value="${escapeHtml(p.q)}">
          <button type="button" class="df-help" id="bpSearchHelp" title="搜索语法说明">语法</button>
        </div>
      </div>
      <div class="bp-fold${p.filterOpen ? '' : ' closed'}" id="bpFilterFold">
        <div class="bp-fold-head" role="button" tabindex="0"
             aria-expanded="${p.filterOpen ? 'true' : 'false'}"
             title="${p.filterOpen ? '收起筛选' : '展开筛选'}">
          <span class="bp-fold-label">筛选</span>
          <span class="bp-fold-toggle" id="bpFilterToggle" aria-hidden="true">${p.filterOpen ? '▾' : '▸'}</span>
        </div>
        <div class="bp-fold-body bp-filter-body">
          <div class="bp-row">
            <select id="bpProduct" aria-label="产品">${productOptions}</select>
            <select id="bpKind" aria-label="来源">${kindOptions}</select>
          </div>
          <div class="bp-row">
            <div class="bp-tagfilter" id="bpTagFilter">
              <button type="button" class="bp-tagbtn" id="bpTagBtn" aria-haspopup="true"
                      aria-expanded="${p.tagOpen ? 'true' : 'false'}"
                      title="标签筛选（可多选，可切换「或 / 且」）">${escapeHtml(tagFilterLabel(p))}</button>
              <div class="bp-tagmenu" id="bpTagMenu"${p.tagOpen ? '' : ' hidden'}>${tagMenu}</div>
            </div>
            <select id="bpSort" class="bp-sort" aria-label="排序">${sortOptions}</select>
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
      </div>
    </div>
    <div class="bp-chips">${chips.map((chip) => `
      <span class="bp-chip" data-clear="${chip.key}">${escapeHtml(chip.label)}<span class="bp-chip-x">✕</span></span>`).join('')}
      ${chips.length > 1 ? '<button type="button" class="filter-clear-all" id="bpClearAll">清除全部</button>' : ''}
    </div>
    <div class="bp-list" id="bpList">${rows || '<div class="bp-empty">没有匹配的批次</div>'}</div>
    <div class="bp-foot">
      <div class="pagination" id="bpPager"></div>
    </div>`;

  ui.byId('bpClose').addEventListener('click', () => togglePanel(false));
  ui.byId('bpFlip').addEventListener('click', () => flipSide());
  bindPanelResize(panel);
  bindInput('bpSearch', (value) => { p.q = value; });
  ui.byId('bpSearchHelp').addEventListener('click', openBatchQueryHelp);
  bindFold('bpSearchFold', 'bpSearchToggle', 'searchOpen', '搜索');
  bindFold('bpFilterFold', 'bpFilterToggle', 'filterOpen', '筛选');
  bindChange('bpProduct', (value) => { p.product = value; });
  bindChange('bpKind', (value) => { p.kind = value; });
  bindChange('bpSort', (value) => { p.sort = value; savePrefs(); });
  bindChange('bpFrom', (value) => { p.from = value; });
  bindChange('bpTo', (value) => { p.to = value; });
  bindTagFilter(panel);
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
  const clearAll = ui.byId('bpClearAll');
  if (clearAll) {
    clearAll.addEventListener('click', clearPanelFilters);
  }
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

/**
 * Shows the floating detail card of a batch next to the list entry it belongs to.
 *
 * @param anchor element the card is placed beside
 * @param batch  batch row from the list API
 * @param mode   "hover" for the dock squares (preview while hovering, click loads) or "click"
 *               for the batch list (single click previews, double click loads)
 */
function showQuickDetail(anchor, batch, mode = 'click') {
  batchCard.show(anchor, batch, { mode, side: state.panel.side, onLoad: loadBatch });
}

/** Closes the card; returns true when there was one. */
function hideQuickDetail() {
  return batchCard.hide();
}

/** Loads a batch into the console: the explicit action behind the double click. */
function loadBatch(batchId) {
  batchCard.hide();
  selectBatch(batchId);
}

function bindQuickDetailDismiss() {
  batchCard.bindDismiss();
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
        aria-label="批量校验"${batchId ? '' : ' disabled'}>${ui.icon('validate', 14)}</button>`;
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
    // a product without a key field shows the case id alone, no empty key line
    const keyLine = item.keyValue
      ? `<span class="cs-key mono" title="${escapeHtml(item.keyValue)}">${escapeHtml(item.keyValue)}</span>`
      : '';
    return `
      <button class="cs-item${active ? ' active' : ''}" data-case="${escapeHtml(item.id)}">
        <span class="cs-id">${escapeHtml(item.testCaseId || ui.shortId(item.id))}</span>
        ${item.formulaCount ? '<span class="cs-formula" title="含公式">ƒ</span>' : ''}
        ${keyLine}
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
  ui.byId('caseSearchHelp').addEventListener('click', openCaseQueryHelp);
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
    // the console only browses the values, editing happens on the batch detail page
    readOnly: true,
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
  const headerQuery = parseQuery(filters.header);
  const valueQuery = parseQuery(filters.value);
  const formulaQuery = parseQuery(filters.formulaText);
  /*
   * The value filter tries the normalized copy first, so a date column written as 09.11.2026 still
   * answers date:>=2026-01-01; the original text stays in the list because it is what users see and
   * what the epoch based timestamp: tag compares against.
   */
  const valueTexts = (row) => (row.normalized ? [row.normalized, row.value] : [row.value]);
  let rows = fieldRows().filter((row) => {
    if (!headerQuery.empty
      && !headerQuery.predicate(row.header)
      // a plain word also matches the internal key, so typing a key still finds the field
      && !(headerQuery.plain && headerQuery.predicate(row.fieldKey))) {
      return false;
    }
    if (!valueQuery.empty && !valueTexts(row).some((text) => valueQuery.predicate(text))) {
      return false;
    }
    if (!formulaQuery.empty && !formulaQuery.predicate(row.formula)) {
      return false;
    }
    if (filters.type && row.type !== filters.type) {
      return false;
    }
    if (filters.shape && !matchesValueFilter(row.value, filters.shape)) {
      return false;
    }
    if (filters.formula && !row.formula) {
      return false;
    }
    return true;
  });
  const { key, dir } = state.detail.sort;
  if (key && dir) {
    // the type column shows the label, so it sorts by what the user reads
    const sortValue = key === 'type' ? (row) => typeLabel(row.type) : (row) => row[key];
    rows = rows.slice().sort((left, right) => String(sortValue(left) ?? '')
      .localeCompare(String(sortValue(right) ?? ''), 'zh-Hans-CN') * dir);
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
  if (filters.formulaText) {
    chips.push({ key: 'formulaText', label: `公式：${filters.formulaText}` });
  }
  if (filters.type) {
    chips.push({ key: 'type', label: `类型：${typeLabel(filters.type)}` });
  }
  if (filters.shape) {
    chips.push({ key: 'shape', label: `值形态：${valueModeLabel(filters.shape)}` });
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

/** Clears every detail filter and rebuilds the filter bar so the inputs match the state. */
function resetDetailFilters() {
  state.detail.col = { header: '', value: '', formulaText: '', type: '', shape: '', formula: false };
  const filters = ui.byId('detailFilters');
  if (filters) {
    filters.dataset.caseId = '';
  }
  renderDetail();
}

/**
 * Drops every chip of the filter bar at once: the four field filters and the sort.
 *
 * <p>Filters stay on when the case or batch changes, so the chips are the only place that needs a
 * combined reset; the per chip ✕ clears one at a time.
 */
function clearDetailChips() {
  resetDetailFilters();
  if (state.detail.sort.key) {
    state.detail.sort = { key: null, dir: 0 };
    renderDetail();
  }
}

/** Value types offered by the type filter: the union of $FIELD_VALUE_TYPE and _FIELD_VALUE_TYPE. */
function valueTypeOptions() {
  const loaded = state.detail.valueTypes;
  if (loaded && loaded.length) {
    return loaded;
  }
  return Object.keys(ui.TYPE_LABELS).map((code) => ({ value: code, label: typeLabel(code) }));
}

/** Loads the value type union once; the filter falls back to the known codes until it arrives. */
async function loadValueTypes() {
  if (state.detail.valueTypes) {
    return;
  }
  try {
    const options = await get('/api/meta/options');
    const items = (options && options.valueTypes && options.valueTypes.items) || [];
    state.detail.valueTypes = items
      .filter((item) => item && item.label)
      .map((item) => ({ value: item.label, label: typeLabel(item.label) }));
    if (!state.detail.valueTypes.length) {
      state.detail.valueTypes = null;
    }
  } catch (error) {
    state.detail.valueTypes = null;
  }
  const filters = ui.byId('detailFilters');
  if (filters) {
    refreshTypeOptions(filters);
  }
}

/** Rebuilds the type select after the value types arrive, keeping the current choice. */
function refreshTypeOptions(filters) {
  const select = filters.querySelector('#dfType');
  if (!select) {
    return;
  }
  const current = state.detail.col.type;
  select.innerHTML = `<option value="">全部类型</option>${valueTypeOptions()
    .map((option) => `<option value="${escapeHtml(option.value)}">${escapeHtml(option.label)}</option>`)
    .join('')}`;
  select.value = current && valueTypeOptions().some((option) => option.value === current) ? current : '';
  state.detail.col.type = select.value;
}

/** Shows the syntax of the filter boxes. */
function showFilterHelp() {
  const rows = QUERY_HELP
    .map(([syntax, description]) => `<tr><td><code>${escapeHtml(syntax)}</code></td><td>${escapeHtml(description)}</td></tr>`)
    .join('');
  ui.openModal('筛选语法', `
    <p class="muted">字段、值、公式三个筛选框共用一套语法，条件之间是「同时满足」。</p>
    <table class="help-table"><tbody>${rows}</tbody></table>`, undefined, { wide: false });
}

function renderDetailHead(head, row, batch, index) {
  const headKey = [row.id, index, state.cases.total, batch ? batch.id : ''].join('|');
  if (head.dataset.headKey === headKey) {
    return;
  }
  head.dataset.headKey = headKey;
  head.innerHTML = `
    <div class="dh-main">
      <button class="dh-id dh-id-btn mono" id="detailBatchName"
              title="查看批次详情（当前批次 ${escapeHtml(batch ? batch.name || batch.sourceFilename : '')}）">${
  escapeHtml(row.testCaseId || row.id)}</button>
      ${row.keyValue ? `<span class="dh-key mono" title="主键">${escapeHtml(row.keyValue)}</span>` : ''}
    </div>
    <div class="dh-actions">
      <span class="dh-nav">
        <button class="tool-btn small" id="detailPrev" title="上一条（K）"${index <= 0 ? ' disabled' : ''}>←</button>
        <span class="dh-index" title="当前第 ${index + 1} 条 / 共 ${state.cases.total} 条">${
  index + 1} / ${state.cases.total}</span>
        <button class="tool-btn small" id="detailNext" title="下一条（J）"
                ${index >= state.cases.items.length - 1 && state.cases.items.length >= state.cases.total ? ' disabled' : ''}>→</button>
      </span>
      ${batch ? ui.iconLink('open-record', `/batches/${encodeURIComponent(batch.id)}`, '批次详情（Enter）') : ''}
      ${ui.iconButton('validate', '校验该用例的字段值', '', 'id="detailValidateCase"')}
      ${ui.iconButton('eye', '用例详情（D）', '', 'id="detailOpenCase"')}
    </div>`;
  const nameBtn = ui.byId('detailBatchName');
  if (nameBtn) {
    // the case name opens the same floating batch card the batch list shows
    nameBtn.addEventListener('click', () => {
      if (batch) {
        showQuickDetail(nameBtn, batch, 'click');
      }
    });
  }
  const prev = ui.byId('detailPrev');
  const next = ui.byId('detailNext');
  if (prev) {
    prev.addEventListener('click', () => moveCase(-1));
  }
  if (next) {
    next.addEventListener('click', () => moveCase(1));
  }
  const validateBtn = ui.byId('detailValidateCase');
  if (validateBtn) {
    // the header validates the case on screen; the batch-wide run lives in the case sidebar
    validateBtn.addEventListener('click', () => {
      const caseId = row.id;
      const subtitle = [`用例 ${row.testCaseId || caseId}`, row.rowNo ? `第 ${row.rowNo} 行` : '']
        .filter(Boolean).join(' · ');
      openValidationPanel(`/api/cases/${encodeURIComponent(caseId)}/validation`, {
        title: '字段值校验',
        subtitle,
      });
    });
  }
  const openCaseBtn = ui.byId('detailOpenCase');
  if (openCaseBtn) {
    openCaseBtn.addEventListener('click', () => openCaseDetail());
  }
}

/**
 * Builds the filter bar once per case: rebuilding it on every keystroke would drop the caret and
 * make typing in the boxes impossible.
 */
function renderFilterBar(filters) {
  if (filters.dataset.caseId === String(state.detail.caseId) && filters.querySelector('#dfHeader')) {
    return;
  }
  filters.dataset.caseId = String(state.detail.caseId);
  const col = state.detail.col;
  filters.innerHTML = `
    <div class="df-row">
      <input type="search" id="dfHeader" placeholder="筛选字段"
             title="支持标签语法：startswith: endswith: regex: length: >1 等，点「语法」查看" value="${escapeHtml(col.header)}">
      <input type="search" id="dfValue" placeholder="筛选值"
             title="支持标签语法：gt: empty: regex: >100 等，点「语法」查看" value="${escapeHtml(col.value)}">
      <input type="search" id="dfFormulaText" placeholder="筛选公式"
             title="支持标签语法：contains: regex: empty: 等，点「语法」查看" value="${escapeHtml(col.formulaText)}">
      <button class="df-help" id="dfHelp" title="筛选语法说明">语法</button>
      <select id="dfType" aria-label="字段类型">
        <option value="">全部类型</option>
        ${valueTypeOptions().map((option) => `<option value="${escapeHtml(option.value)}"${
  col.type === option.value ? ' selected' : ''}>${escapeHtml(option.label)}</option>`).join('')}
      </select>
      <select id="dfShape" aria-label="按值形态筛选"
              title="按值的形态筛选字段，命中后把鼠标移到值上会弹出小浮层，画出命中形态的字符">
        ${valueModeOptionsHtml(col.shape)}
      </select>
      <button class="df-toggle${col.formula ? ' on' : ''}" id="dfFormula" title="只看公式字段">ƒ 公式</button>
      <span class="df-count" id="dfCount"></span>
    </div>
    <div class="df-chips" id="dfChips"></div>`;

  const bindQuery = (id, key) => {
    filters.querySelector(id).addEventListener('input', debounce((event) => {
      state.detail.col[key] = event.target.value;
      renderFilterStatus(filters);
      renderDetailBody();
    }, 200));
  };
  bindQuery('#dfHeader', 'header');
  bindQuery('#dfValue', 'value');
  bindQuery('#dfFormulaText', 'formulaText');
  filters.querySelector('#dfType').addEventListener('change', (event) => {
    state.detail.col.type = event.target.value;
    renderFilterStatus(filters);
    renderDetailBody();
  });
  filters.querySelector('#dfShape').addEventListener('change', (event) => {
    state.detail.col.shape = event.target.value;
    renderFilterStatus(filters);
    renderDetailBody();
  });
  filters.querySelector('#dfFormula').addEventListener('click', () => {
    state.detail.col.formula = !state.detail.col.formula;
    filters.querySelector('#dfFormula').classList.toggle('on', state.detail.col.formula);
    renderFilterStatus(filters);
    renderDetailBody();
  });
  filters.querySelector('#dfHelp').addEventListener('click', showFilterHelp);
  filters.querySelector('#dfChips').addEventListener('click', (event) => {
    const chip = event.target.closest('[data-col-clear]');
    if (!chip) {
      return;
    }
    const key = chip.dataset.colClear;
    if (key === 'formula') {
      state.detail.col.formula = false;
      filters.querySelector('#dfFormula').classList.remove('on');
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
      const input = filters.querySelector({ header: '#dfHeader', value: '#dfValue', formulaText: '#dfFormulaText' }[key]);
      if (input) {
        input.value = '';
      }
    }
    renderFilterStatus(filters);
    renderDetailBody();
  });
}

/** Updates the chips and the match counter without touching the filter inputs themselves. */
function renderFilterStatus(filters) {
  const chips = filters.querySelector('#dfChips');
  const count = filters.querySelector('#dfCount');
  const items = detailFilterChips();
  if (chips) {
    // several chips at once are tedious to remove one by one, so they get a combined reset
    const clearAll = items.length > 1
      ? '<button type="button" class="filter-clear-all" id="dfClearAll">清除全部</button>' : '';
    chips.innerHTML = items.map((chip) => `
      <span class="bp-chip" data-col-clear="${chip.key}">${escapeHtml(chip.label)}<span class="bp-chip-x">✕</span></span>`).join('')
      + clearAll;
    const button = chips.querySelector('#dfClearAll');
    if (button) {
      button.addEventListener('click', () => clearDetailChips());
    }
  }
  if (count) {
    count.textContent = `${visibleRows().length} / ${fieldRows().length}`;
  }
}

function renderDetailBody() {
  const body = ui.byId('detailBody');
  if (!body) {
    return;
  }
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
              ${item.key ? '<span class="ft-badge" title="主键">主键</span>' : ''}
            </td>
            <td class="col-value">${item.value
              ? `<span class="ft-value">${escapeHtml(item.value)}</span>`
              : ''}</td>
            <td class="col-formula">${item.formula
              ? `<span class="ft-formula" title="${escapeHtml(item.formula)}">ƒ ${escapeHtml(item.formula)}</span>`
              : ''}</td>
            <td class="col-type">${escapeHtml(typeLabel(item.type))}</td>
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
  // same interaction as the vertical drawer: with a shape filter on, hovering a value marks the
  // characters the filter targets in a small popover, an empty value shows its ∅ mark instead
  const shape = state.detail.col.shape;
  if (shape) {
    bindValueShapeHover([...body.querySelectorAll('td.col-value')], shape, (cell) => {
      const row = cell.closest('tr');
      const header = row && row.querySelector('.ft-header');
      return header ? header.textContent : '';
    });
  } else {
    hideValuePopover();
  }
  const wrap = body.querySelector('.detail-table-wrap');
  if (wrap) {
    wrap.addEventListener('scroll', hideValuePopover);
  }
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
    head.dataset.headKey = '';
    head.innerHTML = '<div class="detail-placeholder">选择一条用例查看字段明细</div>';
    filters.dataset.caseId = '';
    filters.innerHTML = '';
    body.innerHTML = '';
    return;
  }
  const batch = findBatch(state.cases.batchId);
  renderDetailHead(head, row, batch, currentCaseIndex());
  renderFilterBar(filters);
  renderFilterStatus(filters);
  renderDetailBody();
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
      <div class="help-row"><kbd>batch:x</kbd><span>文件名 / Sheet / 批次描述 / 标签</span></div>
      <div class="help-row"><kbd>case:x</kbd><span>字段值 / $internal_data_id</span></div>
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
        resetDetailFilters();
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
  // the runtime context carries the base product of every product, used to group the filter
  state.ctx = await ui.initShell();
  loadPrefs();
  applySide();
  applyPanelWidth();
  await loadValueTypes();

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
  document.addEventListener('click', closeTagFilterOnOutsideClick);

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
