-- The role names follow the value type names: the internal role identifiers are the labels, so the
-- dictionary reads BUSINESS / MANAGED instead of the Chinese descriptions.
UPDATE meta_item SET label = 'BUSINESS', updated_at = CURRENT_TIMESTAMP
 WHERE set_id = '10000000-0000-4000-8000-000000000002'
   AND id = '30000000-0000-4000-8000-000000000001';

UPDATE meta_item SET label = 'MANAGED', updated_at = CURRENT_TIMESTAMP
 WHERE set_id = '10000000-0000-4000-8000-000000000002'
   AND id = '30000000-0000-4000-8000-000000000002';
