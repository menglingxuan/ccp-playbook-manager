import { del, get, query } from '../api.js';
import * as ui from '../ui.js';
import * as batchCard from '../batch-card.js';
import { openExportRowCompare } from '../export-compare.js';
import { openExportCompare } from '../export-record-compare.js';
import { openValidationPanel } from '../validation-panel.js';
import { bindRemarks, remarkHtml } from '../remark.js';
import { parseScopedQuery, QUERY_HELP } from '../query.js';

/* Export management: exports are stored as records first, the file is downloaded on demand. */

const state = { page: 1, size: 25, q: '', product: '', from: '', to: '', sort: 'created_desc' };

const SORT_FIELDS = new Set(['created', 'rows', 'size']);

const OPTION_LABELS = {
  delimiter: (value) => (value === '\t' ? 'TAB' : `“${value}”`),
  quoteAll: (value) => (value ? '全引号' : ''),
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
      <span>${ui.escapeHtml(override.header || override.fieldKey)}</span>
      <span class="mono" title="${ui.escapeHtml(override.display || '')}">${ui.escapeHtml(override.display || '（空）')}</span>
    </div>`).join('');
  const names = overrides.map((override) => override.header || override.fieldKey).join('、');
  return `<details class="exp-ov">
      <summary><span class="badge warn exp-ov-pill" title="临时更新 ${overrides.length} 项（未写入用例），点击展开明细：${ui.escapeHtml(names)}">${overrides.length} 项</span></summary>
      ${rows}
    </details>`;
}

/** Formula cells that were exported with their error text, empty when the export had none. */
function formulaErrorsOf(item) {
  const list = item.options && item.options.formulaErrors;
  return Array.isArray(list) ? list : [];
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
    : '非整批导出：按所选用例导出（历史记录或跨多个批次，未关联批次）';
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
          ${ui.iconButton('diff', '与其它导出记录对比', 'sm', `data-compare-export="${ui.escapeHtml(item.id)}"`)}
          ${ui.iconButton('shield-check', '批量校验：按产品字段的校验规则检查这份导出的全部行', 'sm', `data-validate-export="${ui.escapeHtml(item.id)}"`)}
          ${download}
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

/**
 * Vertical view of one stored export row: every column on its own line.
 *
 * <p>Rows can be searched and switched without leaving the drawer, and the fields can be filtered
 * with the tagged search syntax (column name / value) or by emptiness.
 */
function openExportVerticalDrawer(item, startRow = 0) {
  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  backdrop.innerHTML = `
    <div class="drawer" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div>
          <h3>纵向查看</h3>
          <div class="mono-sm" id="vertSub">${ui.escapeHtml(item.fileName)}</div>
        </div>
        <div class="row-actions">
          <button class="tool-btn small" id="vertPrev">‹ 上一条</button>
          <button class="tool-btn small" id="vertNext">下一条 ›</button>
          <button class="tool-btn small" id="vertDetail">数据详情</button>
          <button class="modal-close" id="vertClose" aria-label="关闭">×</button>
        </div>
      </div>
      <div class="drawer-tools">
        <input type="search" id="vertRowSearch" placeholder="搜索行内容（跳转匹配行）…" style="flex:1 1 200px">
        <select id="vertRowSelect"></select>
        <span class="muted" id="vertRowCount"></span>
      </div>
      <div class="drawer-tools">
        <input type="search" id="vertFieldSearch" placeholder="搜索字段名 / 值…（支持标签语法）"
               title="支持 field:/value: 两级标签语法，点右侧「语法」查看" style="flex:1 1 180px">
        <button class="tool-btn small" id="vertFieldSearchHelp" title="筛选语法">语法</button>
        <label class="muted" style="display:flex;gap:6px;align-items:center;font-size:12px">
          <input type="checkbox" id="vertOnlyEmpty"> 仅空值
        </label>
        <span class="muted" id="vertFieldCount"></span>
      </div>
      <div class="drawer-body" id="vertBody"></div>
    </div>`;
  host.appendChild(backdrop);

  const $ = (selector) => backdrop.querySelector(selector);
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
  $('#vertClose').addEventListener('click', close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
    }
  });

  let preview = null;
  let limit = 200;
  let index = Math.max(0, startRow);
  let rowNeedle = '';

  /**
   * Formula errors of this export, keyed by data row and column header.
   *
   * <p>The stored error carries the coordinate inside the source workbook, which says nothing about
   * the written CSV; {@code exportRow} is the row this record was written to, so the vertical view
   * can badge the field that was exported with its error text.
   */
  const formulaErrorsByRow = new Map();
  for (const error of formulaErrorsOf(item)) {
    const row = Number(error.exportRow);
    const header = String(error.header || error.fieldKey || '').trim().toLowerCase();
    if (!Number.isFinite(row) || row <= 0 || !header) {
      continue;
    }
    if (!formulaErrorsByRow.has(row)) {
      formulaErrorsByRow.set(row, new Map());
    }
    formulaErrorsByRow.get(row).set(header, error);
  }

  /** Short preview of a row, used as the label of the row selector. */
  const rowLabel = (row, position) => {
    const firstValue = row.find((cell) => cell && cell.trim() !== '') || '';
    const text = firstValue.length > 28 ? `${firstValue.slice(0, 28)}…` : firstValue;
    return `#${position + 1}${text ? ` · ${text}` : ''}`;
  };

  const renderRowSelect = () => {
    const select = $('#vertRowSelect');
    const matches = preview.rows
      .map((row, position) => ({ row, position }))
      .filter((entry) => !rowNeedle
        || entry.row.some((cell) => (cell || '').toLowerCase().includes(rowNeedle)));
    select.innerHTML = matches.length
      ? matches.map((entry) => `<option value="${entry.position}">${ui.escapeHtml(rowLabel(entry.row, entry.position))}</option>`).join('')
      : '<option value="">没有匹配的行</option>';
    select.value = matches.some((entry) => entry.position === index)
      ? String(index)
      : (matches.length ? String(matches[0].position) : '');
    $('#vertRowCount').textContent = rowNeedle
      ? `匹配 ${matches.length} 行（已载入 ${preview.shownRows} / ${preview.rowCount} 行）`
      : `第 ${preview.rows.length ? index + 1 : 0} / ${preview.rowCount} 行`;
    $('#vertPrev').disabled = index <= 0;
    $('#vertNext').disabled = index >= preview.rowCount - 1;
  };

  /** First level of the search syntax: the two things an exported cell row carries. */
  const searchScopes = {
    field: (item) => [item.header],
    value: (item) => [item.value],
  };
  const searchAll = (item) => [...searchScopes.field(item), ...searchScopes.value(item)];

  /** Shows the syntax of the search box; an export has no formulas, so only two scopes exist. */
  const showFieldSyntaxHelp = () => {
    ui.openModal('字段筛选语法', `
      <p class="muted">空格分隔多个条件即「同时满足」，条件前加 <code>!</code> 或
        <code>not:</code> 表示取反，含空格的值用双引号。一级标签限定范围，二 / 三级是运算符与取值；
        导出记录只有列名与取值、没有公式，所以一级标签只有两个。</p>
      <table class="help-table"><tbody>
        <tr><td colspan="2" class="help-group">一级标签：限定搜索范围</td></tr>
        <tr><td><code>—</code></td><td>列名 / 值</td></tr>
        <tr><td><code>field:</code></td><td>列名</td></tr>
        <tr><td><code>value:</code></td><td>单元格值</td></tr>
        <tr><td colspan="2" class="help-group">二 / 三级标签：运算符与取值</td></tr>
        ${QUERY_HELP.map(([syntax, description]) => `<tr><td><code>${ui.escapeHtml(syntax)}</code></td>
          <td>${ui.escapeHtml(description)}</td></tr>`).join('')}
        <tr><td colspan="2" class="help-group">示例</td></tr>
        <tr><td><code>field:startswith:Trade</code></td><td>列名以 Trade 开头</td></tr>
        <tr><td><code>value:&gt;1000</code></td><td>值大于 1000</td></tr>
        <tr><td><code>value:empty:</code></td><td>该列为空</td></tr>
        <tr><td><code>!value:blank:</code></td><td>值不为空</td></tr>
      </tbody></table>`);
  };
  $('#vertFieldSearchHelp').addEventListener('click', showFieldSyntaxHelp);

  const renderFields = () => {
    const body = $('#vertBody');
    if (!preview || !preview.rows.length) {
      body.innerHTML = '<div class="muted">该导出没有数据行。</div>';
      return;
    }
    const row = preview.rows[Math.min(index, preview.rows.length - 1)] || [];
    const onlyEmpty = $('#vertOnlyEmpty').checked;
    // the formula errors of the row on screen, so a field exported with "#N/A" is badged
    const rowErrors = formulaErrorsByRow.get(index + 1) || new Map();
    const matchesQuery = parseScopedQuery(($('#vertFieldSearch').value || '').trim(),
      searchScopes, searchAll);
    const items = preview.headers
      .map((header, column) => ({
        header,
        column,
        value: row[column] === undefined || row[column] === null ? '' : String(row[column]),
      }))
      .filter((item) => (!onlyEmpty || item.value === '') && matchesQuery(item));
    const rows = items.map((item) => {
      const failure = rowErrors.get(item.header.trim().toLowerCase());
      return `<div class="vrow exp-vrow${failure ? ' exp-vrow-error' : ''}">
          <div class="vcol-no" title="第 ${item.column + 1} 列">${item.column + 1}</div>
          <div class="vkey">${ui.escapeHtml(item.header)}${failure
    ? `<span class="exp-err-badge" title="${ui.escapeHtml(
      `公式重算错误：${failure.error || '无法计算'}${failure.formula ? `\n公式：${failure.formula}` : ''}`)}">${
      ui.icon('alert', 11)}</span>` : ''}</div>
          <div class="vval ${item.value === '' ? 'blank' : ''}">${item.value === '' ? '—' : ui.escapeHtml(item.value)}</div>
        </div>`;
    });
    body.innerHTML = rows.length
      ? `<div class="vrow exp-vrow exp-vrow-head">
          <div class="vcol-no">#</div>
          <div class="vkey">列名</div>
          <div class="vval">值</div>
        </div>` + rows.join('')
      : '<div class="muted">没有匹配的字段。</div>';
    $('#vertFieldCount').textContent = `显示 ${items.length} / ${preview.headers.length} 个字段${
      rowErrors.size ? ` · 本行 ${rowErrors.size} 个公式重算错误` : ''}`;
  };

  const renderAll = () => {
    $('#vertSub').textContent = `${item.fileName} · 第 ${preview.rows.length ? index + 1 : 0} / ${preview.rowCount} 行`;
    renderRowSelect();
    renderFields();
  };

  const loadPreview = async (nextLimit) => {
    limit = nextLimit;
    try {
      preview = await get(`/api/exports/${encodeURIComponent(item.id)}/preview?limit=${limit}`);
      // the requested row may sit beyond the first page: widen once before clamping
      if (index >= preview.rows.length && preview.truncated && limit < 500) {
        await loadPreview(500);
        return;
      }
      if (index >= preview.rows.length) {
        index = Math.max(0, preview.rows.length - 1);
      }
      renderAll();
    } catch (error) {
      ui.showError(error);
      $('#vertBody').innerHTML = '<div class="muted">无法读取导出文件。</div>';
    }
  };

  /** Moves to another row, loading more rows when the target is beyond the loaded window. */
  const goTo = async (target) => {
    if (target < 0) {
      return;
    }
    if (target >= preview.rows.length && preview.truncated && limit < 500) {
      await loadPreview(500);
    }
    index = Math.min(target, Math.max(0, preview.rows.length - 1));
    renderAll();
  };

  $('#vertPrev').addEventListener('click', () => goTo(index - 1));
  $('#vertNext').addEventListener('click', () => goTo(index + 1));
  $('#vertDetail').addEventListener('click', () => {
    close();
    openExportDrawer(item);
  });
  $('#vertRowSelect').addEventListener('change', (event) => {
    const target = Number(event.target.value);
    if (!Number.isNaN(target) && event.target.value !== '') {
      goTo(target);
    }
  });
  $('#vertRowSearch').addEventListener('input', (event) => {
    rowNeedle = (event.target.value || '').trim().toLowerCase();
    renderRowSelect();
    // jump to the first matching row so the vertical body follows the search
    const select = $('#vertRowSelect');
    if (rowNeedle && select.value !== '') {
      goTo(Number(select.value));
    }
  });
  ['vertFieldSearch', 'vertOnlyEmpty'].forEach((id) => {
    backdrop.querySelector(`#${id}`)
      .addEventListener(id === 'vertOnlyEmpty' ? 'change' : 'input', renderFields);
  });
  loadPreview(limit);
}

/** Drawer with the metadata and the stored CSV rows of one export record. */
function openExportDrawer(item) {  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  const overrides = overridesOf(item);
  const formulaErrors = formulaErrorsOf(item);
  const formulaErrorBlock = formulaErrors.length
    ? `<div class="exp-meta-item exp-meta-wide"><div class="k">公式重算错误</div>
      <table class="exp-err-table"><thead><tr><th>行</th><th>字段</th><th>错误</th><th>公式</th></tr></thead>
      <tbody>${formulaErrors.map((error) => `<tr>
        <td class="mono">行 ${error.row}</td>
        <td>${ui.escapeHtml(error.header || error.fieldKey || '—')}</td>
        <td class="mono exp-err-code">${ui.escapeHtml(error.error || '')}</td>
        <td class="mono exp-ov-formula" title="${ui.escapeHtml(error.formula || '')}">${
        error.formula ? ui.escapeHtml(error.formula) : '<span class="muted">—</span>'}</td>
      </tr>`).join('')}</tbody></table></div>`
    : '';
  const overrideBlock = overrides.length
    ? `<div class="exp-meta-item"><div class="k">临时更新</div><div class="v">${overrides.map((override) =>
      `<div class="exp-ov-row"><span class="chip info">${ui.escapeHtml(OVERRIDE_MODE_LABELS[override.mode] || override.mode)}</span>`
      + `<span>${ui.escapeHtml(override.header || override.fieldKey)}</span>`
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

  let preview = null;
  let limit = 100;
  let needle = '';

  const metaHtml = `
    <div class="exp-meta">
      <div class="exp-meta-item"><div class="k">导出时间</div><div class="v mono">${ui.escapeHtml(item.createdAt)}</div></div>
      <div class="exp-meta-item"><div class="k">导出 ID</div><div class="v mono">${ui.escapeHtml(item.id)}</div></div>
      <div class="exp-meta-item"><div class="k">产品</div><div class="v">${ui.escapeHtml(item.productName || '—')}</div></div>
      <div class="exp-meta-item"><div class="k">范围</div><div class="v">${item.scopeType === 'BATCH' && item.batchId
    ? `<a class="mono" href="/batches/${encodeURIComponent(item.batchId)}">批次 ${ui.escapeHtml(ui.shortId(item.batchId, 8))}</a>`
    : '按用例选择'}</div></div>
      <div class="exp-meta-item"><div class="k">行数 / 大小</div><div class="v">${item.rowCount} 行 · ${ui.bytes(item.fileSize)}</div></div>
      <div class="exp-meta-item"><div class="k">状态</div><div class="v">${ui.statusBadge(item.status)}</div></div>
      <div class="exp-meta-item"><div class="k">CSV 选项</div><div class="v">${optionSummary(item.options)}</div></div>
      ${overrideBlock}
      ${formulaErrorBlock}
    </div>
    <div class="drawer-tools" style="border-radius:8px;border:1px solid var(--border);margin:0 0 10px">
      <input type="search" id="expPreviewSearch" placeholder="搜索单元格内容…" style="flex:1 1 200px">
      <span class="muted" id="expPreviewInfo"></span>
      <div class="spacer"></div>
      <button class="tool-btn small" id="expPreviewMore" hidden>显示更多行</button>
    </div>
    <div id="expPreviewTable"></div>`;

  const renderTable = () => {
    if (!preview) {
      return;
    }
    const table = root.querySelector('#expPreviewTable');
    const info = root.querySelector('#expPreviewInfo');
    const more = root.querySelector('#expPreviewMore');
    const matches = (row) => !needle
      || row.some((cell) => (cell || '').toLowerCase().includes(needle));
    const visible = preview.rows
      .map((row, position) => ({ row, position }))
      .filter((entry) => matches(entry.row));
    const header = `<tr><th class="num">#</th><th class="icon-cell" data-no-resize="true">操作</th>${preview.headers
      .map((value) => `<th>${ui.escapeHtml(value)}</th>`).join('')}</tr>`;
    const body = visible.map((entry) => `
      <tr><td class="num rowno">${entry.position + 1}</td>
        <td class="icon-cell">
          <button class="icon-btn sm" data-vertical-row="${entry.position}"
            title="纵向查看该行（字段一行一条）" aria-label="纵向查看">
            <svg class="ico" width="13" height="13" viewBox="0 0 16 16" fill="none" stroke="currentColor"
                 stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M1.5 8s2.4-4.2 6.5-4.2S14.5 8 14.5 8s-2.4 4.2-6.5 4.2S1.5 8 1.5 8Z"></path>
              <circle cx="8" cy="8" r="1.9"></circle>
            </svg>
          </button>
          ${ui.iconButton('diff', '与其它导出记录或已导入用例对比该行', 'sm', `data-compare-row="${entry.position}"`)}
          ${ui.iconButton('shield-check', '校验该行的字段值', 'sm', `data-validate-row="${entry.position}"`)}
        </td>
        ${entry.row
    .map((cell) => `<td class="mono" title="${ui.escapeHtml(cell || '')}">${cell === '' ? '—' : ui.escapeHtml(cell)}</td>`)
    .join('')}</tr>`).join('');
    table.innerHTML = `<div class="table-wrap" style="max-height:calc(100vh - 360px)">
        <table class="exp-preview-table"><thead>${header}</thead><tbody>${body
    || `<tr><td colspan="${preview.headers.length + 2}" class="empty">没有匹配的行</td></tr>`}</tbody></table>
      </div>`;
    table.querySelectorAll('button[data-vertical-row]').forEach((button) => {
      button.addEventListener('click', () => {
        // the vertical view replaces the table view so only one drawer is on screen
        openExportVerticalDrawer(item, Number(button.dataset.verticalRow));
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
        openExportValidation(item, Number(button.dataset.validateRow) + 1);
        close();
      });
    });
    const shown = visible.length;
    info.textContent = needle
      ? `匹配 ${shown} 行（已载入 ${preview.shownRows} / ${preview.rowCount} 行）`
      : `已载入 ${preview.shownRows} / ${preview.rowCount} 行`;
    more.hidden = preview.shownRows >= preview.rowCount;
  };

  const loadPreview = async (nextLimit) => {
    limit = nextLimit;
    try {
      preview = await get(`/api/exports/${encodeURIComponent(item.id)}/preview?limit=${limit}`);
      renderTable();
    } catch (error) {
      ui.showError(error);
      root.querySelector('#expPreviewTable').innerHTML = '<div class="muted">无法读取导出文件。</div>';
    }
  };

  root.innerHTML = metaHtml;
  root.querySelector('#expPreviewSearch').addEventListener('input', (event) => {
    needle = (event.target.value || '').trim().toLowerCase();
    renderTable();
  });
  root.querySelector('#expPreviewMore').addEventListener('click', () => loadPreview(Math.min(limit + 200, 500)));
  const downloadLink = backdrop.querySelector('a[data-ov-confirm]');
  if (downloadLink) {
    downloadLink.addEventListener('click', (event) => {
      const fields = downloadLink.dataset.ovConfirm || '';
      if (!window.confirm(`该导出包含临时更新（${fields}）：这些字段的值只写进了 CSV，没有写入用例。仍要下载吗？`)) {
        event.preventDefault();
      }
    });
  }
  loadPreview(limit);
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
