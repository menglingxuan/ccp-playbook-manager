-- The test case id is a derived code, not a field value, so free text search no longer searches it.
-- Rows imported before that change still carry the code as the first entry of search_text; strip it
-- exactly once, and only when the column starts with the id followed by a space, so a field value
-- that happens to contain the same text elsewhere stays untouched.
UPDATE test_case
SET search_text = LTRIM(SUBSTRING(search_text, LENGTH(test_case_id) + 1))
WHERE test_case_id IS NOT NULL
  AND test_case_id <> ''
  AND search_text LIKE CONCAT(test_case_id, ' %');
