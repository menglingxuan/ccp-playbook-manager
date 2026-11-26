-- The leading '$' marks the sets the application maintains: a system set name starts with it, an
-- ordinary set name must not (it may still contain '$' after the first character). Rename the unlikely
-- ordinary set that still carries the prefix, then swap the name constraint for the kind aware one.
UPDATE meta_set SET name = 'SET_' || UPPER(SUBSTRING(REPLACE(id, '-', ''), 1, 8))
WHERE set_type <> 'SYSTEM' AND name LIKE '$%';

ALTER TABLE meta_set DROP CONSTRAINT ck_meta_set_name;

ALTER TABLE meta_set ADD CONSTRAINT ck_meta_set_name CHECK (
    CHAR_LENGTH(name) <= 64 AND (
        (set_type = 'SYSTEM' AND REGEXP_LIKE(name, '^\$[A-Za-z0-9_$]*$'))
        OR (set_type <> 'SYSTEM' AND REGEXP_LIKE(name, '^[A-Za-z][A-Za-z0-9_$]*$'))
    ));
