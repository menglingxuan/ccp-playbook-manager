-- The product code allows 64 characters, so the columns that copy it have to keep the same width.
-- Without this the batch and case rows of a long coded product fail on insert.
ALTER TABLE import_batch ALTER COLUMN product_code SET DATA TYPE VARCHAR(64);
ALTER TABLE test_case ALTER COLUMN product_code SET DATA TYPE VARCHAR(64);
ALTER TABLE export_job ALTER COLUMN product_code SET DATA TYPE VARCHAR(64);
ALTER TABLE external_job ALTER COLUMN product_code SET DATA TYPE VARCHAR(64);
