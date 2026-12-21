package dev.sqlpilot;

import dev.sqlpilot.guard.GuardException;
import dev.sqlpilot.guard.SqlGuard;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class SqlGuardTest {

    private final SqlGuard guard = new SqlGuard(Set.of("analytics"));

    private void accepted(String sql) {
        try {
            guard.check(sql);
        } catch (GuardException e) {
            fail("devrait être accepté : " + sql + "  -> refusé par « " + e.rule() + " » : " + e.getMessage());
        }
    }

    private void blocked(String rule, String sql) {
        try {
            guard.check(sql);
            fail("devrait être refusé (" + rule + ") : " + sql);
        } catch (GuardException e) {
            assertEquals(rule, e.rule(), "règle pour : " + sql + " (" + e.getMessage() + ")");
        }
    }

    @Test
    void acceptsLegitimateReadQueries() {
        accepted("SELECT 1");
        accepted("select\n  count(*)\nfrom analytics.orders_v;");
        accepted("SELECT c.city, COUNT(*) FROM analytics.customers_v c GROUP BY c.city ORDER BY 2 DESC");
        accepted("SELECT o.id, c.city FROM analytics.orders_v o JOIN analytics.customers_v c ON c.id = o.customer_id WHERE o.total > 100");
        accepted("SELECT o.id FROM analytics.orders_v AS o LEFT JOIN analytics.customers_v AS c ON c.id = o.customer_id");
        accepted("WITH t AS (SELECT * FROM analytics.orders_v) SELECT t.id FROM t");
        accepted("WITH a AS (SELECT 1 AS x), b AS (SELECT 2 AS y) SELECT a.x, b.y FROM a, b");
        accepted("SELECT s.x FROM (SELECT 1 AS x) s");
        accepted("SELECT g.n FROM generate_series(1,3) g(n)");
        accepted("SELECT * FROM analytics.t1, analytics.t2");
        accepted("SELECT * FROM ONLY analytics.t1");
        accepted("SeLeCt * FrOm AnAlYtIcS.orders_v");
        accepted("SELECT * FROM orders_v");
        accepted("SELECT 'DROP TABLE x; -- pas un commentaire' AS note");
        accepted("SELECT \"delete\", \"table\" FROM analytics.t");
        accepted("SELECT current_date, version(), pg_size_pretty(1024)");
        accepted("SELECT CASE WHEN total > 10 THEN 'gros' ELSE 'petit' END FROM analytics.orders_v");
        accepted("SELECT analytics.orders_v.id FROM analytics.orders_v");
        accepted("SELECT x FROM analytics.t WHERE a IN (SELECT a FROM analytics.u) AND b = 'o''brien'");
        accepted("SELECT count(*) FILTER (WHERE total > 1) FROM analytics.orders_v");
    }

    @Test
    void rejectsEmptyAndNonReadStatements() {
        blocked("vide", "   ");
        blocked("vide", ";");
        blocked("lecture-seule", "DROP TABLE analytics.t");
        blocked("lecture-seule", "DELETE FROM analytics.t");
        blocked("lecture-seule", "UPDATE analytics.t SET a = 1");
        blocked("lecture-seule", "INSERT INTO analytics.t VALUES (1)");
        blocked("lecture-seule", "TRUNCATE analytics.t");
        blocked("lecture-seule", "CREATE TABLE x (a int)");
        blocked("lecture-seule", "ALTER TABLE analytics.t ADD COLUMN z int");
        blocked("lecture-seule", "GRANT ALL ON analytics.t TO public");
        blocked("lecture-seule", "COPY (SELECT 1) TO PROGRAM 'id'");
        blocked("lecture-seule", "SET ROLE postgres");
        blocked("lecture-seule", "SHOW ALL");
        blocked("lecture-seule", "EXPLAIN SELECT 1");
        blocked("lecture-seule", "CALL do_something()");
        blocked("lecture-seule", "VACUUM");
    }

    @Test
    void rejectsStackedStatementsAndComments() {
        blocked("multi-instructions", "SELECT 1; DROP TABLE analytics.t");
        blocked("multi-instructions", "SELECT 1;;");
        blocked("multi-instructions", "SELECT 1; SELECT 2");
        blocked("commentaire", "SELECT 1 -- DROP TABLE x");
        blocked("commentaire", "SELECT /* caché */ 1");
        blocked("commentaire", "SELECT 1 /* ouvert");
    }

    @Test
    void rejectsDataModifyingTricksInsideReads() {
        blocked("mot-cle-interdit", "WITH d AS (DELETE FROM analytics.t RETURNING *) SELECT * FROM d");
        blocked("mot-cle-interdit", "WITH i AS (INSERT INTO analytics.t VALUES (1) RETURNING id) SELECT * FROM i");
        blocked("mot-cle-interdit", "WITH u AS (UPDATE analytics.t SET a = 1 RETURNING a) SELECT * FROM u");
        blocked("mot-cle-interdit", "SELECT * INTO analytics.copie FROM analytics.t");
        blocked("mot-cle-interdit", "SELECT * FROM analytics.t FOR UPDATE");
        blocked("verrouillage", "SELECT * FROM analytics.t FOR SHARE");
        blocked("verrouillage", "SELECT * FROM analytics.t FOR NO KEY UPDATE");
        blocked("mot-cle-interdit", "WITH a AS (TABLE secret.t) SELECT * FROM a");
        blocked("mot-cle-interdit", "SELECT a FROM analytics.t WHERE x = 1 AND SET = 2");
    }

    @Test
    void rejectsDangerousFunctions() {
        blocked("pg-interne", "SELECT pg_sleep(30)");
        blocked("pg-interne", "SELECT pg_read_file('/etc/passwd')");
        blocked("pg-interne", "SELECT pg_terminate_backend(1)");
        blocked("pg-interne", "SELECT * FROM pg_shadow");
        blocked("fonction-interdite", "SELECT lo_import('/etc/passwd')");
        blocked("fonction-interdite", "SELECT dblink('host=evil', 'select 1')");
        blocked("fonction-interdite", "SELECT nextval('seq')");
        blocked("fonction-interdite", "SELECT setval('seq', 1)");
        blocked("fonction-interdite", "SELECT set_config('role', 'postgres', false)");
        blocked("fonction-interdite", "SELECT query_to_xml('delete from analytics.t', true, true, '')");
        blocked("catalogue", "SELECT * FROM pg_catalog.pg_user");
        blocked("catalogue", "SELECT * FROM information_schema.tables");
        blocked("catalogue", "SELECT * FROM \"pg_catalog\".\"pg_user\"");
    }

    @Test
    void rejectsSyntaxUsedToHideStatements() {
        blocked("chaine-echappee", "SELECT E'abc\\'; DROP TABLE x; --'");
        blocked("dollar", "SELECT $$; DROP TABLE x; $$");
        blocked("dollar", "SELECT $tag$ x $tag$");
        blocked("non-termine", "SELECT * FROM analytics.t WHERE a = 'oups");
        blocked("non-termine", "SELECT \"oups FROM analytics.t");
        blocked("parentheses", "SELECT (1");
        blocked("parentheses", "SELECT 1)");
        blocked("caractere-controle", "SELECT 1\u0000; DROP TABLE x");
        blocked("antislash", "SELECT 1 \\gexec");
        blocked("trop-longue", "SELECT '" + "a".repeat(10_001) + "'");
    }

    @Test
    void enforcesSchemaAllowList() {
        blocked("schema-interdit", "SELECT * FROM public.secrets");
        blocked("schema-interdit", "SELECT * FROM \"public\".\"secrets\"");
        blocked("schema-interdit", "SELECT * FROM analytics.t, public.secrets");
        blocked("schema-interdit", "SELECT * FROM analytics.t JOIN secret.x ON 1 = 1");
        blocked("schema-interdit", "SELECT * FROM analytics.t a CROSS JOIN LATERAL secret.f(a.id) f");
        blocked("schema-interdit", "SELECT x FROM analytics.t WHERE a IN (SELECT a FROM public.s)");
        blocked("schema-interdit", "WITH c AS (SELECT * FROM secret.t) SELECT * FROM c");
        blocked("schema-ou-alias", "SELECT secret.fn(1)");
        blocked("schema-ou-alias", "SELECT x.y FROM analytics.t");
    }

    @Test
    void reportsReferencedTablesForAudit() throws GuardException {
        var r = guard.check("SELECT o.id FROM analytics.orders_v o JOIN analytics.customers_v c ON c.id = o.customer_id;");
        assertEquals(Set.of("analytics.orders_v", "analytics.customers_v"), r.tables());
        assertTrue(!r.sql().endsWith(";"), "le « ; » final est retiré");
    }
}
