-- Every stored-file reference of the database, one per line: "<schema>.<table>.<column><TAB><value>".
-- Same column inventory as restore_drill.py (storage_key, *_storage_key, file_path,
-- photo_file_path, letter_storage_path, in every non-system schema). It deliberately lists
-- every column, the upload ledger (support.upload_records) included: check_backup_references.py
-- decides which columns are CURRENT owning references (required to be in the backup) and
-- reports the ledger, which keeps entries for objects deleted on purpose (a replaced patient
-- photo), as a diagnostic only.
-- Read-only. Run with: psql "$DATABASE_URL" -X -A -t -F '<TAB>' -f backup_references.sql
-- The output holds storage keys (they can carry a patient's words): keep it in an
-- access-controlled temporary folder, never print it, delete it after the check.
SET default_transaction_read_only = on;
SELECT format(
         'SELECT DISTINCT %L, %I::text FROM ONLY %I.%I WHERE %I IS NOT NULL AND %I::text <> %L',
         c.table_schema || '.' || c.table_name || '.' || c.column_name,
         c.column_name, c.table_schema, c.table_name, c.column_name, c.column_name, '')
FROM information_schema.columns c
JOIN pg_namespace n ON n.nspname = c.table_schema
JOIN pg_class t ON t.relnamespace = n.oid AND t.relname = c.table_name AND t.relkind = 'r'
WHERE c.table_schema NOT IN ('pg_catalog', 'information_schema')
  AND c.table_schema NOT LIKE 'pg\_%' ESCAPE '\'
  AND (c.column_name IN ('storage_key', 'file_path', 'photo_file_path', 'letter_storage_path')
       OR c.column_name LIKE '%\_storage\_key' ESCAPE '\')
ORDER BY c.table_schema, c.table_name, c.column_name
\gexec
