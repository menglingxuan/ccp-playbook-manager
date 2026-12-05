import * as ui from './ui.js';

/*
 * Help sheet of the batch console search box: the scopes name the parts of a batch the panel shows,
 * and every condition is a plain case insensitive substring test.
 */

/** The scoped keywords and the column each one looks at. */
const SCOPES = [
  ['name:文字', '批次名称'],
  ['file:文字', '源文件名'],
  ['sheet:文字', '源工作表的 Sheet 名'],
  ['desc:文字', '批次描述'],
  ['（无）', '直接输入文字：同时在批次名称 / 文件名 / Sheet / 批次描述 / 标签 / 产品 / 批次 ID 中查找'],
];

/** How several conditions combine. */
const RULES = [
  ['空格', '多个条件并列即「同时满足」，如 name:untitled file:2026'],
  ['! / not:', '对后面的条件取反，如 !sheet:Sheet2、not:desc:测试'],
  ['"..."', '含空格的取值用双引号包起来，如 name:"Untitled 2"'],
];

const EXAMPLES = [
  ['name:untitled file:2026-03', '名称含 untitled 且源文件名含 2026-03'],
  ['sheet:Sheet1 desc:月度', 'Sheet 名含 Sheet1 且描述含「月度」'],
  ['file:q1.csv !name:test', '源文件名含 q1.csv，且名称不含 test'],
  ['"Untitled 2"', '带空格的名称整体作为一个词'],
];

/** Opens the syntax sheet of the batch console search box. */
export function openBatchQueryHelp() {
  ui.openModal('批次搜索语法', `
    <p class="muted">条件由「限定词 + 文字」组成，文字按子串匹配（忽略大小写）。空格分隔多个条件即「同时满足」，
      限定词只决定在哪个字段里找，不影响匹配方式。</p>
    <table class="help-table"><tbody>
      <tr><td colspan="2" class="help-group">限定词：限定搜索范围</td></tr>
      ${SCOPES.map(([syntax, description]) => `<tr><td>${syntax.startsWith('（')
    ? `<span class="muted">${ui.escapeHtml(syntax)}</span>`
    : `<code>${ui.escapeHtml(syntax)}</code>`}</td><td>${ui.escapeHtml(description)}</td></tr>`).join('')}
      <tr><td colspan="2" class="help-group">组合方式</td></tr>
      ${RULES.map(([syntax, description]) => `<tr><td><code>${ui.escapeHtml(syntax)}</code></td>
        <td>${ui.escapeHtml(description)}</td></tr>`).join('')}
      <tr><td colspan="2" class="help-group">示例</td></tr>
      ${EXAMPLES.map(([syntax, description]) => `<tr><td><code>${ui.escapeHtml(syntax)}</code></td>
        <td>${ui.escapeHtml(description)}</td></tr>`).join('')}
    </tbody></table>
    <p class="muted" style="margin-top:10px">标签筛选可多选，标签框右上的「或 / 且」决定命中任一标签还是全部标签。</p>`);
}
