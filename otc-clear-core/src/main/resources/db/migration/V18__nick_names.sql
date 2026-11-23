-- A nickname is the optional alias of a meta set, a meta item or a base product. It is unique inside
-- its scope (the tenant for sets, the set for items, the platform for base products) and is never used
-- to resolve a reference: codes keep carrying the identity.
ALTER TABLE meta_set ADD COLUMN nick_name VARCHAR(128);

ALTER TABLE meta_item ADD COLUMN nick_name VARCHAR(128);

ALTER TABLE base_product ADD COLUMN nick_name VARCHAR(128);

-- H2 keeps several NULLs in a unique index, so "optional" and "unique when present" coexist.
CREATE UNIQUE INDEX ux_meta_set_nick ON meta_set (tenant_id, nick_name);

CREATE UNIQUE INDEX ux_meta_item_nick ON meta_item (tenant_id, set_code, nick_name);

CREATE UNIQUE INDEX ux_base_product_nick ON base_product (tenant_id, platform_code, nick_name);
