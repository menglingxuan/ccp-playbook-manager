import { openCaseQueryHelp } from './case-query-help.js';

/*
 * Row search of a stored export record, shared by the export browser console and the export detail
 * drawer of the export management page. Both boxes talk to `GET /api/exports/{id}/rows?q=`, so they
 * have to offer the same words and the same syntax sheet.
 */

/** Placeholder of the box: a bare word is the product key, the scopes reach every other column. */
export const ROW_SEARCH_PLACEHOLDER = '搜索主键 / 字段...';

/** Tooltip of the box, shown when it holds the full sentence instead of the short placeholder. */
export const ROW_SEARCH_TITLE = '搜索行：直接输入文字搜索主键，或用 [列名]:表达式筛选其它列';

/** Opens the syntax sheet of the row search of an export record. */
export function openRowSearchHelp() {
  openCaseQueryHelp({
    title: '导出记录行搜索语法',
    intro: `空格分隔多个条件即「同时满足」，条件前加 <code>!</code> 或 <code>not:</code> 表示取反，
      含空格的取值用双引号。导出记录是 CSV 文件：列名就是文件表头，没有公式。
      直接输入的词只搜索产品主键；文件没有主键列时，直接输入的词不会匹配任何行，
      其它列请用 <code>[列名]:</code> 或 <code>value:</code>。`,
    scopes: [
      ['[<列名>]:<表达式>', '按某一列筛选，列名可用表头、字段 key 或别名；带空格的列名必须这样写'],
      ['f("<列名>"):<表达式>', '同上，函数形式，列名可加双引号或单引号'],
      ['<列名>:<表达式>', '列名不含空格时的简写，如 Account:ACC01'],
      ['id:', '管理列 $internal_data_id（用例代号），该列未导出时没有匹配'],
      ['key:', '产品主键列的值'],
      ['value:', '任意单元格'],
      ['', '直接输入文字：搜索产品主键列的值'],
    ],
    examples: [
      ['[Trade ID]:startswith:TRD', '主键列以 TRD 开头'],
      ['f("Notional"):decimal:>1000', 'Notional 列按数值大于 1000（忽略千分位）'],
      ['Account:ACC01', 'Account 列包含 ACC01'],
      ['value:contains:USD', '任意单元格含 USD'],
      ['!value:blank:', '整行没有空白单元格'],
      ['[Trade Date]:date:2026-11', '交易日落在 2026 年 11 月'],
    ],
  });
}
