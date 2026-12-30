-- V33: Uploaded files kept in the database, for the online server (a free host loses its own files at every restart).
-- Used only when app.files.storage=database; on the laptop files stay in the private folder and this table is empty.
-- Adds one table; no existing table, column or row is changed. Applied only after the project owner's approval.

CREATE TABLE public.stored_files (
    file_key uuid PRIMARY KEY,
    content bytea NOT NULL CHECK (length(content) BETWEEN 1 AND 10485760),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp()
);
