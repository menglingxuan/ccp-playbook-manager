-- A product loses its natural code: the generated id is its identity and the name is the only label
-- the user maintains, with an optional nickname. Name and nickname are unique inside the base product,
-- and every row that referenced a product by code now references it by id.
ALTER TABLE product ADD COLUMN nick_name VARCHAR(128);

ALTER TABLE import_batch ADD COLUMN product_id VARCHAR(36);

ALTER TABLE test_case ADD COLUMN product_id VARCHAR(36);

ALTER TABLE export_job ADD COLUMN product_id VARCHAR(36);

ALTER TABLE external_job ADD COLUMN product_id VARCHAR(36);

-- Batches and cases of a product that has since been deleted keep a null id: they are history of a
-- definition that no longer exists, and the product could only be deleted after they were soft deleted.
UPDATE import_batch b SET product_id = (SELECT p.id FROM product p
    WHERE p.tenant_id = b.tenant_id AND p.code = b.product_code);

UPDATE test_case c SET product_id = (SELECT p.id FROM product p
    WHERE p.tenant_id = c.tenant_id AND p.code = c.product_code);

UPDATE export_job e SET product_id = (SELECT p.id FROM product p
    WHERE p.tenant_id = e.tenant_id AND p.code = e.product_code);

UPDATE external_job j SET product_id = (SELECT p.id FROM product p
    WHERE p.tenant_id = j.tenant_id AND p.code = j.product_code);

DROP INDEX ix_batch_tenant_product;

ALTER TABLE import_batch DROP COLUMN product_code;

CREATE INDEX ix_batch_tenant_product ON import_batch (tenant_id, product_id, status);

DROP INDEX ix_case_tenant_product;

DROP INDEX ix_case_tenant_key;

ALTER TABLE test_case DROP COLUMN product_code;

CREATE INDEX ix_case_tenant_product ON test_case (tenant_id, product_id, status);

CREATE INDEX ix_case_tenant_key ON test_case (tenant_id, product_id, key_value);

ALTER TABLE export_job DROP COLUMN product_code;

ALTER TABLE external_job DROP COLUMN product_code;

ALTER TABLE product DROP CONSTRAINT uq_product_code;

ALTER TABLE product DROP COLUMN code;

ALTER TABLE product ADD CONSTRAINT uq_product_name UNIQUE (tenant_id, base_product_id, name);

-- H2 keeps several NULLs in a unique index, so "optional" and "unique when present" coexist.
CREATE UNIQUE INDEX ux_product_nick ON product (tenant_id, base_product_id, nick_name);
