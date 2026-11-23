-- Meta set names are identifiers now: a letter or '$' first, then letters, digits, '_' or '$',
-- at most 64 characters. The starter dictionaries are moved to their seed identifiers; any other
-- set that does not match is renamed from its id so the constraint below can be added.
UPDATE meta_set SET name = 'VALUE_TYPE' WHERE id = '10000000-0000-4000-8000-000000000001' AND name = '值类型';
UPDATE meta_set SET name = 'ROLE_TYPE' WHERE id = '10000000-0000-4000-8000-000000000002' AND name = '角色类型';
UPDATE meta_set SET name = 'FIELD_TAG' WHERE id = '10000000-0000-4000-8000-000000000003' AND name = '字段标签';
UPDATE meta_set SET name = 'CONV_METHOD' WHERE LOWER(name) = 'conversion method';

UPDATE meta_set SET name = 'SET_' || UPPER(SUBSTRING(REPLACE(id, '-', ''), 1, 8))
WHERE NOT REGEXP_LIKE(name, '^[A-Za-z$][A-Za-z0-9_$]*$');

ALTER TABLE meta_set ADD CONSTRAINT ck_meta_set_name
    CHECK (REGEXP_LIKE(name, '^[A-Za-z$][A-Za-z0-9_$]*$') AND CHAR_LENGTH(name) <= 64);
