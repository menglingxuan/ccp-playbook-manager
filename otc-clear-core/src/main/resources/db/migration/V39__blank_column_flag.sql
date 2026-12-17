-- A field created from a column without a header name keeps that fact: the field list shows it, the
-- quick field dialog marks those columns, renaming the field clears the mark, and a definition that
-- still holds one stays in strict matching mode.

ALTER TABLE base_product_field ADD COLUMN blank_column BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE product_field ADD COLUMN blank_column BOOLEAN NOT NULL DEFAULT FALSE;
