import * as ui from './ui.js';

/*
 * Badges of the two field attributes every panel that lists field names shows: the unique key column
 * of the definition and a field created from a column without a header name. Keeping them in one
 * module is what makes the field lists, the vertical views, the compare panels and the validation
 * panel look the same.
 */

/** Badge of the unique key column of a product definition. */
export function keyBadge(title) {
  return `<span class="badge key-badge" title="${ui.escapeHtml(title || ui.t('products.key.badgeHint'))}">${
    ui.escapeHtml(ui.t('products.key.badge'))}</span>`;
}

/** Badge of a field created from a column without a header name. */
export function blankBadge(title) {
  return `<span class="badge blank-badge" title="${ui.escapeHtml(
    title || ui.t('products.blank.badgeHint'))}">${ui.escapeHtml(ui.t('products.blank.badge'))}</span>`;
}

/**
 * Both badges of one field, each separated from the name by a space; empty when the field carries
 * neither attribute.
 *
 * @param field object with {@code keyField} and {@code blankColumn}, may be {@code null}
 */
export function fieldBadges(field) {
  if (!field) {
    return '';
  }
  const badges = [];
  if (field.keyField) {
    badges.push(keyBadge(field.keyHint));
  }
  if (field.blankColumn) {
    badges.push(blankBadge(field.blankHint));
  }
  return badges.length ? ` ${badges.join(' ')}` : '';
}
