import { del, get, patch } from '../api.js';
import * as issueList from '../issue-list.js';
import * as ui from '../ui.js';
import { openBatchCompare } from '../batch-compare.js';
import { bindRemarks, remarkHtml } from '../remark.js';

const taskId = document.body.dataset.taskId;
const NAME_MAX_LENGTH = 256;

function nameCell(batch) {
  const name = batch.name || 'Untitled';
  return `<button type="button" class="name-edit" data-rename="${ui.escapeHtml(batch.id)}"
      data-name="${ui.escapeHtml(name)}"
      title="${ui.escapeHtml(name)}（点击重命名）">${ui.escapeHtml(name)}</button>`;
}

/** Swaps the name cell into an input; Enter or blur commits, Escape cancels. */
function startRename(button) {
  if (button.dataset.editing === 'true') {
    return;
  }
  button.dataset.editing = 'true';
  const original = button.dataset.name;
  const input = document.createElement('input');
  input.type = 'text';
  input.className = 'name-input';
  input.maxLength = NAME_MAX_LENGTH;
  input.value = original;
  // the cell clips a long name, so the editor repeats it as a tooltip while it is open
  input.title = original;
  button.replaceWith(input);
  input.focus();
  input.select();

  let done = false;
  const finish = async (commit) => {
    if (done) {
      return;
    }
    done = true;
    const next = input.value.trim();
    if (!commit || next === original) {
      input.replaceWith(button);
      button.dataset.editing = 'false';
      return;
    }
    if (!next) {
      ui.toast('批次名称不能为空', 'bad');
      input.replaceWith(button);
      button.dataset.editing = 'false';
      return;
    }
    try {
      await patch(`/api/batches/${encodeURIComponent(button.dataset.rename)}/name`, { name: next });
      button.dataset.name = next;
      button.textContent = next;
      button.title = `${next}（点击重命名）`;
      ui.toast('批次名称已更新', 'ok');
    } catch (error) {
      ui.showError(error);
    }
    input.replaceWith(button);
    button.dataset.editing = 'false';
  };

  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      finish(true);
    } else if (event.key === 'Escape') {
      event.preventDefault();
      finish(false);
    }
  });
  input.addEventListener('blur', () => finish(true));
}

async function load() {
  try {
    const detail = await get(`/api/tasks/${encodeURIComponent(taskId)}`);
    const task = detail.task;
    ui.byId('taskTitle').textContent = `任务 ${task.id.slice(0, 8)}`;
    ui.byId('taskSubtitle').textContent = `${task.sourceName} · ${task.kind === 'FILE_UPLOAD' ? '文件导入' : '外部产出'}`;

    ui.setHtml('taskInfo', `
      <div class="k">任务 ID</div><div class="v">${ui.escapeHtml(task.id)}</div>
      <div class="k">状态</div><div class="v">${ui.statusBadge(task.status)}</div>
      <div class="k">源文件</div><div class="v">${ui.escapeHtml(task.sourceName)}</div>
      <div class="k">MD5</div><div class="v mono" title="文件内容 MD5">${ui.escapeHtml(task.sourceMd5 || '—')}</div>
      <div class="k">SHA-256</div><div class="v">${ui.escapeHtml(task.sourceSha256 || '—')}</div>
      <div class="k">创建时间</div><div class="v">${ui.escapeHtml(task.createdAt)}</div>
      <div class="k">完成时间</div><div class="v">${ui.escapeHtml(task.finishedAt || '—')}</div>
      <div class="k">说明</div><div class="v">${ui.escapeHtml(task.message || '—')}</div>`);

    const rows = detail.batches.map((batch) => `
      <tr>
        <td class="mono id-cell">
          <button type="button" class="id-open" data-copy-text="${ui.escapeHtml(batch.id)}"
                  title="${ui.escapeHtml(batch.id)}（点击复制）">${ui.escapeHtml(batch.id.slice(0, 8))}</button>
        </td>
        <td class="name-cell">${nameCell(batch)}</td>
        <td>${ui.escapeHtml(batch.productName || '—')}</td>
        <td>${ui.escapeHtml(batch.sheetName || '—')}</td>
        <td class="num">${batch.headerRow}</td>
        <td class="mono">${batch.tradeStartColumn} – ${batch.tradeEndColumn}</td>
        <td class="num">${batch.totalRows}</td>
        <td class="num">${batch.invalidRows}</td>
        <td class="mono">${ui.escapeHtml(batch.createdAt)}</td>
        <td class="remark-col">${remarkHtml('batch', batch.id, batch.note)}</td>
        <td><div class="row-actions">
          ${ui.iconLink('eye', `/batches/${encodeURIComponent(batch.id)}`, '打开批次工作台', 'sm')}
          ${ui.iconButton('diff', '与其它批次对比', 'sm', `data-compare="${ui.escapeHtml(batch.id)}"`)}
        </div></td>
      </tr>`);
    ui.setHtml('batchRows', rows.length ? rows.join('')
      : '<tr><td colspan="11" class="empty">没有成功导入的批次</td></tr>');
    bindRemarks(ui.byId('batchRows'));
    ui.bindCopyCells(ui.byId('batchRows'));
    ui.byId('batchRows').querySelectorAll('button[data-rename]').forEach((button) => {
      button.addEventListener('click', () => startRename(button));
    });
    ui.byId('batchRows').querySelectorAll('button[data-compare]').forEach((button) => {
      button.addEventListener('click', () => openBatchCompare(button.dataset.compare, { currentTaskId: taskId }));
    });

    const issues = detail.issues || [];
    const errors = issues.filter((issue) => issue.level === 'ERROR').length;
    const warns = issues.filter((issue) => issue.level === 'WARN').length;
    ui.byId('issueCount').textContent = issues.length
      ? `${issues.length} 条（错误 ${errors} · 警告 ${warns}）` : '';
    issueList.mount(ui.byId('taskIssues'), issues, {
      emptyHtml: '<div class="muted">没有记录到问题。</div>',
    });
  } catch (error) {
    ui.showError(error);
  }
}

async function removeTask() {
  if (!window.confirm('删除任务会彻底删除其批次、用例与导出记录（不可恢复），确定继续？')) {
    return;
  }
  try {
    await del(`/api/tasks/${encodeURIComponent(taskId)}`);
    window.location.href = '/';
  } catch (error) {
    ui.showError(error);
  }
}

async function init() {
  const ctx = await ui.initShell();
  // the same display limits as the import wizard: five rows first, a drawer beyond the limit
  issueList.configure(ctx?.ui);
  await load();
  ui.enableColumnResize(document.querySelector('#batchRows').closest('table'), 'task-batches');
  ui.on('backBtn', 'click', () => { window.location.href = '/'; });
  ui.on('deleteTaskBtn', 'click', removeTask);
}

init();
