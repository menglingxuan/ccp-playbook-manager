-- The value types and the field roles become system sets: the application maintains them, they are
-- read-only, carry no nickname and never reference another dictionary. They are renamed with a '$'
-- prefix so the identifier reads as a system dictionary.
UPDATE meta_set SET set_type = 'SYSTEM', name = '$FIELD_VALUE_TYPE', nick_name = NULL,
       description = '系统集合：字段取值的类型，应用依赖，只读'
WHERE id = '10000000-0000-4000-8000-000000000001';
UPDATE meta_set SET set_type = 'SYSTEM', name = '$FIELD_ROLE_TYPE', nick_name = NULL,
       description = '系统集合：字段在交易块中的角色，应用依赖，只读'
WHERE id = '10000000-0000-4000-8000-000000000002';

-- a system set holds plain values only: drop the sample enumeration value type, unless a field still
-- uses it, in which case the reference is cleared and the value stays usable as a plain text type
DELETE FROM meta_item
WHERE set_id = '10000000-0000-4000-8000-000000000001'
  AND ref_set_id IS NOT NULL
  AND id NOT IN (SELECT value_type_id FROM base_product_field WHERE value_type_id IS NOT NULL
                 UNION SELECT value_type_id FROM product_field WHERE value_type_id IS NOT NULL);

-- no dictionary may reference a system set any more
UPDATE meta_item SET ref_set_id = NULL
WHERE ref_set_id IN (SELECT id FROM meta_set WHERE set_type = 'SYSTEM');
