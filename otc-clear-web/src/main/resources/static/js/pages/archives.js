import * as api from '../api.js';
import * as ui from '../ui.js';

/*
 * Data archiving: snapshot the tenant into an archive folder (which also resets the tenant), list and
 * inspect the archives, load one back and delete one. Loading is only offered while the tenant is
 * still in the clean state the last archive left behind.
 */

const state = {
  manifests: [],
  query: '',
  // empty means the server default (newest first); the arrows on the headers show the active one
  sortKey: '',
  sortDir: '',
  // archive the tenant data came from, null when the data is not archive data
  loaded: null,
};

/** Counts the list shows as a one line summary; the labels come from the i18n catalog. */
const SUMMARY_KEYS = [
  ['import_task', 'archives.summary.tasks'],
  ['import_batch', 'archives.summary.batches'],
  ['test_case', 'archives.summary.cases'],
  ['export_job', 'archives.summary.exports'],
  ['external_output', 'archives.summary.outputs'],
  ['base_product', 'archives.summary.baseProducts'],
  ['product', 'archives.summary.products'],
  ['meta_item', 'archives.summary.metaItems'],
];

const t = ui.t;

/** Whether the tenant identifier may be shown; comes from {@code app.ui.show-tenant}. */
let showTenant = false;

/**
 * Replaces the tenant segment of a path.
 *
 * <p>With the tenant hidden the identifier must not leak through the archive path, while the rest of
 * the path keeps its value for locating the folder.
 */
function maskTenant(text) {
  const value = text === null || text === undefined ? '' : String(text);
  return showTenant ? value : value.replace(/([\\/])archives\1[^\\/]+/gi, '$1archives$1***');
}

/** Dump plus moved tenant files; the record keeps the two sizes apart for the detail page. */
function totalBytes(manifest) {
  return Number(manifest.dumpBytes || 0) + Number(manifest.fileBytes || 0);
}

function summaryText(summary) {
  if (!summary) {
    return '—';
  }
  const parts = SUMMARY_KEYS
    .map(([key, label]) => [Number(summary[key] || 0), label])
    .filter(([value]) => value > 0)
    .map(([value, label]) => `${t(label)} ${value}`);
  if (Number(summary.files || 0) > 0) {
    parts.push(`${t('archives.summary.files')} ${Number(summary.files)}`);
  }
  if (!parts.length) {
    return t('archives.summary.empty');
  }
  const text = parts.join(' · ');
  return text.length > 120 ? `${text.slice(0, 117)}…` : text;
}

function renderRows() {
  const host = ui.byId('archiveRows');
  const total = ui.byId('archiveTotal');
  const items = state.manifests;
  if (!items.length) {
    host.innerHTML = `<tr><td class="empty" colspan="8">${ui.escapeHtml(state.query
      ? t('archives.list.emptyFiltered') : t('archives.list.empty'))}</td></tr>`;
    total.textContent = '';
    return;
  }
  total.textContent = t('archives.list.total', items.length);
  host.innerHTML = items.map((manifest) => {
    const loaded = Boolean(state.loaded) && manifest.id === state.loaded.id;
    return `
    <tr data-archive="${ui.escapeHtml(manifest.id)}"${loaded ? ' class="arch-row-loaded"' : ''}>
      <td><span class="arch-name">${ui.escapeHtml(manifest.name)}</span>
        ${loaded ? `<span class="arch-chip-loaded">${ui.escapeHtml(
    t('archives.list.loadedChip'))}</span>` : ''}
        ${manifest.description ? `<div class="arch-desc muted">${ui.escapeHtml(
    manifest.description.split('\n')[0])}</div>` : ''}</td>
      <td class="mono arch-id-cell" title="${ui.escapeHtml(manifest.id)}">${ui.escapeHtml(manifest.id)}</td>
      <td class="nowrap">${ui.escapeHtml(manifest.createdAtText || manifest.createdAt)}</td>
      <td class="num">${Number(manifest.dataVersion || 0)}</td>
      <td class="num">${ui.escapeHtml(manifest.schemaVersion || '—')}</td>
      <td class="num">${ui.escapeHtml(ui.bytes(totalBytes(manifest)))}</td>
      <td class="arch-summary">${ui.escapeHtml(summaryText(manifest.summary))}</td>
      <td>
        <div class="row-actions">
          <button type="button" class="icon-btn sm" data-act="detail"
                  title="${ui.escapeHtml(t('archives.action.detail'))}"
                  aria-label="${ui.escapeHtml(t('archives.action.detail'))}">${ui.icon('eye')}</button>
          <button type="button" class="icon-btn sm" data-act="load"
                  title="${ui.escapeHtml(t('archives.action.load'))}"
                  aria-label="${ui.escapeHtml(t('archives.action.load'))}">${ui.icon('download')}</button>
          <button type="button" class="icon-btn sm danger" data-act="delete"
                  title="${ui.escapeHtml(loaded
    ? t('archives.action.deleteBlocked') : t('common.delete'))}"
                  aria-label="${ui.escapeHtml(t('common.delete'))}"${loaded ? ' disabled' : ''}>${
    ui.icon('trash')}</button>
        </div>
      </td>
    </tr>`;
  }).join('');
  host.querySelectorAll('button[data-act]').forEach((button) => {
    const id = button.closest('tr').dataset.archive;
    const manifest = state.manifests.find((entry) => entry.id === id);
    button.addEventListener('click', () => {
      if (button.dataset.act === 'detail') {
        openDetail(manifest);
      } else if (button.dataset.act === 'load') {
        openLoad(manifest);
      } else if (button.dataset.act === 'delete') {
        if (state.loaded && state.loaded.id === id) {
          ui.toast(t('archives.action.deleteBlocked'), 'warn');
          return;
        }
        confirmDelete(manifest);
      }
    });
  });
  renderLoadedBar();
}

/** Shows which archive the current data came from, with its brief details on click. */
function renderLoadedBar() {
  const bar = ui.byId('archiveLoadedBar');
  if (!bar) {
    return;
  }
  if (!state.loaded) {
    bar.classList.add('hidden');
    bar.innerHTML = '';
    return;
  }
  bar.classList.remove('hidden');
  bar.innerHTML = `<span class="arch-loaded-icon">${ui.icon('archive', 14)}</span>
    <span class="arch-loaded-text">${ui.escapeHtml(t('archives.loaded.bar'))}</span>
    <button type="button" class="arch-loaded-name" id="archiveLoadedName"
            title="${ui.escapeHtml(t('archives.loaded.hint'))}">${
    ui.escapeHtml(state.loaded.name || state.loaded.id)}</button>
    <span class="muted arch-loaded-hint">${ui.escapeHtml(t('archives.loaded.hint'))}</span>`;
  bar.querySelector('#archiveLoadedName')
    .addEventListener('click', (event) => ui.openArchiveBrief(state.loaded, event));
}

/** Reads the archive the tenant data came from; the list marks that row and keeps it undeletable. */
async function loadLoaded() {
  try {
    const result = await api.get('/api/archives/loaded');
    state.loaded = (result && result.manifest) || null;
  } catch (error) {
    state.loaded = null;
  }
}

async function loadList() {
  const params = new URLSearchParams();
  if (state.query) {
    params.set('q', state.query);
  }
  if (state.sortKey) {
    params.set('sort', state.sortKey);
    params.set('dir', state.sortDir);
  }
  const query = params.toString();
  state.manifests = await api.get(query ? `/api/archives?${query}` : '/api/archives');
}

/** Marks the active sort column and draws its arrow, like the other sortable tables of the app. */
function renderSortHeaders() {
  document.querySelectorAll('#archiveTable thead th[data-sort]').forEach((th) => {
    const active = th.dataset.sort === state.sortKey;
    th.classList.toggle('sorted', active);
    const arrow = th.querySelector('.sort-arrow');
    if (arrow) {
      arrow.textContent = !active ? '⇅' : state.sortDir === 'asc' ? '↑' : '↓';
    }
  });
}

/** Cycle of one column: ascending, descending, then the server default order again. */
function cycleSort(key) {
  if (state.sortKey !== key) {
    state.sortKey = key;
    state.sortDir = 'asc';
  } else if (state.sortDir === 'asc') {
    state.sortDir = 'desc';
  } else {
    state.sortKey = '';
    state.sortDir = '';
  }
  renderSortHeaders();
  loadList().then(renderRows).catch(ui.showError);
}

function bindSortHeaders() {
  const head = document.querySelector('#archiveTable thead');
  if (!head) {
    return;
  }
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
  renderSortHeaders();
}

async function refresh() {
  try {
    await loadLoaded();
    await loadList();
    renderRows();
  } catch (error) {
    ui.showError(error);
  }
}

// ------------------------------------------------------------------ archiving

function openCreate() {
  const modal = ui.openModal(t('archives.create.title'), `
    <div class="params">
      <div class="field">
        <label>${ui.escapeHtml(t('archives.form.name'))}</label>
        <input id="archName" type="text" maxlength="120" autocomplete="off"
               placeholder="${ui.escapeHtml(t('archives.form.namePlaceholder'))}">
        <div class="hint">${ui.escapeHtml(t('archives.form.nameHint'))}</div>
      </div>
      <div class="field">
        <label>${ui.escapeHtml(t('archives.form.description'))}</label>
        <textarea id="archDescription" rows="6" maxlength="4000"
                  placeholder="${ui.escapeHtml(t('archives.form.descriptionPlaceholder'))}"></textarea>
        <div class="hint">${ui.escapeHtml(t('archives.form.descriptionHint'))}</div>
      </div>
      <div class="field">
        <label>${ui.escapeHtml(t('archives.form.options'))}</label>
        <label class="arch-option">
          <input type="checkbox" id="archKeepMetadata">
          <span>${ui.escapeHtml(t('archives.form.keepMetadata'))}</span>
        </label>
        <div class="hint">${ui.escapeHtml(t('archives.form.keepMetadataHint'))}</div>
        <label class="arch-option">
          <input type="checkbox" id="archKeepDefinition">
          <span>${ui.escapeHtml(t('archives.form.keepDefinition'))}</span>
        </label>
        <div class="hint">${ui.escapeHtml(t('archives.form.keepDefinitionHint'))}</div>
      </div>
      <div class="notice-bar">${ui.escapeHtml(t('archives.form.notice'))}</div>
    </div>`, `
      <button class="tool-btn" data-act="cancel">${ui.escapeHtml(t('common.cancel'))}</button>
      <button class="tool-btn primary" data-act="confirm">${ui.escapeHtml(t('archives.create.confirm'))}</button>`);
  modal.root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  const keepMetadata = modal.root.querySelector('#archKeepMetadata');
  const keepDefinition = modal.root.querySelector('#archKeepDefinition');
  // keeping the catalogue always keeps the metadata it points at, so the first box follows the second
  let metadataChoice = false;
  keepMetadata.addEventListener('change', () => {
    if (!keepMetadata.disabled) {
      metadataChoice = keepMetadata.checked;
    }
  });
  keepDefinition.addEventListener('change', () => {
    if (keepDefinition.checked) {
      metadataChoice = keepMetadata.checked;
      keepMetadata.checked = true;
      keepMetadata.disabled = true;
    } else {
      keepMetadata.disabled = false;
      keepMetadata.checked = metadataChoice;
    }
  });
  const confirm = modal.root.querySelector('[data-act="confirm"]');
  confirm.addEventListener('click', async () => {
    const name = modal.root.querySelector('#archName').value.trim();
    const description = modal.root.querySelector('#archDescription').value;
    if (!name) {
      ui.toast(t('archives.form.nameRequired'), 'error');
      return;
    }
    confirm.disabled = true;
    confirm.textContent = t('archives.create.running');
    try {
      const manifest = await api.post('/api/archives', {
        name,
        description,
        keepMetadata: keepMetadata.checked,
        keepDefinition: keepDefinition.checked,
      });
      modal.close();
      ui.toast(t(manifest.keepDefinition ? 'archives.toast.archivedKeepDefinition'
        : manifest.keepMetadata ? 'archives.toast.archivedKeepMetadata'
          : 'archives.toast.archived', manifest.name, manifest.id), 'ok');
      await refresh();
    } catch (error) {
      confirm.disabled = false;
      confirm.textContent = t('archives.create.confirm');
      ui.showError(error);
    }
  });
  modal.root.querySelector('#archName').focus();
}

// ------------------------------------------------------------------- details

function detailRow(label, value) {
  return `<tr><th>${ui.escapeHtml(label)}</th><td>${value}</td></tr>`;
}

function openDetail(manifest) {
  api.get(`/api/archives/${encodeURIComponent(manifest.id)}`)
    .then((detail) => renderDetail(detail.manifest, detail.path))
    .catch(ui.showError);
}

function renderDetail(manifest, path) {
  const counts = SUMMARY_KEYS.map(([key, label]) => `${t(label)} ${Number(manifest.summary?.[key] || 0)}`)
    .concat([`${t('archives.summary.files')} ${Number(manifest.summary?.files || 0)}`])
    .join(' · ');
  const description = (manifest.description || '').trim();
  const modal = ui.openModal(`${t('archives.detail.title')} · ${manifest.name}`, `
    <table class="table-dense arch-detail-table">
      <tbody>
        ${detailRow(t('archives.field.id'), `<span class="mono">${ui.escapeHtml(manifest.id)}</span>`)}
        ${detailRow(t('archives.field.name'), ui.escapeHtml(manifest.name))}
        ${detailRow(t('archives.field.path'),
    `<span class="mono arch-path" title="${ui.escapeHtml(maskTenant(path))}">${ui.escapeHtml(
      maskTenant(path))}</span>`)}
        ${detailRow(t('archives.field.createdAt'),
    ui.escapeHtml(manifest.createdAtText || manifest.createdAt))}
        ${detailRow(t('archives.field.dataVersion'), String(manifest.dataVersion))}
        ${detailRow(t('archives.field.keepMetadata'),
    manifest.keepMetadata ? t('common.yes') : t('common.no'))}
        ${detailRow(t('archives.field.keepDefinition'),
    manifest.keepDefinition ? t('common.yes') : t('common.no'))}
        ${detailRow(t('archives.field.schemaVersion'), ui.escapeHtml(manifest.schemaVersion || '—'))}
        ${detailRow(t('archives.field.appVersion'), ui.escapeHtml(manifest.appVersion || '—'))}
        ${detailRow(t('archives.field.dumpSize'),
    `${ui.escapeHtml(ui.bytes(manifest.dumpBytes))} (${ui.escapeHtml(
      ui.bytes(manifest.dumpRawBytes))} ${ui.escapeHtml(t('archives.field.beforeCompression'))})`)}
        ${detailRow(t('archives.field.files'),
    `${Number(manifest.fileCount || 0)} · ${ui.escapeHtml(ui.bytes(manifest.fileBytes))}`)}
        ${detailRow(t('archives.field.total'), ui.escapeHtml(ui.bytes(totalBytes(manifest))))}
        ${detailRow(t('archives.field.summary'), ui.escapeHtml(counts))}
      </tbody>
    </table>
    <div class="arch-detail-desc">
      <div class="muted">${ui.escapeHtml(t('archives.field.description'))}</div>
      <div class="arch-desc-body">${description
    ? ui.escapeHtml(description) : ui.escapeHtml(t('archives.detail.noDescription'))}</div>
    </div>`, `<button class="tool-btn" data-act="close">${ui.escapeHtml(t('common.close'))}</button>`,
  { wide: true });
  modal.root.querySelector('[data-act="close"]').addEventListener('click', () => modal.close());
}

// ---------------------------------------------------------------------- load

function checkRow(check) {
  const tone = check.level === 'BLOCK' ? 'fail' : check.level === 'WARN' ? 'warn' : 'pass';
  return `<li class="arch-check ${tone}"><span class="badge ${tone}">${ui.escapeHtml(
    t(`archives.check.${check.level.toLowerCase()}`))}</span>
    <span>${ui.escapeHtml(check.message)}</span></li>`;
}

/**
 * Second entry point for loading: pick one archive from a list instead of clicking the row icon.
 *
 * <p>The chosen archive then goes through the same precheck dialog as the row action, so the checks
 * are shown exactly once and in one place.
 */
async function openLoadPicker() {
  await loadList();
  renderRows();
  const manifests = state.manifests;
  if (!manifests.length) {
    ui.toast(t('archives.loadPicker.empty'), 'info');
    return;
  }
  const rows = manifests.map((manifest) => `
    <label class="arch-pick" data-id="${ui.escapeHtml(manifest.id)}">
      <input type="radio" name="archPick" value="${ui.escapeHtml(manifest.id)}">
      <span class="arch-pick-main">
        <span class="arch-name">${ui.escapeHtml(manifest.name)}</span>
        <span class="muted">${ui.escapeHtml(manifest.createdAtText || manifest.createdAt)}
          · ${ui.escapeHtml(ui.bytes(totalBytes(manifest)))}</span>
      </span>
      <span class="mono muted arch-pick-id">${ui.escapeHtml(manifest.id)}</span>
    </label>`).join('');
  const modal = ui.openModal(t('archives.loadPicker.title'), `
    <div class="hint" style="margin-bottom:10px">${ui.escapeHtml(t('archives.loadPicker.hint'))}</div>
    <input type="search" id="archPickSearch" placeholder="${ui.escapeHtml(
    t('archives.loadPicker.search'))}" aria-label="${ui.escapeHtml(t('archives.loadPicker.search'))}">
    <div class="arch-pick-list" id="archPickList">${rows}</div>`, `
      <button class="tool-btn" data-act="cancel">${ui.escapeHtml(t('common.cancel'))}</button>
      <button class="tool-btn primary" data-act="confirm">${ui.escapeHtml(t('common.next'))}</button>`,
  { wide: true });
  modal.root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  modal.root.querySelector('#archPickSearch').addEventListener('input', (event) => {
    const needle = event.target.value.trim().toLowerCase();
    modal.root.querySelectorAll('.arch-pick').forEach((label) => {
      const manifest = manifests.find((entry) => entry.id === label.dataset.id);
      const haystack = `${manifest.name} ${manifest.description || ''} ${manifest.id}`.toLowerCase();
      label.classList.toggle('hidden', Boolean(needle) && !haystack.includes(needle));
    });
  });
  modal.root.querySelector('[data-act="confirm"]').addEventListener('click', () => {
    const picked = modal.root.querySelector('input[name="archPick"]:checked');
    if (!picked) {
      ui.toast(t('archives.loadPicker.selectFirst'), 'error');
      return;
    }
    const manifest = manifests.find((entry) => entry.id === picked.value);
    modal.close();
    openLoad(manifest);
  });
}

async function openLoad(manifest) {
  let precheck;
  try {
    precheck = await api.get(`/api/archives/${encodeURIComponent(manifest.id)}/precheck`);
  } catch (error) {
    ui.showError(error);
    return;
  }
  const modal = ui.openModal(`${t('archives.load.title')} · ${manifest.name}`, `
    <div class="${precheck.allowed ? 'notice-bar' : 'notice-bar warn'}">
      ${ui.escapeHtml(precheck.allowed ? t('archives.load.allowedHint') : t('archives.load.blockedHint'))}
    </div>
    <ul class="arch-checks">${precheck.checks.map(checkRow).join('')}</ul>`, `
      <button class="tool-btn" data-act="cancel">${ui.escapeHtml(t('common.cancel'))}</button>
      <button class="tool-btn primary" data-act="confirm"
        ${precheck.allowed ? '' : 'disabled'}>${ui.escapeHtml(t('archives.load.confirm'))}</button>`);
  modal.root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  const confirm = modal.root.querySelector('[data-act="confirm"]');
  confirm.addEventListener('click', async () => {
    confirm.disabled = true;
    confirm.textContent = t('archives.load.running');
    try {
      const result = await api.post(`/api/archives/${encodeURIComponent(manifest.id)}/load`, {});
      modal.close();
      ui.toast(t('archives.toast.loaded', result.archive.id), 'ok');
      await refresh();
    } catch (error) {
      confirm.disabled = false;
      confirm.textContent = t('archives.load.confirm');
      ui.showError(error);
    }
  });
}

// -------------------------------------------------------------------- delete

function confirmDelete(manifest) {
  const modal = ui.openModal(t('archives.delete.title'), `
    <div class="notice-bar warn">${ui.escapeHtml(t('archives.delete.notice', manifest.name))}</div>
    <div class="muted mono">${ui.escapeHtml(manifest.id)}</div>`, `
      <button class="tool-btn" data-act="cancel">${ui.escapeHtml(t('common.cancel'))}</button>
      <button class="tool-btn danger" data-act="confirm">${ui.escapeHtml(t('common.delete'))}</button>`);
  modal.root.querySelector('[data-act="cancel"]').addEventListener('click', () => modal.close());
  modal.root.querySelector('[data-act="confirm"]').addEventListener('click', async () => {
    try {
      await api.del(`/api/archives/${encodeURIComponent(manifest.id)}`);
      modal.close();
      ui.toast(t('archives.toast.deleted', manifest.name), 'ok');
      await refresh();
    } catch (error) {
      ui.showError(error);
    }
  });
}

// ---------------------------------------------------------------------- init

async function init() {
  const ctx = await ui.initShell();
  showTenant = ctx?.showTenant === true;
  ui.on('archiveCreate', 'click', openCreate);
  ui.on('archiveLoad', 'click', openLoadPicker);
  ui.on('archiveSearch', 'input', ui.debounce(() => {
    state.query = ui.byId('archiveSearch').value.trim();
    loadList().then(renderRows).catch(ui.showError);
  }, 200));
  bindSortHeaders();
  await refresh();
}

init();
