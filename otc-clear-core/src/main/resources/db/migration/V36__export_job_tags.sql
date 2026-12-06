-- Export record tags: the export browser groups and filters records by tag the way the batch console
-- does. Tags are stored as ",a,b," so an exact tag match stays a plain LIKE instead of a child table.
ALTER TABLE export_job ADD COLUMN tags VARCHAR(512);
