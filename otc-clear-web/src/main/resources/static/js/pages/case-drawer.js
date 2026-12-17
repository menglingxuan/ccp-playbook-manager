import { get, patch } from '../api.js';
import * as ui from '../ui.js';
import { parseScopedQuery, QUERY_HELP } from '../query.js';
import { bindValueShapeHover, hideValuePopover, matchesValueFilter, valueModeOptionsHtml } from '../value-shape.js';
import { fieldBadges } from '../field-badges.js';

/** Badges of one vertical row: the key column of the definition and a field from a nameless column. */
const rowBadges = (row) => fieldBadges({ keyField: row.key, blankColumn: row.blankColumn });

const ADV_MODES = [
  ['KEEP', '不修改'],
  ['VALUE', '设置为值'],
  ['FORMULA', '设置为公式'],
  ['CLEAR', '清空'],
];

let metaSets = null;
const setItemsCache = new Map();

/** Meta sets used by the advanced editor, loaded once per page. */
async function loadMetaSets() {
  if (!metaSets) {
    metaSets = (await get('/api/meta/sets')).map((entry) => ({ ...entry.set }));
  }
  return metaSets;
}

/** Enabled items of one meta set, cached per set id. */
async function loadSetItems(setId) {
  if (!setItemsCache.has(setId)) {
    setItemsCache.set(setId, await get(`/api/meta/sets/${encodeURIComponent(setId)}/items`));
  }
  return setItemsCache.get(setId);
}

/** Value contributed by a set item: its content when present, otherwise its label. */
async function setItemText(setId, itemId) {
  if (!setId || !itemId) {
    return '';
  }
  const items = await loadSetItems(setId);
  const item = items.find((entry) => entry.id === itemId);
  if (!item) {
    return '';
  }
  const content = (item.content || '').trim();
  return content || item.label;
}

/**
 * Opens the vertical case drawer.
 *
 * @param {string[]} ids case ids of the current page, used for previous/next navigation
 * @param {number} startIndex index of the case to open
 * @param {{onChanged?: Function, readOnly?: boolean}} options callback after an edit; readOnly hides
 *        the edit action so the drawer only browses the values
 */
export async function openCaseDrawer(ids, startIndex, options = {}) {
  const readOnly = options.readOnly === true;
  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  backdrop.innerHTML = `
    <div class="drawer" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div>
          <h3 id="drawerTitle">用例</h3>
          <div class="mono-sm" id="drawerSub"></div>
        </div>
        <div class="row-actions">
          <button class="tool-btn small" id="drawerPrev">‹ 上一条</button>
          <button class="tool-btn small" id="drawerNext">下一条 ›</button>
          ${readOnly ? '' : '<button class="tool-btn small" id="drawerEdit">编辑</button>'}
          <button class="modal-close" id="drawerClose" aria-label="关闭">×</button>
        </div>
      </div>
      <div class="drawer-tools">
        <input type="search" id="fieldSearch" placeholder="搜索字段名 / 值 / 公式…（支持标签语法）"
               title="支持 field:/value:/formula: 三级标签语法，点右侧「语法」查看" style="flex:1 1 180px">
        <button class="tool-btn small" id="fieldSearchHelp" title="筛选语法">语法</button>
        <select id="fieldValueFilter" aria-label="按值筛选" title="按值的形态筛选字段，命中后把鼠标移到值上会弹出小浮层，画出命中形态的字符">
          ${valueModeOptionsHtml()}
        </select>
        <select id="fieldTypeFilter" aria-label="按字段类型筛选" title="按字段值的类型筛选"></select>
        <label class="muted" style="display:flex;gap:6px;align-items:center;font-size:12px">
          <input type="checkbox" id="onlyFormula"> 仅公式
        </label>
      </div>
      <div class="drawer-body" id="drawerBody"></div>
    </div>`;
  host.appendChild(backdrop);

  let index = Math.max(0, Math.min(startIndex, ids.length - 1));
  let view = null;
  let detail = null;
  let editing = false;
  let advanced = false;

  const close = () => {
    hideValuePopover();
    backdrop.remove();
  };
  backdrop.querySelector('#drawerClose').addEventListener('click', close);
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
    }
  });
  // the popover points at a cell, so scrolling the drawer has to take it away
  backdrop.querySelector('#drawerBody').addEventListener('scroll', () => hideValuePopover());

  const filters = () => ({
    text: (backdrop.querySelector('#fieldSearch').value || '').trim(),
    onlyFormula: backdrop.querySelector('#onlyFormula').checked,
    value: backdrop.querySelector('#fieldValueFilter').value,
    type: backdrop.querySelector('#fieldTypeFilter').value,
  });

  /**
   * Fills the type select with the value types: the ones the fields of this record carry (already
   * the value type label, e.g. a custom set name) plus every value type of the tenant, so a named
   * type shows its own name instead of the logical "枚举".
   */
  let tenantValueTypes = null;
  const fillTypeOptions = () => {
    const select = backdrop.querySelector('#fieldTypeFilter');
    if (!select) {
      return;
    }
    const current = select.value;
    const options = new Map();
    (view && view.sections ? view.sections : []).forEach((section) => {
      (section.rows || []).forEach((row) => {
        if (row.type) {
          options.set(row.type, ui.typeLabel(row.type));
        }
      });
    });
    (tenantValueTypes || []).forEach((label) => {
      if (!options.has(label)) {
        options.set(label, ui.typeLabel(label));
      }
    });
    select.innerHTML = ['<option value="">全部类型</option>']
      .concat([...options.entries()].map(([value, label]) => `<option value="${ui.escapeHtml(value)}">${
        ui.escapeHtml(label)}</option>`))
      .join('');
    select.value = options.has(current) ? current : '';
  };

  // the value types of the tenant arrive once; the select is refilled when they do
  get('/api/meta/options').then((options) => {
    const items = (options && options.valueTypes && options.valueTypes.items) || [];
    tenantValueTypes = items
      .filter((item) => item && item.label && item.enabled !== false)
      .map((item) => item.label);
    fillTypeOptions();
  }).catch(() => {
    // the types of this record are enough to filter it
  });

  /** First level of the search syntax: the three things a field row carries. */
  const searchScopes = {
    field: (row) => [row.header, row.fieldKey],
    // the normalized copy lets a typed comparison (date:, decimal:, …) read any stored format
    value: (row) => (row.normalized ? [row.value, row.normalized] : [row.value]),
    formula: (row) => [row.formula || ''],
  };
  const searchAll = (row) => [
    ...searchScopes.field(row), ...searchScopes.value(row), ...searchScopes.formula(row),
  ];

  /** Shows the syntax of the search box; the levels two and three are the shared operators. */
  const showSyntaxHelp = () => {
    ui.openModal('字段筛选语法', `
      <p class="muted">空格分隔多个条件即「同时满足」，条件前加 <code>!</code> 或
        <code>not:</code> 表示取反，含空格的值用双引号。一级标签限定范围，二 / 三级是运算符与取值。</p>
      <table class="help-table"><tbody>
        <tr><td colspan="2" class="help-group">一级标签：限定搜索范围</td></tr>
        <tr><td><code>—</code></td><td>字段名 / 内部键 / 值 / 公式</td></tr>
        <tr><td><code>field:</code></td><td>字段名与内部键</td></tr>
        <tr><td><code>value:</code></td><td>单元格值</td></tr>
        <tr><td><code>formula:</code></td><td>公式</td></tr>
        <tr><td colspan="2" class="help-group">二 / 三级标签：运算符与取值</td></tr>
        ${QUERY_HELP.map(([syntax, description]) => `<tr><td><code>${ui.escapeHtml(syntax)}</code></td>
          <td>${ui.escapeHtml(description)}</td></tr>`).join('')}
        <tr><td colspan="2" class="help-group">示例</td></tr>
        <tr><td><code>field:startswith:Trade</code></td><td>字段名以 Trade 开头</td></tr>
        <tr><td><code>value:&gt;1000</code></td><td>值大于 1000</td></tr>
        <tr><td><code>formula:empty:</code></td><td>没有公式</td></tr>
        <tr><td><code>!value:blank:</code></td><td>值不为空</td></tr>
      </tbody></table>`);
  };
  backdrop.querySelector('#fieldSearchHelp').addEventListener('click', showSyntaxHelp);

  function renderRows() {
    const body = backdrop.querySelector('#drawerBody');
    if (!view) {
      body.innerHTML = '<div class="muted">加载中…</div>';
      return;
    }
    const current = filters();
    const matchesQuery = parseScopedQuery(current.text, searchScopes, searchAll);
    const sections = view.sections.map((section) => {
      const visible = section.rows.filter((row) => {
        if (current.onlyFormula && !row.formula) {
          return false;
        }
        if (current.type && (row.type || '') !== current.type) {
          return false;
        }
        if (!matchesValueFilter(row.value, current.value)) {
          return false;
        }
        return matchesQuery(row);
      });
      if (!visible.length) {
        return '';
      }
      const rows = visible.map((row) => `
        <div class="vrow ${row.key ? 'is-key' : ''}">
          <div class="vkey">${ui.escapeHtml(row.header)}${rowBadges(row)}</div>
          <div class="vval ${row.value === '' ? 'blank' : ''}">${ui.escapeHtml(row.value ?? '')}</div>
          <div class="vformula">${row.formula ? `ƒ ${ui.escapeHtml(row.formula)}` : ''}</div>
        </div>`).join('');
      return `<div class="vertical-section"><h4>${ui.escapeHtml(section.title)}</h4>${rows}</div>`;
    });
    body.innerHTML = sections.join('') || '<div class="muted">没有匹配的字段。</div>';
    // a shape filter makes every value cell open the popover that marks the target characters
    bindValueShapeHover([...backdrop.querySelectorAll('.vrow .vval')], current.value, (cell) => {
      const row = cell.closest('.vrow');
      const key = row && row.querySelector('.vkey');
      return key ? key.textContent : '';
    });
  }

  function renderHeader() {
    backdrop.querySelector('#drawerTitle').textContent = view ? (view.testCaseId || view.caseId.slice(0, 8)) : '用例';
    backdrop.querySelector('#drawerSub').textContent = view
      ? `${view.productName || '—'} · 批次内第 ${view.rowNo} / ${view.rowCount} 条`
      : '';
    backdrop.querySelector('#drawerPrev').disabled = index <= 0;
    backdrop.querySelector('#drawerNext').disabled = index >= ids.length - 1;
  }

  const order = ui.sequence();

  async function load() {
    const token = order.next();
    renderHeader();
    try {
      const loaded = await get(`/api/cases/${encodeURIComponent(ids[index])}/vertical`);
      if (!token()) {
        // the user clicked "next" again while this request was running
        return;
      }
      view = loaded;
      detail = null;
      editing = false;
      const editButton = backdrop.querySelector('#drawerEdit');
      if (editButton) {
        editButton.textContent = '编辑';
      }
      renderHeader();
      fillTypeOptions();
      renderRows();
    } catch (error) {
      if (token()) {
        ui.showError(error);
      }
    }
  }

  function renderEditor() {
    const body = backdrop.querySelector('#drawerBody');
    const trade = view.sections.find((section) => section.code === 'trade');
    const managed = view.sections.find((section) => section.code === 'managed');
    const heading = `<div class="adv-head">
        <label class="adv-toggle"><input type="checkbox" id="advToggle"${advanced ? ' checked' : ''}> 高级模式</label>
        <span class="adv-count" id="editChangedCount">未修改</span>
        <span class="muted adv-head-hint">${advanced
    ? '按字段选择「设置为值 / 设置为公式 / 清空」，可从「字段元信息」集合取值；只提交被改动的字段。'
    : '基础模式：直接编辑字段值并整表保存；公式原文保留，改动只影响导出值。'}</span>
      </div>`;

    const rowHtml = (row, role) => (advanced ? advancedRow(row, role) : basicRow(row, role));
    const rows = (trade ? trade.rows : []).map((row) => rowHtml(row, 'trade')).join('');
    const managedRows = (managed ? managed.rows : []).map((row) => rowHtml(row, 'managed')).join('');
    body.innerHTML = `
      ${heading}
      <div class="vertical-section"><h4>交易字段</h4>${rows}</div>
      ${managedRows ? `<div class="vertical-section"><h4>管理字段</h4>${managedRows}</div>` : ''}
      <div class="row-actions" style="margin-top:14px">
        <button class="tool-btn primary" id="saveCaseBtn">保存</button>
        <button class="tool-btn" id="cancelEditBtn">取消</button>
      </div>
      <p class="muted" style="font-size:12px;margin-top:10px">${advanced
    ? '「设置为值」会移除该字段原有公式；「清空」同时清除值与公式；管理字段与主键字段不支持公式。'
    : '公式字段的修改只影响导出值，公式原文会保留；并发编辑会返回 409。'}</p>`;

    body.querySelector('#advToggle').addEventListener('change', (event) => {
      advanced = event.target.checked;
      renderEditor();
    });
    body.querySelector('#cancelEditBtn').addEventListener('click', () => {
      editing = false;
      const editButton = backdrop.querySelector('#drawerEdit');
      if (editButton) {
        editButton.textContent = '编辑';
      }
      renderRows();
    });
    const saveButton = body.querySelector('#saveCaseBtn');
    saveButton.addEventListener('click', async () => {
      // a double click would send the same version twice and the second answer is a 409
      saveButton.disabled = true;
      try {
        if (advanced) {
          await saveAdvanced(body);
        } else {
          await saveBasic(body);
        }
      } finally {
        saveButton.disabled = false;
      }
    });
    if (advanced) {
      body.querySelectorAll('[data-adv-row]').forEach((row) => {
        row.querySelector('.adv-mode').addEventListener('change', () => {
          syncAdvancedRow(row).then(() => refreshMarks(body));
        });
        row.querySelector('.adv-set').addEventListener('change', () => {
          syncAdvancedRow(row).then(() => refreshMarks(body));
        });
      });
    }
    // every edit updates the "changed" markers of the rows
    body.addEventListener('input', () => refreshMarks(body));
    body.addEventListener('change', () => refreshMarks(body));
    refreshMarks(body);
  }

  /** Marks the rows the current edit session would change and counts them. */
  function refreshMarks(body) {
    let changed = 0;
    body.querySelectorAll('.vrow[data-mark-row]').forEach((row) => {
      let modified;
      if (advanced) {
        // advanced submits every row whose mode is not "keep"
        modified = row.querySelector('.adv-mode').value !== 'KEEP';
      } else {
        const input = row.querySelector('input[data-field], input[data-managed]');
        modified = Boolean(input) && input.value !== (row.dataset.original || '');
      }
      const mark = row.querySelector('.edit-mark');
      if (mark) {
        mark.hidden = !modified;
      }
      row.classList.toggle('is-modified', modified);
      if (modified) {
        changed += 1;
      }
    });
    const counter = body.querySelector('#editChangedCount');
    if (counter) {
      counter.textContent = changed ? `已修改 ${changed} 项` : '未修改';
      counter.classList.toggle('has-changes', changed > 0);
    }
  }

  /** Marker shown before the field name of a row that the edit would change. */
  function editMark() {
    return '<span class="edit-mark" hidden title="已修改">\u270e</span>';
  }

  /** Plain text inputs, one per field, saved as a whole record. */
  function basicRow(row, role) {
    const attr = role === 'trade' ? 'data-field' : 'data-managed';
    return `<div class="vrow" data-mark-row data-original="${ui.escapeHtml(row.value)}">
        <div class="vkey">${editMark()}${ui.escapeHtml(row.header)}${rowBadges(row)}${row.formula
    ? `<div class="vformula">ƒ ${ui.escapeHtml(row.formula)}</div>` : ''}</div>
        <div><input type="text" ${attr}="${ui.escapeHtml(row.fieldKey)}"
          value="${ui.escapeHtml(row.value)}" class="vrow-input"></div>
        <div class="mono-sm">${ui.escapeHtml(ui.typeLabel(role === 'trade' ? row.type : 'TEXT'))}</div>
      </div>`;
  }

  /** Editors with mode, meta set and value/formula controls, like the bulk update dialog. */
  function advancedRow(row, role) {
    const formulaOption = role === 'trade' && !row.key ? '<option value="FORMULA">设置为公式</option>' : '';
    return `<div class="vrow adv-row" data-mark-row data-adv-row data-role="${role}"
        data-key="${ui.escapeHtml(row.fieldKey)}" data-header="${ui.escapeHtml(row.header)}">
        <div class="vkey">${editMark()}${ui.escapeHtml(row.header)}${rowBadges(row)}
          ${row.formula ? `<div class="vformula">ƒ ${ui.escapeHtml(row.formula)}</div>` : ''}</div>
        <div class="adv-controls">
          <select class="adv-mode" aria-label="方式">
            ${ADV_MODES.map(([value, label]) => (value === 'FORMULA' && !formulaOption
        ? '' : `<option value="${value}">${label}</option>`)).join('')}
          </select>
          <select class="adv-set" hidden aria-label="集合类型"><option value="">不指定（自由输入）</option></select>
          <input class="adv-input" type="text" hidden value="${ui.escapeHtml(row.value)}">
          <select class="adv-items" hidden aria-label="集合取值"></select>
        </div>
        <div class="mono-sm">${ui.escapeHtml(ui.typeLabel(role === 'trade' ? row.type : 'TEXT'))}</div>
      </div>`;
  }

  /** Shows the controls that belong to the current mode and keeps the set list in sync. */
  async function syncAdvancedRow(row) {
    const mode = row.querySelector('.adv-mode').value;
    const setSelect = row.querySelector('.adv-set');
    const input = row.querySelector('.adv-input');
    const items = row.querySelector('.adv-items');
    const keepsControls = mode === 'VALUE' || mode === 'FORMULA';
    setSelect.hidden = !keepsControls;
    if (!keepsControls) {
      input.hidden = true;
      items.hidden = true;
      return;
    }
    const wanted = mode === 'FORMULA' ? 'FORMULA' : 'VALUE';
    const previous = setSelect.value;
    let sets = [];
    try {
      sets = (await loadMetaSets()).filter((set) => (set.type || 'VALUE') === wanted);
    } catch (error) {
      ui.showError(error);
    }
    setSelect.innerHTML = ['<option value="">不指定（自由输入）</option>']
      .concat(sets.map((set) => `<option value="${ui.escapeHtml(set.id)}">`
        + `${ui.escapeHtml(set.name)} · ${set.itemCount}</option>`)).join('');
    setSelect.value = sets.some((set) => set.id === previous) ? previous : '';
    const setId = setSelect.value;
    if (!setId) {
      input.hidden = false;
      input.placeholder = mode === 'FORMULA' ? '=D2*E2' : '值';
      items.hidden = true;
      return;
    }
    try {
      const usable = (await loadSetItems(setId)).filter((item) => item.enabled);
      items.innerHTML = usable.length
        ? usable.map((item) => `<option value="${ui.escapeHtml(item.id)}">`
          + `${ui.escapeHtml(item.label)} · ${ui.escapeHtml((item.content || '').trim() || item.label)}</option>`).join('')
        : '<option value="">该集合没有可用枚举值</option>';
    } catch (error) {
      ui.showError(error);
    }
    input.hidden = true;
    items.hidden = false;
  }

  async function currentDetail() {
    if (!detail) {
      detail = await get(`/api/cases/${encodeURIComponent(ids[index])}`);
    }
    return detail;
  }

  /** Basic mode: every input is sent as the new value of its field. */
  async function saveBasic(body) {
    try {
      const record = await currentDetail();
      const values = {};
      const managedValues = {};
      body.querySelectorAll('input[data-field]').forEach((input) => {
        values[input.dataset.field] = input.value;
      });
      body.querySelectorAll('input[data-managed]').forEach((input) => {
        managedValues[input.dataset.managed] = input.value;
      });
      await patch(`/api/cases/${encodeURIComponent(ids[index])}`,
        { version: record.version, values, managed: managedValues });
      ui.toast('已保存', 'ok');
      await load();
      if (options.onChanged) {
        options.onChanged();
      }
    } catch (error) {
      ui.showError(error);
    }
  }

  /** Advanced mode: only the rows whose mode is not "不改動" are submitted. */
  async function saveAdvanced(body) {
    const values = {};
    const managedValues = {};
    const formulas = {};
    try {
      for (const row of body.querySelectorAll('[data-adv-row]')) {
        const mode = row.querySelector('.adv-mode').value;
        if (mode === 'KEEP') {
          continue;
        }
        const key = row.dataset.key;
        const header = row.dataset.header;
        const setId = row.querySelector('.adv-set').value;
        const itemId = row.querySelector('.adv-items').value;
        let text = '';
        if (mode !== 'CLEAR') {
          text = setId ? await setItemText(setId, itemId) : row.querySelector('.adv-input').value;
          if (setId && !text) {
            ui.toast(`字段「${header}」所选集合没有可用枚举值`, 'error');
            return;
          }
          if (mode === 'FORMULA' && !String(text).trim().startsWith('=')) {
            ui.toast(`字段「${header}」的公式必须以 = 开头`, 'error');
            return;
          }
        }
        if (row.dataset.role === 'managed') {
          managedValues[key] = mode === 'CLEAR' ? '' : text;
        } else if (mode === 'CLEAR') {
          values[key] = '';
          formulas[key] = '';
        } else if (mode === 'FORMULA') {
          formulas[key] = String(text).trim();
        } else {
          values[key] = text;
          // a plain value wins over the stored formula, otherwise the export would recalculate it
          formulas[key] = '';
        }
      }
      if (!Object.keys(values).length && !Object.keys(formulas).length
          && !Object.keys(managedValues).length) {
        ui.toast('没有需要保存的改动', 'warn');
        return;
      }
      const record = await currentDetail();
      await patch(`/api/cases/${encodeURIComponent(ids[index])}`, {
        version: record.version, values, managed: managedValues, formulas,
      });
      ui.toast('已保存', 'ok');
      await load();
      if (options.onChanged) {
        options.onChanged();
      }
    } catch (error) {
      ui.showError(error);
    }
  }

  backdrop.querySelector('#drawerEdit')?.addEventListener('click', async () => {
    if (editing) {
      return;
    }
    try {
      detail = await get(`/api/cases/${encodeURIComponent(ids[index])}`);
      editing = true;
      const editButton = backdrop.querySelector('#drawerEdit');
      if (editButton) {
        editButton.textContent = '编辑中';
      }
      renderEditor();
    } catch (error) {
      ui.showError(error);
    }
  });
  backdrop.querySelector('#drawerPrev').addEventListener('click', () => {
    if (index > 0) {
      index -= 1;
      load();
    }
  });
  backdrop.querySelector('#drawerNext').addEventListener('click', () => {
    if (index < ids.length - 1) {
      index += 1;
      load();
    }
  });
  const filter = ui.debounce(() => {
    if (!editing) {
      renderRows();
    }
  }, 180);
  backdrop.querySelector('#fieldSearch').addEventListener('input', filter);
  ['onlyFormula', 'fieldValueFilter', 'fieldTypeFilter'].forEach((id) => backdrop
    .querySelector(`#${id}`).addEventListener('change', () => { if (!editing) { renderRows(); } }));

  await load();
  return { close };
}
