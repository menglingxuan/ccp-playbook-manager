import * as api from '../api.js';
import * as ui from '../ui.js';
import { createFieldTable } from '../field-table.js';
import { fieldBadges } from '../field-badges.js';
import { bindValidationEditor, loadRules, validationEditorHtml } from '../validation-editor.js';
import { bindDefinitionBackup } from '../definition-backup.js';

const t = ui.t;

/** Built-in role that marks a managed column; such a column can never be the key field. */
const MANAGED_ROLE_ID = '30000000-0000-4000-8000-000000000002';

const state = {
  groups: [],
  groupId: null,
  baseId: null,
  base: null,
  options: {},
  fieldFormats: [],
  rules: [],
  productId: null,
  productFields: [],
  baseLocked: true,
  drawerLocked: true,
};

let baseTable = null;
let drawerTable = null;

const optionItems = (setId) => {
  const options = state.options || {};
  if (options.valueTypes && options.valueTypes.id === setId) {
    return options.valueTypes.items || [];
  }
  if (options.roles && options.roles.id === setId) {
    return options.roles.items || [];
  }
  return [];
};

const metaItem = (setId, id) => optionItems(setId).find((item) => item.id === id) || null;

const metaLabel = (setId, id) => {
  const item = metaItem(setId, id);
  if (!item) {
    return id || '—';
  }
  const refName = metaSetName(item.refSetId);
  // a linked custom value type already carries the set name, so the reference adds nothing
  const repeats = refName.toLowerCase() === String(item.label || '').toLowerCase();
  return refName && !repeats ? `${item.label} · ${refName}` : item.label;
};

/** Name of a meta set, used to describe an enumeration reference in the field editor. */
/** Values of a referenced set, cached per set id. */
const refSetValues = async (setId) => {
  state.refValues = state.refValues || {};
  if (!state.refValues[setId]) {
    try {
      const items = await api.get(`/api/meta/sets/${encodeURIComponent(setId)}/items`);
      state.refValues[setId] = items.filter((item) => item.enabled).map((item) => item.label).join('、');
    } catch (error) {
      state.refValues[setId] = '—';
    }
  }
  return state.refValues[setId];
};

const metaSetName = (setId) => {
  if (!setId) {
    return '';
  }
  const entry = (state.metaSets || []).find((row) => row.set.id === setId);
  return entry ? entry.set.name : setId;
};

// ------------------------------------------------------------ value formats

/** Formats offered for one value type, `null` when the type stores its raw text. */
const formatGroup = (valueTypeId) => (state.fieldFormats || [])
  .find((group) => group.type === valueTypeId) || null;

/** All formats of all types, flattened, for lookups by spec. */
const allFormats = () => (state.fieldFormats || []).flatMap((group) => group.formats || []);

/** One option label: the dictionary label, followed by its explanation when it has one. */
function optionText(item) {
  return item.note ? `${item.label} (${item.note})` : item.label;
}

/**
 * Label of a format spec: the dictionary label, or the pattern itself when the entry is gone.
 *
 * @param spec stored spec, may be blank
 */
function specLabel(spec) {
  const text = String(spec || '').trim();
  if (!text) {
    return '';
  }
  const entry = allFormats().find((item) => item.spec === text);
  if (entry) {
    return entry.label;
  }
  const at = text.indexOf('|');
  return at < 0 ? text : text.slice(at + 1);
}

/**
 * Label of the format a field is read with.
 *
 * <p>A field of a normalized type always has one: its own spec, or the default of its type when the
 * stored value is empty. Text and enumerated values have no format at all, which the tables render
 * as an empty cell (the same dash an empty remark shows).
 *
 * @param field field view, carrying {@code valueTypeId} and {@code format}
 */
function fieldFormatLabel(field) {
  const group = formatGroup(field.valueTypeId);
  return group ? specLabel(field.format || group.defaultSpec) : '';
}

/** Options of a format select: the formats of the type, the default one preselected. */
function formatOptionsHtml(valueTypeId, selected) {
  const group = formatGroup(valueTypeId);
  if (!group) {
    return '';
  }
  const formats = group.formats || [];
  const current = String(selected || group.defaultSpec || '');
  const options = formats.map((item) => `<option value="${ui.escapeHtml(item.spec)}"${
    item.spec === current ? ' selected' : ''}>${ui.escapeHtml(optionText(item))}</option>`).join('');
  // a spec the dictionary no longer offers stays selectable, so saving does not change it silently
  const extra = current && !formats.some((item) => item.spec === current)
    ? `<option value="${ui.escapeHtml(current)}" selected>${ui.escapeHtml(specLabel(current))}</option>`
    : '';
  return options + extra;
}

/**
 * Wires the format select of a field dialog to its value type select.
 *
 * <p>Every type that stores a normalized copy has a fixed format list and no "automatic" entry, so the
 * dialog always saves a concrete spec; switching the type preselects the default format of the new
 * type. Text and enumerated values hide the whole row, because they have no format.
 *
 * @param root     dialog root
 * @param idPrefix prefix of the dialog element ids
 * @param field    stored field, {@code null} when a field is added
 * @returns accessor of the chosen spec
 */
function bindFormatSelect(root, idPrefix, field) {
  const typeSelect = root.querySelector(`#${idPrefix}Type`);
  const select = root.querySelector(`#${idPrefix}Format`);
  const hint = root.querySelector(`#${idPrefix}FormatHint`);
  if (!typeSelect || !select) {
    return { value: () => '' };
  }
  const row = select.closest('.field');
  const sync = (keep) => {
    const group = formatGroup(typeSelect.value);
    if (row) {
      row.classList.toggle('hidden', !group);
    }
    if (!group) {
      select.innerHTML = '';
      hint.textContent = '';
      return;
    }
    select.innerHTML = formatOptionsHtml(typeSelect.value, keep);
    const chosen = allFormats().find((item) => item.spec === select.value);
    hint.textContent = chosen ? chosen.note || '' : '';
  };
  sync(field ? field.format : '');
  select.addEventListener('change', () => sync(select.value));
  // another type parses differently, so its default format is preselected instead
  typeSelect.addEventListener('change', () => sync(''));
  return { value: () => select.value };
}

// ------------------------------------------------------------------ rendering

function renderGroupTabs() {
  const host = ui.byId('groupTabs');
  if (!host) {
    return;
  }
  host.innerHTML = state.groups
    .map((group) => {
      const key = group.id || '';
      const active = key === (state.groupId || '') ? 'active' : '';
      const baseCount = group.baseProducts.length;
      const productCount = group.baseProducts.reduce((sum, base) => sum + base.productCount, 0);
      return `<button class="step ${active}" data-group="${ui.escapeHtml(key)}">
        ${ui.escapeHtml(groupLabel(group))}
        <span class="pg-info">${ui.escapeHtml(t('products.tab.summary', baseCount, productCount))}</span>
      </button>`;
    })
    .join('');
  host.querySelectorAll('button[data-group]').forEach((button) => {
    button.addEventListener('click', () => {
      if (button.dataset.group === (state.groupId || '')) {
        return;
      }
      state.groupId = button.dataset.group || null;
      state.baseId = null;
      state.base = null;
      renderGroupTabs();
      renderBaseList();
      renderBasePanel();
    });
  });
}

/** True when the base product only gathers products that define their own fields. */
function isStandalone(base) {
  return Boolean(base) && base.baseProduct.fieldMode === 'STANDALONE';
}

/** A group without an id collects the base products whose group value was removed from the dictionary. */
function groupLabel(group) {
  return group.id ? group.name : t('products.group.ungrouped');
}

function currentGroup() {
  return state.groups.find((group) => (group.id || '') === (state.groupId || '')) || null;
}

function renderBaseList() {
  const host = ui.byId('baseList');
  const group = currentGroup();
  if (!host) {
    return;
  }
  if (!state.groups.some((entry) => entry.id)) {
    // a freshly initialized tenant ships without any product group, so point at the dictionary
    host.innerHTML = `<div class="item muted">${ui.escapeHtml(t('products.sidebar.noGroup'))}</div>
      <div class="item"><a class="link-btn" href="/meta">${ui.escapeHtml(t('products.sidebar.openMeta'))}</a></div>`;
    return;
  }
  if (!group || !group.baseProducts.length) {
    host.innerHTML = `<div class="item muted">${ui.escapeHtml(t('products.sidebar.empty'))}</div>`;
    return;
  }
  host.innerHTML = group.baseProducts
    .map((base) => {
      const active = base.id === state.baseId ? 'active' : '';
      const mode = base.fieldMode === 'STANDALONE'
        ? ` · ${ui.escapeHtml(t('products.fieldMode.standalone'))}` : '';
      // the entry carries the name and the counts only; the alias is shown where it belongs
      return `<div class="item ${active}" data-base="${base.id}">
        <div class="item-id">${ui.escapeHtml(base.name)}</div>
        <div class="item-sub">${ui.escapeHtml(t('common.fields'))} ${base.fieldCount}${mode}
          · ${ui.escapeHtml(t('common.product'))} ${base.productCount}</div>
      </div>`;
    })
    .join('');
  host.querySelectorAll('.item[data-base]').forEach((node) => {
    node.addEventListener('click', () => selectBase(node.dataset.base));
  });
}

function applyLockUi() {
  const lockButton = ui.byId('btnLockBase');
  if (lockButton) {
    lockButton.disabled = !state.base;
    lockButton.setAttribute('aria-pressed', String(!state.baseLocked));
    lockButton.title = state.baseLocked ? t('products.lock.unlock') : t('products.lock.lock');
  }
  const editable = Boolean(state.base) && !state.baseLocked;
  const inheriting = Boolean(state.base) && !isStandalone(state.base);
  ui.byId('btnEditBase').disabled = !editable;
  ui.byId('btnDeleteBase').disabled = !editable;
  // the fields of a standalone base product are defined inside its products
  // comparing is read-only, so it only needs a selected base product, not an unlocked list
  ui.byId('btnCompareBase').disabled = !state.base;
  ui.byId('btnAddField').classList.toggle('hidden', !inheriting);
  ui.byId('btnQuickFields').classList.toggle('hidden', !inheriting);
  ui.byId('btnAddField').disabled = !editable || !inheriting;
  ui.byId('btnQuickFields').disabled = !editable || !inheriting;
  // the key field is chosen on the field list itself, so it needs an unlocked inheriting base
  ui.byId('btnKeyField').classList.toggle('hidden', !inheriting);
  ui.byId('btnKeyField').disabled = !editable || !inheriting;
  // a group without an id only collects base products whose group value is gone
  ui.byId('btnNewBase').disabled = !currentGroup()?.id;
}

function renderBasePanel() {
  const base = state.base;
  const placeholder = ui.byId('basePlaceholder');
  const table = ui.byId('baseFieldTable');
  const description = ui.byId('baseDescription');
  const standalone = isStandalone(base);

  ui.byId('productPanel').classList.toggle('hidden', !base);
  ui.byId('basePlaceholder').classList.toggle('hidden', Boolean(base));
  // a standalone base product defines no field, so the table gives way to its explanation
  table.classList.toggle('hidden', !base || standalone);
  ui.byId('baseStandaloneNote').classList.toggle('hidden', !standalone);
  applyLockUi();

  if (!base) {
    ui.byId('baseTitle').textContent = t('products.panel.placeholder.title');
    description.classList.add('hidden');
    description.textContent = '';
    baseTable.setFields([]);
    // with no product group at all the catalogue cannot start, so the hint names the first step
    const step = ui.byId('basePlaceholderStep');
    if (step) {
      step.textContent = state.groups.some((entry) => entry.id)
        ? '' : t('products.sidebar.noGroup');
    }
    return;
  }

  const summary = base.baseProduct;
  // the heading names the base product only; the group and the alias stay in the sidebar entry
  ui.byId('baseTitle').textContent = summary.name;
  const text = (summary.description || '').trim();
  description.textContent = text;
  description.title = text;
  description.classList.toggle('hidden', !text);

  baseTable.setLocked(state.baseLocked);
  baseTable.setFields(base.fields);
  renderProductRows();
}

function strictSwitch(product) {
  const on = product.strictMatch ? 'on' : '';
  const checked = product.strictMatch ? 'checked' : '';
  // a product holding a field created from a column without a header name stays strict
  const locked = Boolean(product.blankColumns);
  const hint = locked ? t('products.blank.strictLocked') : t('products.products.strictHint');
  return `<label class="switch ${on}${locked ? ' is-locked' : ''}" title="${ui.escapeHtml(hint)}">
      <input type="checkbox" data-act="strict" ${checked}${locked ? ' disabled' : ''} aria-label="${
    ui.escapeHtml(t('products.products.column.strict'))}">
      <span class="switch-track"><span class="switch-thumb"></span></span>
    </label>`;
}

function renderProductRows() {
  const host = ui.byId('productRows');
  const base = state.base;
  if (!host || !base) {
    return;
  }
  ui.byId('btnNewProduct').disabled = false;
  if (!base.products.length) {
    host.innerHTML = `<tr><td class="empty" colspan="7">${ui.escapeHtml(t('products.products.empty'))}</td></tr>`;
    return;
  }
  host.innerHTML = base.products
    .map((product) => `
      <tr data-product="${product.id}">
        <td>${ui.escapeHtml(product.name)}</td>
        <td>${product.nickName ? ui.escapeHtml(product.nickName)
    : '<span class="muted">—</span>'}</td>
        <td class="num">${product.fieldCount}</td>
        <td class="num">${product.caseCount}</td>
        <td>${product.definitionValid
    ? ui.statusBadge(product.status)
    : `<span class="badge fail" title="${ui.escapeHtml(t('products.products.invalidHint'))}">${
      ui.escapeHtml(t('products.products.invalidBadge'))}</span>`}</td>
        <td class="col-switch">${strictSwitch(product)}</td>
        <td>
          <div class="row-actions">
            ${ui.iconButton('list', t('products.btn.productFields'), 'sm', 'data-act="open"')}
            ${ui.iconButton('edit', t('common.edit'), 'sm', 'data-act="rename"')}
            ${ui.iconButton('trash', t('common.delete'), 'sm danger', 'data-act="delete"')}
          </div>
        </td>
      </tr>`)
    .join('');
  host.querySelectorAll('tr[data-product]').forEach((row) => {
    const product = base.products.find((item) => item.id === row.dataset.product);
    row.querySelectorAll('button[data-act]').forEach((button) => {
      button.addEventListener('click', () => {
        const act = button.dataset.act;
        if (act === 'open') {
          openProductDrawer(product.id);
        } else if (act === 'rename') {
          openProductEditor(product);
        } else {
          deleteProduct(product);
        }
      });
    });
    const toggle = row.querySelector('input[data-act="strict"]');
    toggle?.addEventListener('change', () => toggleStrictMode(product, toggle));
  });
}

/** Persists the strict matching switch without touching name or description. */
async function toggleStrictMode(product, input) {
  const target = input.checked;
  input.closest('.switch')?.classList.toggle('on', target);
  try {
    const response = await api.patch(`/api/catalog/products/${product.id}`, { strictMatch: target });
    const updated = response.product || { strictMatch: target };
    product.strictMatch = updated.strictMatch;
    product.definitionValid = updated.definitionValid;
    renderProductRows();
    if (state.productId === product.id && drawerTable) {
      drawerTable.setDuplicateSeverity(product.strictMatch ? 'warn' : 'error');
    }
    ui.toast(t(target ? 'products.toast.strictOn' : 'products.toast.strictOff'), 'ok');
  } catch (error) {
    input.checked = !target;
    input.closest('.switch')?.classList.toggle('on', !target);
    ui.showError(error);
  }
}

// ------------------------------------------------------------------- loading

async function loadGroups() {
  state.groups = await api.get('/api/catalog');
  if (!state.groups.some((group) => (group.id || '') === (state.groupId || ''))) {
    const first = state.groups.find((group) => group.id);
    state.groupId = first ? first.id : null;
  }
  renderGroupTabs();
  renderBaseList();
}

async function loadBase(baseId) {
  state.baseId = baseId;
  state.base = baseId ? await api.get(`/api/catalog/base-products/${baseId}`) : null;
  // a standalone base product never defines fields, so it opens locked like any other filled
  // definition; an empty inheriting list has nothing to protect and opens unlocked so the first
  // field can be added without an extra click
  const standalone = state.base?.baseProduct?.fieldMode === 'STANDALONE';
  state.baseLocked = standalone || (state.base?.fields?.length || 0) > 0;
  renderBaseList();
  renderBasePanel();
}

async function selectBase(baseId) {
  try {
    await loadBase(baseId);
  } catch (error) {
    ui.showError(error);
  }
}

async function refreshBase(baseId) {
  await loadGroups();
  await loadBase(baseId);
}

/** Reloads the base product but keeps the current edit lock state. */
async function refreshBaseKeepingLock(baseId) {
  const locked = state.baseLocked;
  await refreshBase(baseId);
  state.baseLocked = locked;
  baseTable.setLocked(locked);
  applyLockUi();
}

async function refreshAll() {
  try {
    await loadGroups();
    const exists = (currentGroup()?.baseProducts || []).some((base) => base.id === state.baseId);
    await loadBase(exists ? state.baseId : null);
  } catch (error) {
    ui.showError(error);
  }
}

// -------------------------------------------------------------- base editing

function openBaseEditor() {
  if (!currentGroup()?.id) {
    ui.toast(t('products.toast.groupRequired'), 'error');
    return;
  }
  openBaseEditorModal();
}

function openBaseEditorModal() {
  const modal = ui.openModal(t('products.btn.newBase'), `
    <div class="params">
      <div class="field">
        <label>${ui.escapeHtml(t('products.form.displayName'))}</label>
        <input id="baseName" type="text" placeholder="Interest Rate Swap">
        <div class="hint">${ui.escapeHtml(t('products.form.nameHint'))}</div>
      </div>
      <div class="field">
        <label>${ui.escapeHtml(t('products.form.nickName'))}</label>
        <input id="baseNick" type="text" placeholder="${ui.escapeHtml(t('products.form.optionalHint'))}">
        <div class="hint">${ui.escapeHtml(t('products.form.nickNameHint'))}</div>
      </div>
      <div class="field">
        <label>${ui.escapeHtml(t('products.form.fieldMode'))}</label>
        <select id="baseMode">
          <option value="INHERIT">${ui.escapeHtml(t('products.fieldMode.inherit'))}</option>
          <option value="STANDALONE">${ui.escapeHtml(t('products.fieldMode.standalone'))}</option>
        </select>
        <div class="hint">${ui.escapeHtml(t('products.form.fieldModeHint'))}</div>
      </div>
    </div>
    <div class="field" style="margin-bottom:12px">
      <label>${ui.escapeHtml(t('products.form.description'))}</label>
      <input id="baseDesc" type="text" placeholder="${ui.escapeHtml(t('products.form.optionalHint'))}">
    </div>`,
  `<button class="tool-btn" id="baseCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="baseSave">${ui.escapeHtml(t('common.add'))}</button>`);

  const modeSelect = modal.root.querySelector('#baseMode');
  modal.root.querySelector('#baseCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#baseSave').addEventListener('click', async () => {
    const name = modal.root.querySelector('#baseName').value.trim();
    if (!name) {
      ui.toast(t('products.toast.baseNameRequired'), 'error');
      return;
    }
    try {
      const created = await api.post(
        `/api/catalog/groups/${encodeURIComponent(state.groupId)}/base-products`,
        {
          name,
          nickName: modal.root.querySelector('#baseNick').value.trim() || null,
          description: modal.root.querySelector('#baseDesc').value.trim() || null,
          fieldMode: modeSelect.value,
        },
      );
      modal.close();
      ui.toast(t('products.toast.baseCreated', created.name), 'ok');
      await loadGroups();
      await loadBase(created.id);
    } catch (error) {
      ui.showError(error);
    }
  });
}

function openBaseMetaEditor() {
  const base = state.base;
  if (!base) {
    return;
  }
  if (state.baseLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  const summary = base.baseProduct;
  const modal = ui.openModal(t('products.btn.editBase'), `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('products.form.displayName'))}</label>
        <input id="ebName" type="text" value="${ui.escapeHtml(summary.name)}">
        <div class="hint">${ui.escapeHtml(t('products.form.nameHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.nickName'))}</label>
        <input id="ebNick" type="text" value="${ui.escapeHtml(summary.nickName || '')}" placeholder="${
  ui.escapeHtml(t('products.form.optionalHint'))}">
        <div class="hint">${ui.escapeHtml(t('products.form.nickNameHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.sortOrder'))}</label>
        <input id="ebOrder" type="number" min="1" value="${summary.sortOrder}"></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.fieldMode'))}</label>
        <input type="text" value="${ui.escapeHtml(summary.fieldMode === 'STANDALONE'
    ? t('products.fieldMode.standalone') : t('products.fieldMode.inherit'))}" disabled>
        <div class="hint">${ui.escapeHtml(t('products.form.fieldModeLockedHint'))}</div></div>
    </div>
    <div class="field"><label>${ui.escapeHtml(t('products.form.description'))}</label>
      <input id="ebDesc" type="text" value="${ui.escapeHtml(summary.description || '')}"></div>`,
  `<button class="tool-btn" id="ebCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="ebSave">${ui.escapeHtml(t('common.save'))}</button>`);
  modal.root.querySelector('#ebCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#ebSave').addEventListener('click', async () => {
    try {
      await api.patch(`/api/catalog/base-products/${summary.id}`, {
        name: modal.root.querySelector('#ebName').value.trim(),
        nickName: modal.root.querySelector('#ebNick').value.trim() || null,
        description: modal.root.querySelector('#ebDesc').value.trim() || null,
        sortOrder: Number(modal.root.querySelector('#ebOrder').value) || summary.sortOrder,
      });
      modal.close();
      ui.toast(t('products.toast.baseSaved'), 'ok');
      await refreshBase(summary.id);
    } catch (error) {
      ui.showError(error);
    }
  });
}

/**
 * Chooses the key column of a definition.
 *
 * <p>The key is a definition attribute only: it names the column that identifies a case, which the
 * clone naming template and the case list title read. It has no relation to any database key, and
 * the add / edit field dialogs never touch it.
 */
function openKeyFieldDialog({ kind, ownerId, fields, onSaved }) {
  const candidates = (fields || [])
    .filter((field) => field.valueType === 'TEXT' && field.roleId !== MANAGED_ROLE_ID);
  if (!candidates.length) {
    ui.toast(t('products.key.noCandidate'), 'warn');
    return;
  }
  const current = candidates.find((field) => field.keyField);
  const url = kind === 'BASE'
    ? `/api/catalog/base-products/${ownerId}/key-field`
    : `/api/catalog/products/${ownerId}/key-field`;
  const option = (value, label) => `
    <label class="key-opt">
      <input type="radio" name="keyPick" value="${ui.escapeHtml(value)}"${
  (current ? current.id : '') === value ? ' checked' : ''}>
      <span class="key-opt-name">${label}</span>
    </label>`;
  const body = `
    <div class="params">
      <div class="field">
        <label>${ui.escapeHtml(t('products.key.label'))}</label>
        <div class="key-list">
          ${option('', ui.escapeHtml(t('products.key.none')))}
          ${candidates.map((field) => option(field.id,
    `${ui.escapeHtml(field.header)}<span class="key-opt-meta">${
      ui.escapeHtml(field.valueTypeLabel)}</span>`)).join('')}
        </div>
        <div class="hint">${ui.escapeHtml(t('products.key.hint'))}</div>
      </div>
    </div>`;
  const modal = ui.openModal(t('products.key.title'), body,
    `<button class="tool-btn" id="kfCancel">${ui.escapeHtml(t('common.cancel'))}</button>
     <button class="tool-btn primary" id="kfSave">${ui.escapeHtml(t('common.save'))}</button>`,
    { compact: true });
  modal.root.querySelector('#kfCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#kfSave').addEventListener('click', async () => {
    const picked = modal.root.querySelector('input[name="keyPick"]:checked');
    try {
      await api.put(url, { fieldId: picked && picked.value ? picked.value : null });
      modal.close();
      ui.toast(picked && picked.value ? t('products.key.saved') : t('products.key.cleared'), 'ok');
      await onSaved();
    } catch (error) {
      ui.showError(error);
    }
  });
}

async function deleteBase() {
  const base = state.base;
  if (!base) {
    return;
  }
  if (state.baseLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  const summary = base.baseProduct;
  if (!window.confirm(t('products.confirm.deleteBase', summary.name))) {
    return;
  }
  try {
    await api.del(`/api/catalog/base-products/${summary.id}`);
    ui.toast(t('products.toast.baseDeleted'), 'ok');
    state.baseId = null;
    state.base = null;
    await refreshAll();
  } catch (error) {
    ui.showError(error);
  }
}

// ------------------------------------------------------------- base fields

/** Tag selector rendered as directly clickable pills; the active ones use the accent style. */
function tagSelector(selected) {
  const chips = (state.options.tags || [])
    .map((item) => {
      const on = selected.includes(item.id) ? 'on' : '';
      return `<button type="button" class="tag-pill ${on}" data-tag="${ui.escapeHtml(item.id)}"
        aria-pressed="${selected.includes(item.id) ? 'true' : 'false'}">${ui.escapeHtml(item.label)}</button>`;
    })
    .join('');
  return `<div class="tag-pills" id="ffTags">${chips || `<span class="muted">${ui.escapeHtml(t('common.none'))}</span>`}</div>`;
}

function readSelectedTags(root) {
  return [...root.querySelectorAll('#ffTags .tag-pill.on')].map((pill) => pill.dataset.tag);
}

function bindTagPills(root) {
  root.querySelectorAll('#ffTags .tag-pill').forEach((pill) => {
    pill.addEventListener('click', () => {
      if (pill.disabled) {
        return;
      }
      const on = pill.classList.toggle('on');
      pill.setAttribute('aria-pressed', String(on));
    });
  });
}

/** True when another field already uses the given order inside the list. */
function orderTaken(fields, order, selfId) {
  const value = Number(order);
  return (fields || []).some((item) => Number(item.sortOrder) === value && item.id !== selfId);
}

function openFieldEditor(field) {
  const base = state.base;
  if (!base) {
    return;
  }
  if (state.baseLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  const editing = Boolean(field);
  const tags = field ? field.tags : [];
  const modal = ui.openModal(editing ? `${t('common.edit')} · ${field.header}` : t('products.form.newField'), `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('products.form.header'))}</label>
        <input id="ffHeader" type="text" value="${editing ? ui.escapeHtml(field.header) : ''}"></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.valueType'))}</label>
        <select id="ffType">
          ${(state.options.valueTypes.items || []).map((item) => `<option value="${ui.escapeHtml(item.id)}"
            ${editing && field.valueTypeId === item.id ? 'selected' : ''}>${ui.escapeHtml(item.label)}</option>`).join('')}
        </select>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.format'))}</label>
        <select id="ffFormat"></select>
        <div class="hint" id="ffFormatHint"></div>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.role'))}</label>
        <select id="ffRole">
          ${(state.options.roles.items || []).map((item) => `<option value="${ui.escapeHtml(item.id)}"
            ${editing && field.roleId === item.id ? 'selected' : ''}>${ui.escapeHtml(item.label)}</option>`).join('')}
        </select>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.required'))}</label>
        <select id="ffRequired">
          <option value="false" ${editing && field.required ? '' : 'selected'}>${ui.escapeHtml(t('common.optional'))}</option>
          <option value="true" ${editing && field.required ? 'selected' : ''}>${ui.escapeHtml(t('common.required'))}</option>
        </select>
        ${editing && !field.required
    ? `<div class="hint">${ui.escapeHtml(t('products.form.requiredTightenHint'))}</div>` : ''}
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.aliases'))}</label>
        <input id="ffAliases" type="text" value="${editing ? ui.escapeHtml(field.aliases.join(', ')) : ''}"></div>
      ${editing ? `<div class="field"><label>${ui.escapeHtml(t('products.form.order'))}</label>
        <input id="ffOrder" type="number" min="1" value="${field.sortOrder}"></div>` : ''}
    </div>
    ${editing ? `<div class="field" style="margin-bottom:10px">
      <label>${ui.escapeHtml(t('products.form.tags'))}</label>${tagSelector(tags)}</div>` : ''}
    <div class="field"><label>${ui.escapeHtml(t('products.form.remark'))}</label>
      <textarea id="ffRemark" rows="2" placeholder="${ui.escapeHtml(t('products.form.remarkHint'))}">${
  editing ? ui.escapeHtml(field.remark || '') : ''}</textarea></div>
    ${validationEditorHtml('ff', {
    value: editing ? field.validationExpr : '',
    rules: state.rules,
  })}
    <div class="hint" id="ffHint"></div>`,
  `<button class="tool-btn" id="ffCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="ffSave">${ui.escapeHtml(t('common.save'))}</button>`);

  const validation = bindValidationEditor(modal.root, 'ff');

  const typeSelect = modal.root.querySelector('#ffType');
  const hint = modal.root.querySelector('#ffHint');
  const format = bindFormatSelect(modal.root, 'ff', editing ? field : null);
  const syncHint = async () => {
    const item = metaItem((state.options.valueTypes || {}).id, typeSelect.value);
    if (!item || !item.refSetId) {
      hint.textContent = t('products.form.headerHint');
      return;
    }
    const values = await refSetValues(item.refSetId);
    hint.textContent = t('products.form.refHint', metaSetName(item.refSetId), values || '—');
  };
  typeSelect.addEventListener('change', syncHint);
  syncHint();

  bindTagPills(modal.root);

  modal.root.querySelector('#ffCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#ffSave').addEventListener('click', async () => {
    const header = modal.root.querySelector('#ffHeader').value.trim();
    if (!header) {
      ui.toast(t('products.toast.headerRequired'), 'error');
      return;
    }
    // the position and the tags belong to the stored field only: a new field is appended untagged
    const order = editing ? (Number(modal.root.querySelector('#ffOrder').value) || null) : null;
    if (editing && order !== null && orderTaken(base.fields, order, field.id)) {
      ui.toast(t('products.toast.orderTaken', order), 'error');
      return;
    }
    const payload = {
      fieldKey: editing ? field.fieldKey : null,
      header,
      displayName: editing ? field.displayName : header,
      aliases: modal.root.querySelector('#ffAliases').value.split(',')
        .map((alias) => alias.trim()).filter(Boolean),
      valueTypeId: typeSelect.value,
      format: format.value(),
      roleId: modal.root.querySelector('#ffRole').value,
      tags: editing ? readSelectedTags(modal.root) : [],
      required: modal.root.querySelector('#ffRequired').value === 'true',
      remark: modal.root.querySelector('#ffRemark').value.trim() || null,
      sortOrder: order,
      validationExpr: validation.expression(),
    };
    if (!(await validation.validate())) {
      ui.toast(t('validation.toast.invalidExpr'), 'error');
      return;
    }
    try {
      if (editing) {
        await api.patch(`/api/catalog/base-products/${base.baseProduct.id}/fields/${field.id}`, payload);
      } else {
        await api.post(`/api/catalog/base-products/${base.baseProduct.id}/fields`, payload);
      }
      modal.close();
      ui.toast(t('products.toast.fieldSaved'), 'ok');
      await refreshBaseKeepingLock(base.baseProduct.id);
    } catch (error) {
      ui.showError(error);
    }
  });
}

async function deleteBaseField(field) {
  const base = state.base;
  if (!base) {
    return;
  }
  if (state.baseLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  if (!window.confirm(t('products.confirm.deleteField', field.header))) {
    return;
  }
  try {
    const result = await api.del(`/api/catalog/base-products/${base.baseProduct.id}/fields/${field.id}`);
    ui.toast(t('products.toast.fieldDeleted', result.removedProductFields), 'ok');
    await refreshBaseKeepingLock(base.baseProduct.id);
  } catch (error) {
    ui.showError(error);
  }
}

async function reorderBaseFields(fieldIds) {
  const base = state.base;
  if (!base) {
    return;
  }
  try {
    await api.post(`/api/catalog/base-products/${base.baseProduct.id}/fields/reorder`, { fieldIds });
    await refreshBaseKeepingLock(base.baseProduct.id);
  } catch (error) {
    ui.showError(error);
    await refreshBaseKeepingLock(base.baseProduct.id);
  }
}

// ------------------------------------------------------------------ products

function openProductCreator() {
  const base = state.base;
  if (!base) {
    return;
  }
  const modal = ui.openModal(t('products.btn.newProduct'), `
    <div class="hint" style="margin-bottom:10px">${ui.escapeHtml(base.baseProduct.name)}</div>
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('common.name'))}</label>
        <input id="prName" type="text">
        <div class="hint">${ui.escapeHtml(t('products.form.productNameHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.nickName'))}</label>
        <input id="prNick" type="text">
        <div class="hint">${ui.escapeHtml(t('products.form.productNickNameHint'))}</div></div>
    </div>
    <div class="field"><label>${ui.escapeHtml(t('products.form.description'))}</label>
      <input id="prDesc" type="text" placeholder="${ui.escapeHtml(t('products.form.optionalHint'))}">
    </div>
    <div class="panel-note">${ui.escapeHtml(t('products.form.newProductHint', base.fields.length))}</div>`,
  `<button class="tool-btn" id="prCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="prSave">${ui.escapeHtml(t('common.add'))}</button>`);

  modal.root.querySelector('#prCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#prSave').addEventListener('click', async () => {
    const name = modal.root.querySelector('#prName').value.trim();
    if (!name) {
      ui.toast(t('products.toast.productNameRequired'), 'error');
      return;
    }
    try {
      const created = await api.post(`/api/catalog/base-products/${base.baseProduct.id}/products`, {
        name,
        nickName: modal.root.querySelector('#prNick').value.trim() || null,
        description: modal.root.querySelector('#prDesc').value.trim() || null,
        excludedFieldKeys: [],
      });
      modal.close();
      ui.toast(t('products.toast.productCreated', created.name), 'ok');
      await refreshBaseKeepingLock(base.baseProduct.id);
    } catch (error) {
      ui.showError(error);
    }
  });
}

function openProductEditor(product) {
  const modal = ui.openModal(`${t('common.edit')} · ${product.name}`, `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('common.name'))}</label>
        <input id="peName" type="text" value="${ui.escapeHtml(product.name)}">
        <div class="hint">${ui.escapeHtml(t('products.form.productNameHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.nickName'))}</label>
        <input id="peNick" type="text" value="${ui.escapeHtml(product.nickName || '')}">
        <div class="hint">${ui.escapeHtml(t('products.form.productNickNameHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.strict'))}</label>
        <label class="switch ${product.strictMatch ? 'on' : ''}${
    product.blankColumns ? ' is-locked' : ''}">
          <input type="checkbox" id="peStrict" ${product.strictMatch ? 'checked' : ''}${
    product.blankColumns ? ' disabled' : ''}>
          <span class="switch-track"><span class="switch-thumb"></span></span>
          <span class="switch-label">${ui.escapeHtml(product.strictMatch
    ? t('products.form.strictOn') : t('products.form.strictOff'))}</span>
        </label>
        <div class="hint">${ui.escapeHtml(product.blankColumns
    ? t('products.blank.strictLocked') : t('products.form.strictHint'))}</div>
      </div>
    </div>
    <div class="field"><label>${ui.escapeHtml(t('products.form.description'))}</label>
      <input id="peDesc" type="text" value="${ui.escapeHtml(product.description || '')}"></div>`,
  `<button class="tool-btn" id="peCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="peSave">${ui.escapeHtml(t('common.save'))}</button>`);
  const strictInput = modal.root.querySelector('#peStrict');
  const strictLabel = modal.root.querySelector('.switch-label');
  strictInput.addEventListener('change', () => {
    strictInput.closest('.switch').classList.toggle('on', strictInput.checked);
    strictLabel.textContent = strictInput.checked ? t('products.form.strictOn') : t('products.form.strictOff');
  });
  modal.root.querySelector('#peCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#peSave').addEventListener('click', async () => {
    try {
      await api.patch(`/api/catalog/products/${product.id}`, {
        name: modal.root.querySelector('#peName').value.trim(),
        nickName: modal.root.querySelector('#peNick').value.trim() || null,
        description: modal.root.querySelector('#peDesc').value.trim() || null,
        strictMatch: strictInput.checked,
      });
      modal.close();
      ui.toast(t('products.toast.productSaved'), 'ok');
      await refreshBaseKeepingLock(state.baseId);
    } catch (error) {
      ui.showError(error);
    }
  });
}

async function deleteProduct(product) {
  if (!window.confirm(t('products.confirm.deleteProduct', product.name))) {
    return;
  }
  try {
    await api.del(`/api/catalog/products/${product.id}`);
    ui.toast(t('products.toast.productDeleted'), 'ok');
    if (state.productId === product.id) {
      closeDrawer();
    }
    await refreshBaseKeepingLock(state.baseId);
  } catch (error) {
    ui.showError(error);
  }
}

// ------------------------------------------------------------- product drawer

function closeDrawer() {
  const host = ui.byId('productDrawer');
  if (host) {
    host.remove();
  }
  state.productId = null;
  state.productFields = [];
  drawerTable = null;
}

function lockButtonHtml(locked) {
  return `<button class="icon-btn" id="pdLock" aria-pressed="${locked ? 'false' : 'true'}" title="${ui.escapeHtml(locked ? t('products.lock.unlock') : t('products.lock.lock'))}">
      <svg class="ico lock-on" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor"
           stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M4.6 7.2V5.4a3.4 3.4 0 0 1 6.8 0v1.8M3.6 7.2h8.8v5.4a1 1 0 0 1-1 1H4.6a1 1 0 0 1-1-1V7.2z"></path>
      </svg>
      <svg class="ico lock-off" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor"
           stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M4.6 7.2V5.4a3.4 3.4 0 0 1 6.6-1.1M3.6 7.2h8.8v5.4a1 1 0 0 1-1 1H4.6a1 1 0 0 1-1-1V7.2z"></path>
      </svg>
    </button>`;
}

async function openProductDrawer(productId) {
  state.productId = productId;
  const detail = await api.get(`/api/catalog/products/${productId}`);
  renderDrawer(detail);
}

function renderDrawer(detail) {
  closeDrawer();
  state.productId = detail.product.id;
  state.productFields = detail.fields || [];
  // same rule as the base product list: an empty field list opens unlocked, a filled one stays locked
  state.drawerLocked = state.productFields.length > 0;
  const product = detail.product;
  // a standalone base product leaves the complete definition to each of its products
  const standalone = isStandalone(state.base);
  const overlay = document.createElement('div');
  overlay.className = 'drawer-backdrop';
  overlay.id = 'productDrawer';
  overlay.innerHTML = `
    <div class="drawer wide" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div class="panel-title-block">
          <h3>${ui.escapeHtml(product.name)}${
  product.nickName ? ` · ${ui.escapeHtml(product.nickName)}` : ''}</h3>
          <div class="panel-sub">${ui.escapeHtml(t('common.fields'))} ${product.fieldCount}
            · ${ui.escapeHtml(t('common.cases'))} ${product.caseCount}${
  product.definitionValid ? '' : ` · <span class="badge fail">${ui.escapeHtml(
    t('products.products.invalidBadge'))}</span>`}</div>
        </div>
        <button class="modal-close" aria-label="${ui.escapeHtml(t('common.close'))}">×</button>
      </div>
      <div class="drawer-body">
        <div class="drawer-hint">
          <div class="hint">${ui.escapeHtml(standalone
    ? t('products.drawer.ownedHint') : t('products.drawer.inheritHint'))}</div>
          <div class="row-actions">
            <button class="icon-btn" id="pdCompare" title="${ui.escapeHtml(t('products.btn.compare'))}">
              <svg class="ico" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor"
                   stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M2.6 4.4h5.2v5.2H2.6zM8.2 6.4h5.2v5.2H8.2z"></path>
              </svg>
            </button>
            ${lockButtonHtml(state.drawerLocked)}
            ${standalone ? `<button class="icon-btn key" id="pdKeyField"
                title="${ui.escapeHtml(t('products.btn.keyField'))}"
                aria-label="${ui.escapeHtml(t('products.btn.keyField'))}">
              ${ui.icon('key')}
            </button>
            <button class="icon-btn primary" id="pdAddField"
                title="${ui.escapeHtml(t('products.btn.productAddField'))}">
              <svg class="ico" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor"
                   stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
                <path d="M8 3v10M3 8h10"></path>
              </svg>
            </button>
            <button class="icon-btn primary" id="pdQuickFields"
                title="${ui.escapeHtml(t('products.btn.productQuickFields'))}">
              ${ui.icon('quick-field')}
            </button>` : `<button class="icon-btn" id="pdSync"
                title="${ui.escapeHtml(t('products.drawer.syncHint'))}">
              <svg class="ico" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor"
                   stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M13.2 8a5.2 5.2 0 1 1-1.6-3.7M13.2 2.4V5.2h-2.8"></path>
              </svg>
            </button>`}
          </div>
        </div>
        <div id="productFieldTable">
          <div class="filters-bar">
            <div class="filter-input">
              <svg class="ico" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor"
                   stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <circle cx="7" cy="7" r="4.5"></circle>
                <path d="M10.4 10.4L13.6 13.6"></path>
              </svg>
              <input type="search" data-ft="search" autocomplete="off"
                     placeholder="${ui.escapeHtml(t('products.field.searchPlaceholder'))}">
            </div>
            <select data-ft="type" aria-label="value type"></select>
            <select data-ft="role" aria-label="role"></select>
            <select data-ft="tag" aria-label="tag"></select>
            ${ui.iconButton('help', t('products.field.syntax.title'), 'sm', 'data-ft="help"')}
            <button class="icon-btn sm" data-ft="reset" title="${ui.escapeHtml(t('common.reset'))}">
              <svg class="ico" width="13" height="13" viewBox="0 0 16 16" fill="none" stroke="currentColor"
                   stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M2.8 8a5.2 5.2 0 1 0 1.6-3.7M2.8 2.4V5.2h2.8"></path>
              </svg>
            </button>
            <span class="filters-count" data-ft="count"></span>
          </div>
          <div class="notice-bar hidden" data-ft="notice"></div>
          <div class="filters" data-ft="chips"></div>
          <div class="table-wrap">
            <table class="table-dense field-table">
              <thead><tr data-ft="head"></tr></thead>
              <tbody data-ft="body"></tbody>
            </table>
          </div>
        </div>
      </div>
    </div>`;
  document.body.appendChild(overlay);

  overlay.querySelector('.modal-close').addEventListener('click', closeDrawer);
  overlay.addEventListener('click', (event) => {
    if (event.target === overlay) {
      closeDrawer();
    }
  });

  const lockButton = overlay.querySelector('#pdLock');
  lockButton.addEventListener('click', () => {
    state.drawerLocked = !state.drawerLocked;
    lockButton.setAttribute('aria-pressed', String(!state.drawerLocked));
    lockButton.title = state.drawerLocked ? t('products.lock.unlock') : t('products.lock.lock');
    drawerTable.setLocked(state.drawerLocked);
    // the key field is a definition change, so it follows the same lock as add and delete
    const keyButton = overlay.querySelector('#pdKeyField');
    if (keyButton) {
      keyButton.disabled = state.drawerLocked;
    }
  });
  const syncButton = overlay.querySelector('#pdSync');
  if (syncButton) {
    syncButton.addEventListener('click', async () => {
      if (state.drawerLocked) {
        ui.toast(t('products.lock.actionHint'), 'error');
        return;
      }
      try {
        await api.post(`/api/catalog/products/${product.id}/sync`, { addMissing: true });
        ui.toast(t('products.toast.synced'), 'ok');
        await refreshDrawerKeepingLock(product.id);
        await refreshBaseKeepingLock(state.baseId);
      } catch (error) {
        ui.showError(error);
      }
    });
  }
  overlay.querySelector('#pdCompare').addEventListener('click', () => {
    openFieldCompare({ type: 'PRODUCT', id: product.id });
  });
  const addFieldButton = overlay.querySelector('#pdAddField');
  if (addFieldButton) {
    addFieldButton.addEventListener('click', () => openOwnedFieldEditor(product, null));
  }
  const keyFieldButton = overlay.querySelector('#pdKeyField');
  if (keyFieldButton) {
    keyFieldButton.disabled = state.drawerLocked;
    keyFieldButton.addEventListener('click', () => {
      if (state.drawerLocked) {
        ui.toast(t('products.lock.actionHint'), 'error');
        return;
      }
      openKeyFieldDialog({
        kind: 'PRODUCT',
        ownerId: product.id,
        fields: state.productFields,
        onSaved: () => refreshDrawerKeepingLock(product.id),
      });
    });
  }
  const quickFieldsButton = overlay.querySelector('#pdQuickFields');
  if (quickFieldsButton) {
    quickFieldsButton.addEventListener('click', () => openQuickFields({ kind: 'PRODUCT', id: product.id }));
  }

  drawerTable = createFieldTable({
    root: overlay.querySelector('#productFieldTable'),
    // an owned field has no position in a base product, so the parent number is meaningless
    showBaseOrder: !standalone,
    locked: state.drawerLocked,
    duplicateSeverity: product.strictMatch ? 'warn' : 'error',
    onEdit: (field) => (field.baseFieldId
      ? openProductFieldEditor(product, field) : openOwnedFieldEditor(product, field)),
    onDelete: (field) => removeProductField(product, field),
    onReorder: (fieldIds) => reorderProductFields(product.id, fieldIds),
    onLockedAction: () => ui.toast(t('products.lock.actionHint'), 'error'),
    setName: metaSetName,
  formatLabel: fieldFormatLabel,
  });
  drawerTable.setOptions(state.options);
  drawerTable.setFields(detail.fields);
}

/** Marks the drawer as editable, keeping the freshly rendered table in sync. */
function unlockDrawer() {
  state.drawerLocked = false;
  const lock = ui.byId('pdLock');
  if (lock) {
    lock.setAttribute('aria-pressed', 'true');
    lock.title = t('products.lock.lock');
  }
  if (drawerTable) {
    drawerTable.setLocked(false);
  }
}

/** Reloads the product detail and restores the previous edit lock state. */
async function refreshDrawerKeepingLock(productId) {
  const locked = state.drawerLocked;
  const detail = await api.get(`/api/catalog/products/${productId}`);
  renderDrawer(detail);
  if (locked) {
    if (drawerTable) {
      drawerTable.setLocked(true);
    }
  } else {
    unlockDrawer();
  }
}

/**
 * Editor of a field the product defines itself: unlike an inherited copy, the complete definition
 * (header, aliases, value type and role) belongs to the product.
 *
 * @param product owning product
 * @param field   stored field, {@code null} when a new one is defined
 */
function openOwnedFieldEditor(product, field) {
  if (state.drawerLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  const editing = Boolean(field);
  const tags = field ? field.tags : [];
  const modal = ui.openModal(editing ? `${t('common.edit')} · ${field.header}`
    : t('products.btn.productAddField'), `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('products.form.header'))}</label>
        <input id="ofHeader" type="text" value="${editing ? ui.escapeHtml(field.header) : ''}"></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.valueType'))}</label>
        <select id="ofType">
          ${(state.options.valueTypes.items || []).map((item) => `<option value="${ui.escapeHtml(item.id)}"
            ${editing && field.valueTypeId === item.id ? 'selected' : ''}>${ui.escapeHtml(item.label)}</option>`).join('')}
        </select>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.format'))}</label>
        <select id="ofFormat"></select>
        <div class="hint" id="ofFormatHint"></div>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.role'))}</label>
        <select id="ofRole">
          ${(state.options.roles.items || []).map((item) => `<option value="${ui.escapeHtml(item.id)}"
            ${editing && field.roleId === item.id ? 'selected' : ''}>${ui.escapeHtml(item.label)}</option>`).join('')}
        </select>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.required'))}</label>
        <select id="ofRequired">
          <option value="false" ${editing && field.required ? '' : 'selected'}>${ui.escapeHtml(t('common.optional'))}</option>
          <option value="true" ${editing && field.required ? 'selected' : ''}>${ui.escapeHtml(t('common.required'))}</option>
        </select>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.aliases'))}</label>
        <input id="ofAliases" type="text" value="${editing ? ui.escapeHtml(field.aliases.join(', ')) : ''}"></div>
      ${editing ? `<div class="field"><label>${ui.escapeHtml(t('products.form.order'))}</label>
        <input id="ofOrder" type="number" min="1" value="${field.sortOrder}"></div>` : ''}
    </div>
    ${editing ? `<div class="field" style="margin-bottom:10px">
      <label>${ui.escapeHtml(t('products.form.tags'))}</label>${tagSelector(tags)}</div>` : ''}
    <div class="field"><label>${ui.escapeHtml(t('products.form.remark'))}</label>
      <textarea id="ofRemark" rows="2" placeholder="${ui.escapeHtml(t('products.form.remarkHint'))}">${
  editing ? ui.escapeHtml(field.remark || '') : ''}</textarea></div>
    ${validationEditorHtml('of', { value: editing ? field.validationExpr : '', rules: state.rules })}
    <div class="hint" id="ofHint"></div>`,
  `<button class="tool-btn" id="ofCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="ofSave">${ui.escapeHtml(t('common.save'))}</button>`);
  const validation = bindValidationEditor(modal.root, 'of');
  bindTagPills(modal.root);

  const typeSelect = modal.root.querySelector('#ofType');
  const hint = modal.root.querySelector('#ofHint');
  const format = bindFormatSelect(modal.root, 'of', editing ? field : null);
  const syncHint = async () => {
    const item = metaItem((state.options.valueTypes || {}).id, typeSelect.value);
    if (!item || !item.refSetId) {
      hint.textContent = t('products.form.headerHint');
      return;
    }
    const values = await refSetValues(item.refSetId);
    hint.textContent = t('products.form.refHint', metaSetName(item.refSetId), values || '—');
  };
  typeSelect.addEventListener('change', syncHint);
  syncHint();

  modal.root.querySelector('#ofCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#ofSave').addEventListener('click', async () => {
    const header = modal.root.querySelector('#ofHeader').value.trim();
    if (!header) {
      ui.toast(t('products.toast.headerRequired'), 'error');
      return;
    }
    // the position and the tags belong to the stored field only: a new field is appended untagged
    const order = editing ? (Number(modal.root.querySelector('#ofOrder').value) || null) : null;
    if (editing && order !== null && orderTaken(state.productFields, order, field.id)) {
      ui.toast(t('products.toast.orderTaken', order), 'error');
      return;
    }
    const payload = {
      fieldKey: editing ? field.fieldKey : null,
      header,
      aliases: modal.root.querySelector('#ofAliases').value.split(',')
        .map((alias) => alias.trim()).filter(Boolean),
      valueTypeId: typeSelect.value,
      format: format.value(),
      roleId: modal.root.querySelector('#ofRole').value,
      tags: editing ? readSelectedTags(modal.root) : [],
      required: modal.root.querySelector('#ofRequired').value === 'true',
      remark: modal.root.querySelector('#ofRemark').value.trim() || null,
      sortOrder: order,
      // an emptied box has to travel as an empty string: null means "keep the stored expression"
      validationExpr: validation.expression() ?? '',
    };
    if (!(await validation.validate())) {
      ui.toast(t('validation.toast.invalidExpr'), 'error');
      return;
    }
    try {
      if (editing) {
        await api.patch(`/api/catalog/products/${product.id}/fields/${field.id}`, payload);
      } else {
        const created = await api.post(`/api/catalog/products/${product.id}/fields`, payload);
        if (!editing) {
          state.productFields = [...state.productFields, created];
        }
      }
      modal.close();
      ui.toast(t('products.toast.productFieldSaved'), 'ok');
      await refreshDrawerKeepingLock(product.id);
      await refreshBaseKeepingLock(state.baseId);
    } catch (error) {
      ui.showError(error);
    }
  });
}

/** Reads one number input of the quick field dialog, `null` when the field is empty. */
function quickFieldNumber(root, selector) {
  const value = root.querySelector(selector).value.trim();
  return value ? Number(value) : null;
}

/** One selectable value type of the type column, system values first. */
function quickFieldTypeOptions(valueTypes, selectedId) {
  return (valueTypes || []).map((type) => `<option value="${ui.escapeHtml(type.id)}"${
    type.id === selectedId ? ' selected' : ''}>${ui.escapeHtml(type.label)}</option>`).join('');
}

/** Required flag of a column, following the creation mode chosen for the whole list. */
function quickFieldRequired(column, mode) {
  if (mode === 'REQUIRED_ALL') {
    return true;
  }
  if (mode === 'OPTIONAL_ALL') {
    return false;
  }
  return (column.emptyCount || 0) === 0;
}

/**
 * Quick field dialog: creates one field per column of a CSV or Excel file.
 *
 * <p>The file is read through a window (sheet, header row, column range, data rows) so a title above the
 * header or notes below the data do not leak into the definition. The data preview pages lazily through
 * the window, and the field preview lists the columns that would be created, each with the value type the
 * field should get. The creation mode decides the required flag: everything required, everything
 * optional, or automatic, which keeps a column with an empty cell optional.
 *
 * @param target {@code { kind: 'BASE' }} for the selected base product, or
 *               {@code { kind: 'PRODUCT', id }} for a product of a standalone base product
 */
function openQuickFields(target) {
  if (target.kind === 'PRODUCT' && state.drawerLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  const baseId = state.baseId;
  if (!baseId) {
    return;
  }
  const modal = ui.openModal(t('products.quick.title'), `
    <div class="qf-hero-row">
      <section class="qf-hero" id="qfZone" tabindex="0" role="button">
        <span class="qf-hero-badge" id="qfHeroBadge">${ui.icon('upload', 22)}</span>
        <div class="qf-hero-main">
          <div class="qf-hero-title">${ui.escapeHtml(t('products.quick.fileTitle'))}</div>
          <div class="qf-hero-hint">${ui.escapeHtml(t('products.quick.hint'))}</div>
        </div>
        <div class="qf-hero-side">
          <span class="qf-cta">${ui.icon('folder', 14)}<span>${
  ui.escapeHtml(t('products.quick.choose'))}</span></span>
          <span class="qf-file-chip hidden" id="qfPicked"></span>
        </div>
        <input type="file" id="qfInput" accept=".csv,.xlsx,.xls" hidden>
      </section>
      <div class="qf-sheet hidden" id="qfSheetField">
        <label>${ui.escapeHtml(t('products.quick.sheet'))}</label>
        <select id="qfSheet"></select>
      </div>
    </div>
    <section class="qf-sec">
      <header class="qf-sec-head">
        <span class="qf-sec-badge">1</span>
        <div class="qf-sec-title"><h4>${ui.escapeHtml(t('products.quick.step.window'))}</h4>
          <p>${ui.escapeHtml(t('products.quick.sub.window'))}</p></div>
        <div class="qf-toggles">
          <label class="qf-toggle" title="${ui.escapeHtml(t('products.quick.hasHeaderHint'))}">
            <input type="checkbox" id="qfHasHeader" checked>
            <span>${ui.escapeHtml(t('products.quick.hasHeader'))}</span></label>
          <label class="qf-toggle"><input type="checkbox" id="qfTrim" checked>
            <span>${ui.escapeHtml(t('products.quick.trim'))}</span></label>
          <label class="qf-toggle"><input type="checkbox" id="qfSkipEmpty" checked>
            <span>${ui.escapeHtml(t('products.quick.skipEmptyRows'))}</span></label>
          <label class="qf-toggle" title="${ui.escapeHtml(t('products.quick.ignoreBlankColumnsHint'))}">
            <input type="checkbox" id="qfIgnoreBlankCols" checked>
            <span>${ui.escapeHtml(t('products.quick.ignoreBlankColumns'))}</span></label>
        </div>
      </header>
      <div class="qf-fields">
        <label class="qf-field"><span class="qf-field-label">${ui.escapeHtml(t('products.quick.headerRow'))}</span>
          <input type="number" id="qfHeaderRow" min="0" step="1" value="1"></label>
        <label class="qf-field"><span class="qf-field-label">${ui.escapeHtml(t('products.quick.startColumn'))}</span>
          <input type="number" id="qfStartColumn" min="1" step="1" value="1"></label>
        <div class="qf-field"><span class="qf-field-label">${ui.escapeHtml(t('products.quick.endColumn'))}</span>
          <div class="qf-control">
            <input type="number" id="qfEndColumn" min="1" step="1"
                   placeholder="${ui.escapeHtml(t('products.quick.toEnd'))}">
            <button type="button" class="qf-bound" id="qfBoundColumn"
                    title="${ui.escapeHtml(t('products.quick.bounds.column'))}"
                    aria-label="${ui.escapeHtml(t('products.quick.bounds.column'))}">${
  ui.icon('to-end', 13)}</button>
          </div></div>
        <label class="qf-field"><span class="qf-field-label">${ui.escapeHtml(t('products.quick.dataStartRow'))}</span>
          <input type="number" id="qfDataStartRow" min="1" step="1"
                 placeholder="${ui.escapeHtml(t('products.quick.auto'))}"></label>
        <div class="qf-field"><span class="qf-field-label">${ui.escapeHtml(t('products.quick.dataEndRow'))}</span>
          <div class="qf-control">
            <input type="number" id="qfDataEndRow" min="1" step="1"
                   placeholder="${ui.escapeHtml(t('products.quick.toEnd'))}">
            <button type="button" class="qf-bound" id="qfBoundRow"
                    title="${ui.escapeHtml(t('products.quick.bounds.row'))}"
                    aria-label="${ui.escapeHtml(t('products.quick.bounds.row'))}">${
  ui.icon('to-end', 13)}</button>
          </div></div>
        <label class="qf-field"><span class="qf-field-label">${ui.escapeHtml(t('products.quick.headerCase'))}</span>
          <select id="qfHeaderCase">
            <option value="NONE">${ui.escapeHtml(t('products.quick.headerCase.none'))}</option>
            <option value="UPPER">${ui.escapeHtml(t('products.quick.headerCase.upper'))}</option>
            <option value="LOWER">${ui.escapeHtml(t('products.quick.headerCase.lower'))}</option>
          </select></label>
      </div>
    </section>
    <div class="qf-previews" id="qfPreviews">
    <section class="qf-sec" id="qfRowsSec">
      <header class="qf-sec-head">
        <span class="qf-sec-badge">2</span>
        <div class="qf-sec-title"><h4>${ui.escapeHtml(t('products.quick.step.rows'))}</h4>
          <p id="qfRowsSub"></p></div>
        <div class="qf-pager">
          <select id="qfPageSize" class="qf-page-size" title="${ui.escapeHtml(t('products.quick.pageSize'))}">
            <option value="20">20</option><option value="50">50</option><option value="100">100</option>
          </select>
          <button type="button" class="qf-nav" id="qfPrev"
                  title="${ui.escapeHtml(t('products.quick.rows.prev'))}"
                  aria-label="${ui.escapeHtml(t('products.quick.rows.prev'))}">&#8249;</button>
          <span class="qf-page-label" id="qfPageLabel">1 / 1</span>
          <button type="button" class="qf-nav" id="qfNext"
                  title="${ui.escapeHtml(t('products.quick.rows.next'))}"
                  aria-label="${ui.escapeHtml(t('products.quick.rows.next'))}">&#8250;</button>
        </div>
        <button type="button" class="qf-fold" id="qfRowsFold" aria-expanded="true"
                title="${ui.escapeHtml(t('products.quick.fold'))}"
                aria-label="${ui.escapeHtml(t('products.quick.fold'))}">${ui.icon('down', 14)}</button>
      </header>
      <div class="qf-panel">
        <div class="qf-empty" id="qfRowsEmpty">
          <span class="qf-empty-art">${ui.icon('table', 30)}${ui.icon('search', 14)}</span>
          <span>${ui.escapeHtml(t('products.quick.rows.empty'))}</span>
        </div>
        <div class="qf-table-wrap hidden" id="qfRowsWrap">
          <table class="qf-table" id="qfRows"></table>
        </div>
      </div>
    </section>
    <div class="qf-split" id="qfSplit" role="separator" tabindex="0" aria-orientation="horizontal"
         aria-label="${ui.escapeHtml(t('products.quick.resizeHint'))}"
         title="${ui.escapeHtml(t('products.quick.resizeHint'))}"><span class="qf-split-grip">${
  ui.icon('grip', 14)}</span></div>
    <section class="qf-sec" id="qfFieldsSec">
      <header class="qf-sec-head">
        <span class="qf-sec-badge">3</span>
        <div class="qf-sec-title"><h4>${ui.escapeHtml(t('products.quick.step.fields'))}</h4>
          <div class="qf-stats" id="qfSummary">${ui.escapeHtml(t('products.quick.fields.pending'))}</div></div>
        <div class="qf-modes" role="radiogroup" title="${ui.escapeHtml(t('products.quick.mode.caption'))}">
          <label class="qf-mode"><input type="radio" name="qfMode" value="REQUIRED_ALL">
            <span>${ui.escapeHtml(t('products.quick.mode.requiredAll'))}</span></label>
          <label class="qf-mode"><input type="radio" name="qfMode" value="OPTIONAL_ALL">
            <span>${ui.escapeHtml(t('products.quick.mode.optionalAll'))}</span></label>
          <label class="qf-mode"><input type="radio" name="qfMode" value="AUTO" checked>
            <span>${ui.escapeHtml(t('products.quick.mode.auto'))}</span></label>
        </div>
        <button type="button" class="qf-fold" id="qfFieldsFold" aria-expanded="true"
                title="${ui.escapeHtml(t('products.quick.fold'))}"
                aria-label="${ui.escapeHtml(t('products.quick.fold'))}">${ui.icon('down', 14)}</button>
      </header>
      <div class="qf-panel">
        <div class="qf-empty" id="qfFieldsEmpty">
          <span class="qf-empty-art">${ui.icon('layers', 30)}</span>
          <span>${ui.escapeHtml(t('products.quick.fields.empty'))}</span>
        </div>
        <div class="qf-bulk hidden" id="qfBulk">
          <span class="qf-bulk-label">${ui.escapeHtml(t('products.quick.bulk.label'))}</span>
          <select id="qfBulkFormat" title="${ui.escapeHtml(t('products.quick.bulk.hint'))}"></select>
          <button type="button" class="tool-btn" id="qfBulkApply">${
  ui.escapeHtml(t('products.quick.bulk.apply'))}</button>
        </div>
        <div class="qf-table-wrap hidden" id="qfFieldsWrap">
          <table class="qf-table" id="qfFields"></table>
        </div>
      </div>
    </section>
    </div>`,
  `<button class="tool-btn" id="qfCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary qf-create" id="qfCreate" disabled>${
  ui.icon('plus', 14)}<span>${ui.escapeHtml(t('products.quick.create'))}</span></button>`, { wide: true });

  const root = modal.root;
  const modalBox = root.querySelector('.modal');
  if (modalBox) {
    modalBox.classList.add('qf-modal');
    const heading = modalBox.querySelector('.modal-head h3');
    if (heading) {
      heading.insertAdjacentHTML('afterbegin',
        `<span class="qf-title-icon">${ui.icon('bolt', 16)}</span>`);
    }
  }
  const summary = root.querySelector('#qfSummary');
  const rowsEmpty = root.querySelector('#qfRowsEmpty');
  const fieldsEmpty = root.querySelector('#qfFieldsEmpty');
  const rowsWrap = root.querySelector('#qfRowsWrap');
  const fieldsWrap = root.querySelector('#qfFieldsWrap');
  const heroBadge = root.querySelector('#qfHeroBadge');
  const rowsSub = root.querySelector('#qfRowsSub');
  const rowsTable = root.querySelector('#qfRows');
  const bulkBar = root.querySelector('#qfBulk');
  const bulkSelect = root.querySelector('#qfBulkFormat');
  const bulkApply = root.querySelector('#qfBulkApply');
  const fieldsTable = root.querySelector('#qfFields');
  const sheetField = root.querySelector('#qfSheetField');
  const sheetSelect = root.querySelector('#qfSheet');
  const pageLabel = root.querySelector('#qfPageLabel');
  const prevButton = root.querySelector('#qfPrev');
  const nextButton = root.querySelector('#qfNext');
  const pageSizeSelect = root.querySelector('#qfPageSize');
  const createButton = root.querySelector('#qfCreate');
  const hasHeaderToggle = root.querySelector('#qfHasHeader');
  const headerRowInput = root.querySelector('#qfHeaderRow');
  const headerCaseSelect = root.querySelector('#qfHeaderCase');
  const ignoreBlankToggle = root.querySelector('#qfIgnoreBlankCols');
  const ignoreBlankLabel = ignoreBlankToggle.closest('.qf-toggle');
  const previews = root.querySelector('#qfPreviews');
  const splitter = root.querySelector('#qfSplit');
  const rowsSec = root.querySelector('#qfRowsSec');
  const fieldsSec = root.querySelector('#qfFieldsSec');
  const rowsFoldButton = root.querySelector('#qfRowsFold');
  const fieldsFoldButton = root.querySelector('#qfFieldsFold');
  const picked = root.querySelector('#qfPicked');
  const zone = root.querySelector('#qfZone');
  const input = root.querySelector('#qfInput');

  const inspectPath = target.kind === 'BASE'
    ? `/api/catalog/base-products/${encodeURIComponent(baseId)}/fields/inspect`
    : `/api/catalog/products/${encodeURIComponent(target.id)}/fields/inspect`;
  const rowsPath = target.kind === 'BASE'
    ? `/api/catalog/base-products/${encodeURIComponent(baseId)}/fields/rows`
    : `/api/catalog/products/${encodeURIComponent(target.id)}/fields/rows`;
  const createPath = target.kind === 'BASE'
    ? `/api/catalog/base-products/${encodeURIComponent(baseId)}/fields/from-columns`
    : `/api/catalog/products/${encodeURIComponent(target.id)}/fields/from-columns`;
  const boundsPath = target.kind === 'BASE'
    ? `/api/catalog/base-products/${encodeURIComponent(baseId)}/fields/bounds`
    : `/api/catalog/products/${encodeURIComponent(target.id)}/fields/bounds`;

  // chosen value types survive a re-read, they are keyed by the column name
  const chosenTypes = new Map();
  // chosen formats survive a re-read as well, empty means the automatic recognition
  const chosenFormats = new Map();
  const pages = new Map();
  // the last row and column of the sheet, resolved on demand and kept per sheet
  const bounds = new Map();
  const order = ui.sequence();
  const rowsOrder = ui.sequence();
  let file = null;
  let analysis = null;
  let sheetCount = 0;
  let page = 0;
  let limit = Number(pageSizeSelect.value) || 20;

  const mode = () => root.querySelector('input[name="qfMode"]:checked').value;

  /** The primary button carries an icon, so its label is replaced rather than its text. */
  const setCreateLabel = (label) => {
    createButton.innerHTML = `${ui.icon('plus', 14)}<span>${ui.escapeHtml(label)}</span>`;
  };

  /** Shows the placeholder of a preview panel until the analysis produced something to list. */
  const showPanel = (empty, wrap, hasContent) => {
    empty.classList.toggle('hidden', hasContent);
    wrap.classList.toggle('hidden', !hasContent);
  };

  /** A preview folds down to its header once it is dragged below this height. */
  const FOLD_AT = 100;
  // height share of the data preview while both previews are open, restored when one unfolds
  let splitShare = null;
  let split = null;

  /** Height the two previews share: the room left for them between the dialog sections. */
  const previewRoom = () => {
    const gap = parseFloat(getComputedStyle(previews).rowGap) || 0;
    return Math.max(0, previews.clientHeight - splitter.offsetHeight - gap * 2);
  };

  const isFolded = (section) => section.classList.contains('is-folded');

  const setFold = (section, button, fold) => {
    section.classList.toggle('is-folded', fold);
    button.setAttribute('aria-expanded', String(!fold));
    const label = t(fold ? 'products.quick.unfold' : 'products.quick.fold');
    button.title = label;
    button.setAttribute('aria-label', label);
  };

  /**
   * Splits the room of the two previews by the height of the data preview. A preview that would end
   * up below the fold minimum folds down to its header, and the other one then fills the room alone.
   */
  const applySplit = (rowsHeight) => {
    const room = previewRoom();
    const rowsFold = rowsHeight <= FOLD_AT;
    const fieldsFold = !rowsFold && room - rowsHeight <= FOLD_AT;
    setFold(rowsSec, rowsFoldButton, rowsFold);
    setFold(fieldsSec, fieldsFoldButton, fieldsFold);
    if (rowsFold || fieldsFold) {
      rowsSec.style.flex = '';
      fieldsSec.style.flex = '';
      return;
    }
    const share = room > 0 ? rowsHeight / room : 0.5;
    // the share is kept as a flex weight, so a resize of the dialog keeps the split
    rowsSec.style.flex = `${share.toFixed(4)} 1 0`;
    fieldsSec.style.flex = `${(1 - share).toFixed(4)} 1 0`;
    splitShare = share;
  };

  /** Height the data preview starts from when a resize begins, so a folded preview unfolds at once. */
  const splitBase = (room) => {
    if (isFolded(rowsSec)) {
      return FOLD_AT;
    }
    return isFolded(fieldsSec) ? room - FOLD_AT : rowsSec.getBoundingClientRect().height;
  };

  const resizeSplit = (rowsHeight) => {
    const room = previewRoom();
    applySplit(Math.max(0, Math.min(rowsHeight, room)));
  };

  const toggleFold = (key) => {
    const section = key === 'rows' ? rowsSec : fieldsSec;
    const button = key === 'rows' ? rowsFoldButton : fieldsFoldButton;
    if (!isFolded(section)) {
      if (!isFolded(rowsSec) && !isFolded(fieldsSec)) {
        const room = previewRoom();
        splitShare = room > 0 ? rowsSec.getBoundingClientRect().height / room : 0.5;
      }
      setFold(section, button, true);
      rowsSec.style.flex = '';
      fieldsSec.style.flex = '';
      return;
    }
    const room = previewRoom();
    const share = splitShare == null ? 0.5 : splitShare;
    const lowest = FOLD_AT + 1;
    resizeSplit(Math.min(Math.max(share * room, lowest), Math.max(room - lowest, lowest)));
  };

  /** Form fields of the window options, shared by the analysis and the paging request. */
  const windowOptions = () => ({
    sheetIndex: Number(sheetSelect.value || 0),
    // an unchecked "has header" toggle always asks for no header row, whatever the row field says
    headerRow: hasHeaderToggle.checked ? quickFieldNumber(root, '#qfHeaderRow') : 0,
    startColumn: quickFieldNumber(root, '#qfStartColumn'),
    endColumn: quickFieldNumber(root, '#qfEndColumn'),
    dataStartRow: quickFieldNumber(root, '#qfDataStartRow'),
    dataEndRow: quickFieldNumber(root, '#qfDataEndRow'),
    headerCase: root.querySelector('#qfHeaderCase').value,
    skipEmptyRows: root.querySelector('#qfSkipEmpty').checked,
    trim: root.querySelector('#qfTrim').checked,
    ignoreBlankColumns: root.querySelector('#qfIgnoreBlankCols').checked,
  });
  const pageOptions = (index) => ({ ...windowOptions(), offset: index * limit, limit });

  /**
   * Keeps the "has header" toggle and the header row number telling the same story: the toggle turns
   * the header row line off (0), a header row of 0 turns the toggle off and any other row turns it on.
   * Without a header row there is no name to rewrite and no blank column to ignore.
   */
  const syncHeaderOptions = (changed) => {
    const row = Number(headerRowInput.value || 0);
    if (changed === 'toggle') {
      if (hasHeaderToggle.checked) {
        if (row < 1) {
          headerRowInput.value = '1';
        }
      } else if (row !== 0) {
        headerRowInput.value = '0';
      }
    } else if (changed === 'row') {
      hasHeaderToggle.checked = row > 0;
    }
    const hasHeader = hasHeaderToggle.checked;
    headerCaseSelect.disabled = !hasHeader;
    ignoreBlankToggle.disabled = !hasHeader;
    ignoreBlankLabel.title = hasHeader
      ? t('products.quick.ignoreBlankColumnsHint')
      : t('products.quick.ignoreBlankColumnsUnused');
  };

  const pageCount = () => Math.max(1, Math.ceil(((analysis && analysis.totalRows) || 0) / limit));

  /** Columns of the data preview: every column of the window, blank ones included. */
  const previewColumns = () => (analysis && (analysis.previewColumns || analysis.columns)) || [];

  /**
   * Class and tooltip of one data preview cell. A blank column is tinted by its blank state: light
   * blue when it is recognised as a {@code $colN} field, light red when it is left out.
   */
  const blankCell = (column) => {
    const state = column && column.blankState;
    if (state !== 'RECOGNIZED' && state !== 'IGNORED') {
      return { className: '', title: '' };
    }
    const tip = state === 'RECOGNIZED'
      ? t('products.quick.blankTip.recognized', column.header)
      : t('products.quick.blankTip.ignored');
    return {
      className: state === 'RECOGNIZED' ? 'blank-col is-kept' : 'blank-col',
      title: ` title="${ui.escapeHtml(tip)}"`,
    };
  };

  const rowSkeleton = () => {
    const spans = Math.max(previewColumns().length || 1, 1);
    return `<tr><td colspan="${spans + 1}" class="qf-loading">${
      ui.escapeHtml(t('products.quick.rows.loading'))}</td></tr>`;
  };

  const renderRows = () => {
    const columns = previewColumns();
    if (!file || !columns.length) {
      showPanel(rowsEmpty, rowsWrap, false);
      rowsTable.innerHTML = '';
      pageLabel.textContent = t('products.quick.rows.page', 1, 1);
      prevButton.disabled = true;
      nextButton.disabled = true;
      rowsSub.textContent = '';
      return;
    }
    showPanel(rowsEmpty, rowsWrap, true);
    const head = `<thead><tr><th class="qf-col-index">#</th>${
      columns.map((column) => {
        const blank = blankCell(column);
        return `<th${blank.className ? ` class="${blank.className}"` : ''}${blank.title}>${
          ui.escapeHtml(column.header)}</th>`;
      }).join('')}</tr></thead>`;
    let body;
    if (!pages.has(page)) {
      body = rowSkeleton();
    } else {
      const rows = pages.get(page) || [];
      body = rows.length
        ? rows.map((values, index) => `<tr><td class="qf-col-index">${
          page * limit + index + 1}</td>${
          values.map((value, position) => {
            const blank = blankCell(columns[position]);
            return `<td${blank.className ? ` class="${blank.className}"` : ''}${blank.title}>${
              value === null || value === undefined || value === '' ? '' : ui.clipCell(value)}</td>`;
          }).join('')}</tr>`).join('')
        : `<tr><td colspan="${columns.length + 1}" class="empty">${
          ui.escapeHtml(t('products.quick.rows.empty'))}</td></tr>`;
    }
    rowsTable.innerHTML = head + `<tbody>${body}</tbody>`;
    const clipped = ui.bindClipCells(rowsTable);
    pageLabel.textContent = t('products.quick.rows.page', page + 1, pageCount());
    prevButton.disabled = page <= 0;
    nextButton.disabled = page + 1 >= pageCount();
    rowsSub.textContent = analysis
      ? t('products.quick.rows.total', analysis.totalRows)
        + (clipped ? ' · ' + t('products.quick.rows.expandHint') : '')
        + (analysis.truncated ? ' ' + t('products.quick.preview.truncated') : '')
      : t('products.quick.rows.empty');
  };

  /** Options of the bulk format select: every format, grouped by the value type it parses. */
  const renderBulkOptions = () => {
    const current = bulkSelect.value;
    const groups = (state.fieldFormats || []).filter((group) => (group.formats || []).length);
    bulkSelect.innerHTML = `<option value="">${
      ui.escapeHtml(t('products.quick.bulk.placeholder'))}</option>${groups
      .map((group) => `<optgroup label="${ui.escapeHtml(group.label)}">${group.formats
        .map((item) => `<option value="${ui.escapeHtml(item.spec)}">${
          ui.escapeHtml(item.label)}</option>`).join('')}</optgroup>`).join('')}`;
    bulkSelect.value = current;
    bulkApply.disabled = !bulkSelect.value;
  };

  /** Applies the chosen format to every new column whose value type it parses. */
  const applyBulkFormat = () => {
    const spec = bulkSelect.value;
    if (!spec || !analysis) {
      return;
    }
    let applied = 0;
    (analysis.columns || []).forEach((column) => {
      if (column.exists) {
        return;
      }
      const key = column.header.toLowerCase();
      const group = formatGroup(chosenTypes.get(key) || analysis.defaultValueTypeId);
      if (!group || !(group.formats || []).some((item) => item.spec === spec)) {
        return;
      }
      chosenFormats.set(key, spec);
      applied += 1;
    });
    renderFields();
    if (applied) {
      ui.toast(t('products.quick.bulk.applied', applied), 'ok');
    } else {
      ui.toast(t('products.quick.bulk.none'), 'warn');
    }
  };

  const renderFields = () => {
    const columns = (analysis && analysis.columns) || [];
    if (!columns.length) {
      fieldsTable.innerHTML = '';
      showPanel(fieldsEmpty, fieldsWrap, false);
      bulkBar.classList.add('hidden');
      summary.textContent = t('products.quick.fields.pending');
      setCreateLabel(t('products.quick.create'));
      createButton.disabled = true;
      return;
    }
    showPanel(fieldsEmpty, fieldsWrap, true);
    bulkBar.classList.remove('hidden');
    renderBulkOptions();
    const valueTypes = analysis.valueTypes || [];
    const head = `<tr><th class="qf-col-index">#</th><th>${ui.escapeHtml(t('products.quick.col.header'))}</th>
      <th>${ui.escapeHtml(t('products.quick.col.type'))}</th>
      <th>${ui.escapeHtml(t('products.quick.col.format'))}</th>
      <th>${ui.escapeHtml(t('products.quick.col.required'))}</th>
      <th class="qf-col-index">${ui.escapeHtml(t('products.quick.col.empty'))}</th>
      <th>${ui.escapeHtml(t('products.quick.col.status'))}</th>
      <th>${ui.escapeHtml(t('products.quick.col.sample'))}</th></tr>`;
    const body = columns.map((column) => {
      const key = column.header.toLowerCase();
      const selectedId = chosenTypes.get(key) || analysis.defaultValueTypeId;
      const required = quickFieldRequired(column, mode());
      const group = formatGroup(selectedId);
      const formatCell = group
        ? `<select class="qf-format" data-key="${ui.escapeHtml(key)}"${
          column.exists ? ' disabled' : ''}>${formatOptionsHtml(selectedId,
          chosenFormats.get(key) || '')}</select>`
        : '<span class="muted">—</span>';
      return `<tr${column.exists ? ' class="qf-existing"' : ''}>
        <td class="qf-col-index">${column.number}</td>
        <td class="qf-name">${ui.escapeHtml(column.header)}${
  column.blankState === 'RECOGNIZED'
    ? `<span class="qf-badge is-blank" title="${ui.escapeHtml(
      t('products.quick.blankBadgeTitle', column.header))}">${
      ui.escapeHtml(t('products.quick.blankBadge'))}</span>` : ''}</td>
        <td><select class="qf-type" data-key="${ui.escapeHtml(key)}"${
  column.exists ? ' disabled' : ''}>${quickFieldTypeOptions(valueTypes, selectedId)}</select></td>
        <td>${formatCell}</td>
        <td><span class="qf-pill ${required ? 'is-on' : 'is-off'}">${ui.escapeHtml(required
    ? t('products.quick.required') : t('products.quick.optional'))}</span></td>
        <td class="qf-col-index${column.emptyCount ? ' qf-col-warn' : ''}">${column.emptyCount || '—'}</td>
        <td><span class="qf-badge ${column.exists ? 'is-muted' : 'is-new'}">${ui.escapeHtml(
    column.exists ? t('products.quick.status.exists') : t('products.quick.status.new'))}</span></td>
        <td class="qf-sample">${ui.escapeHtml(column.sample || '')}</td>
      </tr>`;
    }).join('');
    fieldsTable.innerHTML = `<thead>${head}</thead><tbody>${body}</tbody>`;
    fieldsTable.querySelectorAll('.qf-type').forEach((select) => {
      select.addEventListener('change', () => {
        chosenTypes.set(select.dataset.key, select.value);
        // a pattern parses one type only, so the format of the previous type is dropped
        chosenFormats.delete(select.dataset.key);
        renderFields();
      });
    });
    fieldsTable.querySelectorAll('.qf-format').forEach((select) => {
      select.addEventListener('change', () => {
        chosenFormats.set(select.dataset.key, select.value);
        renderFields();
      });
    });
    const fresh = columns.filter((column) => !column.exists).length;
    const empties = columns.filter((column) => column.emptyCount > 0).length;
    summary.innerHTML = [
      `<span class="qf-stat">${ui.escapeHtml(t('products.quick.stat.columns', columns.length))}</span>`,
      `<span class="qf-stat is-accent">${ui.escapeHtml(t('products.quick.stat.create', fresh))}</span>`,
      `<span class="qf-stat">${ui.escapeHtml(t('products.quick.stat.exists', columns.length - fresh))}</span>`,
      empties ? `<span class="qf-stat is-warn">${
        ui.escapeHtml(t('products.quick.stat.empty', empties))}</span>` : '',
    ].join('');
    setCreateLabel(t('products.quick.createCount', fresh));
    createButton.disabled = fresh === 0;
  };

  /** Loads one page of the data preview; cached pages are painted without another request. */
  const showPage = async (index) => {
    page = Math.min(Math.max(index, 0), pageCount() - 1);
    renderRows();
    if (!file || pages.has(page)) {
      return;
    }
    const isCurrent = rowsOrder.next();
    const wanted = page;
    try {
      const data = await api.upload(rowsPath, file, pageOptions(wanted));
      pages.set(wanted, data.rows || []);
      if (isCurrent() && page === wanted) {
        renderRows();
      }
    } catch (error) {
      if (isCurrent()) {
        ui.showError(error);
      }
    }
  };

  /** Seeds the end of the window with the last used row or column, then leaves the value editable. */
  const fillBound = async (kind) => {
    if (!file) {
      ui.toast(t('products.quick.needFile'), 'error');
      return;
    }
    const key = String(sheetSelect.value || 0);
    try {
      let data = bounds.get(key);
      if (!data) {
        data = await api.upload(boundsPath, file, windowOptions());
        bounds.set(key, data);
      }
      const input = root.querySelector(kind === 'column' ? '#qfEndColumn' : '#qfDataEndRow');
      input.value = (kind === 'column' ? data.lastColumn : data.lastRow) || '';
      // focus so the seeded number can be stepped up and down right away
      input.focus();
      input.select();
      reInspect();
    } catch (error) {
      ui.showError(error);
    }
  };

  const runInspect = async () => {
    if (!file) {
      return;
    }
    const isCurrent = order.next();
    createButton.disabled = true;
    try {
      const read = await api.upload(inspectPath, file, { ...windowOptions(), limit });
      if (!isCurrent()) {
        return;
      }
      analysis = read;
      pages.clear();
      pages.set(0, read.rows || []);
      page = 0;
      const names = read.sheetNames || [];
      if (names.length !== sheetCount) {
        sheetCount = names.length;
        sheetSelect.innerHTML = names
          .map((name, index) => `<option value="${index}">${ui.escapeHtml(name)}</option>`).join('');
        sheetField.classList.toggle('hidden', names.length < 2);
      }
      sheetSelect.value = String(read.sheetIndex || 0);
      if (read.issue) {
        rowsSub.textContent = read.issue;
        summary.innerHTML = `<span class="qf-stat is-warn">${ui.escapeHtml(read.issue)}</span>`;
        rowsTable.innerHTML = '';
        fieldsTable.innerHTML = '';
        showPanel(rowsEmpty, rowsWrap, false);
        showPanel(fieldsEmpty, fieldsWrap, false);
        setCreateLabel(t('products.quick.create'));
        createButton.disabled = true;
        pageLabel.textContent = t('products.quick.rows.page', 1, 1);
        prevButton.disabled = true;
        nextButton.disabled = true;
        return;
      }
      renderRows();
      renderFields();
    } catch (error) {
      if (isCurrent()) {
        analysis = null;
        pages.clear();
        ui.showError(error);
      }
    }
  };
  const reInspect = ui.debounce(runInspect, 260);

  const readFile = (selected) => {
    if (!selected) {
      return;
    }
    file = selected;
    picked.classList.remove('hidden');
    picked.innerHTML = `<span class="qf-file-name">${ui.escapeHtml(selected.name)}</span>`;
    zone.classList.add('is-filled');
    bounds.clear();
    if (heroBadge) {
      const spreadsheet = /\.(xlsx|xls)$/i.test(selected.name);
      heroBadge.innerHTML = ui.icon(spreadsheet ? 'table' : 'file', 22);
    }
    runInspect();
  };
  zone.addEventListener('click', (event) => {
    // the hidden input sits inside the zone, so its own click must not reopen the picker
    if (event.target !== input) {
      input.click();
    }
  });
  zone.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      input.click();
    }
  });
  input.addEventListener('change', () => readFile(input.files && input.files[0]));
  zone.addEventListener('dragover', (event) => {
    event.preventDefault();
    zone.classList.add('is-drag');
  });
  zone.addEventListener('dragleave', () => zone.classList.remove('is-drag'));
  zone.addEventListener('drop', (event) => {
    event.preventDefault();
    zone.classList.remove('is-drag');
    readFile(event.dataTransfer?.files?.[0]);
  });

  root.querySelector('#qfBoundColumn').addEventListener('click', () => fillBound('column'));
  root.querySelector('#qfBoundRow').addEventListener('click', () => fillBound('row'));
  splitter.addEventListener('pointerdown', (event) => {
    if (event.button !== 0) {
      return;
    }
    event.preventDefault();
    splitter.setPointerCapture(event.pointerId);
    split = { startY: event.clientY, rows: splitBase(previewRoom()) };
    document.body.classList.add('qf-resizing');
  });
  splitter.addEventListener('pointermove', (event) => {
    if (split) {
      resizeSplit(split.rows + event.clientY - split.startY);
    }
  });
  const endSplit = () => {
    if (split) {
      split = null;
      document.body.classList.remove('qf-resizing');
    }
  };
  splitter.addEventListener('pointerup', endSplit);
  splitter.addEventListener('pointercancel', endSplit);
  splitter.addEventListener('lostpointercapture', endSplit);
  splitter.addEventListener('keydown', (event) => {
    if (event.key !== 'ArrowUp' && event.key !== 'ArrowDown') {
      return;
    }
    event.preventDefault();
    const step = (event.shiftKey ? 64 : 24) * (event.key === 'ArrowUp' ? -1 : 1);
    resizeSplit(splitBase(previewRoom()) + step);
  });
  rowsFoldButton.addEventListener('click', () => toggleFold('rows'));
  fieldsFoldButton.addEventListener('click', () => toggleFold('fields'));
  ['input', 'change'].forEach((event) => {
    hasHeaderToggle.addEventListener(event, () => {
      syncHeaderOptions('toggle');
      reInspect();
    });
    headerRowInput.addEventListener(event, () => {
      syncHeaderOptions('row');
      reInspect();
    });
  });
  ['#qfSheet', '#qfStartColumn', '#qfEndColumn', '#qfDataStartRow', '#qfDataEndRow',
    '#qfHeaderCase', '#qfSkipEmpty', '#qfTrim', '#qfIgnoreBlankCols'].forEach((selector) => {
    root.querySelector(selector).addEventListener('input', reInspect);
    root.querySelector(selector).addEventListener('change', reInspect);
  });
  syncHeaderOptions();
  root.querySelectorAll('input[name="qfMode"]').forEach((radio) => {
    // the mode only re-labels the existing list, no request is needed
    radio.addEventListener('change', renderFields);
  });
  pageSizeSelect.addEventListener('change', () => {
    limit = Number(pageSizeSelect.value) || 20;
    runInspect();
  });
  prevButton.addEventListener('click', () => showPage(page - 1));
  nextButton.addEventListener('click', () => showPage(page + 1));
  bulkSelect.addEventListener('change', () => {
    bulkApply.disabled = !bulkSelect.value;
  });
  bulkApply.addEventListener('click', applyBulkFormat);

  root.querySelector('#qfCancel').addEventListener('click', modal.close);
  createButton.addEventListener('click', async () => {
    if (!file || !analysis) {
      ui.toast(t('products.quick.needFile'), 'error');
      return;
    }
    const fields = analysis.columns
      .filter((column) => !column.exists)
      .map((column) => ({
        header: column.header,
        required: quickFieldRequired(column, mode()),
        // a column without a header name keeps the mark: the field list shows it and the product
        // stays in strict matching mode
        blankColumn: column.blankState === 'RECOGNIZED',
        valueTypeId: chosenTypes.get(column.header.toLowerCase()) || analysis.defaultValueTypeId,
        format: chosenFormats.get(column.header.toLowerCase())
          || (formatGroup(chosenTypes.get(column.header.toLowerCase()) || analysis.defaultValueTypeId)
            || {}).defaultSpec || null,
      }));
    if (!fields.length) {
      ui.toast(t('products.toast.quickFieldsNothing', analysis.columns.length), 'warn');
      return;
    }
    createButton.disabled = true;
    try {
      const result = await api.post(createPath, { fields });
      const created = (result.created || []).length;
      if (created) {
        ui.toast(t('products.toast.quickFieldsCreated', created, fields.length), 'ok');
      } else {
        ui.toast(t('products.toast.quickFieldsNothing', fields.length), 'warn');
      }
      modal.close();
      if (target.kind === 'BASE') {
        await loadBase(baseId);
      } else {
        await refreshDrawerKeepingLock(target.id);
        await refreshBaseKeepingLock(baseId);
      }
    } catch (error) {
      createButton.disabled = false;
      ui.showError(error);
    }
  });

  renderRows();
  renderFields();
}

function openProductFieldEditor(product, field) {
  if (state.drawerLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  const requiredLocked = Boolean(field.requiredFromBase);
  const requiredHint = t('products.drawer.requiredLocked');
  const baseField = (state.base ? state.base.fields : []).find((entry) => entry.id === field.baseFieldId);
  const baseExpr = baseField ? baseField.validationExpr : null;
  const inheritedExpr = !baseExpr || baseExpr === field.validationExpr;
  const exprHint = baseExpr
    ? t(inheritedExpr ? 'validation.form.inherited' : 'validation.form.overridden', baseExpr)
    : t('validation.form.clearHint');
  const modal = ui.openModal(`${t('products.btn.productFields')} · ${field.header}`, `
    <div class="params">
      <div class="field">
        <label>${ui.escapeHtml(t('products.form.required'))}</label>
        <select id="pfRequired" ${requiredLocked ? 'disabled' : ''}>
          <option value="false" ${field.required ? '' : 'selected'}>${ui.escapeHtml(t('common.optional'))}</option>
          <option value="true" ${field.required ? 'selected' : ''}>${ui.escapeHtml(t('common.required'))}</option>
        </select>
        ${requiredLocked ? `<div class="hint">${ui.escapeHtml(requiredHint)}</div>` : ''}
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.format'))}</label>
        <div class="hint" id="pfFormat">${ui.escapeHtml(fieldFormatLabel(field))}</div>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.order'))}</label>
        <input id="pfOrder" type="number" min="1" value="${field.sortOrder}"></div>
    </div>
    <div class="field" style="margin-bottom:10px"><label>${ui.escapeHtml(t('products.form.tags'))}</label>${tagSelector(field.tags)}</div>
    <div class="field"><label>${ui.escapeHtml(t('products.form.remark'))}</label>
      <textarea id="pfRemark" rows="2" placeholder="${ui.escapeHtml(t('products.form.remarkHint'))}">${
  ui.escapeHtml(field.remark || '')}</textarea></div>
    ${validationEditorHtml('pf', { value: field.validationExpr, rules: state.rules, hint: exprHint })}`,
  `<button class="tool-btn" id="pfCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="pfSave">${ui.escapeHtml(t('common.save'))}</button>`);
  bindTagPills(modal.root);
  const validation = bindValidationEditor(modal.root, 'pf');

  modal.root.querySelector('#pfCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#pfSave').addEventListener('click', async () => {
    const order = Number(modal.root.querySelector('#pfOrder').value) || field.sortOrder;
    if (orderTaken(state.productFields, order, field.id)) {
      ui.toast(t('products.toast.orderTaken', order), 'error');
      return;
    }
    const requiredSelect = modal.root.querySelector('#pfRequired');
    const required = requiredSelect.disabled ? field.required : requiredSelect.value === 'true';
    const payload = {
      required,
      sortOrder: order,
      tags: readSelectedTags(modal.root),
      remark: modal.root.querySelector('#pfRemark').value.trim() || null,
      // an emptied box has to travel as an empty string: null means "keep the stored expression"
      validationExpr: validation.expression() ?? '',
    };
    if (!(await validation.validate())) {
      ui.toast(t('validation.toast.invalidExpr'), 'error');
      return;
    }
    try {
      await api.patch(`/api/catalog/products/${product.id}/fields/${field.id}`, payload);
      modal.close();
      ui.toast(t('products.toast.productFieldSaved'), 'ok');
      await refreshDrawerKeepingLock(product.id);
      await refreshBaseKeepingLock(state.baseId);
    } catch (error) {
      ui.showError(error);
    }
  });
}

async function removeProductField(product, field) {
  if (state.drawerLocked) {
    ui.toast(t('products.lock.actionHint'), 'error');
    return;
  }
  if (!window.confirm(t('products.confirm.removeProductField', field.header))) {
    return;
  }
  try {
    await api.del(`/api/catalog/products/${product.id}/fields/${field.id}`);
    ui.toast(t('products.toast.productFieldRemoved'), 'ok');
    await refreshDrawerKeepingLock(product.id);
    await refreshBaseKeepingLock(state.baseId);
  } catch (error) {
    ui.showError(error);
  }
}

async function reorderProductFields(productId, fieldIds) {
  try {
    await api.post(`/api/catalog/products/${productId}/fields/reorder`, { fieldIds });
    await refreshDrawerKeepingLock(productId);
    await refreshBaseKeepingLock(state.baseId);
  } catch (error) {
    ui.showError(error);
    await refreshDrawerKeepingLock(productId);
  }
}

// -------------------------------------------------------------- global search

const SEARCH_GROUPS = ['BASE_PRODUCT', 'PRODUCT', 'BASE_FIELD', 'PRODUCT_FIELD'];

/** Qualifiers the catalogue search understands, in the order the help lists them. */
const SEARCH_QUALIFIERS = ['field', 'tags', 'remark', 'product', 'name'];

/** Help document of the search dialog: the qualifiers and the shared syntax. */
function searchHelpDoc() {
  const bullets = (prefix, count) => Array.from({ length: count }, (_, index) => t(`${prefix}.b${index + 1}`));
  return {
    title: t('products.search.help.title'),
    body: ui.helpDoc({
      intro: t('products.search.help.intro'),
      sections: [
        {
          title: t('products.search.help.scope.title'),
          bullets: SEARCH_QUALIFIERS.map((qualifier) => t(`products.search.scope.${qualifier}`)),
        },
        { title: t('products.search.help.syntax.title'), bullets: bullets('products.search.help.syntax', 4) },
      ],
      notesTitle: t('common.notes'),
      notes: bullets('products.search.help.notes', 3),
    }),
  };
}

function searchRow(hit, query) {
  const group = `<span class="chip muted">${ui.escapeHtml(hit.groupName || '')}</span>`;
  const base = `<span class="mono">${ui.escapeHtml(hit.baseProductName || '')}</span>`;
  const isField = hit.kind === 'BASE_FIELD' || hit.kind === 'PRODUCT_FIELD';
  const productPart = hit.kind === 'PRODUCT' || hit.kind === 'PRODUCT_FIELD'
    ? `<span class="muted">›</span><span class="mono">${ui.escapeHtml(hit.productName || '')}</span>`
    : '';
  const title = isField
    ? ui.highlight(ui.escapeHtml(hit.header || ''), query)
    : ui.highlight(ui.escapeHtml(hit.productName || hit.baseProductName), query);
  const matchBadge = `<span class="chip warn">${ui.escapeHtml(t(`search.match.${hit.matchedIn}`))}</span>`;
  const tagBadges = (hit.tags || [])
    .map((tag) => {
      const item = (state.options.tags || []).find((option) => option.id === tag);
      return `<span class="chip muted">${ui.escapeHtml(item ? item.label : tag)}</span>`;
    })
    .join('');
  const showSnippet = !(isField && hit.matchedIn === 'HEADER');
  const snippetHtml = showSnippet ? ui.highlight(ui.escapeHtml(hit.snippet || ''), query) : '';
  return `<div class="gs-row" role="button" tabindex="0"
      data-kind="${hit.kind}" data-group="${ui.escapeHtml(hit.groupId || '')}"
      data-base="${ui.escapeHtml(hit.baseProductId)}" data-product="${ui.escapeHtml(hit.productId || '')}"
      data-field="${ui.escapeHtml(hit.fieldId || '')}">
    <span class="gs-path">${group}${base}${productPart}</span>
    <span class="gs-title">${title}${isField ? tagBadges : ''}</span>
    <span class="gs-snippet">${matchBadge}${snippetHtml ? ` ${snippetHtml}` : ''}</span>
    <span class="gs-goto">${ui.escapeHtml(t('search.goto'))} ›</span>
  </div>`;
}

let searchTimer = null;
let searchSequence = 0;

/** Opens the global catalogue search dialog, which now spans every product group. */
function openGlobalSearch() {
  const modal = ui.openModal(t('search.title'), `
    <input class="gs-input" id="gsInput" type="search" autocomplete="off"
      placeholder="${ui.escapeHtml(t('search.placeholder'))}">
    <div class="gs-results" id="gsResults"></div>`, '', { help: searchHelpDoc });
  modal.root.classList.add('gs-modal');

  const input = modal.root.querySelector('#gsInput');
  const results = modal.root.querySelector('#gsResults');
  const scopeText = t('search.scopeAll');

  let timer = null;
  let sequence = 0;

  const render = (data, query) => {
    const head = `<div class="gs-results-head">
        <span>${ui.escapeHtml(scopeText)}</span>
        <span>${ui.escapeHtml(t('search.resultCount', data.total))}</span>
      </div>`;
    if (!data.hits.length) {
      results.innerHTML = `${head}<div class="gs-empty">${ui.escapeHtml(t('search.noResults'))}</div>`;
      return;
    }
    results.innerHTML = head + SEARCH_GROUPS
      .map((kind) => {
        const hits = data.hits.filter((hit) => hit.kind === kind);
        if (!hits.length) {
          return '';
        }
        return `<section class="gs-group">
          <div class="gs-group-head">${ui.escapeHtml(t(`search.group.${kind}`))}
            <span class="count">${hits.length}</span></div>
          ${hits.map((hit) => searchRow(hit, query)).join('')}
        </section>`;
      })
      .join('');
    results.querySelectorAll('.gs-row').forEach((row) => {
      const activate = () => {
        modal.close();
        locate(row.dataset);
      };
      row.addEventListener('click', activate);
      row.addEventListener('keydown', (event) => {
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault();
          activate();
        }
      });
    });
  };

  const run = async () => {
    const query = input.value.trim();
    const current = ++sequence;
    if (!query) {
      results.innerHTML = '';
      return;
    }
    try {
      // the search spans every product group: the hits carry the id of the group they belong to
      const data = await api.get(`/api/catalog/search?q=${encodeURIComponent(query)}`);
      if (current === sequence) {
        render(data, query);
      }
    } catch (error) {
      if (current === sequence) {
        ui.showError(error);
      }
    }
  };

  input.addEventListener('input', () => {
    clearTimeout(timer);
    timer = setTimeout(run, 180);
  });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      clearTimeout(timer);
      run();
    }
  });
  setTimeout(() => input.focus(), 40);
}

async function locate(dataset) {
  try {
    state.groupId = dataset.group || null;
    await loadGroups();
    await loadBase(dataset.base);
    if (dataset.kind === 'BASE_PRODUCT') {
      ui.flashElement(document.querySelector(`#baseList .item[data-base="${dataset.base}"]`));
      return;
    }
    if (dataset.kind === 'PRODUCT' || dataset.kind === 'PRODUCT_FIELD') {
      await openProductDrawer(dataset.product);
      if (dataset.kind === 'PRODUCT_FIELD' && drawerTable) {
        drawerTable.focusField(dataset.field);
      }
      return;
    }
    if (baseTable) {
      baseTable.focusField(dataset.field);
    }
  } catch (error) {
    ui.showError(error);
  }
}

// ------------------------------------------------------------- field compare

/** Options of one `<option>` of the compare dialog, keyed by `TYPE:id`. */
function compareOption(source) {
  const detail = source.type === 'BASE'
    ? `${source.groupName || t('products.group.ungrouped')}`
    : `${source.baseName || '—'}`;
  return `<option value="${ui.escapeHtml(`${source.type}:${source.id}`)}">${
    ui.escapeHtml(`${detail} · ${source.name}`)} (${source.fieldCount})</option>`;
}

/** One `<optgroup>` list of the compare dialog. */
function compareGroup(label, sources) {
  if (!sources.length) {
    return '';
  }
  return `<optgroup label="${ui.escapeHtml(label)}">${sources.map(compareOption).join('')}</optgroup>`;
}

/** Reads a `TYPE:id` selection back into the two fields the API expects. */
function readCompareSide(root, selector) {
  const value = root.querySelector(selector).value || '';
  const split = value.indexOf(':');
  return split < 0
    ? { type: '', id: '' }
    : { type: value.slice(0, split), id: value.slice(split + 1) };
}

/**
 * Opens the comparison setup dialog.
 *
 * @param leftSide side the caller already knows, so the field list it was opened from becomes the left
 *                 input; omitted, the currently selected base product is used when there is one
 */
async function openFieldCompare(leftSide) {
  let sources = state.compareSources;
  if (!sources) {
    try {
      sources = await api.get('/api/catalog/compare/sources');
      state.compareSources = sources;
    } catch (error) {
      ui.showError(error);
      return;
    }
  }
  const bases = sources.filter((source) => source.type === 'BASE');
  const products = sources.filter((source) => source.type === 'PRODUCT');
  const options = compareGroup(t('products.compare.baseGroup'), bases)
    + compareGroup(t('products.compare.productGroup'), products);
  const selected = leftSide ? `${leftSide.type}:${leftSide.id}`
    : (state.baseId ? `BASE:${state.baseId}` : '');
  const modal = ui.openModal(t('products.compare.title'), `
    <div class="hint" style="margin-bottom:10px">${ui.escapeHtml(t('products.compare.hint'))}</div>
    <div class="params cmp-params">
      <div class="field"><label>${ui.escapeHtml(t('products.compare.left'))}</label>
        <select id="fcLeft">${options}</select></div>
      <div class="cmp-swap">
        <button type="button" class="icon-btn" id="fcSwap"
                title="${ui.escapeHtml(t('products.compare.swap'))}"
                aria-label="${ui.escapeHtml(t('products.compare.swap'))}">
          <svg class="ico" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor"
               stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M12 5.5H4M6.2 3.3L4 5.5l2.2 2.2M4 10.5h8M9.8 8.3L12 10.5l-2.2 2.2"></path>
          </svg>
        </button>
      </div>
      <div class="field"><label>${ui.escapeHtml(t('products.compare.right'))}</label>
        <select id="fcRight">${options}</select></div>
    </div>
    <div class="field">
      <label class="setting"><input type="checkbox" id="fcOrder">
        ${ui.escapeHtml(t('products.compare.option.order'))}</label>
      <label class="setting"><input type="checkbox" id="fcExcludeManaged">
        ${ui.escapeHtml(t('products.compare.option.excludeManaged'))}</label>
      <label class="setting"><input type="checkbox" id="fcIgnoreCase" checked>
        ${ui.escapeHtml(t('products.compare.option.ignoreCase'))}</label>
      <label class="setting"><input type="checkbox" id="fcIgnoreRequired" checked>
        ${ui.escapeHtml(t('products.compare.option.ignoreRequired'))}</label>
    </div>`,
  `<button class="tool-btn" id="fcCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="fcStart">${ui.escapeHtml(t('products.compare.start'))}</button>`);
  const left = modal.root.querySelector('#fcLeft');
  const right = modal.root.querySelector('#fcRight');
  if (selected && [...left.options].some((option) => option.value === selected)) {
    left.value = selected;
  }
  // the same definition on both sides compares nothing, so the other side moves to a neighbour
  const avoidSame = () => {
    if (right.value === left.value && right.options.length > 1) {
      const next = [...right.options].find((option) => option.value !== left.value);
      if (next) {
        right.value = next.value;
      }
    }
  };
  left.addEventListener('change', avoidSame);
  avoidSame();
  modal.root.querySelector('#fcSwap').addEventListener('click', () => {
    const swap = left.value;
    left.value = right.value;
    right.value = swap;
  });

  modal.root.querySelector('#fcCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#fcStart').addEventListener('click', async () => {
    const leftSide = readCompareSide(modal.root, '#fcLeft');
    const rightSide = readCompareSide(modal.root, '#fcRight');
    if (!leftSide.id || !rightSide.id) {
      ui.toast(t('products.compare.needBoth'), 'error');
      return;
    }
    if (leftSide.type === rightSide.type && leftSide.id === rightSide.id) {
      ui.toast(t('products.compare.sameSide'), 'error');
      return;
    }
    try {
      const result = await api.post('/api/catalog/compare', {
        leftType: leftSide.type,
        leftId: leftSide.id,
        rightType: rightSide.type,
        rightId: rightSide.id,
        compareOrder: modal.root.querySelector('#fcOrder').checked,
        excludeManaged: modal.root.querySelector('#fcExcludeManaged').checked,
        ignoreCase: modal.root.querySelector('#fcIgnoreCase').checked,
        ignoreRequired: modal.root.querySelector('#fcIgnoreRequired').checked,
      });
      modal.close();
      renderFieldCompare(result);
    } catch (error) {
      ui.showError(error);
    }
  });
}

/**
 * One clickable summary chip of the comparison panel.
 *
 * <p>The chips stay `aria-pressed` buttons so the filter state is visible and reachable with the
 * keyboard; several of them combine into a union of the statuses they cover.
 */
function compareFilterChip(filter, cls, text) {
  return `<button type="button" class="chip cmp-filter ${cls}" data-filter="${filter}"
    aria-pressed="false" title="${ui.escapeHtml(t('products.compare.filterHint'))}">${
    ui.escapeHtml(text)}</button>`;
}

/** Human readable side label of the comparison result. */
function compareSideLabel(side) {
  return side.type === 'BASE'
    ? `${t('products.compare.baseGroup')} · ${side.name}`
    : `${side.baseName || '—'} › ${side.name}`;
}

/** Markup of one attribute difference row. */
function compareAttributeRow(diff) {
  const value = (text) => (text === null || text === undefined || text === ''
    ? '<span class="muted">—</span>' : ui.escapeHtml(text));
  return `<tr class="cmp-value">
    <td>${ui.escapeHtml(t(`products.compare.attr.${diff.attribute}`))}</td>
    <td class="mono">${value(diff.leftValue)}</td>
    <td class="mono">${value(diff.rightValue)}</td>
  </tr>`;
}

/** Independent panel with the field by field difference of two definitions. */
function renderFieldCompare(result) {
  const host = ui.byId('drawerHost') || document.body;
  const backdrop = document.createElement('div');
  backdrop.className = 'drawer-backdrop';
  const header = (text, missing) => (missing
    ? '<span class="muted">—</span>'
    : ui.escapeHtml(text));
  const rows = result.fields.map((field, index) => {
    const attributes = field.attributes.map((diff) => `<span class="chip muted">${
      ui.escapeHtml(t(`products.compare.attr.${diff.attribute}`))}</span>`).join(' ');
    const expandable = field.attributes.length > 0;
    const chips = field.managed && !result.options.excludeManaged
      ? ` <span class="chip muted">${ui.escapeHtml(t('products.compare.managed'))}</span>` : '';
    return `
      <tr class="cmp-field cmp-${field.status.toLowerCase()}" data-cmp-row="${index}"
          data-status="${field.status}" data-detail="${expandable ? 1 : 0}"
          data-search="${ui.escapeHtml(`${field.leftHeader || ''} ${field.rightHeader || ''} ${
            field.leftFieldKey || ''} ${field.rightFieldKey || ''}`.toLowerCase())}">
        <td>${ui.escapeHtml(t(`products.compare.status.${field.status}`))}</td>
        <td title="${ui.escapeHtml(field.leftFieldKey || '')}">${header(field.leftHeader,
          !field.leftHeader)}${fieldBadges({
    keyField: field.leftKeyField, blankColumn: field.leftBlankColumn })}${chips}</td>
        <td title="${ui.escapeHtml(field.rightFieldKey || '')}">${header(field.rightHeader,
          !field.rightHeader)}${fieldBadges({
    keyField: field.rightKeyField, blankColumn: field.rightBlankColumn })}</td>
        <td class="num">${field.leftIndex || '—'} → ${field.rightIndex || '—'}</td>
        <td class="attr-chips">${attributes || '<span class="muted">—</span>'}</td>
        <td class="num">${expandable ? ui.icon('expand', 12) : ''}</td>
      </tr>
      ${expandable ? `<tr class="cmp-detail" data-cmp-detail="${index}" hidden><td colspan="6">
        <table class="cmp-table"><thead><tr>
          <th>${ui.escapeHtml(t('products.compare.col.attribute'))}</th>
          <th>${ui.escapeHtml(t('products.compare.col.leftValue'))}</th>
          <th>${ui.escapeHtml(t('products.compare.col.rightValue'))}</th>
        </tr></thead><tbody>${field.attributes.map(compareAttributeRow).join('')}</tbody></table>
      </td></tr>` : ''}`;
  }).join('');
  const summary = result.summary;
  const optionsOn = t('products.compare.optionsOn',
    result.options.compareOrder ? t('products.compare.option.order') : '—',
    result.options.excludeManaged ? t('products.compare.option.excludeManaged') : '—',
    result.options.ignoreCase ? t('products.compare.caseIgnore')
      : t('products.compare.caseSensitive'),
    result.options.ignoreRequired ? t('products.compare.option.ignoreRequired') : '—',
    t('products.compare.matchBy.header'));
  backdrop.innerHTML = `
    <div class="drawer wide cmp" role="dialog" aria-modal="true">
      <div class="drawer-head">
        <div>
          <h3>${ui.escapeHtml(t('products.compare.summary'))}</h3>
          <div class="mono-sm">${ui.escapeHtml(compareSideLabel(result.left))} ↔ ${
            ui.escapeHtml(compareSideLabel(result.right))} · ${ui.escapeHtml(optionsOn)}</div>
        </div>
        <div class="row-actions">
          <button class="modal-close" id="fcClose" aria-label="${ui.escapeHtml(t('common.close'))}">×</button>
        </div>
      </div>
      <div class="drawer-body">
        <div class="cmp-summary">
          ${compareFilterChip('DIFFERENT', summary.fieldsDifferent ? 'fail' : 'muted',
            t('products.compare.chip.different', summary.fieldsDifferent))}
          ${compareFilterChip('SAME', 'muted',
            t('products.compare.chip.same', summary.fieldsSame))}
          ${result.options.compareOrder ? compareFilterChip('MOVED',
            summary.fieldsMoved ? 'warn' : 'muted',
            t('products.compare.chip.moved', summary.fieldsMoved)) : ''}
          ${compareFilterChip('LEFT_ONLY', 'muted',
            t('products.compare.chip.leftOnly', summary.fieldsLeftOnly))}
          ${compareFilterChip('RIGHT_ONLY', 'muted',
            t('products.compare.chip.rightOnly', summary.fieldsRightOnly))}
          ${compareFilterChip('MATCHED', 'muted',
            t('products.compare.chip.compared', summary.fieldsCompared))}
          ${summary.managedExcluded ? `<span class="chip muted">${ui.escapeHtml(
            t('products.compare.chip.excluded', summary.managedExcluded))}</span>` : ''}
        </div>
        <div class="filters-bar">
          <div class="filter-input">
            ${ui.icon('search', 14)}
            <input type="search" id="fcFilter" autocomplete="off"
                   placeholder="${ui.escapeHtml(t('products.compare.search'))}">
          </div>
          <label class="setting"><input type="checkbox" id="fcOnlyDiff">
            ${ui.escapeHtml(t('products.compare.onlyDiff'))}</label>
          <span class="filters-count" id="fcCount"></span>
        </div>
        <div class="table-wrap">
          <table class="cmp-table" id="fcTable">
            <thead><tr>
              <th>${ui.escapeHtml(t('products.compare.col.status'))}</th>
              <th>${ui.escapeHtml(t('products.compare.col.left'))}</th>
              <th>${ui.escapeHtml(t('products.compare.col.right'))}</th>
              <th class="num">${ui.escapeHtml(t('products.compare.col.order'))}</th>
              <th>${ui.escapeHtml(t('products.compare.col.attributes'))}</th>
              <th></th>
            </tr></thead>
            <tbody>${rows || `<tr><td colspan="6" class="empty">${
              ui.escapeHtml(t('products.compare.empty'))}</td></tr>`}</tbody>
          </table>
        </div>
      </div>
    </div>`;
  host.appendChild(backdrop);

  const filter = backdrop.querySelector('#fcFilter');
  const onlyDiff = backdrop.querySelector('#fcOnlyDiff');
  const count = backdrop.querySelector('#fcCount');
  const fields = [...backdrop.querySelectorAll('#fcTable tbody tr.cmp-field')];
  // a chip covers one status, the matched chip the three states of a paired field
  const filters = new Set();
  const matchesFilter = (status) => {
    if (!filters.size) {
      return true;
    }
    for (const name of filters) {
      if (name === status) {
        return true;
      }
      if (name === 'MATCHED' && status !== 'LEFT_ONLY' && status !== 'RIGHT_ONLY') {
        return true;
      }
    }
    return false;
  };
  const apply = () => {
    const needle = filter.value.trim().toLowerCase();
    let shown = 0;
    fields.forEach((row) => {
      const status = row.dataset.status || '';
      const matches = (!needle || (row.dataset.search || '').includes(needle))
        && matchesFilter(status);
      row.hidden = !matches || (onlyDiff.checked && status === 'SAME');
      if (row.hidden) {
        const detail = backdrop.querySelector(`[data-cmp-detail="${row.dataset.cmpRow}"]`);
        if (detail) {
          detail.hidden = true;
        }
      } else {
        shown++;
      }
    });
    count.textContent = t('products.compare.count', shown, fields.length);
  };
  filter.addEventListener('input', apply);
  onlyDiff.addEventListener('change', apply);
  backdrop.querySelectorAll('.cmp-filter').forEach((chip) => {
    chip.addEventListener('click', () => {
      const name = chip.dataset.filter;
      if (filters.has(name)) {
        filters.delete(name);
      } else {
        filters.add(name);
      }
      chip.setAttribute('aria-pressed', String(filters.has(name)));
      apply();
    });
  });
  apply();

  const close = () => {
    backdrop.remove();
    document.removeEventListener('keydown', onKey);
  };
  const onKey = (event) => {
    if (event.key === 'Escape') {
      close();
    }
  };
  backdrop.addEventListener('click', (event) => {
    if (event.target === backdrop) {
      close();
      return;
    }
    const row = event.target.closest('[data-cmp-row]');
    if (row && row.dataset.detail === '1') {
      const detail = backdrop.querySelector(`[data-cmp-detail="${row.dataset.cmpRow}"]`);
      if (detail) {
        detail.hidden = !detail.hidden;
      }
    }
  });
  backdrop.querySelector('#fcClose').addEventListener('click', close);
  document.addEventListener('keydown', onKey);
}

// ---------------------------------------------------------------------- init

async function init() {
  const ctx = await ui.initShell();
  if (!ctx) {
    return;
  }
  try {
    state.options = await api.get('/api/meta/options');
    state.metaSets = await api.get('/api/meta/sets');
    state.fieldFormats = await api.get('/api/meta/field-formats');
  } catch (error) {
    ui.showError(error);
  }
  try {
    state.rules = await loadRules(true);
  } catch (error) {
    state.rules = [];
  }

  baseTable = createFieldTable({
    root: ui.byId('baseFieldTable'),
    showBaseOrder: false,
    locked: true,
    onEdit: (field) => openFieldEditor(field),
    onDelete: (field) => deleteBaseField(field),
    onReorder: (fieldIds) => reorderBaseFields(fieldIds),
    onLockedAction: () => ui.toast(t('products.lock.actionHint'), 'error'),
  setName: metaSetName,
  formatLabel: fieldFormatLabel,
  });
  baseTable.setOptions(state.options);

  ui.on('btnNewBase', 'click', openBaseEditor);
  ui.on('btnCompareBase', 'click', () => openFieldCompare(
    state.baseId ? { type: 'BASE', id: state.baseId } : null));
  ui.on('btnEditBase', 'click', openBaseMetaEditor);
  ui.on('btnDeleteBase', 'click', deleteBase);
  ui.on('btnKeyField', 'click', () => {
    const base = state.base;
    if (!base || state.baseLocked) {
      ui.toast(t('products.lock.actionHint'), 'error');
      return;
    }
    openKeyFieldDialog({
      kind: 'BASE',
      ownerId: base.baseProduct.id,
      fields: base.fields || [],
      onSaved: () => refreshBaseKeepingLock(base.baseProduct.id),
    });
  });
  ui.on('btnAddField', 'click', () => openFieldEditor(null));
  ui.on('btnQuickFields', 'click', () => openQuickFields({ kind: 'BASE' }));
  ui.on('btnNewProduct', 'click', openProductCreator);
  ui.on('btnGlobalSearch', 'click', openGlobalSearch);
  ui.on('btnLockBase', 'click', () => {
    if (!state.base) {
      return;
    }
    state.baseLocked = !state.baseLocked;
    baseTable.setLocked(state.baseLocked);
    applyLockUi();
  });
  document.addEventListener('keydown', (event) => {
    if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') {
      event.preventDefault();
      openGlobalSearch();
    }
  });
  bindDefinitionBackup('PRODUCT', {
    sql: 'btnExportSql',
    xlsx: 'btnExportXlsx',
    import: 'btnImportDefinitions',
  }, {
    label: t('definitions.scope.product'),
    onApplied: refreshAll,
  });
  await refreshAll();
}

init();
