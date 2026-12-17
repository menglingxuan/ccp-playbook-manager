import * as api from './api.js';
import * as ui from './ui.js';
import { fieldBadges } from './field-badges.js';

const t = ui.t;

/**
 * Characters shown before a long cell ends with an ellipsis; a wider allowance for the allowed-value
 * list of an enum mismatch, which is a list of names rather than one value.
 */
const VALUE_LIMIT = 40;
const ALLOWED_LIMIT = 60;

function failureRows(rows, marks) {
  if (!rows.length) {
    return `<tr><td colspan="7" class="empty">${ui.escapeHtml(t('validation.panel.noFailure'))}</td></tr>`;
  }
  return rows.map((row) => row.failures.map((failure) => `<tr class="v-fail${
    failure.severity === 'ERROR' ? ' v-block' : ''}">
      <td class="num">${row.rowNo}</td>
      <td class="mono">${ui.escapeHtml(row.testCaseId || '—')}</td>
      <td>${ui.escapeHtml(failure.header)}${fieldBadges(marks.get(failure.fieldKey))}</td>
      <td class="mono val">${failure.value === null || failure.value === ''
    ? '<span class="muted">（空）</span>' : ui.longTextCell(failure.value, VALUE_LIMIT)}</td>
      <td class="mono">${ui.longTextCell(failure.expression, VALUE_LIMIT)}</td>
      <td class="mono">${ui.longTextCell((failure.failedRules || []).join(', '), VALUE_LIMIT)}</td>
      <td>${failure.severity === 'ERROR'
    ? `<span class="chip fail">${ui.escapeHtml(t('validation.panel.severity.error'))}</span>`
    : `<span class="chip warn">${ui.escapeHtml(t('validation.panel.severity.warn'))}</span>`}</td>
    </tr>`).join('')).join('');
}

/** Rows whose stored value left the value set of its type; reported apart from the rule failures. */
function enumRows(mismatches, marks) {
  return mismatches.map((row) => `<tr class="v-warn">
      <td class="num">${row.rowNo}</td>
      <td class="mono">${ui.escapeHtml(row.testCaseId || '—')}</td>
      <td>${ui.escapeHtml(row.header)}${fieldBadges(marks.get(row.fieldKey))}</td>
      <td class="mono val">${row.value === null || row.value === ''
    ? '<span class="muted">（空）</span>' : ui.longTextCell(row.value, VALUE_LIMIT)}</td>
      <td class="mono">${ui.escapeHtml(row.setName || '—')}</td>
      <td class="mono">${ui.longTextCell((row.allowed || []).join(' / '), ALLOWED_LIMIT)}</td>
    </tr>`).join('');
}

function fieldRows(fields) {
  if (!fields.length) {
    return `<tr><td colspan="6" class="empty">${ui.escapeHtml(t('validation.panel.noField'))}</td></tr>`;
  }
  return fields.map((field) => `<tr class="${field.ruled ? (field.failed ? 'v-fail' : '') : 'v-unruled'}">
      <td title="${ui.escapeHtml(field.fieldKey)}">${ui.escapeHtml(field.header)}${
        fieldBadges(field)}</td>
      <td>${field.scope === 'MANAGED'
    ? `<span class="chip muted">${ui.escapeHtml(t('validation.panel.managed'))}</span>` : '—'}</td>
      <td class="mono">${field.expression ? ui.escapeHtml(field.expression)
    : `<span class="muted">${ui.escapeHtml(t('validation.panel.unruled'))}</span>`}${
    field.implicit ? ` <span class="chip info" title="${ui.escapeHtml(t('validation.panel.implicitHint'))}">${
      ui.escapeHtml(t('validation.panel.implicit'))}</span>` : ''}</td>
      <td class="num">${field.checked}</td>
      <td class="num">${field.failed ? `<span class="v-bad">${field.failed}</span>` : 0}</td>
      <td class="num">${field.blocked ? `<span class="v-bad">${field.blocked}</span>` : 0}</td>
    </tr>`).join('');
}

/** Toolbar holding the switches and the button that runs the validation again. */
function optionsBar(settings) {
  return `
    <div class="drawer-tools v-toolbar">
      <label class="setting"><input type="checkbox" id="vIgnoreCase"${settings.ignoreCase
    ? ' checked' : ''}> ${ui.escapeHtml(t('validation.panel.ignoreCase'))}</label>
      <label class="setting"><input type="checkbox" id="vSkipBlank"${settings.skipBlank
    ? ' checked' : ''}> ${ui.escapeHtml(t('validation.panel.skipBlank'))}</label>
      <button class="tool-btn" id="vRefresh" type="button">${ui.escapeHtml(t('validation.panel.refresh'))}</button>
    </div>`;
}

function panelHtml(result, options, settings) {
  const clean = result.rowsFailed === 0;
  // the field table carries the marks of every field, the other tables look them up by field key
  const marks = new Map((result.fields || []).map((field) => [field.fieldKey, field]));
  const stat = result.fields.filter((field) => field.ruled).length;
  const unruledFree = !result.unruledFields.length;
  // the dictionary may have moved after the rows were written; that is not a rule failure
  const enumMismatches = result.enumMismatches || [];
  return `
        <div class="cmp-summary">
          <span class="chip ${clean ? 'pass' : 'fail'}">${clean
    ? ui.escapeHtml(t('validation.panel.allPassed'))
    : ui.escapeHtml(t('validation.panel.failedRows', result.rowsFailed))}</span>
          ${result.rowsBlocked
    ? `<span class="chip fail">${ui.escapeHtml(t('validation.panel.blockedRows', result.rowsBlocked))}</span>`
    : ''}
          <span class="chip muted">${ui.escapeHtml(t('validation.panel.rowsChecked', result.rowsChecked))}</span>
          <span class="chip muted">${ui.escapeHtml(t('validation.panel.ruledFields', stat))}</span>
          <span class="chip ${unruledFree ? 'muted' : 'warn'}">${ui.escapeHtml(
    t('validation.panel.unruledCount', result.unruledFields.length))}</span>
          <span class="chip muted">${ui.escapeHtml(result.productName || '')} · ${ui.escapeHtml(result.scope)}</span>
          ${result.ignoreCase
    ? `<span class="chip info">${ui.escapeHtml(t('validation.panel.ignoreCase'))}</span>` : ''}
          ${result.skipBlank
    ? `<span class="chip info">${ui.escapeHtml(t('validation.panel.skipBlank'))}</span>` : ''}
          ${result.truncated
    ? `<span class="chip warn">${ui.escapeHtml(t('validation.panel.truncated'))}</span>` : ''}
          ${result.formulaCells
    ? `<span class="chip info">${ui.escapeHtml(t('validation.panel.formulaSkipped', result.formulaCells))}</span>`
    : ''}
          ${enumMismatches.length
    ? `<span class="chip warn" title="${ui.escapeHtml(t('validation.panel.enumHint'))}">${
      ui.escapeHtml(t('validation.panel.enumCount', enumMismatches.length))}</span>` : ''}
        </div>
        <h4 class="cmp-section">${ui.escapeHtml(t('validation.panel.failures'))}</h4>
        <div class="table-wrap"><table class="cmp-table" id="vFailures"><thead><tr>
          <th class="num">${ui.escapeHtml(t('validation.panel.col.row'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.caseId'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.field'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.value'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.expression'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.rules'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.severity'))}</th>
        </tr></thead><tbody>${failureRows(result.failures, marks)}</tbody></table></div>
        <h4 class="cmp-section">${ui.escapeHtml(t('validation.panel.fieldStats'))}</h4>
        <div class="table-wrap"><table class="cmp-table" id="vFields"><thead><tr>
          <th>${ui.escapeHtml(t('validation.panel.col.field'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.scope'))}</th>
          <th>${ui.escapeHtml(t('validation.panel.col.expression'))}</th>
          <th class="num">${ui.escapeHtml(t('validation.panel.col.checked'))}</th>
          <th class="num">${ui.escapeHtml(t('validation.panel.col.failed'))}</th>
          <th class="num">${ui.escapeHtml(t('validation.panel.col.blocked'))}</th>
        </tr></thead><tbody>${fieldRows(result.fields)}</tbody></table></div>
        ${result.unruledFields.length ? `
          <h4 class="cmp-section">${ui.escapeHtml(t('validation.panel.unruledTitle'))}</h4>
          <div class="v-unruled-list">${result.unruledFields
    .map((header) => `<span class="chip muted">${ui.escapeHtml(header)}</span>`).join('')}</div>
          <div class="hint">${ui.escapeHtml(t('validation.panel.unruledHint'))}</div>` : ''}
        ${enumMismatches.length ? `
          <h4 class="cmp-section">${ui.escapeHtml(t('validation.panel.enumTitle'))}</h4>
          <div class="table-wrap"><table class="cmp-table" id="vEnum"><thead><tr>
            <th class="num">${ui.escapeHtml(t('validation.panel.col.row'))}</th>
            <th>${ui.escapeHtml(t('validation.panel.col.caseId'))}</th>
            <th>${ui.escapeHtml(t('validation.panel.col.field'))}</th>
            <th>${ui.escapeHtml(t('validation.panel.col.value'))}</th>
            <th>${ui.escapeHtml(t('validation.panel.col.set'))}</th>
            <th>${ui.escapeHtml(t('validation.panel.col.allowed'))}</th>
          </tr></thead><tbody>${enumRows(enumMismatches, marks)}</tbody></table></div>
          <div class="hint">${ui.escapeHtml(t('validation.panel.enumHint'))}</div>` : ''}
        <div class="hint">${ui.escapeHtml(t('validation.panel.hint'))}</div>`;
}

/**
 * Fetches a validation result and shows it in a standalone panel.
 *
 * <p>The panel carries two switches (ignore case, skip blank) plus a refresh button; refreshing runs
 * the validation again with the switches currently ticked and repaints the same panel.
 *
 * @param {string} url  validation endpoint of a case or a batch, without a query string
 * @param {object} options panel title and subtitle
 * @returns {Promise<object|null>} the last result, or null when the request failed
 */
export async function openValidationPanel(url, options) {
  const { title, subtitle } = options || {};
  const settings = { ignoreCase: false, skipBlank: true };
  let result = null;
  const drawer = ui.openDrawer({
    title: title || t('validation.panel.title'),
    subtitle: subtitle || '',
    wide: true,
    toolsHtml: optionsBar(settings),
    bodyHtml: `<div class="hint">${ui.escapeHtml(t('validation.panel.refreshing'))}</div>`,
  });
  drawer.root.querySelector('.drawer').classList.add('vpanel');
  const order = ui.sequence();
  const refreshButton = drawer.root.querySelector('#vRefresh');

  function setBusy(busy) {
    if (!refreshButton) {
      return;
    }
    refreshButton.disabled = busy;
    refreshButton.textContent = t(busy
      ? 'validation.panel.refreshing' : 'validation.panel.refresh');
  }

  // bound once: the body is repainted on every refresh, the toolbar is not
  refreshButton?.addEventListener('click', () => {
    settings.ignoreCase = drawer.root.querySelector('#vIgnoreCase').checked;
    settings.skipBlank = drawer.root.querySelector('#vSkipBlank').checked;
    load(true);
  });

  function paint() {
    drawer.body.innerHTML = panelHtml(result, { title, subtitle }, settings);
    // the value columns clip long or multi-line text; a click opens the full text
    ui.bindLongText(drawer.body);
  }

  async function load(busy) {
    const token = order.next();
    setBusy(busy);
    try {
      // a caller may already carry a query, such as the row of an export record
      const separator = url.includes('?') ? '&' : '?';
      const loaded = await api.get(
        `${url}${separator}ignoreCase=${settings.ignoreCase}&skipBlank=${settings.skipBlank}`);
      if (!token()) {
        // a newer refresh is on its way; the older answer must not repaint the panel
        return;
      }
      result = loaded;
      settings.ignoreCase = result.ignoreCase === true;
      settings.skipBlank = result.skipBlank === true;
      paint();
    } catch (error) {
      ui.showError(error);
    } finally {
      // a newer request owns the button while its token is the live one
      if (token()) {
        setBusy(false);
      }
    }
  }

  await load(false);
  return result;
}
