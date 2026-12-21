package dev.sqlpilot.db;

import dev.sqlpilot.guard.GuardException;
import dev.sqlpilot.guard.GuardResult;
import dev.sqlpilot.guard.SqlGuard;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Exécute une requête déjà validée par le garde, dans des conditions bornées : connexion en lecture seule,
 * transaction annulée à la fin, délai maximal, nombre de lignes plafonné, concurrence limitée,
 * colonnes sensibles masquées. Chaque limite est appliquée côté JDBC, indépendamment du texte SQL.
 */
public final class QueryExecutor {

    private static final int MAX_CELL_CHARS = 2000;

    private final Database db;
    private final SqlGuard guard;
    private final int maxRows;
    private final int timeoutSeconds;
    private final Semaphore slots;
    private final Set<String> maskedColumns;

    public QueryExecutor(Database db, SqlGuard guard, int maxRows, int timeoutSeconds, int maxConcurrent, Set<String> maskedColumns) {
        this.db = db;
        this.guard = guard;
        this.maxRows = maxRows;
        this.timeoutSeconds = timeoutSeconds;
        this.slots = new Semaphore(Math.max(1, maxConcurrent));
        this.maskedColumns = maskedColumns;
    }

    public int maxRows() {
        return maxRows;
    }

    public GuardResult validate(String sql) throws GuardException {
        return guard.check(sql);
    }

    public QueryResult run(String sql, Integer requestedMaxRows) throws GuardException, QueryException {
        GuardResult checked = guard.check(sql);
        int limit = requestedMaxRows == null ? maxRows : Math.max(1, Math.min(requestedMaxRows, maxRows));
        boolean acquired = false;
        try {
            acquired = slots.tryAcquire(5, TimeUnit.SECONDS);
            if (!acquired) throw new QueryException("Serveur occupé (trop de requêtes simultanées) : réessaie dans quelques secondes.");
            return execute(checked.sql(), limit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QueryException("Requête interrompue.");
        } finally {
            if (acquired) slots.release();
        }
    }

    private QueryResult execute(String sql, int limit) throws QueryException {
        long start = System.nanoTime();
        try (Connection c = db.open()) {
            c.setReadOnly(true);
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(timeoutSeconds);
                st.setMaxRows(limit + 1); // une ligne de plus pour savoir s'il y a eu troncature
                st.setFetchSize(Math.min(limit + 1, 500));
                try (ResultSet rs = st.executeQuery(sql)) {
                    return read(rs, limit, start);
                }
            } finally {
                try {
                    c.rollback(); // rien n'est jamais validé
                } catch (SQLException ignored) {
                    // la connexion est fermée juste après
                }
            }
        } catch (SQLException e) {
            throw translate(e);
        }
    }

    private QueryResult read(ResultSet rs, int limit, long start) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        int n = md.getColumnCount();
        List<String> columns = new ArrayList<>(n);
        boolean[] masked = new boolean[n];
        List<String> maskedNames = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            String label = md.getColumnLabel(i);
            columns.add(label);
            String underlying = md.getColumnName(i);
            masked[i - 1] = maskedColumns.contains(label.toLowerCase(Locale.ROOT))
                    || (underlying != null && maskedColumns.contains(underlying.toLowerCase(Locale.ROOT)));
            if (masked[i - 1]) maskedNames.add(label);
        }
        List<List<Object>> rows = new ArrayList<>();
        boolean truncated = false;
        while (rs.next()) {
            if (rows.size() >= limit) {
                truncated = true;
                break;
            }
            List<Object> row = new ArrayList<>(n);
            for (int i = 1; i <= n; i++) row.add(masked[i - 1] && rs.getObject(i) != null ? "***" : convert(rs.getObject(i)));
            rows.add(row);
        }
        return new QueryResult(columns, rows, truncated, (System.nanoTime() - start) / 1_000_000, maskedNames);
    }

    /** Types JDBC -> valeurs JSON sûres (nombres, texte, dates ISO). */
    static Object convert(Object v) throws SQLException {
        if (v == null) return null;
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte || v instanceof Boolean) return v;
        if (v instanceof BigDecimal bd) {
            if (bd.precision() > 15) return bd.toPlainString(); // pas de perte de précision en JSON
            return bd.scale() <= 0 ? (Object) bd.longValue() : (Object) bd.doubleValue();
        }
        if (v instanceof Number num) return Double.isFinite(num.doubleValue()) ? num : String.valueOf(num);
        if (v instanceof java.sql.Date d) return d.toLocalDate().toString();
        if (v instanceof Timestamp t) return t.toLocalDateTime().toString();
        if (v instanceof java.sql.Time t) return t.toLocalTime().toString();
        if (v instanceof byte[] b) return "<binaire : " + b.length + " octets>";
        if (v instanceof java.sql.Array a) {
            Object arr = a.getArray();
            List<Object> out = new ArrayList<>();
            if (arr instanceof Object[] items) for (Object o : items) out.add(convert(o));
            return out;
        }
        String s = v.toString();
        return s.length() > MAX_CELL_CHARS ? s.substring(0, MAX_CELL_CHARS) + "…[tronqué]" : s;
    }

    private QueryException translate(SQLException e) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        String msg = e.getMessage() == null ? "" : e.getMessage();
        if (state.equals("57014") || state.equals("XCL52") || msg.toLowerCase(Locale.ROOT).contains("timeout")
                || msg.toLowerCase(Locale.ROOT).contains("annul")) {
            return new QueryException("La requête a dépassé le délai de " + timeoutSeconds + " s : ajoute un filtre ou une agrégation.", e);
        }
        String first = msg.split("\\R", 2)[0];
        if (first.length() > 300) first = first.substring(0, 300) + "…";
        return new QueryException("Erreur SQL (" + state + ") : " + first, e);
    }
}
