import { get, post, query } from './api.js';
import * as ui from './ui.js';
import { createColumnPicker } from './column-picker.js';
import { createBatchPicker } from './batch-picker.js';
import { fieldBadges } from './field-badges.js';

/**
 * Comparison of one stored export record with another export record or with an imported batch.
 *
 * <p>Both sides are compared column by column: the union of the headers (paired by name, then by
 * occurrence for repeated headers) and the cell texts of every row. An export side is a CSV file, a
 * batch side takes the original case texts. The rows of an export carry no case identity, so the only
 * alignments are the row number and a column chosen per side.
 */

const PAGE_LIMIT = 50;
const STATUS_LABEL = {
  SAME: '一致',
  DIFFERENT: '不同',
  MOVED: '顺序不同',
  LEFT_ONLY: '仅左侧',
  RIGHT_ONLY: '仅右侧',
};
const KIND_LABEL = { EXPORT: 'CSV 导出', BATCH: '已导入批次' };

/** Columns per side, cached because both pickers and the dialog ask for them. */
const columnCache = new Map();
/** Resolved columns per side, so the comparison panel can badge the names without waiting again. */
const resolvedColumns = new Map();

/** Turns one header into the key the server uses: normalized text plus its occurrence. */
function headerKey(seen, raw, marks) {
  const text = raw === null || raw === undefined ? '' : String(raw);
  const normalized = text.trim().toLowerCase();
  const occurrence = (seen.get(normalized) || 0) + 1;
  seen.set(normalized, occurrence);
  return {
    key: `${normalized}#${occurrence}`,
    header: occurrence > 1 ? `${text || '（空列名）'} (#${occurrence})` : (text || '（空列名）'),
    keyField: Boolean(marks && marks.keyField),
    blankColumn: Boolean(marks && marks.blankColumn),
  };
}

/** Marks of the columns of one product by lower case column header; empty when unknown. */
async function productMarks(productId) {
  if (!productId) {
    return new Map();
  }
  try {
    const schema = await get(`/api/products/${encodeURIComponent(productId)}`);
    return new Map((schema.fields || []).map((field) => [
      String(field.header || '').trim().toLowerCase(),
      { keyField: field.keyField, blankColumn: field.blankColumn },
    ]));
  } catch (error) {
    return new Map();
  }
}

/** Columns of one export record, read from the preview headers. */
async function exportColumnsOf(exportId) {
  const cacheKey = `EXPORT:${exportId}`;
  if (!columnCache.has(cacheKey)) {
    columnCache.set(cacheKey, (async () => {
      const preview = await get(`/api/exports/${encodeURIComponent(exportId)}/preview?limit=1`);
      // the marks of the columns come from the product the record was exported from
      let marks = new Map();
      try {
        const record = await get(`/api/exports/${encodeURIComponent(exportId)}`);
        marks = await productMarks(record.productId);
      } catch (error) {
        marks = new Map();
      }
      const seen = new Map();
      const columns = (preview.headers || []).map((raw) => headerKey(seen, raw,
        marks.get(String(raw || '').trim().toLowerCase())));
      resolvedColumns.set(cacheKey, columns);
      return columns;
    })().catch((error) => {
      columnCache.delete(cacheKey);
      throw error;
    }));
  }
  return columnCache.get(cacheKey);
}

/** Columns of one batch, read from the product definition of the batch. */
async function batchColumnsOf(batchId) {
  const cacheKey = `BATCH:${batchId}`;
  if (!columnCache.has(cacheKey)) {
    columnCache.set(cacheKey, (async () => {
      const batch = await get(`/api/batches/${encodeURIComponent(batchId)}`);
      const product = await get(`/api/products/${encodeURIComponent(batch.productId)}`);
      const seen = new Map();
      const columns = (product.fields || []).map((field) => headerKey(seen, field.header, field));
      resolvedColumns.set(cacheKey, columns);
      return columns;
    })().catch((error) => {
      columnCache.delete(cacheKey);
      throw error;
    }));
  }
  return columnCache.get(cacheKey);
}

/** Dialogue that picks the other record, the mode and the alignment, then shows the result. */
export function openExportCompare(leftItem) {
  const modal = ui.openModal('导出记录对比', `
    <div class="be-field">
      <label class="be-label">对比对象</label>
      <div class="setting-list">
        <label class="setting"><input type="radio" name="ecTarget" value="EXPORT" checked>另一个导出记录</label>
        <label class="setting"><input type="radio" name="ecTarget" value="BATCH">已导入批次</label>
      </div>
    </div>
    <div class="be-field" id="ecExportPane">
      <div class="picker">
        <input class="picker-input" id="ecSearch" autocomplete="off" spellcheck="false"
               placeholder="搜索文件名 / 产品 / 批次 ID / 导出 ID">
        <div class="picker-selected" id="ecPicked" hidden></div>
        <div class="picker-list" id="ecList" role="listbox"></div>
      </div>
    </div>
    <div class="be-field" id="ecBatchPane" hidden>
      <div id="ecBatchHost"></div>
    </div>
    <div class="be-field">
      <label class="be-label">对比方式</label>
      <div class="setting-list">
        <label class="setting"><input type="radio" name="ecMode" value="VALUES" checked>列名 + 值</label>
        <label class="setting"><input type="radio" name="ecMode" value="FIELDS">仅列名</label>
      </div>
    </div>
    <div class="be-field">
      <label class="be-label">行对齐方式</label>
      <div class="setting-list">
        <label class="setting"><input type="radio" name="ecAlign" value="ROW" checked>按行号</label>
        <label class="setting"><input type="radio" name="ecAlign" value="COLUMN">按列</label>
      </div>
      <div class="cmp-columns" id="ecColumns" hidden>
        <div id="ecLeftColumnHost"></div>
        <div id="ecRightColumnHost"></div>
      </div>
    </div>
    <div class="be-field">
      <label class="be-label">对比选项</label>
      <div class="setting-list">
        <label class="setting"><input type="checkbox" id="ecOrder">比对顺序（列顺序与数据行顺序）</label>
      </div>
    </div>`, `
    <button class="tool-btn" data-act="cancel">取消</button>
    <button class="tool-btn primary" data-act="start">开始对比</button>`);

  const root = modal.root;
  const columnsBox = root.querySelector('#ecColumns');
  const exportPane = root.querySelector('#ecExportPane');
  const batchPane = root.querySelector('#ecBatchPane');
  const search = root.querySelector('#ecSearch');
  const list = root.querySelector('#ecList');
  const pickedBox = root.querySelector('#ecPicked');
  const leftColumns = createColumnPicker(root.querySelector('#ecLeftColumnHost'),
    { label: '左侧列（当前记录）' });
  const rightColumns = createColumnPicker(root.querySelector('#ecRightColumnHost'),
    { label: '右侧列（对比对象）' });
  // the picker renders its own label, so it can only be read once the picker is built
  const rightLabel = root.querySelector('#ecRightColumnHost .cmp-col-label');

  let items = [];
  /** The other side: `{kind, id, title, rows}`, or null while nothing is chosen. */
  let picked = null;
  let batchPicker = null;
  let loadToken = 0;

  const target = () => root.querySelector('input[name="ecTarget"]:checked').value;

  const renderPicked = () => {
    pickedBox.innerHTML = picked && picked.kind === 'EXPORT'
      ? `<span class="picker-chip"><span class="picker-chip-label">${ui.escapeHtml(picked.title)}</span>
          <span class="picker-chip-origin">${picked.rows} 行</span>
          <button type="button" class="picker-chip-clear" title="清除">✕</button></span>`
      : '';
    pickedBox.hidden = !(picked && picked.kind === 'EXPORT');
  };

  const optionHtml = (item) => `
    <div class="picker-option${picked && picked.kind === 'EXPORT' && picked.id === item.id ? ' picked' : ''}"
         role="option" data-export="${ui.escapeHtml(item.id)}">
      <span class="picker-option-label">${ui.escapeHtml(item.fileName)}</span>
      <span class="picker-option-sub">${ui.escapeHtml(item.createdAt || '')} · ${item.rowCount} 行${
        item.productName ? ` · ${ui.escapeHtml(item.productName)}` : ''}</span>
    </div>`;

  const renderList = () => {
    const rows = items.filter((item) => item.id !== leftItem.id);
    list.innerHTML = rows.length
      ? `<div class="picker-group">共 ${rows.length} 条可选记录</div>` + rows.map(optionHtml).join('')
      : '<div class="picker-empty">没有匹配的其它导出记录</div>';
    list.querySelectorAll('[data-export]').forEach((node) => {
      node.addEventListener('click', () => {
        const item = items.find((entry) => entry.id === node.dataset.export);
        if (item) {
          pick(item);
        }
      });
    });
  };

  const load = async (text) => {
    const token = ++loadToken;
    list.innerHTML = '<div class="picker-empty">正在读取导出记录…</div>';
    try {
      const page = await get(`/api/exports${query({ q: text, page: 1, size: PAGE_LIMIT })}`);
      if (token !== loadToken) {
        return;
      }
      items = page.items || [];
      renderList();
    } catch (error) {
      if (token !== loadToken) {
        return;
      }
      items = [];
      list.innerHTML = `<div class="picker-empty">${ui.escapeHtml(error.message)}</div>`;
    }
  };

  const pick = async (item) => {
    picked = item
      ? { kind: 'EXPORT', id: item.id, title: item.fileName, rows: item.rowCount }
      : null;
    renderPicked();
    renderList();
    if (!item) {
      rightColumns.setFields([]);
      return;
    }
    try {
      rightColumns.setFields(await exportColumnsOf(item.id));
    } catch (error) {
      rightColumns.setFields([]);
      ui.showError(error);
    }
  };

  /** The other side is a batch: its columns come from the product definition of that batch. */
  const pickBatch = async (batch) => {
    picked = batch
      ? { kind: 'BATCH', id: batch.id, title: batch.name || batch.id, rows: batch.totalRows }
      : null;
    rightColumns.setFields([]);
    if (!batch) {
      return;
    }
    try {
      rightColumns.setFields(await batchColumnsOf(batch.id));
    } catch (error) {
      rightColumns.setFields([]);
      ui.showError(error);
    }
  };

  const syncAlign = () => {
    columnsBox.hidden = root.querySelector('input[name="ecAlign"]:checked').value !== 'COLUMN';
  };

  const syncTarget = () => {
    const byBatch = target() === 'BATCH';
    exportPane.hidden = byBatch;
    batchPane.hidden = !byBatch;
    rightLabel.textContent = byBatch ? '右侧列（对比批次）' : '右侧列（对比对象）';
    picked = null;
    renderPicked();
    rightColumns.setFields([]);
    if (byBatch) {
      if (!batchPicker) {
        batchPicker = createBatchPicker(root.querySelector('#ecBatchHost'), {
          onPick: (batch) => pickBatch(batch),
        });
      } else if (batchPicker.value()) {
        // coming back to this side restores the choice the picker still shows
        pickBatch(batchPicker.value());
      }
    } else {
      renderList();
      search.focus();
    }
  };

  root.querySelectorAll('input[name="ecAlign"]').forEach((radio) => {
    radio.addEventListener('change', syncAlign);
  });
  root.querySelectorAll('input[name="ecTarget"]').forEach((radio) => {
    radio.addEventListener('change', syncTarget);
  });
  syncAlign();
  exportColumnsOf(leftItem.id).then((fields) => leftColumns.setFields(fields))
    .catch((error) => ui.showError(error));

  const debounced = ui.debounce(() => load(search.value.trim()));
  search.addEventListener('input', () => {
    if (picked) {
      pick(null);
    }
    debounced();
  });
  pickedBox.addEventListener('click', (event) => {
    if (event.target.closest('.picker-chip-clear')) {
      pick(null);
      search.focus();
    }
  });

  root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  root.querySelector('[data-act="start"]').addEventListener('click', async () => {
    if (!picked) {
      ui.toast('请先选择要对比的对象', 'bad');
      if (target() === 'BATCH' && batchPicker) {
        batchPicker.focus();
      } else {
        search.focus();
      }
      return;
    }
    const mode = root.querySelector('input[name="ecMode"]:checked').value;
    const align = root.querySelector('input[name="ecAlign"]:checked').value;
    const leftFieldKey = align === 'COLUMN' ? leftColumns.value() : '';
    const rightFieldKey = align === 'COLUMN' ? rightColumns.value() : '';
    if (align === 'COLUMN' && (!leftFieldKey || !rightFieldKey)) {
      ui.toast('请选择两侧用于对齐的列', 'bad');
      (leftFieldKey ? rightColumns : leftColumns).focus();
      return;
    }
    try {
      const result = await post(`/api/exports/${encodeURIComponent(leftItem.id)}/compare`, {
        rightExportId: picked.kind === 'EXPORT' ? picked.id : '',
        rightBatchId: picked.kind === 'BATCH' ? picked.id : '',
        mode, align,
        compareOrder: root.querySelector('#ecOrder').checked,
        leftFieldKey, rightFieldKey,
      });
      modal.close();
      renderCompare(result);
    } catch (error) {
      ui.showError(error);
    }
  });

  load('');
  search.focus();
}

/** Standalone drawer with the column and row diff of two export records. */
function renderCompare(result) {
  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  // the columns of both sides are already in the cache of the pickers, the marks come from there
  const marksOf = (side) => new Map((resolvedColumns.get(`${side.kind}:${side.id}`) || [])
    .map((column) => [column.key, column]));
  const leftMarks = marksOf(result.left);
  const rightMarks = marksOf(result.right);
  const fieldRows = result.fields.map((field) => `
    <tr class="cmp-${field.status.toLowerCase()}">
      <td>${field.leftHeader === null
    ? '<span class="muted">—</span>'
    : `${ui.escapeHtml(field.leftHeader)}${fieldBadges(leftMarks.get(field.fieldKey))}`}</td>
      <td>${field.rightHeader === null
    ? '<span class="muted">—</span>'
    : `${ui.escapeHtml(field.rightHeader)}${fieldBadges(rightMarks.get(field.fieldKey))}`}</td>
      <td class="num">${field.leftIndex || '—'}</td>
      <td class="num">${field.rightIndex || '—'}</td>
      <td>${ui.escapeHtml(STATUS_LABEL[field.status] || field.status)}</td>
    </tr>`).join('');
  const rowRows = result.rows.map((row, index) => {
    const values = row.values.map((value) => `
      <tr class="cmp-value">
        <td>${ui.escapeHtml(value.header)}${fieldBadges(
        leftMarks.get(value.fieldKey) || rightMarks.get(value.fieldKey))}</td>
        <td class="mono">${value.leftValue === null
    ? '<span class="muted">（无）</span>' : ui.escapeHtml(value.leftValue)}</td>
        <td class="mono">${value.rightValue === null
    ? '<span class="muted">（无）</span>' : ui.escapeHtml(value.rightValue)}</td>
      </tr>`).join('');
    return `
      <tr class="cmp-case cmp-${row.status.toLowerCase()}" data-cmp-row="${index}">
        <td class="mono">${ui.escapeHtml(row.key)}</td>
        <td class="num">${row.leftRow || '—'}</td>
        <td class="num">${row.rightRow || '—'}</td>
        <td>${ui.escapeHtml(STATUS_LABEL[row.status] || row.status)}</td>
        <td class="num">${row.values.length || '—'}</td>
      </tr>
      ${values ? `<tr class="cmp-detail" data-cmp-detail="${index}" hidden><td colspan="5">
        <table class="cmp-table"><thead><tr>
          <th>列名</th><th>${ui.escapeHtml(result.left.fileName)}</th>
          <th>${ui.escapeHtml(result.right.fileName)}</th>
        </tr></thead><tbody>${values}</tbody></table></td></tr>` : ''}`;
  }).join('');

  const summary = result.summary;
  // the record keeps an ISO timestamp, the list shows it with a space instead of the T
  const stamp = (value) => (value ? String(value).replace('T', ' ') : '—');
  const alignText = result.align === 'COLUMN' && result.leftAlignField
    ? `按列：${result.leftAlignField.header} ↔ ${
      result.rightAlignField ? result.rightAlignField.header : '—'}`
    : (result.align === 'ROW' ? '按行号' : result.align);
  backdrop.innerHTML = `
    <div class="drawer wide cmp" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div>
          <h3>导出记录对比</h3>
          <div class="mono-sm">${ui.escapeHtml(result.left.fileName)} ↔ ${
    ui.escapeHtml(result.right.fileName)} · ${
    result.mode === 'FIELDS' ? '仅列名' : '列名 + 值'} · ${ui.escapeHtml(alignText)}</div>
        </div>
        <div class="row-actions">
          <button class="modal-close" id="ecClose" aria-label="关闭">×</button>
        </div>
      </div>
      <div class="drawer-body">
        <div class="cmp-summary">
          <span class="chip ${summary.fieldsDifferent ? 'fail' : 'muted'}">列差异 ${summary.fieldsDifferent}</span>
          <span class="chip muted">共同列 ${summary.fieldsCompared}</span>
          <span class="chip muted">仅左 ${summary.fieldsLeftOnly}</span>
          <span class="chip muted">仅右 ${summary.fieldsRightOnly}</span>
          ${result.rows.length ? `
            <span class="chip ${summary.rowsDifferent ? 'fail' : 'muted'}">行差异 ${summary.rowsDifferent}</span>
            <span class="chip muted">一致 ${summary.rowsSame}</span>
            <span class="chip muted">仅左 ${summary.rowsLeftOnly}</span>
            <span class="chip muted">仅右 ${summary.rowsRightOnly}</span>` : ''}
          ${result.compareOrder
    ? `<span class="chip muted">比对顺序${summary.orderDifferent ? '：不一致' : '：一致'}</span>` : ''}
          ${result.truncated ? '<span class="chip warn">仅对比前 500 行</span>' : ''}
          <span class="chip muted">${ui.escapeHtml(KIND_LABEL[result.left.kind] || result.left.kind)}
            ↔ ${ui.escapeHtml(KIND_LABEL[result.right.kind] || result.right.kind)}</span>
          <span class="chip muted">${ui.escapeHtml(stamp(result.left.createdAt))} · ${result.left.rowCount} 行
            ↔ ${ui.escapeHtml(stamp(result.right.createdAt))} · ${result.right.rowCount} 行</span>
        </div>
        <h4 class="cmp-section">列对比
          <label class="setting"><input type="checkbox" id="ecOnlyFieldDiff">仅差异</label></h4>
        <div class="table-wrap"><table class="cmp-table" id="ecFields"><thead><tr>
          <th>左侧名称</th><th>右侧名称</th><th class="num">左序</th>
          <th class="num">右序</th><th>状态</th>
        </tr></thead><tbody>${fieldRows
    || '<tr><td colspan="5" class="empty">没有列</td></tr>'}</tbody></table></div>
        ${result.rows.length ? `
          <h4 class="cmp-section">数据行对比（点击行展开差异列）
            <label class="setting"><input type="checkbox" id="ecOnlyRowDiff">仅差异</label></h4>
          <div class="table-wrap"><table class="cmp-table" id="ecRows"><thead><tr>
            <th>对齐键</th><th class="num">左行</th><th class="num">右行</th><th>状态</th><th class="num">差异列</th>
          </tr></thead><tbody>${rowRows}</tbody></table></div>
          ${result.left.kind !== result.right.kind ? '<div class="hint">导出侧取 CSV 里的文本，'
            + '批次侧取用例的原始文本；公式列在 CSV 里是计算结果，因此这类列通常会显示差异。</div>' : ''}`
    : '<div class="hint">「仅列名」只比较列清单，没有逐行对比结果。</div>'}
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
  backdrop.querySelector('#ecClose').addEventListener('click', close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
    }
  });

  // clicking a row toggles the differing cells below it
  backdrop.querySelectorAll('#ecRows tbody tr[data-cmp-row]').forEach((row) => {
    row.addEventListener('click', () => {
      const detail = backdrop.querySelector(`tr[data-cmp-detail="${row.dataset.cmpRow}"]`);
      if (detail) {
        detail.hidden = !detail.hidden;
      }
    });
  });

  const filterTable = (tableSelector, checkboxId, selector) => {
    const box = backdrop.querySelector(checkboxId);
    if (!box) {
      return;
    }
    box.addEventListener('change', () => {
      const rows = backdrop.querySelectorAll(`${tableSelector} tbody tr${selector}`);
      rows.forEach((row) => {
        row.hidden = box.checked && !row.classList.contains('cmp-different')
          && !row.classList.contains('cmp-left_only') && !row.classList.contains('cmp-right_only');
      });
    });
  };
  filterTable('#ecFields', '#ecOnlyFieldDiff', '');
  filterTable('#ecRows', '#ecOnlyRowDiff', '[data-cmp-row]');
}
