package ro.myfinance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import ro.myfinance.support.AbstractPostgresIT;

/**
 * Guard: every table in {@code public} must have row-level security enabled. On Supabase the
 * {@code public} schema is exposed over the Data API, so a table without RLS is readable and writable
 * by anyone holding the (public) anon key — the "rls_disabled_in_public" advisor finding.
 */
class RlsCoverageIT extends AbstractPostgresIT {

    @Autowired @Qualifier("adminJdbcTemplate") JdbcTemplate admin;

    @Test
    void everyPublicTableHasRowLevelSecurityEnabled() {
        List<String> withoutRls = admin.queryForList("""
                select c.relname from pg_class c
                join pg_namespace n on n.oid = c.relnamespace
                where n.nspname = 'public' and c.relkind in ('r', 'p') and not c.relrowsecurity
                  and c.relname <> 'flyway_schema_history' -- see supabase/enable_rls_flyway_history.sql
                order by c.relname
                """, String.class);
        assertThat(withoutRls).as("public tables without RLS").isEmpty();
    }
}
