import { VALUE_MODES, matchesValueFilter } from './value-shape-rules.js';

// Tag syntax shared by the filter boxes of the console and the case field lists.
// A query is a space separated list of conditions that all have to hold (AND). Every condition is
// either a bare text (substring match), a tag with a value ("contains:abc"), a comparison on the
// length ("length:>5"), a numeric comparison in symbolic form (">100") or a typed comparison
// ("decimal:>1000.5", "date:>=2026-01-01"). Value shape tags ("empty:", "trim:", "tab:" …) test the
// form of the text instead of comparing it. Text matching ignores the case; values that contain
// spaces are wrapped in double quotes.

const TEXT_TAGS = new Set(['contains', 'startswith', 'endswith', 'eq']);
const NUMERIC_TAGS = new Set(['gt', 'lt', 'gte', 'lte']);
// typed comparisons: the literal and the cell text are read as that kind of value before comparing
const TYPED_TAGS = new Set(['decimal', 'date', 'time', 'datetime', 'timestamp']);
const SYMBOL_OPERATORS = ['>=', '<=', '!=', '>', '<', '='];
// value shape tags: the predicates behind the "按值形态" filter, shared with the field lists
const SHAPE_TAGS = new Set(VALUE_MODES.map(([code]) => code));

/** Label shown by the help dialog, kept next to the parser so both stay in sync. */
export const QUERY_HELP = [
  ['文本', '按字段原文做子串匹配（忽略大小写），如 new trade'],
  ['contains: / startswith: / endswith:', '包含 / 前缀 / 后缀匹配，如 startswith:Counter'],
  ['eq: / =', '完全相等（两侧都是数字时按数值比较），如 eq:1000、=USD'],
  ['regex:', '正则匹配（忽略大小写），如 regex:^\\w+\\.\\d+$'],
  ['empty: / blank:', '值为空 / 值为空白（只含空格），不写值即视为 true；取反写 !empty: 或 not:empty:'],
  ['trim: / tab: / newline:', '值有首尾空白 / 含制表符 / 含换行符（LF 或 CR），与「按值形态」下拉同源'],
  ['invisible: / punct: / fullwidth:', '含不可见字符（控制字符、零宽、BOM）/ 含标点符 / 含全角字符；同样不写值即视为 true'],
  ['length:', '按字符数比较，如 length:>8、length:5'],
  ['gt: / gte: / lt: / lte:', '数值比较，如 gt:1000'],
  ['> < >= <= = !=', '符号式数值比较，如 >1000、<=0.5、!=0'],
  ['decimal:', '按小数比较（忽略千分位），如 decimal:>1000.5、decimal:=0.0325'],
  ['date: / time: / datetime:', '按 ISO 比较，可只写到需要的精度：date:2026-11（该月）、'
    + 'date:>=2026-01-01、time:>=12:00、datetime:>=2026-11-09 22:00'],
  ['timestamp:', '按纪元数字比较：秒数或毫秒数（13 位起按毫秒），如 timestamp:>1794256440、' +
    'timestamp:>=1794256440000；不接受日期文本'],
  ['not: / !', '对后面的条件取反，如 not:contains:test、!decimal:>0'],
  ['"..."', '含空格的取值用双引号包起来，如 contains:"new trade"'],
  ['空格', '多个条件并列即「同时满足」'],
];

/**
 * Splits a query into tokens, keeping quoted runs (single or double quotes) together.
 *
 * @param {string} text raw query text
 * @returns {string[]} tokens in input order
 */
export function tokenizeQuery(text) {
  const tokens = [];
  let current = '';
  let quote = '';
  for (const char of String(text || '')) {
    if (quote) {
      if (char === quote) {
        quote = '';
      } else {
        current += char;
      }
      continue;
    }
    if (char === '"' || char === '\'') {
      quote = char;
      continue;
    }
    if (/\s/.test(char)) {
      if (current) {
        tokens.push(current);
        current = '';
      }
      continue;
    }
    current += char;
  }
  if (current) {
    tokens.push(current);
  }
  return tokens;
}

/** A token ending with a date but no time; the next token may complete it (e.g. "22:00"). */
const DATE_TAIL = /\d{4}[-/]\d{1,2}(?:[-/]\d{1,2})?$/;
const TIME_HEAD = /^\d{1,2}:\d{2}(?::\d{2})?$/;

/**
 * Joins ">=2026-11-09 22:00" again after the tokenizer split it at the space, so a date time literal
 * does not have to be quoted.
 *
 * @param {string[]} tokens tokens in input order
 * @returns {string[]} tokens with the time fragment merged into its date time token
 */
function mergeTimeFragments(tokens) {
  const merged = [];
  for (let index = 0; index < tokens.length; index += 1) {
    const token = tokens[index];
    const next = tokens[index + 1];
    if (next && TIME_HEAD.test(next) && DATE_TAIL.test(token)) {
      merged.push(`${token} ${next}`);
      index += 1;
      continue;
    }
    merged.push(token);
  }
  return merged;
}

/** Parses a value as a finite number, returning NaN for blank or non numeric text. */
function numberOf(text) {
  const trimmed = String(text ?? '').trim();
  if (!trimmed) {
    return Number.NaN;
  }
  const value = Number(trimmed);
  return Number.isFinite(value) ? value : Number.NaN;
}

/** Splits a leading symbolic operator off a tag value, e.g. the ">" of ">5". */
function splitSymbol(text) {
  const trimmed = String(text ?? '').trim();
  const symbol = SYMBOL_OPERATORS.find((item) => trimmed.startsWith(item));
  return symbol
    ? { symbol, rest: trimmed.slice(symbol.length).trim() }
    : { symbol: '', rest: trimmed };
}

const pad2 = (text) => String(text).padStart(2, '0');

/** A timestamp literal is an epoch number: the TIMESTAMP value type offers seconds or milliseconds. */
const EPOCH_TEXT = /^-?\d+$/;

/**
 * Canonical form of a typed value: numbers for {@code decimal} and {@code timestamp}, an ISO string
 * for the date family. A literal may stop early ("date:2026-11"), so the key keeps only the parts
 * that were written and the comparison runs at that precision.
 *
 * @param {string} kind one of {@code decimal}, {@code date}, {@code time}, {@code datetime},
 *        {@code timestamp}
 * @param {string} text raw cell text or literal
 * @returns {string|number} canonical key, NaN or "" when the text does not fit the kind
 */
function typedKey(kind, text) {
  const raw = String(text ?? '').trim();
  if (!raw) {
    return kind === 'decimal' || kind === 'timestamp' ? Number.NaN : '';
  }
  if (kind === 'decimal') {
    const value = Number(raw.replace(/,/g, ''));
    return Number.isFinite(value) ? value : Number.NaN;
  }
  if (kind === 'timestamp') {
    // the value type spells an epoch, never a date: seconds, or milliseconds from 13 digits on, so
    // both sides of the comparison end up in milliseconds
    if (!EPOCH_TEXT.test(raw)) {
      return Number.NaN;
    }
    const digits = raw.startsWith('-') ? raw.length - 1 : raw.length;
    return digits >= 13 ? Number(raw) : Number(raw) * 1000;
  }
  if (kind === 'time') {
    // a clock cell is HH:mm[:ss]; a date time cell contributes the clock it carries, so time: works
    // on date time and timestamp columns too
    const time = raw.match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?/)
      ?? raw.match(/[T ](\d{1,2}):(\d{2})(?::(\d{2}))?/);
    return time ? `${pad2(time[1])}:${time[2]}:${time[3] ?? '00'}` : '';
  }
  const date = raw.match(/^(\d{4})[-/](\d{1,2})(?:[-/](\d{1,2}))?/);
  if (!date) {
    return '';
  }
  const month = `${date[1]}-${pad2(date[2])}`;
  if (kind === 'date') {
    return date[3] ? `${month}-${pad2(date[3])}` : month;
  }
  if (!date[3]) {
    return month;
  }
  const base = `${month}-${pad2(date[3])}`;
  const clock = raw.match(/[T ](\d{1,2}):(\d{2})(?::(\d{2}))?/);
  if (!clock) {
    return base;
  }
  return `${base}T${pad2(clock[1])}:${clock[2]}:${clock[3] ?? '00'}`;
}

/**
 * Trims a canonical key to the precision of the literal, or pads the missing parts (day, time) so a
 * date cell still compares against a date time literal.
 *
 * @param {string} key canonical key of the cell text
 * @param {number} width length of the literal
 * @returns {string} key comparable with the literal
 */
function padKey(key, width) {
  if (key.length >= width) {
    return key.slice(0, width);
  }
  if (key.length === 7 && width >= 10) {
    return `${key}-01${'T00:00:00'.slice(0, Math.max(0, width - 10))}`;
  }
  if (key.length === 10 && width > 10) {
    return `${key}${'T00:00:00'.slice(0, width - 10)}`;
  }
  return key;
}

/** Evaluates a numeric operator against two numbers. */
function applyNumeric(operator, actual, target) {
  switch (operator) {
    case 'gt':
    case '>':
      return actual > target;
    case 'gte':
    case '>=':
      return actual >= target;
    case 'lt':
    case '<':
      return actual < target;
    case 'lte':
    case '<=':
      return actual <= target;
    case 'ne':
    case '!=':
      return actual !== target;
    default:
      return actual === target;
  }
}

/** Builds a comparison over a typed value, e.g. "date:>=2026-01-01" or "decimal:>1000.5". */
function typedCondition(kind, expected) {
  const { symbol, rest } = splitSymbol(expected);
  const operator = symbol || '=';
  const literal = typedKey(kind, rest);
  const numeric = kind === 'decimal' || kind === 'timestamp';
  if (numeric ? !Number.isFinite(literal) : !literal) {
    // an unreadable literal cannot match anything, which keeps typos visible
    return () => false;
  }
  return (value) => {
    const key = typedKey(kind, value);
    if (numeric) {
      return Number.isFinite(key) && applyNumeric(operator, key, literal);
    }
    if (!key) {
      return false;
    }
    // compare at the precision of the literal so "date:2026-11" covers the whole month
    return applyNumeric(operator, padKey(key, literal.length), literal);
  };
}

/** Builds a comparison predicate for the symbolic and numeric operators. */
function compare(operator, expected) {
  const target = numberOf(expected);
  return (value) => {
    const text = String(value ?? '');
    switch (operator) {
      case 'empty':
        return text === '';
      case 'blank':
        return text.trim() === '';
      case 'length': {
        const { symbol, rest } = splitSymbol(expected);
        const wanted = numberOf(rest);
        if (Number.isNaN(wanted)) {
          return false;
        }
        return applyNumeric(symbol || '=', text.length, wanted);
      }
      case 'gt':
      case 'gte':
      case 'lt':
      case 'lte': {
        const actual = numberOf(text);
        if (Number.isNaN(actual) || Number.isNaN(target)) {
          return false;
        }
        return applyNumeric(operator, actual, target);
      }
      default:
        return false;
    }
  };
}
/** Matches one token against a value; returns null when the token carries no condition. */
function buildCondition(token) {
  if (!token) {
    return null;
  }
  const lowered = token.toLowerCase();
  if (lowered.startsWith('not:') || token.startsWith('!')) {
    const rest = token.startsWith('!') ? token.slice(1) : token.slice(4);
    const inner = buildCondition(rest);
    return inner ? (value) => !inner(value) : null;
  }
  const symbol = SYMBOL_OPERATORS.find((item) => token.startsWith(item));
  if (symbol) {
    const expected = token.slice(symbol.length).trim();
    if (!expected) {
      return null;
    }
    const operator = { '>': 'gt', '>=': 'gte', '<': 'lt', '<=': 'lte', '=': 'eq', '!=': 'ne' }[symbol];
    if (operator === 'eq' || operator === 'ne') {
      const wanted = expected.toLowerCase();
      const numeric = numberOf(expected);
      return (value) => {
        const text = String(value ?? '');
        const same = text.toLowerCase() === wanted
          || (!Number.isNaN(numeric) && numberOf(text) === numeric);
        return operator === 'eq' ? same : !same;
      };
    }
    return compare(operator, expected);
  }
  const colon = token.indexOf(':');
  if (colon > 0) {
    const tag = lowered.slice(0, colon);
    const expected = token.slice(colon + 1);
    if (TEXT_TAGS.has(tag)) {
      const wanted = expected.toLowerCase();
      if (tag === 'eq') {
        return (value) => String(value ?? '').toLowerCase() === wanted;
      }
      return (value) => {
        const text = String(value ?? '').toLowerCase();
        if (tag === 'startswith') {
          return text.startsWith(wanted);
        }
        if (tag === 'endswith') {
          return text.endsWith(wanted);
        }
        return wanted === '' || text.includes(wanted);
      };
    }
    if (NUMERIC_TAGS.has(tag)) {
      return compare(tag, expected);
    }
    if (TYPED_TAGS.has(tag)) {
      return typedCondition(tag, expected);
    }
    if (tag === 'regex') {
      let pattern = null;
      try {
        pattern = new RegExp(expected, 'i');
      } catch (error) {
        pattern = null;
      }
      if (!pattern) {
        const wanted = expected.toLowerCase();
        return (value) => String(value ?? '').toLowerCase().includes(wanted);
      }
      return (value) => pattern.test(String(value ?? ''));
    }
    if (SHAPE_TAGS.has(tag)) {
      // "empty:false" flips the check, so an omitted value still means "has that shape"
      const negate = String(expected).trim().toLowerCase() === 'false';
      const check = (value) => matchesValueFilter(value, tag);
      return negate ? (value) => !check(value) : check;
    }
    if (tag === 'length') {
      return compare('length', expected);
    }
  }
  const wanted = token.toLowerCase();
  return (value) => String(value ?? '').toLowerCase().includes(wanted);
}

/**
 * Parses a query and returns a predicate over one text value.
 *
 * @param {string} text raw query text
 * @returns {{empty: boolean, plain: boolean, predicate: (value: string) => boolean}} parsed query
 */
export function parseQuery(text) {
  const tokens = mergeTimeFragments(tokenizeQuery(text));
  const conditions = tokens.map(buildCondition).filter(Boolean);
  const plain = tokens.length === 1 && conditions.length === 1
    && !/[:=<>!]/.test(tokens[0]);
  return {
    empty: conditions.length === 0,
    plain,
    predicate: (value) => conditions.every((condition) => condition(value)),
  };
}

/**
 * Parses a query whose tokens may carry a scope: "field:abc" limits the match to the values the
 * scope reader returns, "value:>1000" adds an operator (the deepest form has three levels), and a
 * leading "!" or "not:" negates the token.
 *
 * @param {string} text raw query text
 * @param {Object<string, (item: any) => string[]>} scopes first level tag to its values
 * @param {(item: any) => string[]} allValues values a token without a scope is matched against
 * @param {(spec: string) => (((value: string) => boolean)|null)} [build] condition builder, defaults
 *        to the full operator set; pass {@link textCondition} to drop the numeric comparisons
 * @returns {(item: any) => boolean} predicate over one item, always true for an empty query
 */
export function parseScopedQuery(text, scopes, allValues, build = buildCondition) {
  const conditions = mergeTimeFragments(tokenizeQuery(text)).map((token) => {
    let body = token;
    let negate = false;
    if (body.startsWith('!')) {
      negate = true;
      body = body.slice(1);
    } else if (/^not:/i.test(body)) {
      negate = true;
      body = body.slice(4);
    }
    let scope = '';
    let spec = body;
    const colon = body.indexOf(':');
    if (colon > 0) {
      const head = body.slice(0, colon).toLowerCase();
      if (scopes[head]) {
        scope = head;
        spec = body.slice(colon + 1);
      }
    }
    const condition = build(spec);
    if (!condition) {
      return null;
    }
    const read = scope ? scopes[scope] : allValues;
    const matched = (item) => read(item).some((value) => condition(value));
    return negate ? (item) => !matched(item) : matched;
  }).filter(Boolean);
  if (!conditions.length) {
    return () => true;
  }
  return (item) => conditions.every((condition) => condition(item));
}

/**
 * Builds one condition over a single text, restricted to the text operators: numeric comparisons
 * carry no meaning for names, tags and remarks, so "gt:5" or ">5" fall back to a plain substring.
 *
 * @param {string} spec one token such as "startswith:Trade", "regex:^a", "not:abc" or "abc"
 * @returns {((value: string) => boolean)|null} condition, null for an empty token
 */
export function textCondition(spec) {
  const token = String(spec ?? '').trim();
  if (!token) {
    return null;
  }
  const lowered = token.toLowerCase();
  if (lowered.startsWith('not:') || token.startsWith('!')) {
    const rest = token.startsWith('!') ? token.slice(1) : token.slice(4);
    const inner = textCondition(rest);
    return inner ? (value) => !inner(value) : null;
  }
  const colon = token.indexOf(':');
  const tag = colon > 0 ? lowered.slice(0, colon) : '';
  const symbolic = SYMBOL_OPERATORS.some((symbol) => token.startsWith(symbol));
  if (symbolic || NUMERIC_TAGS.has(tag) || TYPED_TAGS.has(tag)) {
    const wanted = lowered;
    return (value) => String(value ?? '').toLowerCase().includes(wanted);
  }
  return buildCondition(token);
}
