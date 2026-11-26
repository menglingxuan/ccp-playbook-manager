-- Remarks for the built-in value types: explain how each type is stored, so the meta page shows what
-- the type does for sorting, filtering and hashing instead of an empty remark column.
UPDATE meta_item SET remark = '不存归一化副本，行体积最小；原文即值'
 WHERE id = '20000000-0000-4000-8000-000000000001';
UPDATE meta_item SET remark = '存整数归一化副本，用于数值排序、范围筛选与稳定哈希'
 WHERE id = '20000000-0000-4000-8000-000000000002';
UPDATE meta_item SET remark = '存定点小数归一化副本（去尾零），用于精确比较与排序'
 WHERE id = '20000000-0000-4000-8000-000000000003';
UPDATE meta_item SET remark = '存 ISO 日期归一化副本，用于按日期排序与范围筛选'
 WHERE id = '20000000-0000-4000-8000-000000000004';
UPDATE meta_item SET remark = '存 ISO 时间归一化副本，用于按时间排序与比较'
 WHERE id = '20000000-0000-4000-8000-000000000005';
UPDATE meta_item SET remark = '存 ISO 日期时间归一化副本，用于排序与范围筛选'
 WHERE id = '20000000-0000-4000-8000-000000000006';
UPDATE meta_item SET remark = '存布尔归一化副本，统一 TRUE/FALSE 等写法'
 WHERE id = '20000000-0000-4000-8000-000000000007';
