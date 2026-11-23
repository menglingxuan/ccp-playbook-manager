-- The sample enumeration value left a hole in the system set order (1,2,3,4,5,7,8). A system set is
-- read-only for the user, so the numbering is normalised here: 1..N per set, following the stored order.
MERGE INTO meta_item k USING (
    SELECT id, tenant_id,
           ROW_NUMBER() OVER (PARTITION BY tenant_id, set_id ORDER BY sort_order, id) AS rn
    FROM meta_item
    WHERE set_id IN (SELECT id FROM meta_set WHERE set_type = 'SYSTEM')
) s ON k.id = s.id AND k.tenant_id = s.tenant_id
WHEN MATCHED THEN UPDATE SET k.sort_order = s.rn;
