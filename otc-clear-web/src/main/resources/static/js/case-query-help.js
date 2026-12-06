import * as ui from './ui.js';
import { QUERY_HELP } from './query.js';

/*
 * Help sheet of the advanced case search, shared by the batch console sidebar and the batch detail
 * page. The operator table is the one of the field filters (query.js), so both stay in sync.
 */

/** First level of the expression: what a condition can be matched against. */
const SCOPE_HELP = [
  ['[<字段名>]:<表达式>', '按某个字段筛选，字段名可用列名、内部 key 或别名；带空格的列名必须这样写'],
  ['f("<字段名>"):<表达式>', '同上，函数形式，字段名可加双引号或单引号'],
  ['<字段名>:<表达式>', '列名不含空格时的简写，如 Account:ACC01'],
  ['id:', '$internal_data_id（用例代号）'],
  ['key:', '产品主键列的值'],
  ['value:', '任意字段值（交易字段、管理列、未映射列）'],
  ['formula:', '任意字段的公式'],
  ['', '直接输入文字：只匹配 $internal_data_id 与主键，与旧搜索框一致'],
];

/** Examples that show how the levels combine. */
const EXAMPLES = [
  ['[Trade ID]:startswith:TRD', '主键以 TRD 开头'],
  ['f("Notional"):decimal:>1000', 'Notional 字段按数值大于 1000（忽略千分位）'],
  ['Account:ACC01', 'Account 字段包含 ACC01'],
  ['[Remark]:empty:', '备注为空的用例'],
  ['value:contains:USD key:startswith:A', '任意字段含 USD，且主键以 A 开头'],
  ['!value:blank:', '所有字段都有非空白值'],
  ['id:startswith:TC- [Trade Date]:date:2026-11', '用例代号以 TC- 开头，且交易日为 2026 年 11 月'],
];

/** Opens the syntax sheet of the case search boxes. */
export function openCaseQueryHelp(overrides = {}) {
  const scopes = overrides.scopes || SCOPE_HELP;
  const examples = overrides.examples || EXAMPLES;
  ui.openModal(overrides.title || '用例搜索语法', `
    <p class="muted">${overrides.intro || `空格分隔多个条件即「同时满足」，条件前加 <code>!</code> 或
      <code>not:</code> 表示取反，含空格的取值用双引号。字段后面接的是与字段筛选框相同的一套表达式。`}</p>
    <table class="help-table"><tbody>
      <tr><td colspan="2" class="help-group">条件写法：字段与范围</td></tr>
      ${scopes.map(([syntax, description]) => `<tr><td>${syntax
    ? `<code>${ui.escapeHtml(syntax)}</code>` : '<span class="muted">（无）</span>'}</td>
        <td>${ui.escapeHtml(description)}</td></tr>`).join('')}
      <tr><td colspan="2" class="help-group">表达式：运算符与取值</td></tr>
      ${QUERY_HELP.map(([syntax, description]) => `<tr><td><code>${ui.escapeHtml(syntax)}</code></td>
        <td>${ui.escapeHtml(description)}</td></tr>`).join('')}
      <tr><td colspan="2" class="help-group">示例</td></tr>
      ${examples.map(([syntax, description]) => `<tr><td><code>${ui.escapeHtml(syntax)}</code></td>
        <td>${ui.escapeHtml(description)}</td></tr>`).join('')}
    </tbody></table>`);
}
