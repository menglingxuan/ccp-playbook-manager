import { get, query } from './api.js';
import * as ui from './ui.js';
import { parseScopedQuery, QUERY_HELP } from './query.js';
import {
  bindValueShapeHover, hideValuePopover, matchesValueFilter, valueModeOptionsHtml,
} from './value-shape.js';
import { fieldBadges } from './field-badges.js';

/*
 * Vertical view of the stored rows of one export record, shared by the export list and the export
 * browser page.
 *
 * A record is a CSV file on disk, so the rows are read through the row browser endpoint in windows:
 * the drawer opens on the row picked in the page behind it, and the arrows walk the file one row at a
 * time. The field list itself is filtered the way the batch console filters its own vertical view:
 * text expression, value shape and declared type.
 */

/** Rows per window; the row endpoint caps a window at this size. */
const WINDOW = 200;

/** Formula cells that were exported with their error text, empty when the export had none. */
export function formulaErrorsOf(item) {
  const list = item && item.options && item.options.formulaErrors;
  return Array.isArray(list) ? list : [];
}

/**
 * Opens the vertical view of the stored rows of one export record: every column of the row on its own
 * line.
 *
 * <p>The drawer always opens on the row the caller points at (the active row of the console sidebar or
 * the row of the list), because the row is picked in the page behind it; the arrows walk the rows of
 * the file one by one and the field filter narrows the columns on screen.
 *
 * @param {object}   item     export record, as the list and the record endpoint return it
 * @param {number}   startRow zero based position of the row to show, counted in the whole file
 * @param {object}   options  {@code onDetail} opens the detail view of the record; the button is
 *                            hidden when the caller cannot offer one
 */
export function openExportVerticalDrawer(item, startRow = 0, options = {}) {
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
          ${options.onDetail ? '<button class="tool-btn small" id="vertDetail">数据详情</button>' : ''}
          <button class="modal-close" id="vertClose" aria-label="关闭">×</button>
        </div>
      </div>
      <div class="drawer-tools">
        <input type="search" id="vertFieldSearch" placeholder="搜索字段名 / 值…（支持标签语法）"
               title="支持 field:/value: 两级标签语法，点右侧「语法」查看" style="flex:1 1 180px">
        <button class="tool-btn small" id="vertFieldSearchHelp" title="筛选语法">语法</button>
        <select id="vertValueFilter" aria-label="按值形态筛选"
                title="按值的形态筛选字段，命中后把鼠标移到值上会弹出小浮层，画出命中形态的字符">
          ${valueModeOptionsHtml()}
        </select>
        <select id="vertTypeFilter" aria-label="按值类型筛选" title="按产品定义里该列的值类型筛选">
          <option value="">全部类型</option>
        </select>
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
    hideValuePopover();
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

  const state = {
    from: 0,
    headers: [],
    rows: [],
    total: 0,
    index: Math.max(0, startRow),
    /** Value type by lower case column header, filled from the product definition. */
    types: new Map(),
    /** Key mark and blank column mark by lower case column header, from the same definition. */
    marks: new Map(),
    /** Value type label to display name, the options of the type filter. */
    typeOptions: new Map(),
  };

  /**
   * Reads the declared type of every column from the product behind the record, and fills the type
   * filter with every value type of the tenant so a type outside this record can still be picked.
   *
   * <p>An exported column is matched to the product field by its header, the same rule the console
   * uses; a column the product does not declare (a managed column without a field, an unmapped column)
   * simply has no type, so choosing a type hides it.
   */
  const loadTypes = async () => {
    const fillOptions = () => {
      const select = $('#vertTypeFilter');
      if (!select) {
        return;
      }
      const options = [...state.typeOptions.entries()]
        .map(([value, label]) => `<option value="${ui.escapeHtml(value)}">${ui.escapeHtml(label)}</option>`)
        .join('');
      select.innerHTML = `<option value="">全部类型</option>${options}`;
    };
    if (item.productId) {
      try {
        const schema = await get(`/api/products/${encodeURIComponent(item.productId)}`);
        (schema.fields || []).forEach((field) => {
          const valueType = field.valueTypeLabel && field.valueTypeLabel.trim()
            ? field.valueTypeLabel.trim() : (field.type || '');
          const name = String(field.header || '').trim().toLowerCase();
          state.types.set(name, valueType);
          state.marks.set(name, { keyField: field.keyField, blankColumn: field.blankColumn });
          if (valueType) {
            state.typeOptions.set(valueType, ui.typeLabel(valueType));
          }
        });
      } catch (error) {
        // a record whose product is gone still browses: only the type filter has nothing to offer
      }
    }
    try {
      const options = await get('/api/meta/options');
      ((options && options.valueTypes && options.valueTypes.items) || [])
        .filter((entry) => entry && entry.label && entry.enabled !== false)
        .forEach((entry) => state.typeOptions.set(entry.label, ui.typeLabel(entry.label)));
    } catch (error) {
      // the value types of the product are enough to filter this record
    }
    fillOptions();
  };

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

  /** Cells of one absolute row, {@code null} while that row is outside the loaded window. */
  const rowAt = (absolute) => {
    const offset = absolute - state.from;
    return offset >= 0 && offset < state.rows.length ? state.rows[offset].cells : null;
  };

  /** Loads the window that holds the given absolute row. */
  const loadWindow = async (absolute) => {
    const from = Math.max(0, Math.floor(absolute / WINDOW) * WINDOW);
    const page = await get(`/api/exports/${encodeURIComponent(item.id)}/rows`
      + query({ from, size: WINDOW }));
    state.from = page.from;
    state.headers = page.headers;
    state.rows = page.rows;
    state.total = page.total;
  };

  /** Enables the arrows of the row on screen; the row itself is picked in the page behind the drawer. */
  const renderNav = () => {
    $('#vertPrev').disabled = state.index <= 0;
    $('#vertNext').disabled = state.index >= state.total - 1;
  };

  /** First level of the search syntax: the two things an exported cell row carries. */
  const searchScopes = {
    field: (entry) => [entry.header],
    value: (entry) => [entry.value],
  };
  const searchAll = (entry) => [...searchScopes.field(entry), ...searchScopes.value(entry)];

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
    const cells = rowAt(state.index);
    if (!cells) {
      hideValuePopover();
      body.innerHTML = `<div class="muted">${state.total
        ? '正在读取该行…'
        : '该导出没有数据行。'}</div>`;
      return;
    }
    const onlyEmpty = $('#vertOnlyEmpty').checked;
    const shape = $('#vertValueFilter').value;
    const type = $('#vertTypeFilter').value;
    // the formula errors of the row on screen, so a field exported with "#N/A" is badged
    const rowErrors = formulaErrorsByRow.get(state.index + 1) || new Map();
    const matchesQuery = parseScopedQuery(($('#vertFieldSearch').value || '').trim(),
      searchScopes, searchAll);
    const items = state.headers
      .map((header, column) => ({
        header,
        column,
        type: state.types.get(String(header || '').trim().toLowerCase()) || '',
        marks: state.marks.get(String(header || '').trim().toLowerCase()) || null,
        value: cells[column] === undefined || cells[column] === null ? '' : String(cells[column]),
      }))
      .filter((entry) => {
        if (onlyEmpty && entry.value !== '') {
          return false;
        }
        if (type && entry.type !== type) {
          return false;
        }
        if (!matchesValueFilter(entry.value, shape)) {
          return false;
        }
        return matchesQuery(entry);
      });
    const rows = items.map((entry) => {
      const failure = rowErrors.get(entry.header.trim().toLowerCase());
      return `
        <div class="vrow exp-vrow">
          <div class="vcol-no" title="第 ${entry.column + 1} 列">${entry.column + 1}</div>
          <div class="vkey">${ui.escapeHtml(entry.header)}${fieldBadges(entry.marks)}${failure
    ? `<span class="exp-err-badge" title="${ui.escapeHtml(
      `公式重算错误：${failure.error || '无法计算'}${failure.formula ? `\n公式：${failure.formula}` : ''}`)}">${
      ui.icon('alert', 11)}</span>` : ''}</div>
          <div class="vval ${entry.value === '' ? 'blank' : ''}">${ui.escapeHtml(entry.value ?? '')}</div>
        </div>`;
    });
    body.innerHTML = rows.length
      ? `<div class="vrow exp-vrow exp-vrow-head">
          <div class="vcol-no">#</div>
          <div class="vkey">列名</div>
          <div class="vval">值</div>
        </div>` + rows.join('')
      : '<div class="muted">没有匹配的字段。</div>';
    // a shape filter makes every value cell open the popover that marks the target characters
    bindValueShapeHover([...body.querySelectorAll('.vrow .vval')], shape, (cell) => {
      const row = cell.closest('.vrow');
      const key = row && row.querySelector('.vkey');
      return key ? key.textContent : '';
    });
    $('#vertFieldCount').textContent = `显示 ${items.length} / ${state.headers.length} 个字段${
      rowErrors.size ? ` · 本行 ${rowErrors.size} 个公式重算错误` : ''}`;
  };

  const renderAll = () => {
    $('#vertSub').textContent = `${item.fileName} · 第 ${state.total ? state.index + 1 : 0} / ${state.total} 行`;
    renderNav();
    renderFields();
  };

  /** Moves to an absolute row, loading the window that holds it when needed. */
  const goTo = async (target) => {
    if (target < 0 || state.total === 0) {
      return;
    }
    const absolute = Math.min(target, state.total - 1);
    try {
      if (!rowAt(absolute)) {
        await loadWindow(absolute);
      }
    } catch (error) {
      ui.showError(error);
      return;
    }
    state.index = absolute;
    renderAll();
  };

  $('#vertPrev').addEventListener('click', () => {
    goTo(state.index - 1);
  });
  $('#vertNext').addEventListener('click', () => {
    goTo(state.index + 1);
  });
  if (options.onDetail) {
    $('#vertDetail').addEventListener('click', () => {
      close();
      options.onDetail();
    });
  }

  ['vertFieldSearch', 'vertOnlyEmpty', 'vertValueFilter', 'vertTypeFilter'].forEach((id) => {
    const event = id === 'vertFieldSearch' ? 'input' : 'change';
    backdrop.querySelector(`#${id}`).addEventListener(event, renderFields);
  });

  (async () => {
    try {
      await Promise.all([loadWindow(state.index), loadTypes()]);
      if (state.index >= state.total) {
        state.index = Math.max(0, state.total - 1);
      }
      renderAll();
    } catch (error) {
      ui.showError(error);
      $('#vertBody').innerHTML = '<div class="muted">无法读取导出文件。</div>';
    }
  })();
}
