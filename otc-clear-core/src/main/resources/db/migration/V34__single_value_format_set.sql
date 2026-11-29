-- The value formats are fixed in code: the parsers of FieldFormats and the dictionary items of
-- $FIELD_VALUE_FORMAT are generated from one list, so a second, user maintained format set would only
-- be able to offer formats nothing can parse. It is dropped together with its members.
DELETE FROM meta_item WHERE set_id = '10000000-0000-4000-8000-000000000007';

DELETE FROM meta_set WHERE id = '10000000-0000-4000-8000-000000000007';

-- Every field of a normalized type now declares its format instead of letting the importer guess the
-- spelling. Fields written before this migration carry no spec, so they get the default format of
-- their value type (the first one that type offers). Text and enumerated values keep an empty spec.
UPDATE base_product_field SET format_hint = 'INTEGER|#,##0', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000002'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE base_product_field SET format_hint = 'DECIMAL|#,##0.*', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000003'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE base_product_field SET format_hint = 'DATE|yyyy-MM-dd', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000004'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE base_product_field SET format_hint = 'TIME|HH:mm:ss', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000005'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE base_product_field SET format_hint = 'DATETIME|yyyy-MM-dd HH:mm:ss', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000006'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE base_product_field SET format_hint = 'BOOLEAN|true,yes,y,1;false,no,n,0', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000007'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE product_field SET format_hint = 'INTEGER|#,##0', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000002'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE product_field SET format_hint = 'DECIMAL|#,##0.*', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000003'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE product_field SET format_hint = 'DATE|yyyy-MM-dd', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000004'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE product_field SET format_hint = 'TIME|HH:mm:ss', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000005'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE product_field SET format_hint = 'DATETIME|yyyy-MM-dd HH:mm:ss', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000006'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');

UPDATE product_field SET format_hint = 'BOOLEAN|true,yes,y,1;false,no,n,0', updated_at = CURRENT_TIMESTAMP
 WHERE value_type_id = '20000000-0000-4000-8000-000000000007'
   AND (format_hint IS NULL OR TRIM(format_hint) = '');
