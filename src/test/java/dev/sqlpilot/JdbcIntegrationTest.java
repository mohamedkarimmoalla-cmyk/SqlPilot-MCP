package dev.sqlpilot;

import com.fasterxml.jackson.databind.JsonNode;
import dev.sqlpilot.db.Database;
import dev.sqlpilot.db.QueryException;
import dev.sqlpilot.db.QueryResult;
import dev.sqlpilot.db.TableInfo;
import dev.sqlpilot.guard.GuardException;
import dev.sqlpilot.util.Json;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcIntegrationTest {

    private AppContext context(int maxRows, int timeout) {
        Database db = TestDb.create();
        return new AppContext(TestDb.config(maxRows, timeout), db, new dev.sqlpilot.audit.AuditLog("", false));
    }

    @Test
    void catalogListsOnlyAllowedSchemasWithKeys() {
        var catalog = context(100, 5).catalog();
        List<String> names = catalog.tables().stream().map(TableInfo::qualifiedName).toList();
        assertEquals(List.of("ANALYTICS.BIG", "ANALYTICS.CUSTOMERS", "ANALYTICS.ORDERS"), names);

        TableInfo orders = catalog.find("analytics.orders").orElseThrow();
        assertEquals(4, orders.columns().size());
        assertTrue(orders.columns().stream().filter(c -> c.name().equals("ID")).findFirst().orElseThrow().primaryKey());
        assertEquals("ANALYTICS.CUSTOMERS", orders.foreignKeys().get(0).refTable());
        assertEquals("CUSTOMER_ID", orders.foreignKeys().get(0).column());

        TableInfo customers = catalog.find("customers").orElseThrow(); // nom court accepté
        assertTrue(customers.columns().stream().filter(c -> c.name().equals("EMAIL")).findFirst().orElseThrow().masked());
        assertTrue(catalog.find("secret.tokens").isEmpty(), "le schéma SECRET n'est pas exposé");
    }

    @Test
    void aggregationQueryReturnsTypedRows() throws Exception {
        var ex = context(100, 5).executor();
        QueryResult r = ex.run("SELECT city, COUNT(*) AS n FROM analytics.customers GROUP BY city ORDER BY n DESC, city", null);
        assertEquals(List.of("CITY", "N"), r.columns());
        assertEquals("Tunis", r.rows().get(0).get(0));
        assertEquals(4, ((Number) r.rows().get(0).get(1)).intValue());
        assertFalse(r.truncated());
        assertEquals(5, r.rowCount());
    }

    @Test
    void decimalsAndDatesAreJsonFriendly() throws Exception {
        var ex = context(100, 5).executor();
        QueryResult r = ex.run("SELECT total, ordered_on FROM analytics.orders WHERE id = 3", null);
        assertEquals(30.5, ((Number) r.rows().get(0).get(0)).doubleValue(), 0.0001);
        assertEquals("2026-12-04", r.rows().get(0).get(1));
    }

    @Test
    void capsRowsAndFlagsTruncation() throws Exception {
        var ex = context(7, 5).executor();
        QueryResult r = ex.run("SELECT id FROM analytics.orders ORDER BY id", null);
        assertEquals(7, r.rowCount());
        assertTrue(r.truncated());
        QueryResult small = ex.run("SELECT id FROM analytics.orders ORDER BY id", 3);
        assertEquals(3, small.rowCount());
        QueryResult huge = ex.run("SELECT id FROM analytics.orders ORDER BY id", 5000);
        assertEquals(7, huge.rowCount(), "le plafond serveur l'emporte sur la demande du client");
    }

    @Test
    void masksSensitiveColumns() throws Exception {
        var ex = context(100, 5).executor();
        QueryResult r = ex.run("SELECT id, email FROM analytics.customers WHERE id = 1", null);
        assertEquals("***", r.rows().get(0).get(1));
        assertEquals(List.of("EMAIL"), r.maskedColumns());
    }

    @Test
    void guardStopsWritesAndForeignSchemasBeforeTheDatabase() {
        var ex = context(100, 5).executor();
        assertThrows(GuardException.class, () -> ex.run("DELETE FROM analytics.orders", null));
        assertThrows(GuardException.class, () -> ex.run("SELECT * FROM secret.tokens", null));
        assertThrows(GuardException.class, () -> ex.run("SELECT 1; DROP TABLE analytics.orders", null));
    }

    @Test
    void dataIsUntouchedAfterRejectedAttempts() throws Exception {
        AppContext ctx = context(100, 5);
        try {
            ctx.executor().run("DELETE FROM analytics.orders", null);
        } catch (GuardException expected) {
            // attendu
        }
        QueryResult r = ctx.executor().run("SELECT COUNT(*) FROM analytics.orders", null);
        assertEquals(25, ((Number) r.rows().get(0).get(0)).intValue());
    }

    @Test
    void slowQueryIsCancelledByTimeout() {
        var ex = context(100, 1).executor();
        QueryException e = assertThrows(QueryException.class,
                () -> ex.run("SELECT COUNT(*) FROM analytics.big a, analytics.big b, analytics.big c", null));
        assertTrue(e.getMessage().contains("dépassé le délai"), e.getMessage());
    }

    @Test
    void sqlErrorsComeBackAsReadableMessages() {
        var ex = context(100, 5).executor();
        QueryException e = assertThrows(QueryException.class, () -> ex.run("SELECT nope FROM analytics.orders", null));
        assertTrue(e.getMessage().startsWith("Erreur SQL"), e.getMessage());
        assertTrue(e.getMessage().toUpperCase().contains("NOPE"), e.getMessage());
    }

    @Test
    void sampleRowsToolReturnsJson() throws Exception {
        AppContext ctx = context(100, 5);
        var tool = new dev.sqlpilot.mcp.SqlTools(ctx.catalog(), ctx.executor()).all().stream()
                .filter(t -> t.name().equals("sample_rows")).findFirst().orElseThrow();
        JsonNode out = Json.read(tool.call(Json.obj().put("table", "analytics.customers").put("limit", 4)));
        assertEquals(4, out.path("row_count").asInt());
        assertNotNull(out.path("columns"));
        assertEquals("***", out.path("rows").get(0).get(3).asText());
    }
}
