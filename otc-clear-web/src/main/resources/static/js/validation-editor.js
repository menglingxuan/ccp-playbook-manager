import * as api from './api.js';
import * as ui from './ui.js';

const t = ui.t;

let ruleCache = null;

/**
 * Loads the enabled validation rules used as suggestion chips.
 *
 * @param {boolean} force reload even when cached
 * @returns {Promise<Array<object>>} rules with code, label, content and ruleType
 */
export async function loadRules(force) {
  if (!ruleCache || force) {
    ruleCache = await api.get('/api/meta/rules');
  }
  return ruleCache;
}

/** Drops the cache so the next editor mount reloads the rules. */
export function invalidateRules() {
  ruleCache = null;
}

/**
 * Characters a rule reference may contain; {@link RuleExpression} on the server tokenizes the same
 * way, so a label made only of these characters can stand in for the generated id.
 */
const TOKEN_CHARS = /[A-Za-z0-9_.-]+/g;
const KEYWORDS = new Set(['AND', 'OR', 'NOT']);

/**
 * Tells how a rule is written inside the expression box: its readable label when the label can be a
 * token and no other rule uses it, the generated id otherwise (an id is always unambiguous).
 */
function displayToken(rule, taken) {
  const label = (rule.label || '').trim();
  const upper = label.toUpperCase();
  const usable = label !== '' && !KEYWORDS.has(upper) && /^[A-Za-z0-9_.-]+$/.test(label)
    && !taken.has(upper) && label !== rule.id;
  if (usable) {
    taken.add(upper);
  }
  return usable ? label : rule.id;
}

/** Rewrites the members of one token list into the other one, leaving unknown tokens alone. */
function swapTokens(text, from, to) {
  const mapping = new Map(from.map((key, index) => [key.toUpperCase(), to[index]]));
  return text.replace(TOKEN_CHARS, (token) => mapping.get(token.toUpperCase()) ?? token);
}

function chipsHtml(prefix, rules) {
  if (!rules.length) {
    return `<div class="hint">${ui.escapeHtml(t('validation.noRules'))}</div>`;
  }
  const taken = new Set();
  const chips = rules
    .map((rule) => {
      const severity = rule.severity === 'ERROR'
        ? t('meta.severity.errorShort') : t('meta.severity.warnShort');
      // the label is shown (and inserted) when it can replace the id, so the expression stays readable
      const token = displayToken(rule, taken);
      return `<button type="button" class="chip rule-chip" data-rule="${ui.escapeHtml(rule.id)}"
      data-token="${ui.escapeHtml(token)}"
      title="${ui.escapeHtml(`${rule.ruleType || 'REGEX'} ${rule.content || ''} · ${severity}`)}">${
        ui.escapeHtml(rule.label || rule.id)}</button>`;
    })
    .join('');
  return `<div class="rule-chips" id="${prefix}Chips">${chips}</div>`;
}

/**
 * Markup of the rule expression editor: expression input, rule chips and the instant test row.
 *
 * @param {string} prefix id prefix of the generated elements
 * @param {object} options initial expression, extra hint and the rule list
 * @returns {string} HTML block
 */
export function validationEditorHtml(prefix, options) {
  const { value, hint, rules } = options || {};
  return `
    <div class="field"><label>${ui.escapeHtml(t('validation.form.expr'))}</label>
      <textarea id="${prefix}Expr" rows="2" class="mono" spellcheck="false"
        placeholder="${ui.escapeHtml(t('validation.form.exprPlaceholder'))}"
        >${value ? ui.escapeHtml(value) : ''}</textarea>
      <div class="hint" id="${prefix}ExprState"></div>
      ${chipsHtml(prefix, rules || [])}
      ${hint ? `<div class="hint">${ui.escapeHtml(hint)}</div>` : ''}
    </div>
    <div class="field"><label>${ui.escapeHtml(t('validation.form.test'))}</label>
      <textarea id="${prefix}TestText" rows="2"
        placeholder="${ui.escapeHtml(t('validation.form.testPlaceholder'))}"></textarea>
      <div class="row-actions">
        <button class="tool-btn" id="${prefix}TestRun" type="button">${ui.escapeHtml(t('validation.form.testRun'))}</button>
      </div>
      <div class="hint" id="${prefix}TestResult"></div>
    </div>`;
}

/**
 * Wires a mounted editor: syntax checking while typing, rule chips and the instant test.
 *
 * @param {HTMLElement} root modal root containing the editor
 * @param {string} prefix id prefix used by {@link validationEditorHtml}
 * @returns {{expression: () => (string|null), validate: () => Promise<boolean>}}
 */
export function bindValidationEditor(root, prefix) {
  const input = root.querySelector(`#${prefix}Expr`);
  const stateEl = root.querySelector(`#${prefix}ExprState`);
  const testResult = root.querySelector(`#${prefix}TestResult`);
  const testText = root.querySelector(`#${prefix}TestText`);
  let checked = '';
  let valid = true;
  /*
   * The stored expression references rules by their generated id, which nobody can read. The box
   * therefore shows a readable token per rule (its label when usable) and translates back on save.
   */
  const chips = [...root.querySelectorAll(`#${prefix}Chips .rule-chip`)];
  const displayTokens = chips.map((chip) => chip.dataset.token);
  const storedTokens = chips.map((chip) => chip.dataset.rule);
  const toStored = (text) => swapTokens(text, displayTokens, storedTokens);
  const toDisplay = (text) => swapTokens(text, storedTokens, displayTokens);
  if (chips.length) {
    input.value = toDisplay(input.value);
  }
  /*
   * The box is a textarea so a long rule list stays readable; the grammar is one line, so line
   * breaks and repeated blanks are folded into single spaces before the expression is checked.
   */
  const typedExpression = () => input.value.replace(/\s+/g, ' ').trim();

  const check = async () => {
    const expression = typedExpression();
    if (!expression) {
      checked = '';
      valid = true;
      stateEl.className = 'hint';
      stateEl.textContent = t('validation.form.exprEmpty');
      return true;
    }
    try {
      const result = await api.post('/api/meta/rules/test', { expression: toStored(expression), text: '' });
      checked = expression;
      valid = result.valid;
      stateEl.className = result.valid ? 'hint ok' : 'hint error';
      stateEl.textContent = result.valid ? t('validation.form.exprOk') : toDisplay(result.message || '');
    } catch (error) {
      checked = expression;
      valid = false;
      stateEl.className = 'hint error';
      stateEl.textContent = error.message || String(error);
    }
    return valid;
  };

  let timer = null;
  input.addEventListener('input', () => {
    window.clearTimeout(timer);
    stateEl.className = 'hint';
    stateEl.textContent = t('validation.form.exprChecking');
    timer = window.setTimeout(check, 400);
  });

  chips.forEach((chip) => {
    chip.addEventListener('click', () => {
      const token = chip.dataset.token;
      const current = typedExpression();
      input.value = current ? `${current} ${token}` : token;
      input.dispatchEvent(new Event('input'));
      input.focus();
    });
  });

  root.querySelector(`#${prefix}TestRun`).addEventListener('click', async () => {
    if (!(await check())) {
      testResult.className = 'hint error';
      testResult.textContent = stateEl.textContent;
      return;
    }
    const expression = typedExpression();
    if (!expression) {
      testResult.className = 'hint';
      testResult.textContent = t('validation.form.exprEmpty');
      return;
    }
    try {
      const result = await api.post('/api/meta/rules/test',
        { expression: toStored(expression), text: testText.value });
      if (!result.valid) {
        testResult.className = 'hint error';
        testResult.textContent = toDisplay(result.message || '');
        return;
      }
      testResult.className = result.matched ? 'hint ok' : 'hint error';
      testResult.textContent = result.matched
        ? t('validation.form.testMatched')
        : t('validation.form.testFailed', (result.problems || []).map((code) => toDisplay(code)).join(', ') || '—');
    } catch (error) {
      testResult.className = 'hint error';
      testResult.textContent = error.message || String(error);
    }
  });

  stateEl.className = 'hint';
  stateEl.textContent = t('validation.form.exprEmpty');
  if (typedExpression()) {
    check();
  }

  return {
    expression: () => toStored(typedExpression()) || null,
    /** Resolves the current expression syntax, checking again when it changed. */
    validate: async () => {
      const expression = typedExpression();
      if (!expression) {
        return true;
      }
      return expression === checked ? valid : check();
    },
  };
}
