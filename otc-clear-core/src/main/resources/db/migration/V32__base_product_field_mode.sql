-- A base product either defines the fields its products inherit, or only gathers products that carry
-- their own definitions. The mode is chosen when the base product is created and never changes, so a
-- base product never mixes inherited and owned fields.
ALTER TABLE base_product ADD COLUMN field_mode VARCHAR(16) NOT NULL DEFAULT 'INHERIT';

ALTER TABLE base_product ADD CONSTRAINT ck_base_product_field_mode
    CHECK (field_mode IN ('INHERIT', 'STANDALONE'));

-- an owned product field belongs to no base product field, so the link becomes optional
ALTER TABLE product_field ALTER COLUMN base_field_id SET NULL;
