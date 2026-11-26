-- The first character marks the owner of a set: '$' for a system set, '_' for a built-in set the user
-- fills, a letter for a set the user created. The old check forbade the '_' prefix, so it goes first;
-- then the two built-in sets are renamed and the wider check is installed.
ALTER TABLE meta_set DROP CONSTRAINT ck_meta_set_name;

UPDATE meta_set SET name = '_FIELD_VALUE_TYPE', updated_at = CURRENT_TIMESTAMP
 WHERE id = '10000000-0000-4000-8000-000000000004' AND name = 'FIELD_VALUE_TYPE';

UPDATE meta_set SET name = '_BASE_PRODUCT_GROUP', updated_at = CURRENT_TIMESTAMP
 WHERE id = '10000000-0000-4000-8000-000000000005' AND name = 'BASE_PRODUCT_GROUP';

-- an ordinary set may not keep a '_' prefix now that the marker belongs to the built-in sets
UPDATE meta_set SET name = 'SET_' || UPPER(SUBSTRING(REPLACE(id, '-', ''), 1, 8))
WHERE set_type <> 'SYSTEM' AND built_in = FALSE AND name LIKE '\_%' ESCAPE '\';

ALTER TABLE meta_set ADD CONSTRAINT ck_meta_set_name CHECK (
    CHAR_LENGTH(name) <= 64 AND (
        (set_type = 'SYSTEM' AND REGEXP_LIKE(name, '^\$[A-Za-z0-9_$]*$'))
        OR (set_type <> 'SYSTEM' AND built_in = TRUE AND REGEXP_LIKE(name, '^_[A-Za-z0-9_$]*$'))
        OR (set_type <> 'SYSTEM' AND built_in = FALSE AND REGEXP_LIKE(name, '^[A-Za-z][A-Za-z0-9_$]*$'))
    ));
