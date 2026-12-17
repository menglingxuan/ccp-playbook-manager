import { del, get, query } from '../api.js';
import * as ui from '../ui.js';
import * as batchCard from '../batch-card.js';
import { openExportRowCompare } from '../export-compare.js';
import { openExportCompare } from '../export-record-compare.js';
import { openValidationPanel } from '../validation-panel.js';
import { bindRemarks, remarkHtml } from '../remark.js';
import { formulaErrorsOf, openExportVerticalDrawer } from '../export-rows.js';
import { ROW_SEARCH_PLACEHOLDER, ROW_SEARCH_TITLE, openRowSearchHelp } from '../export-row-search.js';
import { fieldBadges } from '../field-badges.js';

/* Export management: exports are stored as records first, the file is downloaded on demand. */

const state = { page: 1, size: 25, q: '', product: '', from: '', to: '', sort: 'created_desc' };

const SORT_FIELDS = new Set(['created', 'rows', 'size']);

const OPTION_LABELS = {
  delimiter: (value) => (value === '\t' ? 'TAB' : `“${value}”`),
  quoteAll: (value) => (value ? '全引号' : ''),
  includeHeader: (value) => (value === false ? '无表头' : ''),
  blankHeaders: (value) => (value === false ? '空列保留列名' : ''),
  blankColumnHeaders: (value) => (Array.isArray(value) && value.length
    ? `空列还空 ${value.length} 列` : ''),
  managedColumns: (value) => ({
    ALL: '全部列',
    MANAGED: '仅管理字段',
    BUSINESS: '仅业务字段',
    CUSTOM: '自定义列',
  }[value] || '仅业务字段'),
  bom: (value) => (value ? 'BOM' : ''),
  lineEnding: (value) => value,
  forceFormulaErrors: (value) => (value ? '强制忽略公式重算错误' : ''),
};

/** Shared debounce; the page keeps its own default delay. */
const debounce = (fn, delay = 300) => ui.debounce(fn, delay);

/**
 * Compact CSV option summary.
 *
 * @param {object} options stored export options
 * @param {boolean} compact single line text for the dense list, chips otherwise
 */
function optionSummary(options, compact = false) {
  if (!options) {
    return '<span class="muted">—</span>';
  }
  const parts = [];
  Object.entries(OPTION_LABELS).forEach(([key, render]) => {
    if (options[key] === undefined || options[key] === null || options[key] === '') {
      return;
    }
    const text = render(options[key]);
    if (text) {
      parts.push(text);
    }
  });
  if (!parts.length) {
    return '<span class="muted">—</span>';
  }
  if (compact) {
    const text = parts.join(' · ');
    return `<span class="exp-opts" title="${ui.escapeHtml(text)}">${ui.escapeHtml(text)}</span>`;
  }
  return parts.map((text) => `<span class="chip muted">${ui.escapeHtml(text)}</span>`).join(' ');
}

const OVERRIDE_MODE_LABELS = { VALUE: '值', FORMULA: '公式', CLEAR: '清空' };

/** Overrides stored on the record, empty when the export used the stored data only. */
function overridesOf(item) {
  const list = item.options && item.options.overrides;
  return Array.isArray(list) ? list : [];
}

/** Marker with the overridden fields of one export; empty when there was no override. */
function overrideCell(overrides) {
  if (!overrides.length) {
    return '<span class="muted">—</span>';
  }
  const rows = overrides.map((override) => `
    <div class="exp-ov-row">
      <span class="chip info">${ui.escapeHtml(OVERRIDE_MODE_LABELS[override.mode] || override.mode)}</span>
      <span>${ui.escapeHtml(override.header || override.fieldKey)}${fieldBadges(override)}</span>
      <span class="mono" title="${ui.escapeHtml(override.display || '')}">${ui.escapeHtml(override.display || '（空）')}</span>
    </div>`).join('');
  const names = overrides.map((override) => override.header || override.fieldKey).join('、');
  return `<details class="exp-ov">
      <summary><span class="badge warn exp-ov-pill" title="临时更新 ${overrides.length} 项（未写入用例），点击展开明细：${ui.escapeHtml(names)}">${overrides.length} 项</span></summary>
      ${rows}
    </details>`;
}

/** Workbook the formula recalculation kept for one export, null when it kept none. */
function recalcWorkbookOf(item) {
  const kept = item && item.recalcWorkbook;
  return kept && kept.exists ? kept : null;
}

/**
 * Download link of the recalculated workbook: it holds the case values written back onto the batch
 * baseline plus the restored formulas, which is the file to open when a formula has to be traced.
 */
function recalcWorkbookLink(item, extraClass = 'sm') {
  const kept = recalcWorkbookOf(item);
  if (!kept) {
    return '';
  }
  const title = `下载重算工作簿 ${kept.fileName}（${ui.bytes(kept.size)}）：含写回后的取值与原始公式，可用来排查公式错误`;
  return ui.iconLink('download-sheet', kept.downloadUrl, title, extraClass);
}

/** Marker with the formula error cells of one export; empty when every cell computed. */
function formulaErrorCell(item) {
  const errors = formulaErrorsOf(item);
  if (!errors.length) {
    return '<span class="muted">—</span>';
  }
  const total = Number((item.options && item.options.formulaErrorCount) || errors.length);
  const rows = errors.map((error) => `
    <div class="exp-ov-row">
      <span class="chip warn mono">行 ${error.row}</span>
      <span>${ui.escapeHtml(error.header || error.fieldKey || '—')}</span>
      <span class="mono" title="${ui.escapeHtml(error.error || '')}">${ui.escapeHtml(error.error || '')}</span>
      ${error.formula ? `<span class="mono exp-ov-formula" title="${ui.escapeHtml(error.formula)}">${
    ui.escapeHtml(error.formula)}</span>` : ''}
    </div>`).join('');
  return `<details class="exp-ov">
      <summary><span class="badge warn exp-ov-pill" title="公式重算失败 ${total} 个单元格，已按错误文本导出，点击展开明细">${total} 个</span></summary>
      ${rows}
    </details>`;
}

function rowHtml(item) {
  const overrides = overridesOf(item);
  const batchId = item.batchId || '';
  const batchExport = item.scopeType === 'BATCH';
  const scopeLabel = batchExport ? '整批' : '非整批';
  const scopeTitle = batchId
    ? `${batchExport ? '整批' : '非整批（按所选用例）'}导出：所属批次 ${batchId}，点击打开`
    : '非整批导出（按所选记录导出；历史记录或跨多个批次，未关联批次）';
  const scope = batchId
    ? `<a class="exp-scope" href="/batches/${encodeURIComponent(batchId)}" title="${ui.escapeHtml(scopeTitle)}">${scopeLabel}</a>`
    : `<span class="muted exp-scope" title="${ui.escapeHtml(scopeTitle)}">${scopeLabel}</span>`;
  const confirmAttrs = overrides.length
    ? ` data-ov-confirm="${ui.escapeHtml(overrides.map((o) => o.header || o.fieldKey).join('、'))}"`
    : '';
  const download = item.fileExists
    ? ui.iconLink('download', item.downloadUrl, '下载 CSV 文件', `sm${overrides.length ? ' warn' : ''}`, confirmAttrs)
    : `<span class="icon-btn sm" aria-disabled="true" title="文件已不在磁盘上">${ui.icon('download', 13)}</span>`;
  return `
    <tr data-export="${ui.escapeHtml(item.id)}">
      <td class="mono exp-time" title="${ui.escapeHtml(item.createdAt)}">${ui.escapeHtml(item.createdAt)}</td>
      <td class="mono" title="${ui.escapeHtml(item.fileName)}">
        <button class="link-btn mono exp-file" data-detail="${ui.escapeHtml(item.id)}" title="查看数据详情：${ui.escapeHtml(item.fileName)}">${ui.escapeHtml(item.fileName)}</button>
      </td>
      <td>${batchId
    ? `<button class="link-btn exp-product" data-batch-card="${ui.escapeHtml(batchId)}"
          title="查看所属批次详情：${ui.escapeHtml(item.productName || '')}">${ui.escapeHtml(item.productName || '—')}</button>`
    : `${ui.escapeHtml(item.productName || '')}`}</td>
      <td class="exp-scope-cell">${scope}</td>
      <td class="num">${item.rowCount}</td>
      <td class="num">${ui.bytes(item.fileSize)}</td>
      <td class="exp-opts-cell">${optionSummary(item.options, true)}</td>
      <td class="exp-ov-cell">${overrideCell(overrides)}</td>
      <td class="exp-ov-cell">${formulaErrorCell(item)}</td>
      <td class="remark-col">${remarkHtml('export', item.id, item.note)}</td>
      <td>
        <div class="row-actions">
          ${ui.iconButton('eye', '查看数据详情', 'sm', `data-detail="${ui.escapeHtml(item.id)}"`)}
          ${ui.iconButton('table', '在导出浏览控制台里查看：dock + 记录面板 + 数据行侧栏 + 字段明细', 'sm',
    `data-open-page="${ui.escapeHtml(item.id)}"`)}
          ${ui.iconButton('diff', '与其它导出记录对比', 'sm', `data-compare-export="${ui.escapeHtml(item.id)}"`)}
          ${ui.iconButton('shield-check', '批量校验：按产品字段的校验规则检查这份导出的全部行', 'sm', `data-validate-export="${ui.escapeHtml(item.id)}"`)}
          ${download}
          ${recalcWorkbookLink(item)}
          ${ui.iconButton('trash', '删除导出记录', 'sm danger', `data-delete="${ui.escapeHtml(item.id)}"`)}
        </div>
      </td>
    </tr>`;
}

/** Opens the floating detail card of a batch; the product cell of a row is the entry point. */
async function showBatchCard(anchor, batchId) {
  try {
    anchor.disabled = true;
    const batch = await get(`/api/batches/${encodeURIComponent(batchId)}`);
    batchCard.show(anchor, batch, { hint: '单击查看批次详情 · 点击别处关闭' });
  } catch (error) {
    ui.showError(error);
  } finally {
    anchor.disabled = false;
  }
}

/** Drawer with the metadata and the stored CSV rows of one export record. */
function openExportDrawer(item) {  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  const overrides = overridesOf(item);
  const formulaErrors = formulaErrorsOf(item);
  const workbook = recalcWorkbookOf(item);
  const workbookBlock = workbook
    ? `<div class="exp-meta-item"><div class="k">重算工作簿</div><div class="v">${
      ui.iconLink('download-sheet', workbook.downloadUrl, `下载 ${workbook.fileName}`, 'sm')}
      <span class="mono-sm">${ui.escapeHtml(workbook.fileName)} · ${ui.bytes(workbook.size)}</span></div></div>`
    : '';
  const formulaErrorBlock = formulaErrors.length
    ? `<div class="exp-meta-item exp-meta-wide"><div class="k">公式重算错误</div>
      <table class="exp-err-table"><thead><tr><th>行</th><th>字段</th><th>错误</th><th>公式</th></tr></thead>
      <tbody>${formulaErrors.map((error) => `<tr>
        <td class="mono">行 ${error.row}</td>
        <td>${ui.escapeHtml(error.header || error.fieldKey || '—')}</td>
        <td class="mono exp-err-code">${ui.escapeHtml(error.error || '')}</td>
        <td class="mono exp-ov-formula" title="${ui.escapeHtml(error.formula || '')}">${
        error.formula ? ui.escapeHtml(error.formula) : '<span class="muted">—</span>'}</td>
      </tr>`).join('')}</tbody></table>
      ${workbook ? '<div class="hint">下载重算工作簿后，失败的单元格带有批注（错误码 + 原因），可据此定位公式问题。</div>' : ''}
      </div>`
    : '';
  const overrideBlock = overrides.length
    ? `<div class="exp-meta-item"><div class="k">临时更新</div><div class="v">${overrides.map((override) =>
      `<div class="exp-ov-row"><span class="chip info">${ui.escapeHtml(OVERRIDE_MODE_LABELS[override.mode] || override.mode)}</span>`
      + `<span>${ui.escapeHtml(override.header || override.fieldKey)}${fieldBadges(override)}</span>`
      + `<span class="mono">${ui.escapeHtml(override.display || '（空）')}</span></div>`).join('')}</div></div>`
    : '';
  backdrop.innerHTML = `
    <div class="drawer wide" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div>
          <h3>导出详情</h3>
          <div class="mono-sm">${ui.escapeHtml(item.fileName)} · ${item.rowCount} 行 · ${ui.bytes(item.fileSize)}</div>
        </div>
        <div class="row-actions">
          ${item.fileExists
    ? ui.iconLink('download', item.downloadUrl, '下载 CSV 文件', `sm${overrides.length ? ' warn' : ''}`,
      overrides.length ? `data-ov-confirm="${ui.escapeHtml(overrides.map((o) => o.header || o.fieldKey).join('、'))}"` : '')
    : `<span class="icon-btn sm" aria-disabled="true" title="文件已不在磁盘上">${ui.icon('download', 13)}</span>`}
          ${recalcWorkbookLink(item)}
          <a class="tool-btn small" href="/exports/browse?record=${encodeURIComponent(item.id)}"
             title="在导出浏览控制台里查看：dock + 记录面板 + 数据行侧栏 + 字段明细">导出浏览</a>
          <button class="modal-close" id="expDrawerClose" aria-label="关闭">×</button>
        </div>
      </div>
      <div class="drawer-body" id="expDrawerBody"></div>
    </div>`;
  host.appendChild(backdrop);
  const root = backdrop.querySelector('#expDrawerBody');
  const onKey = (event) => {
    if (event.key === 'Escape') {
      close();
    }
  };
  const close = () => {
    backdrop.remove();
    document.removeEventListener('keydown', onKey);
  };
  document.addEventListener('keydown', onKey);
  backdrop.querySelector('#expDrawerClose').addEventListener('click', close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
    }
  });

  // the table reads the stored rows through the endpoint of the browser console, so the search box
  // here answers the same expression language instead of a substring test over the loaded rows
  const WINDOW = 200;
  let rows = [];
  let headers = [];
  let total = 0;
  let matched = 0;
  let rowQuery = '';
  /** Bumped per request, so a slow answer of a replaced search cannot overwrite the newer one. */
  let loadToken = 0;
  /** Key mark and blank column mark by lower case header, from the product of the record. */
  let marks = new Map();

  const metaHtml = `
    <div class="exp-meta">
      <div class="exp-meta-item"><div class="k">导出时间</div><div class="v mono">${ui.escapeHtml(item.createdAt)}</div></div>
      <div class="exp-meta-item"><div class="k">导出 ID</div><div class="v mono">${ui.escapeHtml(item.id)}</div></div>
      <div class="exp-meta-item"><div class="k">产品</div><div class="v">${ui.escapeHtml(item.productName || '—')}</div></div>
      <div class="exp-meta-item"><div class="k">范围</div><div class="v">${item.scopeType === 'BATCH' && item.batchId
    ? `<a class="mono" href="/batches/${encodeURIComponent(item.batchId)}">批次 ${ui.escapeHtml(ui.shortId(item.batchId, 8))}</a>`
    : '非整批'}</div></div>
      <div class="exp-meta-item"><div class="k">行数 / 大小</div><div class="v">${item.rowCount} 行 · ${ui.bytes(item.fileSize)}</div></div>
      <div class="exp-meta-item"><div class="k">状态</div><div class="v">${ui.statusBadge(item.status)}</div></div>
      <div class="exp-meta-item"><div class="k">CSV 选项</div><div class="v">${optionSummary(item.options)}</div></div>
      ${workbookBlock}
      ${overrideBlock}
      ${formulaErrorBlock}
    </div>
    <div class="drawer-tools" style="border-radius:8px;border:1px solid var(--border);margin:0 0 10px">
      <input type="search" id="expPreviewSearch" placeholder="${ui.escapeHtml(ROW_SEARCH_PLACEHOLDER)}"
             title="${ui.escapeHtml(ROW_SEARCH_TITLE)}" style="flex:1 1 200px">
      <button class="df-help" id="expPreviewHelp" type="button" title="搜索语法说明">语法</button>
      <span class="muted" id="expPreviewInfo"></span>
      <div class="spacer"></div>
      <button class="tool-btn small" id="expPreviewMore" hidden>显示更多行</button>
    </div>
    <div id="expPreviewTable"></div>`;

  const renderTable = () => {
    const table = root.querySelector('#expPreviewTable');
    if (!table) {
      return;
    }
    const info = root.querySelector('#expPreviewInfo');
    const more = root.querySelector('#expPreviewMore');
    const header = `<tr><th class="num">#</th><th class="icon-cell" data-no-resize="true">操作</th>${headers
      .map((value) => `<th>${ui.escapeHtml(value)}${fieldBadges(
        marks.get(String(value || '').trim().toLowerCase()))}</th>`).join('')}</tr>`;
    const body = rows.map((row) => `
      <tr><td class="num rowno">${row.rowNo}</td>
        <td class="icon-cell">
          <button class="icon-btn sm" data-vertical-row="${row.rowNo - 1}"
            title="纵向查看该行（字段一行一条）" aria-label="纵向查看">
            <svg class="ico" width="13" height="13" viewBox="0 0 16 16" fill="none" stroke="currentColor"
                 stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M1.5 8s2.4-4.2 6.5-4.2S14.5 8 14.5 8s-2.4 4.2-6.5 4.2S1.5 8 1.5 8Z"></path>
              <circle cx="8" cy="8" r="1.9"></circle>
            </svg>
          </button>
          ${ui.iconButton('diff', '与其它导出记录或已导入用例对比该行', 'sm', `data-compare-row="${row.rowNo - 1}"`)}
          ${ui.iconButton('shield-check', '校验该行的字段值', 'sm', `data-validate-row="${row.rowNo}"`)}
        </td>
        ${row.cells
    .map((cell) => `<td class="mono" title="${ui.escapeHtml(cell || '')}">${cell === '' ? '—' : ui.escapeHtml(cell)}</td>`)
    .join('')}</tr>`).join('');
    table.innerHTML = `<div class="table-wrap" style="max-height:calc(100vh - 360px)">
        <table class="exp-preview-table"><thead>${header}</thead><tbody>${body
    || `<tr><td colspan="${headers.length + 2}" class="empty">${emptyText()}</td></tr>`}</tbody></table>
      </div>`;
    table.querySelectorAll('button[data-vertical-row]').forEach((button) => {
      button.addEventListener('click', () => {
        // the vertical view replaces the table view so only one drawer is on screen
        openExportVerticalDrawer(item, Number(button.dataset.verticalRow),
          { onDetail: () => openExportDrawer(item) });
        close();
      });
    });
    table.querySelectorAll('button[data-compare-row]').forEach((button) => {
      button.addEventListener('click', () => {
        openExportRowCompare(item, Number(button.dataset.compareRow));
        close();
      });
    });
    table.querySelectorAll('button[data-validate-row]').forEach((button) => {
      button.addEventListener('click', () => {
        openExportValidation(item, Number(button.dataset.validateRow));
        close();
      });
    });
    info.textContent = rowQuery
      ? `匹配 ${matched} 行（已载入 ${rows.length} / ${matched}）`
      : `已载入 ${rows.length} / ${total} 行`;
    more.hidden = rows.length >= matched;
  };

  /** Set when the last request was rejected, so the empty table explains the expression, not the file. */
  let loadError = false;

  const emptyText = () => {
    if (loadError) {
      return '搜索表达式无效：见提示，改正后立即重新搜索';
    }
    return rowQuery ? '没有匹配的行' : '该记录没有数据行';
  };

  /** Reads the marks of the columns from the product definition; the table redraws when they arrive. */
  const loadMarks = async () => {
    if (!item.productId) {
      return;
    }
    try {
      const schema = await get(`/api/products/${encodeURIComponent(item.productId)}`);
      const map = new Map();
      (schema.fields || []).forEach((field) => {
        map.set(String(field.header || '').trim().toLowerCase(), {
          keyField: field.keyField, blankColumn: field.blankColumn,
        });
      });
      marks = map;
      renderTable();
    } catch (error) {
      // a record whose product is gone still browses: the columns simply carry no badge
    }
  };

  const loadRows = async (reset) => {
    const token = ++loadToken;
    try {
      const from = reset ? 0 : rows.length;
      const page = await get(`/api/exports/${encodeURIComponent(item.id)}/rows`
        + query({ q: rowQuery, from, size: WINDOW }));
      if (token !== loadToken) {
        return;
      }
      headers = page.headers;
      rows = reset ? page.rows : rows.concat(page.rows);
      total = page.total;
      matched = page.matched;
      loadError = false;
      renderTable();
    } catch (error) {
      if (token !== loadToken) {
        return;
      }
      ui.showError(error);
      // a rejected expression keeps the columns on screen and empties the window, like the console
      loadError = true;
      rows = [];
      matched = 0;
      renderTable();
    }
  };

  root.innerHTML = metaHtml;
  root.querySelector('#expPreviewSearch').addEventListener('input', debounce((event) => {
    rowQuery = (event.target.value || '').trim();
    loadRows(true);
  }));
  root.querySelector('#expPreviewHelp').addEventListener('click', openRowSearchHelp);
  root.querySelector('#expPreviewMore').addEventListener('click', () => loadRows(false));
  const downloadLink = backdrop.querySelector('a[data-ov-confirm]');
  if (downloadLink) {
    downloadLink.addEventListener('click', (event) => {
      const fields = downloadLink.dataset.ovConfirm || '';
      if (!window.confirm(`该导出包含临时更新（${fields}）：这些字段的值只写进了 CSV，没有写入用例。仍要下载吗？`)) {
        event.preventDefault();
      }
    });
  }
  loadMarks();
  loadRows(true);
}

/**
 * Runs the field rule validation of one export record, or of one of its rows, in the shared panel.
 *
 * <p>The rows come from the stored CSV, so a formula column is checked on the value the file carries.
 *
 * @param {object} item export record of the list
 * @param {number|null} rowNo 1-based data row, {@code null} validates the whole record
 */
function openExportValidation(item, rowNo) {
  const base = `/api/exports/${encodeURIComponent(item.id)}/validation`;
  openValidationPanel(rowNo ? `${base}?row=${rowNo}` : base, {
    title: rowNo ? '导出行字段值校验' : '导出记录字段值校验',
    subtitle: rowNo
      ? `导出 ${item.fileName} · 第 ${rowNo} 行`
      : `导出 ${item.fileName} · ${item.rowCount} 行`,
  });
}

function renderSortHeaders() {
  document.querySelectorAll('#exportTable thead th[data-sort]').forEach((th) => {
    const field = th.dataset.sort;
    const active = state.sort.startsWith(`${field}_`);
    th.classList.toggle('sorted', active);
    const arrow = th.querySelector('.sort-arrow');
    if (arrow) {
      arrow.textContent = !active ? '⇅' : state.sort.endsWith('_asc') ? '↑' : '↓';
    }
  });
}

function cycleSort(field) {
  if (!SORT_FIELDS.has(field)) {
    return;
  }
  if (state.sort === `${field}_asc`) {
    state.sort = `${field}_desc`;
  } else if (state.sort === `${field}_desc`) {
    state.sort = '';
  } else {
    state.sort = `${field}_asc`;
  }
  state.page = 1;
  renderSortHeaders();
  load();
}

async function load() {
  const order = ui.sequence();
  const token = order.next();
  ui.markLoading('exportRows', 10);
  try {
    const result = await get('/api/exports' + query({
      q: state.q, product: state.product, from: state.from, to: state.to, sort: state.sort,
      page: state.page, size: state.size,
    }));
    if (!token()) {
      return;
    }
    state.page = result.page;
    const rows = result.items.map(rowHtml);
    ui.setHtml('exportRows', rows.length ? rows.join('')
      : '<tr><td colspan="11" class="empty">还没有导出记录：在批次详情页导出后会出现在这里</td></tr>');
    bindRemarks(ui.byId('exportRows'));
    ui.setHtml('exportTotal', `共 ${result.total} 条`);
    ui.byId('exportRows').querySelectorAll('button[data-delete]').forEach((button) => {
      button.addEventListener('click', () => remove(button.dataset.delete));
    });
    ui.byId('exportRows').querySelectorAll('[data-detail]').forEach((button) => {
      button.addEventListener('click', () => {
        const item = result.items.find((entry) => entry.id === button.dataset.detail);
        if (item) {
          openExportDrawer(item);
        }
      });
    });
    ui.byId('exportRows').querySelectorAll('[data-batch-card]').forEach((button) => {
      button.addEventListener('click', () => showBatchCard(button, button.dataset.batchCard));
    });
    ui.byId('exportRows').querySelectorAll('[data-open-page]').forEach((button) => {
      button.addEventListener('click', () => {
        // the browser page is the deep link of one record, so it opens in the same tab
        // the browser console keeps the record on its dock, so the deep link selects it there
        window.location.href = `/exports/browse?record=${encodeURIComponent(button.dataset.openPage)}`;
      });
    });
    ui.byId('exportRows').querySelectorAll('[data-compare-export]').forEach((button) => {
      button.addEventListener('click', () => {
        const item = result.items.find((entry) => entry.id === button.dataset.compareExport);
        if (item) {
          openExportCompare(item);
        }
      });
    });
    ui.byId('exportRows').querySelectorAll('[data-validate-export]').forEach((button) => {
      button.addEventListener('click', () => {
        const item = result.items.find((entry) => entry.id === button.dataset.validateExport);
        if (item) {
          openExportValidation(item, null);
        }
      });
    });
    ui.byId('exportRows').querySelectorAll('a[data-ov-confirm]').forEach((link) => {
      link.addEventListener('click', (event) => {
        const fields = link.dataset.ovConfirm || '';
        const ok = window.confirm(`该导出包含临时更新（${fields}）：这些字段的值只写进了 CSV，没有写入用例。仍要下载吗？`);
        if (!ok) {
          event.preventDefault();
        }
      });
    });
    ui.renderPager('exportPager', result.page, result.totalPages, result.total, (page) => {
      state.page = page;
      load();
    });
  } catch (error) {
    ui.showError(error);
  }
}

async function remove(id) {
  if (!window.confirm('删除该导出记录？同时删除已存档的 CSV 文件，无法恢复。')) {
    return;
  }
  try {
    await del(`/api/exports/${encodeURIComponent(id)}`);
    ui.toast('导出记录已删除', 'ok');
    load();
  } catch (error) {
    ui.showError(error);
  }
}

async function loadProductOptions() {
  const select = ui.byId('exportProduct');
  try {
    const ctx = await get('/api/context');
    select.innerHTML = '<option value="">全部产品</option>' + ctx.products
      .map((product) => `<option value="${ui.escapeHtml(product.id)}">${ui.escapeHtml(product.name)}</option>`)
      .join('');
  } catch (error) {
    ui.showError(error);
  }
}

/** Flashes the record that the batch page just created ({@code ?focus=<id>}). */
function highlightFocused() {
  const focus = new URLSearchParams(window.location.search).get('focus');
  if (!focus) {
    return;
  }
  const row = Array.from(ui.byId('exportRows').querySelectorAll('tr[data-export]'))
    .find((item) => item.dataset.export === focus);
  if (!row) {
    return;
  }
  row.scrollIntoView({ block: 'center' });
  ui.flashElement(row);
}

async function init() {
  await ui.initShell();
  batchCard.bindDismiss();
  await loadProductOptions();
  await load();
  renderSortHeaders();
  ui.enableColumnResize(ui.byId('exportTable'), 'exports');
  highlightFocused();

  ui.on('exportSearch', 'input', debounce((event) => {
    state.q = event.target.value;
    state.page = 1;
    load();
  }, 350));
  ui.on('exportProduct', 'change', (event) => {
    state.product = event.target.value;
    state.page = 1;
    load();
  });
  ['exportFrom', 'exportTo'].forEach((id) => ui.on(id, 'change', () => {
    state.from = ui.byId('exportFrom').value;
    state.to = ui.byId('exportTo').value;
    state.page = 1;
    load();
  }));
  const head = ui.byId('exportTable').querySelector('thead');
  head.addEventListener('click', (event) => {
    const th = event.target.closest('th[data-sort]');
    if (th) {
      cycleSort(th.dataset.sort);
    }
  });
  head.addEventListener('keydown', (event) => {
    const th = event.target.closest('th[data-sort]');
    if (th && (event.key === 'Enter' || event.key === ' ')) {
      event.preventDefault();
      cycleSort(th.dataset.sort);
    }
  });
  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && batchCard.isOpen()) {
      batchCard.hide();
    }
  });
}

init();
