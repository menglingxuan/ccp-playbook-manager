-- A product group replaces the platform: a base product belongs to one value of the built-in
-- _BASE_PRODUCT_GROUP dictionary. The platform rows become those values, and the base products and
-- their derived products keep nothing but the reference to the value.
INSERT INTO meta_item (id, tenant_id, set_id, label, sort_order, enabled, created_at, updated_at)
SELECT CAST(RANDOM_UUID() AS VARCHAR(36)), s.tenant_id, s.id, p.code, p.sort_order, p.enabled,
    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM meta_set s CROSS JOIN platform p
WHERE s.id = '10000000-0000-4000-8000-000000000005';

ALTER TABLE base_product ADD COLUMN group_id VARCHAR(36);

UPDATE base_product bp SET group_id = (
    SELECT m.id FROM meta_item m
    WHERE m.tenant_id = bp.tenant_id
      AND m.set_id = '10000000-0000-4000-8000-000000000005'
      AND m.label = bp.platform_code);

ALTER TABLE base_product ALTER COLUMN group_id SET NOT NULL;

DROP INDEX ux_base_product_nick;
DROP INDEX ix_base_product_platform;
DROP INDEX ix_base_product_name;

ALTER TABLE base_product DROP COLUMN platform_code;

CREATE INDEX ix_base_product_group ON base_product (tenant_id, group_id, sort_order);
CREATE INDEX ix_base_product_name ON base_product (tenant_id, group_id, name);
CREATE UNIQUE INDEX ux_base_product_nick ON base_product (tenant_id, group_id, nick_name);

ALTER TABLE product DROP COLUMN platform_code;

DROP TABLE platform;
