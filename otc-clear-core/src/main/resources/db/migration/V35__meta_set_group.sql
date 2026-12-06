-- A meta set may belong to a group: a member of the built-in _META_SET_GROUP dictionary. The group
-- carries a prefix (the member content) that is prepended to the stored set name, so the same short
-- name can live in several groups. System and built-in sets never belong to a group, so the column
-- stays nullable and nothing is backfilled.
ALTER TABLE meta_set ADD COLUMN group_id VARCHAR(36);

CREATE INDEX ix_meta_set_group ON meta_set (tenant_id, group_id, sort_order);
