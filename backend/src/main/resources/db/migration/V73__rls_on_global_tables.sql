-- =====================================================================
-- Close the Supabase Data API hole (security advisor: rls_disabled_in_public).
--
-- Supabase exposes every table in `public` over PostgREST to the `anon` and
-- `authenticated` roles, and its default privileges GRANT those roles full DML
-- on tables `postgres` creates. The frontend's anon key is public, so any table
-- here without RLS could be read, edited and deleted by anyone holding it —
-- including platform_treasury_account (the state IBANs used in payment emails).
--
-- Tables that were intentionally left outside RLS (no tenant_id — global
-- reference data / infrastructure) now get RLS ENABLED (not FORCED, so the
-- owning admin role used by Flyway and the admin datasource is unaffected) with
-- a single permissive policy for the backend's app role only. Every other role,
-- anon/authenticated included, sees zero rows.
--
-- Defense in depth: the app never uses the Data API (the frontend uses Supabase
-- for auth only), so anon/authenticated lose all table privileges in `public`,
-- now and for tables created later. Guarded so local/test DBs without those
-- roles migrate cleanly.
-- =====================================================================

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY[
        'platform_tax_rate', 'platform_treasury_account',
        'platform_treasury_sync_run', 'platform_treasury_sync_item',
        'platform_declaration_deadline', 'shedlock'
    ] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY;', t);
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'myfinance_app') THEN
            EXECUTE format(
                'CREATE POLICY app_role_access ON %I TO myfinance_app USING (true) WITH CHECK (true);', t);
        END IF;
    END LOOP;
    -- NOT flyway_schema_history: Flyway holds a lock on it during migrate, so ALTERing it from a
    -- migration self-deadlocks. Its RLS is switched on once by supabase/enable_rls_flyway_history.sql;
    -- the anon/authenticated REVOKE below already shuts it off the Data API.
END $$;

DO $$
DECLARE r text;
BEGIN
    FOREACH r IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
            EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA public FROM %I;', r);
            EXECUTE format('REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM %I;', r);
            EXECUTE format(
                'ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON TABLES FROM %I;', r);
            EXECUTE format(
                'ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON SEQUENCES FROM %I;', r);
        END IF;
    END LOOP;
END $$;
