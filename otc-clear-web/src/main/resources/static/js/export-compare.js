import { get, query } from './api.js';
import * as ui from './ui.js';
import { fieldBadges } from './field-badges.js';

/**
 * Comparison of one row of a stored export record with another export row or with an imported case.
 *
 * <p>An export record is a CSV file on disk and its rows carry no case identity, so a row of it is read
 * back through the preview endpoint and both sides are turned into a "column name to value" list; the
 * two sides are then paired by column name, the same way the case comparison pairs fields. Only the
 * values are compared here: a CSV keeps no formula, and the point of the screen is to check what was
 * written against what the database now holds.
 */

const PREVIEW_LIMIT = 500;
const PICKER_LIMIT = 50;
const CASE_LIMIT = 20;

const STATUS_LABEL = {
  SAME: '一致',
  DIFFERENT: '不同',
  LEFT_ONLY: '仅左',
  RIGHT_ONLY: '仅右',
};

const MATCH_HINT = {
  CASE: '已按用例 ID 定位到该用例',
  BATCH: '已按批次 ID 定位，以下为该批次的用例',
  TASK: '已按任务 ID 定位，以下为该任务下各批次的用例',
  NONE: '没有找到匹配的用例、批次或任务 ID',
};

/** Marks of the columns of one product, by lower case column header; the two sides read it once. */
const marksCache = new Map();
async function marksOfExport(exportId) {
  try {
    const record = await get(`/api/exports/${encodeURIComponent(exportId)}`);
    if (!record.productId) {
      return new Map();
    }
    if (!marksCache.has(record.productId)) {
      marksCache.set(record.productId, (async () => {
        const schema = await get(`/api/products/${encodeURIComponent(record.productId)}`);
        return new Map((schema.fields || []).map((field) => [
          String(field.header || '').trim().toLowerCase(),
          { keyField: field.keyField, blankColumn: field.blankColumn },
        ]));
      })());
    }
    return marksCache.get(record.productId);
  } catch (error) {
    // a record whose product is gone still compares: its columns simply carry no badge
    return new Map();
  }
}

/** Label of one export row: its position plus a hint taken from its first non-empty cell. */
function rowLabel(row, position) {
  const first = row.find((cell) => cell && String(cell).trim() !== '');
  const text = first ? String(first).trim() : '';
  return `#${position + 1}${text ? ` · ${text.length > 26 ? `${text.slice(0, 26)}…` : text}` : ''}`;
}

/** One comparable side: a title, a subtitle and one entry per column. */
async function loadExportSide(exportId, rowIndex) {
  const page = await get(`/api/exports/${encodeURIComponent(exportId)}/rows`
    + query({ from: rowIndex, size: 1 }));
  const entry = page.rows[0];
  if (!entry) {
    throw new Error(`该导出记录只有 ${page.total} 行，第 ${rowIndex + 1} 行无法比较`);
  }
  const marks = await marksOfExport(exportId);
  return {
    kind: 'EXPORT',
    title: page.fileName,
    subtitle: `导出行 #${entry.rowNo} / 共 ${page.total} 行`,
    fields: page.headers.map((header, column) => ({
      header: header || `列 ${column + 1}`,
      value: entry.cells[column] === undefined || entry.cells[column] === null
        ? '' : String(entry.cells[column]),
      scope: 'TRADE',
      ...(marks.get(String(header || '').trim().toLowerCase()) || {}),
    })),
  };
}

/** One imported case, read through the vertical view so managed columns come along as well. */
async function loadCaseSide(entry) {
  const view = await get(`/api/cases/${encodeURIComponent(entry.id)}/vertical`);
  const fields = [];
  (view.sections || []).forEach((section) => {
    (section.rows || []).forEach((row) => {
      fields.push({
        header: row.header || row.fieldKey || '',
        value: row.value === undefined || row.value === null ? '' : String(row.value),
        scope: section.code || 'TRADE',
        keyField: row.key,
        blankColumn: row.blankColumn,
      });
    });
  });
  const batch = entry.batchName || (view.batchId ? ui.shortId(view.batchId, 8) : '');
  return {
    kind: 'CASE',
    title: view.testCaseId || entry.testCaseId || entry.id,
    subtitle: [view.productName || entry.productName || '—',
      batch ? `批次 ${batch}` : '', `第 ${view.rowNo} 行`].filter(Boolean).join(' · '),
    fields,
  };
}

/**
 * Pairs the two sides by column name and compares the stored text of each pair.
 *
 * <p>A repeated column header is paired by occurrence, so the second {@code Rate} of one side meets
 * the second {@code Rate} of the other and the leftovers stay as left only / right only.
 */
function compareSides(left, right) {
  const leftGroups = new Map();
  const rightGroups = new Map();
  const order = [];
  const orderedKeys = new Set();
  const group = (groups, field) => {
    const key = String(field.header || '').trim().toLowerCase();
    if (!groups.has(key)) {
      groups.set(key, []);
    }
    groups.get(key).push(field);
    // the column order of the left side leads, the columns only the right side has follow at the end
    if (!orderedKeys.has(key)) {
      orderedKeys.add(key);
      order.push({ key, header: field.header });
    }
  };
  left.fields.forEach((field) => group(leftGroups, field));
  right.fields.forEach((field) => group(rightGroups, field));

  const fields = [];
  let same = 0;
  let different = 0;
  let leftOnly = 0;
  let rightOnly = 0;
  order.forEach((entry) => {
    const leftFields = leftGroups.get(entry.key) || [];
    const rightFields = rightGroups.get(entry.key) || [];
    const occurrences = Math.max(leftFields.length, rightFields.length);
    for (let position = 0; position < occurrences; position++) {
      const leftField = leftFields[position] || null;
      const rightField = rightFields[position] || null;
      const leftValue = leftField ? leftField.value : null;
      const rightValue = rightField ? rightField.value : null;
      let status;
      if (!leftField) {
        status = 'RIGHT_ONLY';
        rightOnly += 1;
      } else if (!rightField) {
        status = 'LEFT_ONLY';
        leftOnly += 1;
      } else if (leftValue === rightValue) {
        status = 'SAME';
        same += 1;
      } else {
        status = 'DIFFERENT';
        different += 1;
      }
      const source = leftField || rightField;
      fields.push({
        header: occurrences > 1 ? `${entry.header} #${position + 1}` : entry.header,
        scope: source.scope,
        keyField: source.keyField,
        blankColumn: source.blankColumn,
        leftValue,
        rightValue,
        status,
      });
    }
  });
  return {
    left,
    right,
    fields,
    summary: {
      fieldsCompared: same + different,
      fieldsSame: same,
      fieldsDifferent: different,
      fieldsLeftOnly: leftOnly,
      fieldsRightOnly: rightOnly,
    },
  };
}

/** Field by field panel of one comparison, laid out like the case comparison screen. */
function renderCompare(result, reopen) {
  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  const rows = result.fields.map((field) => `
    <tr class="cmp-${field.status.toLowerCase()}" data-status="${ui.escapeHtml(field.status)}">
      <td>${ui.escapeHtml(field.header)}${fieldBadges(field)}${
        field.scope === 'MANAGED' ? ' <span class="chip muted">管理列</span>' : ''}</td>
      <td class="mono val">${field.leftValue === null
    ? '<span class="muted">（无）</span>' : ui.escapeHtml(field.leftValue)}</td>
      <td class="mono val">${field.rightValue === null
    ? '<span class="muted">（无）</span>' : ui.escapeHtml(field.rightValue)}</td>
      <td>${ui.escapeHtml(STATUS_LABEL[field.status] || field.status)}</td>
    </tr>`).join('');
  const summary = result.summary;
  const sideText = (side) => `${side.title} · ${side.subtitle}`;
  const kindLabel = (side) => (side.kind === 'CASE' ? '已导入' : 'CSV 导出');
  backdrop.innerHTML = `
    <div class="drawer wide cmp" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div>
          <h3>导出行对比</h3>
          <div class="mono-sm">${ui.escapeHtml(sideText(result.left))} ↔ ${
    ui.escapeHtml(sideText(result.right))}</div>
        </div>
        <div class="row-actions">
          <button class="modal-close" id="vcClose" aria-label="关闭">×</button>
        </div>
      </div>
      <div class="drawer-body">
        <div class="cmp-summary">
          ${ui.compareChip('DIFFERENT', summary.fieldsDifferent ? 'fail' : 'muted',
    `取值差异 ${summary.fieldsDifferent}`, summary.fieldsDifferent)}
          ${ui.compareChip('SAME', 'muted', `一致 ${summary.fieldsSame}`, summary.fieldsSame)}
          ${ui.compareChip('MATCHED', 'muted', `共同字段 ${summary.fieldsCompared}`,
    summary.fieldsCompared)}
          ${ui.compareChip('LEFT_ONLY', 'muted', `仅左 ${summary.fieldsLeftOnly}`,
    summary.fieldsLeftOnly)}
          ${ui.compareChip('RIGHT_ONLY', 'muted', `仅右 ${summary.fieldsRightOnly}`,
    summary.fieldsRightOnly)}
          <span class="chip muted">${ui.escapeHtml(kindLabel(result.left))} ↔ ${
    ui.escapeHtml(kindLabel(result.right))}</span>
        </div>
        <h4 class="cmp-section">字段对比<span class="cmp-count" id="vcCount"></span></h4>
        <div class="table-wrap"><table class="cmp-table" id="vcFields"><thead><tr>
          <th>列名</th>
          <th>${ui.escapeHtml(result.left.title)}</th>
          <th>${ui.escapeHtml(result.right.title)}</th>
          <th>状态</th>
        </tr></thead><tbody>${rows
    || '<tr><td colspan="4" class="empty">没有可比较的字段</td></tr>'}</tbody></table></div>
        <div class="hint">这里只比较取值，不比较公式：按存储文本逐字符比较（1000 与 1,000.00 视为不同），
          「仅左」「仅右」表示该列只出现在一侧。</div>
      </div>
      <div class="drawer-foot row-actions">
        <button class="tool-btn" id="vcAgain">再对比一次</button>
      </div>
    </div>`;
  host.appendChild(backdrop);

  const close = () => {
    backdrop.remove();
    document.removeEventListener('keydown', onKey);
  };
  const onKey = (event) => {
    if (event.key === 'Escape') {
      close();
    }
  };
  document.addEventListener('keydown', onKey);
  backdrop.querySelector('#vcClose').addEventListener('click', close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
    }
  });
  backdrop.querySelector('#vcAgain').addEventListener('click', () => {
    close();
    reopen();
  });

  const countLabel = backdrop.querySelector('#vcCount');
  const tableRows = [...backdrop.querySelectorAll('#vcFields tbody tr')];
  // one chip covers one status and MATCHED the two states of a paired column, so several chips
  // combine into a union instead of a filter chain
  const filters = new Set();
  const matchesFilter = (status) => {
    if (!filters.size) {
      return true;
    }
    for (const name of filters) {
      if (name === status) {
        return true;
      }
      if (name === 'MATCHED' && (status === 'SAME' || status === 'DIFFERENT')) {
        return true;
      }
    }
    return false;
  };
  const applyFilter = () => {
    let shown = 0;
    tableRows.forEach((row) => {
      const visible = matchesFilter(row.dataset.status || '');
      row.hidden = !visible;
      if (visible) {
        shown += 1;
      }
    });
    countLabel.textContent = tableRows.length ? `（显示 ${shown} / ${tableRows.length}）` : '';
  };
  backdrop.querySelectorAll('.cmp-filter').forEach((chip) => {
    chip.addEventListener('click', () => {
      const name = chip.dataset.filter;
      if (filters.has(name)) {
        filters.delete(name);
      } else {
        filters.add(name);
      }
      chip.setAttribute('aria-pressed', String(filters.has(name)));
      applyFilter();
    });
  });
  applyFilter();
}

/**
 * Opens the comparison of one export row.
 *
 * <p>The other side is either another row of any export record (including another row of the same
 * file) or an imported case found through the global case search, so a stored CSV can be checked
 * against what the database holds now.
 *
 * @param {object} item     export record the row belongs to
 * @param {number} rowIndex zero based data row inside that export
 */
export function openExportRowCompare(item, rowIndex) {
  const modal = ui.openModal('导出行对比', `
    <div class="be-field">
      <label class="be-label">当前导出行</label>
      <div class="cmp-side">
        <strong class="mono">${ui.escapeHtml(item.fileName)}</strong>
        <span class="mono muted">#${rowIndex + 1}</span>
        <span class="muted">${ui.escapeHtml(item.productName || '—')}</span>
      </div>
    </div>
    <div class="be-field">
      <label class="be-label">对比对象</label>
      <div class="qf-modes" role="radiogroup">
        <label class="qf-mode"><input type="radio" name="vcKind" value="EXPORT" checked>
          <span>另一个导出记录</span></label>
        <label class="qf-mode"><input type="radio" name="vcKind" value="CASE">
          <span>已导入用例</span></label>
      </div>
    </div>
    <div class="be-field" id="vcExportPane">
      <input id="vcExportSearch" class="picker-input" autocomplete="off" spellcheck="false"
             placeholder="搜索文件名 / 产品 / 批次，或直接选择下面的记录">
      <div class="picker-list" id="vcExportList" role="listbox"></div>
      <div class="field" id="vcRowPane" hidden>
        <label>对比的导出行</label>
        <select id="vcRowSelect"></select>
        <div class="picker-hint" id="vcRowHint"></div>
      </div>
    </div>
    <div class="be-field" id="vcCasePane" hidden>
      <input id="vcCaseSearch" class="picker-input" autocomplete="off" spellcheck="false"
             placeholder="搜索 $internal_data_id / 字段值，或粘贴用例 / 批次 / 任务 ID">
      <div class="picker-selected" id="vcCasePicked" hidden></div>
      <div class="picker-list" id="vcCaseList" role="listbox"></div>
      <div class="picker-hint" id="vcCaseHint"></div>
    </div>`, `
    <button class="tool-btn" id="vcCancel">取消</button>
    <button class="tool-btn primary" id="vcStart" disabled>开始对比</button>`);

  const root = modal.root;
  const kindRadios = [...root.querySelectorAll('input[name="vcKind"]')];
  const exportPane = root.querySelector('#vcExportPane');
  const casePane = root.querySelector('#vcCasePane');
  const exportSearch = root.querySelector('#vcExportSearch');
  const exportList = root.querySelector('#vcExportList');
  const rowPane = root.querySelector('#vcRowPane');
  const rowSelect = root.querySelector('#vcRowSelect');
  const rowHint = root.querySelector('#vcRowHint');
  const caseSearch = root.querySelector('#vcCaseSearch');
  const caseList = root.querySelector('#vcCaseList');
  const caseHint = root.querySelector('#vcCaseHint');
  const casePicked = root.querySelector('#vcCasePicked');
  const startButton = root.querySelector('#vcStart');

  const exportSide = { items: [], active: -1, picked: null, total: 0 };
  const caseSide = { items: [], active: -1, picked: null, total: 0 };
  let rowIndexPicked = 0;
  let exportToken = 0;
  let caseToken = 0;

  const kind = () => (kindRadios.find((radio) => radio.checked) || kindRadios[0]).value;
  /** The other side of the comparison, {@code null} until it is fully chosen. */
  const rightSide = () => (kind() === 'EXPORT'
    ? (exportSide.picked
      ? { kind: 'EXPORT', exportId: exportSide.picked.id, rowIndex: rowIndexPicked } : null)
    : (caseSide.picked ? { kind: 'CASE', entry: caseSide.picked } : null));
  const refreshStart = () => {
    const chosen = rightSide();
    const sameRow = Boolean(chosen && chosen.kind === 'EXPORT'
      && chosen.exportId === item.id && chosen.rowIndex === rowIndex);
    startButton.disabled = !chosen || sameRow;
    startButton.title = sameRow ? '请选择另一个导出记录或同一记录的另一行' : '';
  };

  const optionHtml = (label, sub, picked, index, active) => `
    <div class="picker-option${picked ? ' picked' : ''}${index === active ? ' active' : ''}"
         role="option" data-index="${index}">
      <span class="picker-option-label">${ui.escapeHtml(label)}</span>
      <span class="picker-option-sub">${ui.escapeHtml(sub)}</span>
    </div>`;

  // ------------------------------------------------------------- export side

  const renderExportList = () => {
    const { items, total, picked, active } = exportSide;
    if (!items.length) {
      exportList.innerHTML = '<div class="picker-empty">没有匹配的导出记录</div>';
      return;
    }
    exportList.innerHTML = `<div class="picker-group">共 ${total} 条记录${
      total > items.length ? `（列出前 ${items.length} 条，输入关键字可缩小范围）` : ''}</div>`
      + items.map((entry, index) => optionHtml(
        entry.fileName,
        `${entry.createdAt || ''} · ${entry.rowCount} 行 · ${entry.productName || '—'}`,
        Boolean(picked && picked.id === entry.id),
        index,
        active,
      )).join('');
  };

  /** Loads the rows of one export record so the other side can be a specific row of it. */
  const pickExport = async (entry) => {
    exportSide.picked = entry;
    rowPane.hidden = false;
    rowSelect.innerHTML = '<option>正在读取导出文件…</option>';
    rowHint.textContent = '';
    renderExportList();
    refreshStart();
    try {
      const preview = await get(
        `/api/exports/${encodeURIComponent(entry.id)}/preview?limit=${PREVIEW_LIMIT}`);
      if (!preview.rows.length) {
        rowSelect.innerHTML = '<option value="">该导出没有数据行</option>';
        exportSide.picked = null;
        refreshStart();
        return;
      }
      // the current row is skipped when the same file is on the other side: comparing a row with
      // itself says nothing
      const skipped = entry.id === item.id ? rowIndex : -1;
      const candidates = preview.rows.map((row, position) => position)
        .filter((position) => position !== skipped);
      rowIndexPicked = candidates.length ? candidates[0] : -1;
      rowSelect.innerHTML = preview.rows.map((row, position) => `<option value="${position}"${
        position === skipped ? ' disabled' : ''}>${ui.escapeHtml(rowLabel(row, position))}${
        position === skipped ? '（当前导出行）' : ''}</option>`).join('');
      if (rowIndexPicked >= 0) {
        rowSelect.value = String(rowIndexPicked);
      } else {
        exportSide.picked = null;
      }
      rowHint.textContent = preview.truncated
        ? `该记录共 ${preview.rowCount} 行，仅前 ${preview.shownRows} 行可比较。` : '';
      refreshStart();
    } catch (error) {
      rowSelect.innerHTML = '<option value="">无法读取导出文件</option>';
      exportSide.picked = null;
      refreshStart();
      ui.showError(error);
    }
  };

  const loadExports = async (text) => {
    const token = ++exportToken;
    exportList.innerHTML = '<div class="picker-empty">正在读取导出记录…</div>';
    try {
      const page = await get(`/api/exports${query({ q: text, page: 1, size: PICKER_LIMIT })}`);
      if (token !== exportToken) {
        return;
      }
      exportSide.items = page.items || [];
      exportSide.total = page.total || exportSide.items.length;
      exportSide.active = -1;
      renderExportList();
    } catch (error) {
      if (token !== exportToken) {
        return;
      }
      exportSide.items = [];
      exportSide.total = 0;
      exportList.innerHTML = `<div class="picker-empty">${ui.escapeHtml(error.message)}</div>`;
    }
  };

  // --------------------------------------------------------------- case side

  const caseLabel = (entry) => `${entry.testCaseId || entry.id}${
    entry.keyValue ? ` · ${entry.keyValue}` : ''}`;
  const caseOrigin = (entry) => [entry.taskName ? `任务 ${entry.taskName}` : '',
    entry.batchName ? `批次 ${entry.batchName}` : ''].filter(Boolean).join(' · ');

  const renderCaseList = () => {
    const { items, total, picked, active } = caseSide;
    if (!items.length) {
      caseList.innerHTML = `<div class="picker-empty">${total ? '没有其他匹配的用例' : '没有匹配的用例'}</div>`;
      return;
    }
    caseList.innerHTML = `<div class="picker-group">匹配 ${total} 条${
      total > items.length ? `（列出前 ${items.length} 条，输入关键字可缩小范围）` : ''}</div>`
      + items.map((entry, index) => optionHtml(caseLabel(entry), caseOrigin(entry),
        Boolean(picked && picked.id === entry.id), index, active)).join('');
  };

  const pickCase = (entry) => {
    caseSide.picked = entry;
    casePicked.innerHTML = entry
      ? `<span class="picker-chip"><span class="picker-chip-label">${
        ui.escapeHtml(caseLabel(entry))}</span>
          <span class="picker-chip-origin">${ui.escapeHtml(caseOrigin(entry))}</span>
          <button type="button" class="picker-chip-clear" title="清除">✕</button></span>`
      : '';
    casePicked.hidden = !entry;
    renderCaseList();
    refreshStart();
  };

  const loadCases = async (text) => {
    const token = ++caseToken;
    caseList.innerHTML = '<div class="picker-empty">正在搜索…</div>';
    try {
      const page = await get(`/api/cases/search${query({ q: text, size: CASE_LIMIT, page: 1 })}`);
      if (token !== caseToken) {
        return;
      }
      caseSide.items = page.items || [];
      caseSide.total = page.total || caseSide.items.length;
      caseSide.active = -1;
      caseHint.textContent = MATCH_HINT[page.match] || '';
      renderCaseList();
    } catch (error) {
      if (token !== caseToken) {
        return;
      }
      caseSide.items = [];
      caseSide.total = 0;
      caseList.innerHTML = `<div class="picker-empty">${ui.escapeHtml(error.message)}</div>`;
    }
  };

  // ------------------------------------------------------------- interaction

  const switchKind = () => {
    const exportMode = kind() === 'EXPORT';
    exportPane.hidden = !exportMode;
    casePane.hidden = exportMode;
    refreshStart();
    if (exportMode) {
      if (!exportSide.items.length) {
        loadExports('');
      }
      exportSearch.focus();
    } else {
      if (!caseSide.items.length) {
        caseList.innerHTML = '<div class="picker-empty">输入关键字开始搜索</div>';
      }
      caseSearch.focus();
    }
  };

  /** Arrow keys and Enter work on both pickers, the way the case comparison picker behaves. */
  const bindKeys = (input, side, list, onPick) => {
    input.addEventListener('keydown', (event) => {
      if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        if (!side.items.length) {
          return;
        }
        event.preventDefault();
        const step = event.key === 'ArrowDown' ? 1 : -1;
        side.active = (side.active + step + side.items.length) % side.items.length;
        const node = list.querySelector(`[data-index="${side.active}"]`);
        if (node) {
          node.scrollIntoView({ block: 'nearest' });
        }
        list.querySelectorAll('.picker-option').forEach((option, index) => {
          option.classList.toggle('active', index === side.active);
        });
      } else if (event.key === 'Enter' && side.active >= 0 && side.items[side.active]) {
        event.preventDefault();
        onPick(side.items[side.active]);
      }
    });
  };

  kindRadios.forEach((radio) => radio.addEventListener('change', switchKind));

  const exportDebounced = ui.debounce(() => loadExports(exportSearch.value.trim()));
  exportSearch.addEventListener('input', () => exportDebounced());
  exportList.addEventListener('click', (event) => {
    const node = event.target.closest('[data-index]');
    if (!node) {
      return;
    }
    const entry = exportSide.items[Number(node.dataset.index)];
    if (entry) {
      exportSide.active = -1;
      pickExport(entry);
    }
  });
  bindKeys(exportSearch, exportSide, exportList, (entry) => {
    exportSide.active = -1;
    pickExport(entry);
  });
  rowSelect.addEventListener('change', () => {
    rowIndexPicked = Number(rowSelect.value);
    refreshStart();
  });

  const caseDebounced = ui.debounce(() => loadCases(caseSearch.value.trim()));
  caseSearch.addEventListener('input', () => {
    // typing again invalidates the choice, the visible list becomes the source of truth
    if (caseSide.picked) {
      pickCase(null);
    }
    const text = caseSearch.value.trim();
    if (!text) {
      caseSide.items = [];
      caseSide.total = 0;
      caseHint.textContent = '';
      caseList.innerHTML = '<div class="picker-empty">输入关键字开始搜索</div>';
      return;
    }
    caseDebounced();
  });
  caseList.addEventListener('click', (event) => {
    const node = event.target.closest('[data-index]');
    if (!node) {
      return;
    }
    const entry = caseSide.items[Number(node.dataset.index)];
    if (entry) {
      caseSide.active = -1;
      pickCase(entry);
    }
  });
  bindKeys(caseSearch, caseSide, caseList, (entry) => {
    caseSide.active = -1;
    pickCase(entry);
  });
  casePicked.addEventListener('click', (event) => {
    if (event.target.closest('.picker-chip-clear')) {
      pickCase(null);
      caseSearch.focus();
    }
  });

  root.querySelector('#vcCancel').addEventListener('click', () => modal.close());
  startButton.addEventListener('click', async () => {
    const chosen = rightSide();
    if (!chosen) {
      return;
    }
    startButton.disabled = true;
    try {
      const [leftLoaded, rightLoaded] = await Promise.all([
        loadExportSide(item.id, rowIndex),
        chosen.kind === 'CASE'
          ? loadCaseSide(chosen.entry)
          : loadExportSide(chosen.exportId, chosen.rowIndex),
      ]);
      const result = compareSides(leftLoaded, rightLoaded);
      modal.close();
      renderCompare(result, () => openExportRowCompare(item, rowIndex));
    } catch (error) {
      refreshStart();
      ui.showError(error);
    }
  });

  caseList.innerHTML = '<div class="picker-empty">输入关键字开始搜索</div>';
  loadExports('');
  exportSearch.focus();
}
