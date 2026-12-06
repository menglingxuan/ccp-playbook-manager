-- Export records can be starred, the way batches are, so the browser can keep a short list of the
-- records used most. The default keeps every existing record unstarred.
ALTER TABLE export_job ADD COLUMN favorite BOOLEAN NOT NULL DEFAULT FALSE;
