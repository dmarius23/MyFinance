-- Run ONCE in the Supabase SQL editor (as 'postgres'), with the backend stopped or idle.
--
-- Clears the last "rls_disabled_in_public" advisor finding: Flyway's own history table. It can't be done
-- from a Flyway migration (Flyway locks this table while migrating, so the ALTER would hang).
-- Flyway connects as the table owner, and RLS is enabled but not forced, so Flyway keeps working.
-- V73 already revoked anon/authenticated privileges; this is the belt to that brace.

alter table public.flyway_schema_history enable row level security;
