/*
 * Value shapes: the predicates behind the "按值形态" filter. Kept free of any UI import so the search
 * expression parser (query.js) can use the same rules as the select and the hover popover.
 */

/**
 * Control characters and zero width marks a stored value should never carry. Tab, line feed and the
 * carriage return stay allowed: a multi line cell legitimately holds them.
 */
export const INVISIBLE_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F-\u009F\u200B-\u200F\u2028\u2029\uFEFF]/;

/** Full width forms: the ASCII variants, the ideographic space and the full width currency signs. */
export const FULLWIDTH_CHARS = /[\u3000\uFF01-\uFF60\uFFE0-\uFFE6]/;

/**
 * Punctuation and symbols a value carries besides letters, digits, marks and spaces: the Unicode
 * punctuation categories plus currency, math and modifier signs. Emoji and other pictographs
 * ({@code So}) stay out: they are not punctuation.
 */
export const PUNCT_CHARS = /[\p{P}\p{Sc}\p{Sm}\p{Sk}]/u;

/** Selectable value shapes, in the order the filter shows them. */
export const VALUE_MODES = [
  ['empty', '空值'],
  ['blank', '空白值'],
  ['trim', '首尾空白'],
  ['tab', '含制表符'],
  ['newline', '含换行符'],
  ['invisible', '含不可见字符'],
  ['punct', '含标点符'],
  ['fullwidth', '含全角字符'],
];

/** Shape code to its Chinese name, shown in the select and in the hover popover title. */
export const VALUE_MODE_LABEL = Object.fromEntries(VALUE_MODES);

/**
 * Value shape filter of a field list, and the test behind the matching search tags
 * ({@code value:empty:}, {@code value:trim:}, {@code [Remark]:tab:} …).
 *
 * @param {string} value cell text as stored
 * @param {string} mode one of {@link VALUE_MODE_LABEL}, or blank for no filter
 * @returns {boolean} true when the text has that shape
 */
export function matchesValueFilter(value, mode) {
  const text = String(value ?? '');
  switch (mode) {
    case 'empty':
      return text === '';
    case 'blank':
      return text.trim() === '';
    case 'trim':
      return text !== text.trim();
    case 'tab':
      return text.includes('\t');
    case 'newline':
      return text.includes('\n') || text.includes('\r');
    case 'invisible':
      return INVISIBLE_CHARS.test(text);
    case 'punct':
      return PUNCT_CHARS.test(text);
    case 'fullwidth':
      return FULLWIDTH_CHARS.test(text);
    default:
      return true;
  }
}
