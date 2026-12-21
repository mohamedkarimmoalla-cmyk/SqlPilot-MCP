package dev.sqlpilot;

import dev.sqlpilot.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

/** Base Derby embarquée en mémoire : un vrai pilote JDBC, sans serveur, pour tester le code SQL réellement. */
final class TestDb {
    private static final AtomicInteger COUNTER = new AtomicInteger();

    private TestDb() {}

    /** Schéma ANALYTICS (lisible) + schéma SECRET (interdit) + une grosse table pour les tests de délai. */
    static Database create() {
        String url = "jdbc:derby:memory:sqlpilot" + COUNTER.incrementAndGet() + ";create=true";
        Database db = () -> java.sql.DriverManager.getConnection(url);
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA ANALYTICS");
            st.execute("CREATE SCHEMA SECRET");
            st.execute("CREATE TABLE ANALYTICS.CUSTOMERS (ID INTEGER PRIMARY KEY, CITY VARCHAR(40), SEGMENT VARCHAR(20), EMAIL VARCHAR(100))");
            st.execute("CREATE TABLE ANALYTICS.ORDERS (ID INTEGER PRIMARY KEY, CUSTOMER_ID INTEGER REFERENCES ANALYTICS.CUSTOMERS(ID), "
                    + "TOTAL DECIMAL(10,2), ORDERED_ON DATE)");
            st.execute("CREATE TABLE SECRET.TOKENS (ID INTEGER PRIMARY KEY, VALUE VARCHAR(40))");
            st.execute("INSERT INTO SECRET.TOKENS VALUES (1, 'super-secret')");
            st.execute("CREATE TABLE ANALYTICS.BIG (N INTEGER)");
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO ANALYTICS.CUSTOMERS VALUES (?,?,?,?)")) {
                String[] cities = {"Tunis", "Sfax", "Sousse", "Tunis", "Sfax", "Tunis", "Bizerte", "Sousse", "Tunis", "Nabeul"};
                for (int i = 1; i <= 10; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, cities[i - 1]);
                    ps.setString(3, i % 2 == 0 ? "pro" : "particulier");
                    ps.setString(4, "client" + i + "@example.org");
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO ANALYTICS.ORDERS VALUES (?,?,?,?)")) {
                for (int i = 1; i <= 25; i++) {
                    ps.setInt(1, i);
                    ps.setInt(2, (i % 10) + 1);
                    ps.setBigDecimal(3, new java.math.BigDecimal(i * 10 + ".50"));
                    ps.setDate(4, java.sql.Date.valueOf("2026-12-" + String.format("%02d", (i % 28) + 1)));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO ANALYTICS.BIG VALUES (?)")) {
                for (int i = 0; i < 3000; i++) {
                    ps.setInt(1, i);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return db;
    }

    static Config config(int maxRows, int timeoutSeconds) {
        return Config.from(java.util.Map.of("ALLOWED_SCHEMAS", "analytics", "MAX_ROWS", String.valueOf(maxRows),
                "QUERY_TIMEOUT_SECONDS", String.valueOf(timeoutSeconds), "MASKED_COLUMNS", "email"));
    }
}
