import { get } from './api.js';
import * as ui from './ui.js';

/*
 * Tag editor shared by the batch meta dialog and the export record dialog.
 *
 * Tags are edited one by one as chips, with the predefined tags of the tenant offered as buttons, so
 * both consoles collect the same free text tags.
 */

/** Upper bound of the tags of one record, matching the server. */
const MAX_TAGS = 10;
/** Upper bound of a single tag, matching the server. */
const MAX_TAG_LENGTH = 32;

/** Predefined tags of the tenant; an empty list when the dictionary cannot be read. */
export async function predefinedTags() {
  try {
    return await get('/api/meta/tags');
  } catch (error) {
    return [];
  }
}

/**
 * Markup of the tag field: current tags, the add row and the suggestions.
 *
 * @param {string[]} presets predefined tags to offer
 * @returns {string} field markup, bound by {@link bindTagEditor}
 */
export function tagEditorHtml(presets) {
  const suggest = (presets || []).length
    ? `<div class="tag-suggest" id="metaTagSuggest">${presets.map((tag) => `<button type="button"
        data-tag-suggest="${ui.escapeHtml(tag)}">+ ${ui.escapeHtml(tag)}</button>`).join('')}</div>`
    : '';
  return `
    <div class="tag-list" id="metaTagList"></div>
    <div class="tag-add-row">
      <input id="metaTagInput" type="text" maxlength="${MAX_TAG_LENGTH}" placeholder="输入标签后按回车添加">
      <button class="tool-btn small" type="button" id="metaTagAdd">添加</button>
    </div>
    ${suggest}`;
}

/**
 * Binds the tag field of a dialog.
 *
 * @param {Element}  root    dialog root holding the tag list, input and suggestions
 * @param {string[]} initial tags of the record
 * @param {string[]} presets predefined tags offered as suggestions
 * @returns {string[]} the live draft list of tags
 */
export function bindTagEditor(root, initial, presets) {
  const draft = (initial || []).slice();
  const listEl = root.querySelector('#metaTagList');
  const inputEl = root.querySelector('#metaTagInput');
  const suggestEl = root.querySelector('#metaTagSuggest');

  const render = () => {
    listEl.innerHTML = draft.length
      ? draft.map((tag, index) => `<span class="tag-pill">${ui.escapeHtml(tag)}
          <button type="button" class="tag-pill-del" data-tag-remove="${index}"
            title="移除" aria-label="移除 ${ui.escapeHtml(tag)}">✕</button></span>`).join('')
      : '<span class="tag-empty">还没有标签，可添加自由标签或点选常用标签</span>';
    if (suggestEl) {
      suggestEl.querySelectorAll('[data-tag-suggest]').forEach((button) => {
        const on = draft.some((tag) => tag.toLowerCase() === button.dataset.tagSuggest.toLowerCase());
        button.classList.toggle('on', on);
        button.textContent = `${on ? '✓' : '+'} ${button.dataset.tagSuggest}`;
      });
    }
  };

  const add = (value) => {
    const tag = String(value || '').trim().slice(0, MAX_TAG_LENGTH);
    if (!tag) {
      return;
    }
    if (tag.includes(',')) {
      ui.toast('单个标签不能包含逗号', 'bad');
      return;
    }
    if (draft.some((item) => item.toLowerCase() === tag.toLowerCase())) {
      ui.toast(`标签「${tag}」已存在`, 'bad');
      inputEl.select();
      return;
    }
    if (draft.length >= MAX_TAGS) {
      ui.toast(`最多 ${MAX_TAGS} 个标签`, 'bad');
      inputEl.select();
      return;
    }
    draft.push(tag);
    inputEl.value = '';
    render();
  };

  const toggle = (tag) => {
    const index = draft.findIndex((item) => item.toLowerCase() === tag.toLowerCase());
    if (index >= 0) {
      draft.splice(index, 1);
      render();
    } else {
      add(tag);
    }
  };

  root.querySelector('#metaTagAdd').addEventListener('click', () => add(inputEl.value));
  inputEl.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      add(inputEl.value);
    }
  });
  listEl.addEventListener('click', (event) => {
    const remove = event.target.closest('[data-tag-remove]');
    if (!remove) {
      return;
    }
    draft.splice(Number(remove.dataset.tagRemove), 1);
    render();
  });
  if (suggestEl) {
    suggestEl.addEventListener('click', (event) => {
      const button = event.target.closest('[data-tag-suggest]');
      if (button) {
        toggle(button.dataset.tagSuggest);
      }
    });
  }
  render();
  return draft;
}
