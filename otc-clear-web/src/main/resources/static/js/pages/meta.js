import * as api from '../api.js';
import * as ui from '../ui.js';
import { bindDefinitionBackup } from '../definition-backup.js';
import { invalidateRules } from '../validation-editor.js';

const t = ui.t;

const state = {
  sets: [],
  setId: null,
};

/** Built-in value type set the user extends; the id is fixed by the seed (see RequiredMeta). */
const BUILT_IN_VALUE_TYPE_SET_ID = '10000000-0000-4000-8000-000000000004';

/** Display label of a meta set kind. */
function kindLabel(type) {
  if (type === 'SYSTEM') {
    return t('meta.kind.system');
  }
  if (type === 'FORMULA') {
    return t('meta.kind.formula');
  }
  if (type === 'TAG') {
    return t('meta.kind.tag');
  }
  if (type === 'FORMAT') {
    return t('meta.kind.format');
  }
  return type === 'VALIDATION' ? t('meta.kind.validation') : t('meta.kind.value');
}

/** True when the set is the built-in value type dictionary the field editor reads. */
function isValueTypeSet(entry) {
  return Boolean(entry && entry.set.id === BUILT_IN_VALUE_TYPE_SET_ID);
}

/** True when the item is the value type member created by a set's value type switch. */
function isValueTypeLink(entry, item) {
  return isValueTypeSet(entry) && Boolean(item && item.refSetId);
}

/** True when the current set is maintained by the application and therefore read-only. */
function isSystemSet(entry) {
  return Boolean(entry && entry.set.type === 'SYSTEM');
}

/** True when the current set holds field validation rules. */
function isRuleSet() {
  const entry = currentSet();
  return Boolean(entry && entry.set.type === 'VALIDATION');
}

/**
 * True when a member carries a content besides its name; such a set cannot take a name-only batch,
 * because a formula, an expression or a format spec is what the member means.
 */
function carriesContent(set) {
  return Boolean(set) && (set.type === 'FORMULA' || set.type === 'VALIDATION'
    || (set.kind || set.type) === 'FORMAT');
}

function currentSet() {
  return state.sets.find((entry) => entry.set.id === state.setId) || null;
}

/** Name of a meta set, falling back to its id when the set is not loaded. */
function refSetName(setId) {
  const entry = state.sets.find((row) => row.set.id === setId);
  return entry ? entry.set.name : setId;
}

function renderSetList() {
  const host = ui.byId('setList');
  if (!state.sets.length) {
    host.innerHTML = `<div class="item muted">${ui.escapeHtml(t('meta.sidebar.empty'))}</div>`;
    return;
  }
  host.innerHTML = state.sets
    .map(({ set }) => {
      const active = set.id === state.setId ? 'active' : '';
      const source = set.type === 'SYSTEM'
        ? t('meta.kind.system')
        : (set.builtIn ? t('meta.builtIn') : t('meta.customSet'));
      const setKind = kindLabel(set.kind || set.type);
      const alias = set.nickName ? ` · ${set.nickName}` : '';
      // a custom set switched on as a field value type is worth calling out: it also feeds the
      // field editor's type dropdown, which the source / kind line alone does not tell
      const valueBadge = !set.builtIn && set.valueTypeLinked
        ? `<span class="item-tag" title="${ui.escapeHtml(t('meta.valueType'))}">${
          ui.escapeHtml(t('meta.valueTypeBadge'))}</span>`
        : '';
      return `<div class="item ${active}" data-set="${ui.escapeHtml(set.id)}">
        <div class="item-id">${ui.escapeHtml(set.name)}${valueBadge}</div>
        <div class="item-sub">${ui.escapeHtml(alias)}${ui.escapeHtml(source)} · ${
  ui.escapeHtml(setKind)} · ${set.itemCount}</div>
      </div>`;
    })
    .join('');
  host.querySelectorAll('.item[data-set]').forEach((node) => {
    node.addEventListener('click', () => {
      state.setId = node.dataset.set;
      renderSetList();
      renderSetPanel();
    });
  });
}

function renderSetPanel() {
  const entry = currentSet();
  const system = isSystemSet(entry);
  ui.byId('btnEditSet').disabled = !entry || system;
  ui.byId('btnDeleteSet').disabled = !entry || entry.set.builtIn || system;
  ui.byId('btnNewItem').disabled = !entry || system;
  ui.byId('btnBulkItems').disabled = !entry || system || carriesContent(entry.set);
  // the value formats come with the code, so the format dictionary explains how to extend them
  ui.byId('btnFormatHelp').classList.toggle('hidden',
    !entry || (entry.set.kind || entry.set.type) !== 'FORMAT');
  ui.byId('setPlaceholder').classList.toggle('hidden', Boolean(entry));
  ui.byId('setMeta').classList.toggle('hidden', !entry);
  ui.byId('setTableWrap').classList.toggle('hidden', !entry);
  if (!entry) {
    ui.byId('setTitle').textContent = t('meta.panel.placeholder.title');
    return;
  }
  const set = entry.set;
  const setKind = kindLabel(set.kind || set.type);
  const sourceLabel = system ? t('meta.source.system')
    : (set.builtIn ? t('meta.builtIn') : t('meta.customSet'));
  const typeSummary = [sourceLabel, setKind, set.valueTypeLinked ? t('meta.valueType') : null,
    system ? t('meta.readOnly') : null].filter(Boolean).join(' · ');
  ui.byId('setTitle').textContent = set.name;
  ui.byId('setTitle').title = `ID: ${set.id}`;
  const kvLabel = (key) => ui.escapeHtml(`${t(key)}${t('common.labelSeparator')}`);
  ui.byId('setMeta').innerHTML = `
    <div class="kv">
      <span class="k">${kvLabel('meta.column.type')}</span>
      <span class="v">${ui.escapeHtml(typeSummary)}</span>
      <span class="k">${kvLabel('meta.column.items')}</span>
      <span class="v">${set.itemCount}</span>
      <span class="k">${kvLabel('common.description')}</span>
      <span class="v">${ui.escapeHtml(set.description || '—')}</span>
    </div>`;

  // formulas, rule expressions and format specs carry a content; for the other kinds the name is the value
  const showContent = carriesContent(set);
  const contentHead = ui.byId('thContent');
  if (contentHead) {
    contentHead.hidden = !showContent;
  }

  // a system set is read-only, so its order cannot change either
  const canDrag = !system && entry.items.length > 1;
  const rows = entry.items
    .map((item) => {
      const fixed = item.readonly || system;
      // a linked value type is maintained by the switch of its set, so it can only be removed here
      const link = isValueTypeLink(entry, item);
      const contentCell = showContent
        ? `<td class="mono">${item.content ? ui.escapeHtml(item.content) : '<span class="muted">—</span>'}${
  set.type === 'VALIDATION' && item.content
    ? ` <span class="chip ${item.severity === 'ERROR' ? 'fail' : 'warn'}" title="${ui.escapeHtml(
      t('meta.form.severityHint'))}">${ui.escapeHtml(item.severity === 'ERROR'
      ? t('meta.severity.errorShort') : t('meta.severity.warnShort'))}</span>`
    : ''}</td>`
        : '';
      const grip = canDrag
        ? `<span class="drag-grip" title="${ui.escapeHtml(t('meta.dragHint'))}">${ui.icon('grip', 12)}</span>`
        : '';
      return `
      <tr data-item="${ui.escapeHtml(item.id)}" draggable="${canDrag}">
        <td class="num col-no">${grip}<span class="no-value">${item.sortOrder}</span></td>
        <td title="ID: ${ui.escapeHtml(item.id)}">${ui.escapeHtml(item.label)}</td>
        <td>${item.nickName ? ui.escapeHtml(item.nickName) : '<span class="muted">—</span>'}</td>
        ${contentCell}
        <td>${item.refSetId
          ? `<span class="chip info" title="${ui.escapeHtml(item.refSetId)}">${
            ui.escapeHtml(refSetName(item.refSetId))}</span>`
          : '<span class="muted">—</span>'}</td>
        <td>${item.enabled
          ? `<span class="badge pass">${ui.escapeHtml(t('meta.enabled'))}</span>`
          : `<span class="badge muted">${ui.escapeHtml(t('meta.disabled'))}</span>`}</td>
        <td>${ui.longTextCell(item.remark, 26)}</td>
        <td>
          <div class="row-actions">
            ${fixed || link ? '' : ui.iconButton('edit', t('common.edit'), 'sm', 'data-act="edit"')}
            ${fixed ? '' : ui.iconButton('trash', t('common.delete'), 'sm danger', 'data-act="delete"')}
          </div>
        </td>
      </tr>`;
    })
    .join('');
  const body = ui.byId('itemRows');
  body.innerHTML = rows || `<tr><td class="empty" colspan="${showContent ? 8 : 7}">${
    ui.escapeHtml(t('common.none'))}</td></tr>`;
  // the item of a row is looked up once per row instead of scanning the list for every row
  const itemsById = new Map(entry.items.map((item) => [item.id, item]));
  body.querySelectorAll('tr[data-item]').forEach((row) => {
    const item = itemsById.get(row.dataset.item);
    row.querySelectorAll('button[data-act]').forEach((button) => {
      button.addEventListener('click', () => {
        if (button.dataset.act === 'edit') {
          openItemEditor(item);
        } else {
          deleteItem(item);
        }
      });
    });
  });
  ui.bindLongText(body);
}

async function load() {
  state.sets = await api.get('/api/meta/sets');
  if (!state.sets.some((entry) => entry.set.id === state.setId)) {
    state.setId = state.sets.length ? state.sets[0].set.id : null;
  }
  renderSetList();
  renderSetPanel();
}

function setOptions(excludeSetId, kind) {
  return state.sets
    // only a custom dictionary of the same kind can be referenced: a system set is read-only, a
    // built-in one is composed into the value types or the catalogue by the application itself
    .filter((entry) => entry.set.id !== excludeSetId
      && entry.set.type !== 'SYSTEM'
      && !entry.set.builtIn
      && (!kind || (entry.set.kind || entry.set.type) === kind))
    .map((entry) => `<option value="${ui.escapeHtml(entry.set.id)}">${ui.escapeHtml(
      `${entry.set.name}`)}</option>`)
    .join('');
}

// the first character marks the owner: '$' for a system set, '_' for a built-in set, a letter otherwise
const SET_NAME_PATTERN = /^[A-Za-z][A-Za-z0-9_$]*$/;
const BUILT_IN_SET_NAME_PATTERN = /^_[A-Za-z0-9_$]*$/;

/** Reason a set name is not acceptable, or null when it is. */
function setNameError(value, builtIn) {
  const text = (value || '').trim();
  if (!text) {
    return t('meta.toast.setNameRequired');
  }
  const pattern = builtIn ? BUILT_IN_SET_NAME_PATTERN : SET_NAME_PATTERN;
  if (text.length <= 64 && pattern.test(text)) {
    return null;
  }
  return t(builtIn ? 'meta.toast.setNameInvalidBuiltIn' : 'meta.toast.setNameInvalid');
}

/**
 * Live validation of the set name field: highlights the hint and disables the save button while the
 * value is empty or does not match the name rule.
 *
 * @param root dialog root
 * @param inputSelector name input
 * @param hintSelector hint element below the input
 * @param saveSelector save button
 * @returns function telling whether the current value can be saved
 */
function bindSetNameInput(root, inputSelector, hintSelector, saveSelector, builtIn) {
  const input = root.querySelector(inputSelector);
  const hint = root.querySelector(hintSelector);
  const save = root.querySelector(saveSelector);
  const check = () => {
    const error = setNameError(input.value, builtIn);
    hint.classList.toggle('error', Boolean(error));
    hint.textContent = error || t(builtIn ? 'meta.form.setNameHintBuiltIn' : 'meta.form.setNameHint');
    save.disabled = Boolean(error);
    return !error;
  };
  input.addEventListener('input', check);
  check();
  return check;
}

/**
 * Help document of the create / edit set dialog; both share the field sections and differ in the
 * dialog specific intro, the order section and the notes.
 */
function setHelpDoc(editing, set) {
  const bullets = (prefix, count) => Array.from({ length: count }, (_, index) => t(`${prefix}.b${index + 1}`));
  const sections = [{ title: t('meta.help.name.title'), bullets: bullets('meta.help.name', 2) }];
  if (editing) {
    sections.push({ title: t('meta.help.sort.title'), bullets: bullets('meta.help.sort', 1) });
  }
  sections.push(
    { title: t('meta.help.kind.title'), bullets: bullets('meta.help.kind', 5) },
    { title: t('meta.help.valueType.title'), bullets: bullets('meta.help.valueType', 3) },
    { title: t('meta.help.desc.title'), bullets: bullets('meta.help.desc', 1) },
  );
  const scope = editing ? 'meta.help.editSet' : 'meta.help.newSet';
  const notes = editing
    ? [`${scope}.n1`, `${scope}.n2`, `${scope}.n3`, `${scope}.n4`]
    : [`${scope}.n1`, `${scope}.n2`, `${scope}.n3`];
  if (set && set.builtIn) {
    notes.push(`${scope}.n5`);
  }
  return {
    title: t(`${scope}.title`),
    body: ui.helpDoc({
      intro: t(`${scope}.intro`),
      sections,
      notesTitle: t('common.notes'),
      notes: notes.map((key) => t(key)),
    }),
  };
}

/**
 * Help document of the value format dictionary: the formats and their parsers live in the code, so
 * this explains the three places to touch when a new format has to be supported.
 */
function formatHelpDoc() {
  const bullets = (prefix, count) => Array.from({ length: count }, (_, index) => t(`${prefix}.b${index + 1}`));
  return {
    title: t('meta.help.format.title'),
    body: ui.helpDoc({
      intro: t('meta.help.format.intro'),
      sections: [
        { title: t('meta.help.format.step.title'), bullets: bullets('meta.help.format.step', 3) },
        { title: t('meta.help.format.spec.title'), bullets: bullets('meta.help.format.spec', 3) },
        { title: t('meta.help.format.result.title'), bullets: bullets('meta.help.format.result', 3) },
      ],
      notesTitle: t('common.notes'),
      notes: ['n1', 'n2', 'n3'].map((key) => t(`meta.help.format.notes.${key}`)),
    }),
  };
}

/**
 * Markup of the "as field value type" switch: only a value set can offer its values to the field
 * editor, and a value type still used by fields cannot be withdrawn.
 *
 * @param prefix id prefix of the create (ms) or edit (es) dialog
 * @param set    stored set when editing
 */
function valueTypeSwitchHtml(prefix, set) {
  const locked = Boolean(set) && set.valueTypeUsage > 0;
  const hint = locked
    ? t('meta.form.valueTypeLockedHint', set.valueTypeUsage)
    : t('meta.form.valueTypeHint');
  return `
      <div class="field" id="${prefix}ValueTypeField" hidden>
        <label class="switch ${set && set.valueTypeLinked ? 'on' : ''}" id="${prefix}ValueTypeSwitch">
          <input type="checkbox" id="${prefix}ValueType"${set && set.valueTypeLinked ? ' checked' : ''}${
  locked ? ' disabled' : ''}>
          <span class="switch-track"><span class="switch-thumb"></span></span>
          <span class="switch-label">${ui.escapeHtml(t('meta.form.valueType'))}</span>
        </label>
        <div class="hint" id="${prefix}ValueTypeHint">${ui.escapeHtml(hint)}</div>
      </div>`;
}

/**
 * Shows the switch only while the value kind is selected and keeps its visual state in step.
 *
 * @param root   dialog root
 * @param prefix id prefix of the dialog
 * @param kind   select element holding the chosen content type
 */
function bindValueTypeSwitch(root, prefix, kind) {
  const field = root.querySelector(`#${prefix}ValueTypeField`);
  const box = root.querySelector(`#${prefix}ValueType`);
  const shell = root.querySelector(`#${prefix}ValueTypeSwitch`);
  if (!field || !box) {
    return;
  }
  const sync = () => {
    field.hidden = kind.value !== 'VALUE';
    if (field.hidden) {
      box.checked = false;
    }
    shell.classList.toggle('on', box.checked);
  };
  box.addEventListener('change', sync);
  kind.addEventListener('change', sync);
  sync();
}

/** Value of the switch, or null when the dialog does not offer it for the chosen kind. */
function valueTypeFlag(root, prefix, kind) {
  const field = root.querySelector(`#${prefix}ValueTypeField`);
  const box = root.querySelector(`#${prefix}ValueType`);
  if (!field || !box || field.hidden || kind.value !== 'VALUE') {
    return null;
  }
  return box.checked;
}

function openSetEditor() {
  const modal = ui.openModal(t('meta.btn.newSet'), `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('products.form.displayName'))}</label>
        <input id="msName" type="text" placeholder="VALUE_TYPE" maxlength="64" autocomplete="off">
        <div class="hint" id="msNameHint">${ui.escapeHtml(t('meta.form.setNameHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('meta.form.kind'))}</label>
        <select id="msKind">
          <option value="VALUE">${ui.escapeHtml(t('meta.kind.value'))}</option>
          <option value="FORMULA">${ui.escapeHtml(t('meta.kind.formula'))}</option>
          <option value="TAG">${ui.escapeHtml(t('meta.kind.tag'))}</option>
          <option value="VALIDATION">${ui.escapeHtml(t('meta.kind.validation'))}</option>
        </select></div>
      ${valueTypeSwitchHtml('ms')}
    </div>
    <div class="field"><label>${ui.escapeHtml(t('common.description'))}</label>
      <input id="msDesc" type="text" placeholder="${ui.escapeHtml(t('products.form.optionalHint'))}"></div>`,
  `<button class="tool-btn" id="msCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="msSave">${ui.escapeHtml(t('common.add'))}</button>`,
  { help: () => setHelpDoc(false) });
  const checkName = bindSetNameInput(modal.root, '#msName', '#msNameHint', '#msSave');
  const msKind = modal.root.querySelector('#msKind');
  bindValueTypeSwitch(modal.root, 'ms', msKind);
  modal.root.querySelector('#msCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#msSave').addEventListener('click', async () => {
    if (!checkName()) {
      return;
    }
    try {
      const created = await api.post('/api/meta/sets', {
        name: modal.root.querySelector('#msName').value.trim(),
        description: modal.root.querySelector('#msDesc').value.trim() || null,
        type: msKind.value,
        asValueType: valueTypeFlag(modal.root, 'ms', msKind) === true,
      });
      modal.close();
      ui.toast(t('meta.toast.setCreated', created.name), 'ok');
      state.setId = created.id;
      await load();
    } catch (error) {
      ui.showError(error);
    }
  });
}

function openSetMetaEditor() {
  const entry = currentSet();
  if (!entry) {
    return;
  }
  const set = entry.set;
  const modal = ui.openModal(`${t('meta.btn.editSet')} · ${set.name}`, `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('products.form.displayName'))}</label>
        <input id="esName" type="text" value="${ui.escapeHtml(set.name)}" maxlength="64" autocomplete="off">
        <div class="hint" id="esNameHint">${ui.escapeHtml(t('meta.form.setNameHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.sortOrder'))}</label>
        <input id="esOrder" type="number" min="0" value="${set.sortOrder}"></div>
      <div class="field"><label>${ui.escapeHtml(t('meta.form.kind'))}</label>
        <select id="esKind"${set.builtIn ? ' disabled' : ''}>
          <option value="VALUE"${set.type === 'VALUE' ? ' selected' : ''}>${
  ui.escapeHtml(t('meta.kind.value'))}</option>
          <option value="FORMULA"${set.type === 'FORMULA' ? ' selected' : ''}>${
  ui.escapeHtml(t('meta.kind.formula'))}</option>
          <option value="TAG"${set.type === 'TAG' ? ' selected' : ''}>${
  ui.escapeHtml(t('meta.kind.tag'))}</option>
          <option value="VALIDATION"${set.type === 'VALIDATION' ? ' selected' : ''}>${
  ui.escapeHtml(t('meta.kind.validation'))}</option>
        </select>${set.builtIn ? `<div class="hint">${ui.escapeHtml(t('meta.form.builtInKindHint'))}</div>` : ''}</div>
      ${valueTypeSwitchHtml('es', set)}
    </div>
    <div class="field"><label>${ui.escapeHtml(t('common.description'))}</label>
      <input id="esDesc" type="text" value="${ui.escapeHtml(set.description || '')}"></div>`,
  `<button class="tool-btn" id="esCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="esSave">${ui.escapeHtml(t('common.save'))}</button>`,
  { help: () => setHelpDoc(true, set) });
  const checkName = bindSetNameInput(modal.root, '#esName', '#esNameHint', '#esSave', set.builtIn);
  const esKind = modal.root.querySelector('#esKind');
  // a built-in set is composed by the application, so it never offers itself as a field value type
  if (!set.builtIn) {
    bindValueTypeSwitch(modal.root, 'es', esKind);
  }
  modal.root.querySelector('.modal-head h3').title = `ID: ${set.id}`;
  modal.root.querySelector('#esCancel').addEventListener('click', modal.close);
  modal.root.querySelector('#esSave').addEventListener('click', async () => {
    if (!checkName()) {
      return;
    }
    try {
      await api.patch(`/api/meta/sets/${encodeURIComponent(set.id)}`, {
        name: modal.root.querySelector('#esName').value.trim(),
        // the dialog has no alias field, keep whatever the set already stores
        nickName: set.nickName || null,
        description: modal.root.querySelector('#esDesc').value.trim() || null,
        sortOrder: Number(modal.root.querySelector('#esOrder').value) || set.sortOrder,
        type: esKind.value,
        asValueType: set.builtIn ? null : valueTypeFlag(modal.root, 'es', esKind),
      });
      modal.close();
      ui.toast(t('meta.toast.setSaved'), 'ok');
      await load();
    } catch (error) {
      ui.showError(error);
    }
  });
}

async function deleteSet() {
  const entry = currentSet();
  if (!entry) {
    return;
  }
  const set = entry.set;
  if (!window.confirm(t('meta.confirm.deleteSet', set.name))) {
    return;
  }
  try {
    await api.del(`/api/meta/sets/${encodeURIComponent(set.id)}`);
    ui.toast(t('meta.toast.setDeleted'), 'ok');
    state.setId = null;
    await load();
  } catch (error) {
    ui.showError(error);
  }
}

/**
 * Help document of the create / edit item dialog; the sections follow the fields of the set kind, so a
 * formula set explains the content and a rule set the expression.
 */
function itemHelpDoc(entry, editing) {
  const bullets = (prefix, count) => Array.from({ length: count }, (_, index) => t(`${prefix}.b${index + 1}`));
  const sections = [
    { title: t('meta.help.item.name.title'), bullets: bullets('meta.help.item.name', 3) },
    { title: t('meta.help.item.alias.title'), bullets: bullets('meta.help.item.alias', 1) },
    { title: t('meta.help.item.ref.title'), bullets: bullets('meta.help.item.ref', 1) },
    { title: t('meta.help.item.order.title'), bullets: bullets('meta.help.item.order', 2) },
    { title: t('meta.help.item.status.title'), bullets: bullets('meta.help.item.status', 1) },
  ];
  if (entry.set.type === 'VALIDATION') {
    sections.push({ title: t('meta.help.item.rule.title'), bullets: bullets('meta.help.item.rule', 3) });
  } else if (entry.set.type === 'FORMULA') {
    sections.push({ title: t('meta.help.item.content.title'), bullets: bullets('meta.help.item.content', 1) });
  }
  sections.push({ title: t('meta.help.item.remark.title'), bullets: bullets('meta.help.item.remark', 1) });
  const notes = ['c1', 'c2', 'c3'].map((key) => t(`meta.help.item.notes.${key}`));
  if (entry.set.id === BUILT_IN_VALUE_TYPE_SET_ID) {
    notes.push(t('meta.help.item.notes.c5'), t('meta.help.item.notes.c6'));
  }
  if (editing) {
    notes.push(t('meta.help.item.notes.c4'));
  }
  const scope = editing ? 'meta.help.editItem' : 'meta.help.newItem';
  return {
    title: t(`${scope}.title`),
    body: ui.helpDoc({
      intro: t(`${scope}.intro`),
      sections,
      notesTitle: t('common.notes'),
      notes,
    }),
  };
}

function openItemEditor(item) {
  const entry = currentSet();
  if (!entry) {
    return;
  }
  const editing = Boolean(item);
  const isRule = entry.set.type === 'VALIDATION';
  const ruleType = editing && item.ruleType ? item.ruleType : 'REGEX';
  const severity = editing && item.severity ? item.severity : 'WARN';
  const ruleForm = isRule ? `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('meta.form.ruleType'))}</label>
        <select id="miRuleType">
          <option value="REGEX"${ruleType === 'REGEX' ? ' selected' : ''}>${ui.escapeHtml(t('meta.ruleType.regex'))}</option>
          <option value="WILDCARD"${ruleType === 'WILDCARD' ? ' selected' : ''}>${ui.escapeHtml(t('meta.ruleType.wildcard'))}</option>
        </select></div>
      <div class="field"><label>${ui.escapeHtml(t('meta.form.severity'))}</label>
        <select id="miSeverity">
          <option value="WARN"${severity === 'WARN' ? ' selected' : ''}>${ui.escapeHtml(t('meta.severity.warn'))}</option>
          <option value="ERROR"${severity === 'ERROR' ? ' selected' : ''}>${ui.escapeHtml(t('meta.severity.error'))}</option>
        </select>
        <div class="hint">${ui.escapeHtml(t('meta.form.severityHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('meta.form.rulePattern'))}</label>
        <input id="miContent" type="text" class="mono" placeholder="${ui.escapeHtml(
    ruleType === 'REGEX' ? '^[A-Z]{3}$' : '???')}" value="${editing ? ui.escapeHtml(item.content || '') : ''}">
        <div class="hint" id="miPatternState"></div></div>
    </div>
    <div class="field"><label>${ui.escapeHtml(t('meta.form.ruleTest'))}</label>
      <div class="inline-row">
        <input id="miTestText" type="text" placeholder="${ui.escapeHtml(t('meta.form.ruleTestHint'))}">
        <button class="tool-btn" id="miTestRun" type="button">${ui.escapeHtml(t('meta.form.ruleTestRun'))}</button>
      </div>
      <div class="hint" id="miTestResult"></div></div>` : '';
  // a formula set carries the expression; the name of a value or tag item is the value itself
  const contentForm = entry.set.type === 'FORMULA' ? `
    <div class="field"><label>${ui.escapeHtml(t('meta.form.content'))}</label>
      <textarea id="miContent" rows="2" placeholder="=D2*E2">${
  editing ? ui.escapeHtml(item.content || '') : ''}</textarea>
      <div class="hint">${ui.escapeHtml(t('meta.form.contentHint'))}</div></div>` : '';
  const modal = ui.openModal(editing ? `${t('common.edit')} · ${item.label}` : t('meta.btn.newItem'), `
    <div class="params">
      <div class="field"><label>${ui.escapeHtml(t('meta.form.label'))}</label>
        <input id="miLabel" type="text" value="${editing ? ui.escapeHtml(item.label) : ''}">
        <div class="hint">${ui.escapeHtml(t('meta.form.labelHint'))}</div></div>
      <div class="field"><label>${ui.escapeHtml(t('products.form.nickName'))}</label>
        <input id="miNick" type="text" value="${editing ? ui.escapeHtml(item.nickName || '') : ''}"
               placeholder="${ui.escapeHtml(t('products.form.optionalHint'))}"></div>
      ${isValueTypeSet(entry) ? `<div class="field"><label>${ui.escapeHtml(t('meta.form.refSet'))}</label>
        <div class="hint">${ui.escapeHtml(t('meta.form.valueTypeRefHint'))}</div></div>` : `
      <div class="field"><label>${ui.escapeHtml(t('meta.form.refSet'))}</label>
        <select id="miRef">
          <option value=""></option>
          ${setOptions(entry.set.id, entry.set.kind || entry.set.type)}
        </select>
      </div>`}
      <div class="field"><label>${ui.escapeHtml(t('products.form.sortOrder'))}</label>
        <input id="miOrder" type="number" min="0" value="${editing ? item.sortOrder : entry.items.length + 1}"></div>
      <div class="field"><label>${ui.escapeHtml(t('meta.form.status'))}</label>
        <select id="miEnabled">
          <option value="true" ${editing && !item.enabled ? '' : 'selected'}>${ui.escapeHtml(t('meta.enabled'))}</option>
          <option value="false" ${editing && !item.enabled ? 'selected' : ''}>${ui.escapeHtml(t('meta.disabled'))}</option>
        </select>
      </div>
    </div>
    ${ruleForm}
    <div class="field"><label>${ui.escapeHtml(t('common.remark'))}</label>
      <textarea id="miRemark" rows="2" placeholder="${ui.escapeHtml(t('products.form.remarkHint'))}">${
  editing ? ui.escapeHtml(item.remark || '') : ''}</textarea></div>
    ${isRule ? '' : contentForm}
    ${isValueTypeSet(entry) ? '' : `<div class="hint">${ui.escapeHtml(t('meta.form.refHint'))}</div>`}`,
  `<button class="tool-btn" id="miCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="miSave">${ui.escapeHtml(t('common.save'))}</button>`,
  { help: () => itemHelpDoc(entry, editing) });
  if (editing && item.refSetId && modal.root.querySelector('#miRef')) {
    modal.root.querySelector('#miRef').value = item.refSetId;
  }
  const saveBtn = modal.root.querySelector('#miSave');
  const patternInput = modal.root.querySelector('#miContent');
  const stateEl = modal.root.querySelector('#miPatternState');
  const testResultEl = modal.root.querySelector('#miTestResult');
  let patternValid = !isRule;

  /**
   * Compiles the pattern on the server so the user sees syntax errors before saving.
   */
  const checkPattern = async () => {
    if (!isRule) {
      return true;
    }
    const expression = patternInput.value.trim();
    patternValid = false;
    saveBtn.disabled = true;
    if (!expression) {
      stateEl.className = 'hint';
      stateEl.textContent = t('meta.form.rulePatternRequired');
      return false;
    }
    try {
      const result = await api.post('/api/meta/rules/match', {
        ruleType: modal.root.querySelector('#miRuleType').value,
        expression,
        text: '',
      });
      patternValid = result.valid;
      stateEl.className = result.valid ? 'hint ok' : 'hint error';
      stateEl.textContent = result.valid ? t('meta.form.rulePatternOk') : result.message;
    } catch (error) {
      stateEl.className = 'hint error';
      stateEl.textContent = error.message || String(error);
    }
    saveBtn.disabled = !patternValid;
    return patternValid;
  };
  if (isRule) {
    let timer = null;
    patternInput.addEventListener('input', () => {
      window.clearTimeout(timer);
      timer = window.setTimeout(checkPattern, 350);
    });
    modal.root.querySelector('#miRuleType').addEventListener('change', checkPattern);
    modal.root.querySelector('#miTestRun').addEventListener('click', async () => {
      if (!(await checkPattern())) {
        testResultEl.className = 'hint error';
        testResultEl.textContent = stateEl.textContent;
        return;
      }
      try {
        const result = await api.post('/api/meta/rules/match', {
          ruleType: modal.root.querySelector('#miRuleType').value,
          expression: patternInput.value.trim(),
          text: modal.root.querySelector('#miTestText').value,
        });
        testResultEl.className = result.matched ? 'hint ok' : 'hint error';
        testResultEl.textContent = result.matched
          ? t('meta.form.ruleTestMatched')
          : t('meta.form.ruleTestFailed');
      } catch (error) {
        testResultEl.className = 'hint error';
        testResultEl.textContent = error.message || String(error);
      }
    });
    checkPattern();
  }
  modal.root.querySelector('#miCancel').addEventListener('click', modal.close);
  saveBtn.addEventListener('click', async () => {
    if (isRule && !(await checkPattern())) {
      return;
    }
    const order = Number(modal.root.querySelector('#miOrder').value) || null;
    if (order !== null && entry.items.some((other) => other.sortOrder === order
        && (!editing || other.id !== item.id))) {
      ui.toast(t('meta.toast.orderTaken', order), 'error');
      return;
    }
    const contentInput = modal.root.querySelector('#miContent');
    const payload = {
      label: modal.root.querySelector('#miLabel').value.trim(),
      nickName: modal.root.querySelector('#miNick').value.trim() || null,
      refSetId: modal.root.querySelector('#miRef') ? modal.root.querySelector('#miRef').value || null : null,
      sortOrder: order,
      enabled: modal.root.querySelector('#miEnabled').value === 'true',
      remark: modal.root.querySelector('#miRemark').value.trim() || null,
      content: contentInput ? contentInput.value.trim() || null : null,
      ruleType: isRule ? modal.root.querySelector('#miRuleType').value : null,
      severity: isRule ? modal.root.querySelector('#miSeverity').value : null,
    };
    try {
      if (editing) {
        await api.patch(
          `/api/meta/sets/${encodeURIComponent(entry.set.id)}/items/${encodeURIComponent(item.id)}`, payload);
      } else {
        await api.post(`/api/meta/sets/${encodeURIComponent(entry.set.id)}/items`, payload);
      }
      modal.close();
      ui.toast(t('meta.toast.itemSaved'), 'ok');
      await load();
    } catch (error) {
      ui.showError(error);
    }
  });
}

/**
 * Batch add dialog: one member per pasted line, existing names reported instead of failing.
 *
 * <p>The server trims the lines, drops the blanks and the repeats, and skips the names the set
 * already holds, so the page only shows the summary it returns.
 */
function openBulkItemEditor() {
  const entry = currentSet();
  if (!entry || isSystemSet(entry) || carriesContent(entry.set)) {
    return;
  }
  const modal = ui.openModal(`${t('meta.btn.bulkItems')} · ${entry.set.name}`, `
    <div class="field"><label>${ui.escapeHtml(t('meta.form.labels'))}</label>
      <textarea id="mbText" rows="10" class="mono" placeholder="${ui.escapeHtml(
    t('meta.form.labelsPlaceholder'))}"></textarea>
      <div class="hint" id="mbHint">${ui.escapeHtml(t('meta.form.labelsHint'))}</div></div>`,
  `<button class="tool-btn" id="mbCancel">${ui.escapeHtml(t('common.cancel'))}</button>
   <button class="tool-btn primary" id="mbSave" disabled>${ui.escapeHtml(t('meta.btn.bulkAdd'))}</button>`);
  const area = modal.root.querySelector('#mbText');
  const hint = modal.root.querySelector('#mbHint');
  const saveBtn = modal.root.querySelector('#mbSave');

  /** Lines that would be sent: trimmed, blanks dropped. */
  const lines = () => area.value.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
  const refresh = () => {
    const count = lines().length;
    saveBtn.disabled = count === 0;
    hint.className = 'hint';
    hint.textContent = count
      ? t('meta.form.labelsCount', count)
      : t('meta.form.labelsHint');
  };
  area.addEventListener('input', refresh);
  refresh();
  area.focus();

  modal.root.querySelector('#mbCancel').addEventListener('click', modal.close);
  saveBtn.addEventListener('click', async () => {
    saveBtn.disabled = true;
    try {
      const result = await api.post(
        `/api/meta/sets/${encodeURIComponent(entry.set.id)}/items/batch`, { text: area.value });
      modal.close();
      ui.toast(t('meta.toast.itemsBulk', result.created.length, result.skipped.length), 'ok');
      await load();
    } catch (error) {
      saveBtn.disabled = false;
      ui.showError(error);
    }
  });
}

async function deleteItem(item) {
  const entry = currentSet();
  if (!entry) {
    return;
  }
  if (!window.confirm(t('meta.confirm.deleteItem', item.label))) {
    return;
  }
  try {
    await api.del(`/api/meta/sets/${encodeURIComponent(entry.set.id)}/items/${encodeURIComponent(item.id)}`);
    ui.toast(t('meta.toast.itemDeleted'), 'ok');
    await load();
  } catch (error) {
    ui.showError(error);
  }
}

/**
 * Drag & drop over the item rows; the new order is written through the reorder endpoint.
 *
 * <p>The table body survives a re-render, so the listeners are bound once and read the current set on
 * every drop. A system set is read-only and its rows carry {@code draggable="false"}.
 */
function bindItemDrag() {
  const body = ui.byId('itemRows');
  if (!body || body.dataset.dragBound === 'true') {
    return;
  }
  body.dataset.dragBound = 'true';
  let dragged = null;
  const clearMarkers = () => body.querySelectorAll('.drop-before, .drop-after, .dragging')
    .forEach((row) => row.classList.remove('drop-before', 'drop-after', 'dragging'));
  body.addEventListener('dragstart', (event) => {
    const row = event.target.closest('tr[data-item]');
    if (!row || row.getAttribute('draggable') !== 'true') {
      event.preventDefault();
      return;
    }
    dragged = row.dataset.item;
    row.classList.add('dragging');
    event.dataTransfer.effectAllowed = 'move';
    try {
      event.dataTransfer.setData('text/plain', dragged);
    } catch (error) {
      // some browsers restrict the payload; the local state already tracks the id
    }
  });
  body.addEventListener('dragover', (event) => {
    if (!dragged) {
      return;
    }
    event.preventDefault();
    event.dataTransfer.dropEffect = 'move';
    const row = event.target.closest('tr[data-item]');
    body.querySelectorAll('.drop-before, .drop-after')
      .forEach((node) => node.classList.remove('drop-before', 'drop-after'));
    if (!row || row.dataset.item === dragged) {
      return;
    }
    const rect = row.getBoundingClientRect();
    row.classList.add(event.clientY - rect.top > rect.height / 2 ? 'drop-after' : 'drop-before');
  });
  body.addEventListener('drop', (event) => {
    if (!dragged) {
      return;
    }
    event.preventDefault();
    const row = event.target.closest('tr[data-item]');
    const source = dragged;
    dragged = null;
    const after = Boolean(row) && row.classList.contains('drop-after');
    clearMarkers();
    if (row && row.dataset.item !== source) {
      commitItemOrder(source, row.dataset.item, after);
    }
  });
  body.addEventListener('dragend', () => {
    dragged = null;
    clearMarkers();
  });
}

/** Moves one item next to another and stores the resulting order. */
async function commitItemOrder(draggedId, targetId, after) {
  const entry = currentSet();
  if (!entry) {
    return;
  }
  const ids = entry.items.map((item) => item.id);
  const from = ids.indexOf(draggedId);
  if (from < 0) {
    return;
  }
  ids.splice(from, 1);
  let to = ids.indexOf(targetId);
  if (to < 0) {
    return;
  }
  ids.splice(after ? to + 1 : to, 0, draggedId);
  try {
    await api.post(`/api/meta/sets/${encodeURIComponent(entry.set.id)}/items/reorder`, { itemIds: ids });
    ui.toast(t('meta.toast.itemsReordered'), 'ok');
  } catch (error) {
    ui.showError(error);
  }
  await load();
}

async function init() {
  const ctx = await ui.initShell();
  if (!ctx) {
    return;
  }
  ui.on('btnNewSet', 'click', openSetEditor);
  ui.on('btnEditSet', 'click', openSetMetaEditor);
  ui.on('btnDeleteSet', 'click', deleteSet);
  ui.on('btnNewItem', 'click', () => openItemEditor(null));
  ui.on('btnBulkItems', 'click', openBulkItemEditor);
  ui.on('btnFormatHelp', 'click', () => {
    const doc = formatHelpDoc();
    const modal = ui.openModal(doc.title, doc.body,
      `<button class="tool-btn" id="fhClose">${ui.escapeHtml(t('common.close'))}</button>`);
    modal.root.querySelector('#fhClose').addEventListener('click', modal.close);
  });
  bindItemDrag();
  bindDefinitionBackup('META', {
    sql: 'btnExportSql',
    xlsx: 'btnExportXlsx',
    import: 'btnImportDefinitions',
  }, {
    label: t('definitions.scope.meta'),
    onApplied: async () => {
      invalidateRules();
      await load();
    },
  });
  try {
    await load();
  } catch (error) {
    ui.showError(error);
  }
}

init();
