import { get, post } from './api.js';
import * as ui from './ui.js';
import { createBatchPicker } from './batch-picker.js';
import { createColumnPicker } from './column-picker.js';
import { fieldBadges } from './field-badges.js';

/*
 * Batch comparison: pick another batch, the comparison mode, the row alignment and whether the order
 * matters, then show the field and case differences side by side. The dialog is shared by the task
 * detail page and the batch console, which is why the batch to compare from is a parameter.
 */

const ALIGN_LABEL = { ROW: '按行号', TESTCASE: '按 $internal_data_id', COLUMN: '按列' };
/** Product fields per batch, kept for the dialog lifetime so the two sides load once each. */
const fieldCache = new Map();
/** Resolved fields per batch, so the comparison panel can badge the names without waiting again. */
const fieldsOfBatch = new Map();
const STATUS_LABEL = {
  SAME: '一致',
  DIFFERENT: '不同',
  MOVED: '顺序不同',
  LEFT_ONLY: '仅左侧',
  RIGHT_ONLY: '仅右侧',
};
/** Comparison dialog: pick the other batch, the mode, the alignment and whether order matters. */
export function openBatchCompare(leftBatchId, options = {}) {
  const modal = ui.openModal('批次对比', `
    <div class="be-field">
      <label class="be-label">对比批次</label>
      <div id="cmpBatchHost"></div>
    </div>
    <div class="be-field">
      <label class="be-label">对比方式</label>
      <div class="setting-list">
        <label class="setting"><input type="radio" name="cmpMode" value="VALUES" checked>字段名 + 值（含公式）</label>
        <label class="setting"><input type="radio" name="cmpMode" value="FIELDS">仅字段名</label>
      </div>
    </div>
    <div class="be-field">
      <label class="be-label">行对齐方式</label>
      <div class="setting-list">
        <label class="setting"><input type="radio" name="cmpAlign" value="ROW" checked>按行号</label>
        <label class="setting"><input type="radio" name="cmpAlign" value="TESTCASE">按 $internal_data_id</label>
        <label class="setting"><input type="radio" name="cmpAlign" value="COLUMN">按列</label>
      </div>
      <div class="cmp-columns" id="cmpAlignColumns" hidden>
        <div id="cmpLeftColumnHost"></div>
        <div id="cmpRightColumnHost"></div>
      </div>
    </div>
    <div class="be-field">
      <label class="be-label">对比选项</label>
      <div class="setting-list">
        <label class="setting"><input type="checkbox" id="cmpOrder">比对顺序（字段顺序与用例行顺序）</label>
      </div>
    </div>`, `
    <button class="tool-btn" data-act="cancel">取消</button>
    <button class="tool-btn primary" data-act="start">开始对比</button>`);
  const root = modal.root;
  const columnsBox = root.querySelector('#cmpAlignColumns');
  const leftColumns = createColumnPicker(root.querySelector('#cmpLeftColumnHost'),
    { label: '左侧列（当前批次）' });
  const rightColumns = createColumnPicker(root.querySelector('#cmpRightColumnHost'),
    { label: '右侧列（对比批次）' });

  let rightFieldsToken = 0;

  /** Product fields of one batch; both sides usually share the product, so the answer is cached. */
  const fieldsOf = async (batchId) => {
    if (!batchId) {
      return [];
    }
    if (!fieldCache.has(batchId)) {
      fieldCache.set(batchId, (async () => {
        const batch = await get(`/api/batches/${encodeURIComponent(batchId)}`);
        const product = await get(`/api/products/${encodeURIComponent(batch.productId)}`);
        const fields = (product.fields || []).map((field) => ({
          key: field.key,
          header: field.header,
          keyField: field.keyField,
          blankColumn: field.blankColumn,
        }));
        fieldsOfBatch.set(batchId, fields);
        return fields;
      })().catch((error) => {
        fieldCache.delete(batchId);
        throw error;
      }));
    }
    return fieldCache.get(batchId);
  };

  const syncAlign = () => {
    const align = root.querySelector('input[name="cmpAlign"]:checked').value;
    columnsBox.hidden = align !== 'COLUMN';
  };

  const picker = createBatchPicker(root.querySelector('#cmpBatchHost'), {
    currentTaskId: options.currentTaskId || '',
    excludeId: leftBatchId,
    onPick: async (batch) => {
      const token = ++rightFieldsToken;
      if (!batch) {
        rightColumns.setFields([]);
        return;
      }
      try {
        const fields = await fieldsOf(batch.id);
        if (token === rightFieldsToken) {
          rightColumns.setFields(fields);
        }
      } catch (error) {
        if (token === rightFieldsToken) {
          rightColumns.setFields([]);
          ui.showError(error);
        }
      }
    },
  });

  fieldsOf(leftBatchId).then((fields) => leftColumns.setFields(fields))
    .catch((error) => ui.showError(error));
  root.querySelectorAll('input[name="cmpAlign"]').forEach((radio) => {
    radio.addEventListener('change', syncAlign);
  });
  syncAlign();

  root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  root.querySelector('[data-act="start"]').addEventListener('click', async () => {
    const rightBatchId = picker.value() ? picker.value().id : '';
    if (!rightBatchId) {
      ui.toast('请先选择要对比的批次', 'bad');
      picker.focus();
      return;
    }
    const mode = root.querySelector('input[name="cmpMode"]:checked').value;
    const align = root.querySelector('input[name="cmpAlign"]:checked').value;
    const compareOrder = root.querySelector('#cmpOrder').checked;
    const leftFieldKey = align === 'COLUMN' ? leftColumns.value() : '';
    const rightFieldKey = align === 'COLUMN' ? rightColumns.value() : '';
    if (align === 'COLUMN' && (!leftFieldKey || !rightFieldKey)) {
      ui.toast('请选择两侧用于对齐的列', 'bad');
      (leftFieldKey ? rightColumns : leftColumns).focus();
      return;
    }
    try {
      const result = await post(`/api/batches/${encodeURIComponent(leftBatchId)}/compare`,
        { rightBatchId, mode, align, compareOrder, leftFieldKey, rightFieldKey });
      modal.close();
      renderCompare(result);
    } catch (error) {
      ui.showError(error);
    }
  });
}

/** Standalone panel with the side by side difference of the two batches. */
function renderCompare(result) {
  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  // both products are already in the cache of the pickers, the marks of a name come from there
  const marksOf = (batchId) => new Map((fieldsOfBatch.get(batchId) || [])
    .map((field) => [field.key, field]));
  const leftMarks = marksOf(result.left.id);
  const rightMarks = marksOf(result.right.id);
  const fieldRows = result.fields.map((field) => `
    <tr class="cmp-${field.status.toLowerCase()}">
      <td>${field.leftHeader
    ? `${ui.escapeHtml(field.leftHeader)}${fieldBadges(leftMarks.get(field.fieldKey))}`
    : '<span class="muted">—</span>'}</td>
      <td>${field.rightHeader
    ? `${ui.escapeHtml(field.rightHeader)}${fieldBadges(rightMarks.get(field.fieldKey))}`
    : '<span class="muted">—</span>'}</td>
      <td class="num">${field.leftIndex || '—'}</td>
      <td class="num">${field.rightIndex || '—'}</td>
      <td>${ui.escapeHtml(STATUS_LABEL[field.status] || field.status)}</td>
    </tr>`).join('');
  const caseRows = result.cases.map((row, index) => {
    const values = row.values.map((value) => `
      <tr class="cmp-value">
        <td>${ui.escapeHtml(value.header)}${fieldBadges(
        leftMarks.get(value.fieldKey) || rightMarks.get(value.fieldKey))}</td>
        <td class="mono">${value.leftValue === null ? '<span class="muted">（空）</span>' : ui.escapeHtml(value.leftValue)}</td>
        <td class="mono">${value.rightValue === null ? '<span class="muted">（空）</span>' : ui.escapeHtml(value.rightValue)}</td>
        <td class="mono">${value.leftFormula ? ui.escapeHtml(value.leftFormula) : '—'}</td>
        <td class="mono">${value.rightFormula ? ui.escapeHtml(value.rightFormula) : '—'}</td>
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
          <th>名称</th><th>${ui.escapeHtml(result.left.name || '左侧')}</th>
          <th>${ui.escapeHtml(result.right.name || '右侧')}</th><th>左侧公式</th><th>右侧公式</th>
        </tr></thead><tbody>${values}</tbody></table></td></tr>` : ''}`;
  }).join('');
  const summary = result.summary;
  // COLUMN alignment names one column per side, so the header shows both instead of the mode name
  const alignText = result.align === 'COLUMN' && result.leftAlignField
    ? `按列：${result.leftAlignField.header || result.leftAlignField.key} ↔ ${
      result.rightAlignField ? result.rightAlignField.header || result.rightAlignField.key : '—'}`
    : (ALIGN_LABEL[result.align] || result.align);
  backdrop.innerHTML = `
    <div class="drawer wide cmp" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div>
          <h3>批次对比</h3>
          <div class="mono-sm">${ui.escapeHtml(result.left.name || result.left.id)} ↔ ${
            ui.escapeHtml(result.right.name || result.right.id)} · ${
            result.mode === 'FIELDS' ? '仅字段名' : '字段名 + 值（含公式）'} · ${
            ui.escapeHtml(alignText)}</div>
        </div>
        <div class="row-actions">
          <button class="modal-close" id="cmpClose" aria-label="关闭">×</button>
        </div>
      </div>
      <div class="drawer-body">
        <div class="cmp-summary">
          <span class="chip ${summary.fieldsDifferent || summary.fieldsLeftOnly || summary.fieldsRightOnly ? 'fail' : 'muted'}">字段差异 ${summary.fieldsDifferent}</span>
          <span class="chip muted">共同字段 ${summary.fieldsCompared}</span>
          <span class="chip muted">仅左 ${summary.fieldsLeftOnly}</span>
          <span class="chip muted">仅右 ${summary.fieldsRightOnly}</span>
          ${result.cases.length ? `
            <span class="chip ${summary.casesDifferent ? 'fail' : 'muted'}">用例差异 ${summary.casesDifferent}</span>
            <span class="chip muted">一致 ${summary.casesSame}</span>
            <span class="chip muted">仅左 ${summary.casesLeftOnly}</span>
            <span class="chip muted">仅右 ${summary.casesRightOnly}</span>` : ''}
          ${result.compareOrder ? `<span class="chip muted">比对顺序${summary.orderDifferent ? '：不一致' : '：一致'}</span>` : ''}
          ${result.truncated ? '<span class="chip warn">仅对比前 1000 行</span>' : ''}
          <span class="chip muted">${ui.escapeHtml(result.left.productName || '—')}
            ${result.left.caseCount} 行 ↔ ${ui.escapeHtml(result.right.productName || '—')}
            ${result.right.caseCount} 行</span>
        </div>
        <h4 class="cmp-section">字段对比
          <label class="setting"><input type="checkbox" id="cmpOnlyFieldDiff">仅差异</label></h4>
        <div class="table-wrap"><table class="cmp-table" id="cmpFields"><thead><tr>
          <th>左侧名称</th><th>右侧名称</th><th class="num">左序</th>
          <th class="num">右序</th><th>状态</th>
        </tr></thead><tbody>${fieldRows || '<tr><td colspan="5" class="empty">没有字段</td></tr>'}</tbody></table></div>
        ${result.cases.length ? `
          <h4 class="cmp-section">用例对比（点击行展开差异字段）
            <label class="setting"><input type="checkbox" id="cmpOnlyCaseDiff">仅差异</label></h4>
          <div class="table-wrap"><table class="cmp-table" id="cmpCases"><thead><tr>
            <th>对齐键</th><th class="num">左行</th><th class="num">右行</th><th>状态</th><th class="num">差异字段</th>
          </tr></thead><tbody>${caseRows}</tbody></table></div>` : ''}
      </div>
    </div>`;
  host.appendChild(backdrop);
  const close = () => backdrop.remove();
  const applyFilter = () => {
    const onlyFieldDiff = backdrop.querySelector('#cmpOnlyFieldDiff').checked;
    backdrop.querySelectorAll('#cmpFields tbody tr').forEach((row) => {
      row.hidden = onlyFieldDiff && row.classList.contains('cmp-same');
    });
    const onlyCaseDiff = backdrop.querySelector('#cmpOnlyCaseDiff').checked;
    backdrop.querySelectorAll('#cmpCases tbody tr.cmp-case').forEach((row) => {
      row.hidden = onlyCaseDiff && row.classList.contains('cmp-same');
      const detail = row.nextElementSibling;
      if (detail && detail.classList.contains('cmp-detail') && row.hidden) {
        detail.hidden = true;
      }
    });
  };
  backdrop.querySelectorAll('#cmpOnlyFieldDiff, #cmpOnlyCaseDiff').forEach((box) => {
    box.addEventListener('change', applyFilter);
  });
  backdrop.querySelector('#cmpClose').addEventListener('click', close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
    }
    const row = event.target.closest('[data-cmp-row]');
    if (row) {
      const detail = backdrop.querySelector(`[data-cmp-detail="${row.dataset.cmpRow}"]`);
      if (detail) {
        detail.hidden = !detail.hidden;
      }
    }
  });
  const onKey = (event) => {
    if (event.key === 'Escape') {
      close();
      document.removeEventListener('keydown', onKey);
    }
  };
  document.addEventListener('keydown', onKey);
}
