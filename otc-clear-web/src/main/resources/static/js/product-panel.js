/**
 * Product definition panel opened from the import wizard.
 *
 * <p>Shows the fields of one product and lets the user change the attributes that decide how a file
 * is read - required, value type, format and the validation expression with its instant test - so a
 * missing required flag is fixed without a detour through the product definition page. A product that
 * inherits its fields also gets a tab for the base product, because the definition of an inherited
 * field can only be edited there; the stored base field is propagated to every derived copy by the
 * server, so switching back reads the product again. Changes are written straight to the stored
 * definition; the caller refreshes its preview afterwards.
 */
import { get, patch } from './api.js';
import * as ui from './ui.js';
import { fieldBadges } from './field-badges.js';
import { bindValidationEditor, loadRules, validationEditorHtml } from './validation-editor.js';

/** Why the required select is disabled: only the base product can relax such a field. */
const REQUIRED_FROM_BASE = '由基产品强制必填，无法在此取消';

/** Why the type and format selects are disabled: an inherited field owns no definition here. */
const INHERITED_DEFINITION = '值类型与格式继承自基产品，切到「基产品字段」即可修改';

/** Why the expression may be left empty: the base product rule then applies again. */
const INHERITED_RULE = '留空则沿用基产品的校验规则';

/** Shown above the base product fields: one edit reaches every product of that base. */
const BASE_NOTICE = '基产品字段：这里的修改会同步到该基产品的所有派生产品';

/** Value type of the base product that leaves the field definitions to its products. */
const STANDALONE = 'STANDALONE';

/**
 * Opens the definition panel of one product.
 *
 * @param {object} options               panel options
 * @param {string} options.productId     product whose fields are edited
 * @param {Function} [options.onSaved]   called after a field was stored, so the caller can refresh
 * @returns {Promise<object|null>} the drawer handle, or {@code null} when the panel did not open
 */
export async function openProductDefinitionPanel({ productId, onSaved }) {
  if (!productId) {
    return null;
  }
  let options;
  let formats;
  let rules;
  let productDetail;
  try {
    [productDetail, options, formats, rules] = await Promise.all([
      get(`/api/catalog/products/${encodeURIComponent(productId)}`),
      get('/api/meta/options'),
      get('/api/meta/field-formats'),
      loadRules(),
    ]);
  } catch (error) {
    ui.showError(error);
    return null;
  }
  const baseId = productDetail.product.baseProductId;
  let baseDetail = null;
  if (baseId) {
    try {
      baseDetail = await get(`/api/catalog/base-products/${encodeURIComponent(baseId)}`);
    } catch (error) {
      // the base product is gone: the product copies stay editable, the tab simply does not show
      baseDetail = null;
    }
  }
  // a standalone base product never owns the definition, its products do
  const inheriting = Boolean(baseDetail) && baseDetail.baseProduct.fieldMode !== STANDALONE;
  const baseName = baseDetail ? baseDetail.baseProduct.name : '';
  const subtitle = '修改直接写入产品定义，导入预览会自动刷新';
  let scope = 'product';
  let productFields = productDetail.fields || [];
  let baseFields = baseDetail ? baseDetail.fields || [] : [];
  // each tab remembers the field it was on, so switching back and forth keeps the place
  const selected = {
    product: productFields.length ? productFields[0].id : null,
    base: baseFields.length ? baseFields[0].id : null,
  };
  let query = '';
  const formatsOf = (typeId) => (formats || []).find((group) => group.type === typeId) || null;
  const scopeFields = () => (scope === 'base' ? baseFields : productFields);
  const currentField = () => scopeFields().find((field) => field.id === selected[scope]) || null;

  const drawer = ui.openDrawer({
    title: `产品定义 · ${productDetail.product.name}`,
    subtitle,
    bodyHtml: `
      <div class="pdef-body">
        <div class="pdef-side">
          ${inheriting ? `<div class="pdef-scope" role="tablist" aria-label="定义来源">
            <button type="button" class="pdef-tab" role="tab" data-pdef-scope="product">产品字段</button>
            <button type="button" class="pdef-tab" role="tab" data-pdef-scope="base"
              title="${ui.escapeHtml(`基产品：${baseName}`)}">基产品字段</button>
          </div>` : ''}
          <input type="search" id="pdefSearch" placeholder="搜索字段名" autocomplete="off">
          <div class="pdef-list" id="pdefList" role="listbox" aria-label="字段"></div>
        </div>
        <div class="pdef-form" id="pdefForm"></div>
      </div>`,
    footerHtml: `<span class="muted pdef-count" id="pdefCount"></span>
      <button class="tool-btn" data-pdef-close>${ui.escapeHtml(ui.t('common.close'))}</button>`,
  });
  const list = drawer.body.querySelector('#pdefList');
  const form = drawer.body.querySelector('#pdefForm');
  const count = drawer.root.querySelector('#pdefCount');
  drawer.foot.querySelector('[data-pdef-close]').addEventListener('click', drawer.close);
  drawer.body.querySelector('#pdefSearch').addEventListener('input', (event) => {
    query = event.target.value.trim().toLowerCase();
    renderList();
  });
  drawer.body.querySelectorAll('[data-pdef-scope]').forEach((button) => {
    button.addEventListener('click', () => switchScope(button.dataset.pdefScope));
  });

  /** Marks the active tab; the base tab only exists for an inheriting product. */
  function syncScopeTabs() {
    drawer.body.querySelectorAll('[data-pdef-scope]').forEach((button) => {
      const active = button.dataset.pdefScope === scope;
      button.classList.toggle('active', active);
      button.setAttribute('aria-selected', String(active));
    });
  }

  /** Ticks of the field list: required mark, key badge and the inheritance mark. */
  function renderList() {
    const fields = scopeFields();
    const shown = fields.filter((field) => !query
      || field.header.toLowerCase().includes(query)
      || String(field.fieldKey || '').toLowerCase().includes(query));
    count.textContent = scope === 'base'
      ? `基产品字段 ${fields.length} 个` : `${fields.length} 个字段`;
    list.innerHTML = shown.map((field) => `
      <button type="button" class="pdef-item${field.id === selected[scope] ? ' active' : ''}" role="option"
        aria-selected="${field.id === selected[scope]}" data-pdef-field="${ui.escapeHtml(field.id)}">
        ${field.required ? '<span class="pdef-flag" title="必填">*</span>' : ''}
        <span class="pdef-name">${ui.escapeHtml(field.header)}</span>${fieldBadges(field)}
        ${scope === 'product' && field.baseFieldId
    ? '<span class="pdef-inherit" title="定义来自基产品">继承</span>' : ''}
      </button>`).join('') || '<div class="muted">没有匹配的字段</div>';
    list.querySelectorAll('button[data-pdef-field]').forEach((button) => {
      button.addEventListener('click', () => {
        if (button.dataset.pdefField === selected[scope]) {
          return;
        }
        selected[scope] = button.dataset.pdefField;
        renderList();
        renderForm();
      });
    });
  }

  /** Attributes of one field: only the ones the wizard needs, the rest keeps its stored value. */
  function renderForm() {
    const field = currentField();
    if (!field) {
      form.innerHTML = '<div class="muted">选择左侧字段查看可修改的属性</div>';
      return;
    }
    const onBase = scope === 'base';
    const inherited = !onBase && Boolean(field.baseFieldId);
    const requiredLocked = !onBase && Boolean(field.requiredFromBase);
    const typeOptions = (options.valueTypes.items || []).map((item) => `<option value="${
      ui.escapeHtml(item.id)}"${item.id === field.valueTypeId ? ' selected' : ''}>${
      ui.escapeHtml(item.label)}</option>`).join('');
    form.innerHTML = `
      <div class="field"><label>列名</label>
        <div class="pdef-header">${ui.escapeHtml(field.header)}${fieldBadges(field)}</div>
        ${onBase ? `<div class="hint">${BASE_NOTICE}</div>` : ''}
      </div>
      <div class="field"><label>必填</label>
        <select id="pdefRequired"${requiredLocked ? ' disabled' : ''}>
          <option value="false"${field.required ? '' : ' selected'}>选填</option>
          <option value="true"${field.required ? ' selected' : ''}>必填</option>
        </select>
        ${requiredLocked ? `<div class="hint">${REQUIRED_FROM_BASE}</div>` : ''}
      </div>
      <div class="field"><label>值类型</label>
        <select id="pdefType"${inherited ? ' disabled' : ''}>${typeOptions
  || `<option value="${ui.escapeHtml(field.valueTypeId)}" selected>${
    ui.escapeHtml(field.valueTypeLabel || '—')}</option>`}</select>
        ${inherited ? `<div class="hint">${INHERITED_DEFINITION}</div>` : ''}
      </div>
      <div class="field" id="pdefFormatRow"><label>格式</label>
        <select id="pdefFormat"${inherited ? ' disabled' : ''}></select>
        <div class="hint" id="pdefFormatHint"></div>
      </div>
      ${validationEditorHtml('pdef', {
    value: field.validationExpr,
    rules,
    hint: inherited ? INHERITED_RULE : '',
  })}
      <div class="row-actions pdef-actions">
        <button class="tool-btn primary" id="pdefSave">保存</button>
      </div>`;

    const typeSelect = form.querySelector('#pdefType');
    const formatRow = form.querySelector('#pdefFormatRow');
    const formatSelect = form.querySelector('#pdefFormat');
    const formatHint = form.querySelector('#pdefFormatHint');
    const syncFormat = (keep) => {
      const group = formatsOf(typeSelect.value);
      formatRow.classList.toggle('hidden', !group);
      if (!group) {
        formatSelect.innerHTML = '';
        formatHint.textContent = '';
        return;
      }
      const specs = group.formats || [];
      const current = String(keep || group.defaultSpec || '');
      formatSelect.innerHTML = specs.map((item) => `<option value="${ui.escapeHtml(item.spec)}"${
        item.spec === current ? ' selected' : ''}>${ui.escapeHtml(item.label)}</option>`).join('');
      // a spec the dictionary no longer offers stays chosen, so saving does not change it silently
      if (current && !specs.some((item) => item.spec === current)) {
        formatSelect.insertAdjacentHTML('beforeend', `<option value="${ui.escapeHtml(current)}" selected>${
          ui.escapeHtml(current)}</option>`);
      }
      const chosen = specs.find((item) => item.spec === formatSelect.value);
      formatHint.textContent = chosen && chosen.note ? chosen.note : '';
    };
    syncFormat(field.format);
    typeSelect.addEventListener('change', () => syncFormat(''));
    formatSelect.addEventListener('change', () => syncFormat(formatSelect.value));

    const editor = bindValidationEditor(form, 'pdef');
    const saveButton = form.querySelector('#pdefSave');
    saveButton.addEventListener('click', async () => {
      if (!(await editor.validate())) {
        ui.toast('校验规则表达式不合法', 'error');
        return;
      }
      const formatHidden = formatRow.classList.contains('hidden');
      const format = formatHidden ? '' : formatSelect.value;
      const required = form.querySelector('#pdefRequired').value === 'true';
      // an emptied box drops the override, so the base product rule applies again
      const validationExpr = editor.expression() ?? '';
      saveButton.disabled = true;
      try {
        if (onBase) {
          // a base field request carries the whole definition; a null order keeps the stored one
          await patch(`/api/catalog/base-products/${encodeURIComponent(baseId)}/fields/${
            encodeURIComponent(field.id)}`, {
            fieldKey: field.fieldKey,
            header: field.header,
            displayName: field.displayName === undefined ? null : field.displayName,
            aliases: field.aliases || [],
            valueTypeId: typeSelect.value,
            roleId: field.roleId,
            tags: field.tags || [],
            required,
            remark: field.remark === undefined ? null : field.remark,
            sortOrder: null,
            validationExpr,
            format,
          });
        } else {
          const payload = {
            required,
            // the stored order, tags and note are sent back unchanged: a blank value would clear them
            sortOrder: 0,
            tags: field.tags || [],
            remark: field.remark === undefined ? null : field.remark,
            validationExpr,
          };
          if (!inherited) {
            payload.valueTypeId = typeSelect.value;
            payload.format = format;
          }
          await patch(`/api/catalog/products/${encodeURIComponent(productId)}/fields/${
            encodeURIComponent(field.id)}`, payload);
        }
        ui.toast(`已保存「${field.header}」`, 'ok');
        await reload(scope);
        if (onSaved) {
          await onSaved();
        }
      } catch (error) {
        ui.showError(error);
        saveButton.disabled = false;
      }
    });
  }

  /** Reads one side of the definition again and repaints it, keeping the selected field. */
  async function reload(which) {
    try {
      if (which === 'base') {
        baseDetail = await get(`/api/catalog/base-products/${encodeURIComponent(baseId)}`);
        baseFields = baseDetail.fields || [];
        if (!baseFields.some((field) => field.id === selected.base)) {
          selected.base = baseFields.length ? baseFields[0].id : null;
        }
      } else {
        productDetail = await get(`/api/catalog/products/${encodeURIComponent(productId)}`);
        productFields = productDetail.fields || [];
        if (!productFields.some((field) => field.id === selected.product)) {
          selected.product = productFields.length ? productFields[0].id : null;
        }
        drawer.setTitle(`产品定义 · ${productDetail.product.name}`, subtitle);
      }
    } catch (error) {
      ui.showError(error);
    }
    renderList();
    renderForm();
  }

  /**
   * Moves to the other tab.
   *
   * <p>Coming back to the product reads it again: the base field the user just stored has already
   * been propagated into this product's copy, and the preview depends on that definition.
   */
  async function switchScope(next) {
    if (next === scope) {
      return;
    }
    scope = next;
    syncScopeTabs();
    await reload(scope);
    if (scope === 'product' && onSaved) {
      await onSaved();
    }
  }

  syncScopeTabs();
  renderList();
  renderForm();
  return drawer;
}