-- Export records get a name of their own. The console lists the record by its name instead of the
-- stored file name, and the name is editable; existing records keep their file name as the default,
-- which is what an export writes when the caller does not rename it.
ALTER TABLE export_job ADD COLUMN name VARCHAR(256);
UPDATE export_job SET name = file_name WHERE name IS NULL OR name = '';
