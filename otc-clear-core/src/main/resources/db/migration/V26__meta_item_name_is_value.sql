-- The name of a value or tag item is the value itself: the content column only survives for formulas
-- and rule expressions. The built-in sets still carry the codes the application relies on in their
-- content, so promote those codes into the name first, then drop the content everywhere else.
UPDATE meta_item SET label = content
 WHERE content IS NOT NULL AND TRIM(content) <> ''
   AND set_id IN ('10000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000002');

-- the two value types added after the content backfill never had a code, name them like their peers
UPDATE meta_item SET label = 'TIME' WHERE id = '20000000-0000-4000-8000-000000000005';
UPDATE meta_item SET label = 'DATETIME' WHERE id = '20000000-0000-4000-8000-000000000006';

UPDATE meta_item SET content = NULL
 WHERE set_id IN (SELECT id FROM meta_set WHERE set_type IN ('VALUE', 'TAG', 'SYSTEM'));
