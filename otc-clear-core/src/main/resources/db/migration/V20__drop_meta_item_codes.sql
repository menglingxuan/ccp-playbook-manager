-- The dictionary entries are identified by their generated id only, so the natural keys go away. The
-- nickname index of the items still points at the old set key, so it is recreated on the new one.
DROP INDEX ux_meta_item_nick;

ALTER TABLE meta_item DROP COLUMN set_code;
ALTER TABLE meta_item DROP COLUMN code;
ALTER TABLE meta_item DROP COLUMN ref_set_code;

CREATE UNIQUE INDEX ux_meta_item_nick ON meta_item (tenant_id, set_id, nick_name);
