package dev.sqlpilot.db;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Description de la base via JDBC (DatabaseMetaData), limitée aux schémas autorisés : tables et vues,
 * colonnes, clés primaires et étrangères. Mise en cache brève pour ne pas interroger le catalogue à chaque appel.
 */
public final class SchemaCatalog {

    private static final long TTL_MS = 60_000;

    private final Database db;
    private final Set<String> allowedSchemas;
    private final Set<String> maskedColumns;
    private volatile List<TableInfo> cache;
    private volatile long loadedAt;

    public SchemaCatalog(Database db, Set<String> allowedSchemas, Set<String> maskedColumns) {
        this.db = db;
        this.allowedSchemas = allowedSchemas;
        this.maskedColumns = maskedColumns;
    }

    public synchronized List<TableInfo> tables() {
        if (cache == null || System.currentTimeMillis() - loadedAt > TTL_MS) {
            cache = load();
            loadedAt = System.currentTimeMillis();
        }
        return cache;
    }

    public synchronized void invalidate() {
        cache = null;
    }

    /** Recherche par « table » ou « schema.table », sans tenir compte de la casse. */
    public Optional<TableInfo> find(String name) {
        String wanted = name.strip().toLowerCase(Locale.ROOT).replace("\"", "");
        List<TableInfo> matches = tables().stream()
                .filter(t -> t.qualifiedName().toLowerCase(Locale.ROOT).equals(wanted) || t.name().toLowerCase(Locale.ROOT).equals(wanted))
                .toList();
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    private List<TableInfo> load() {
        List<TableInfo> out = new ArrayList<>();
        try (Connection c = db.open()) {
            DatabaseMetaData md = c.getMetaData();
            List<String[]> found = new ArrayList<>();
            try (ResultSet rs = md.getTables(null, null, "%", new String[]{"TABLE", "VIEW"})) {
                while (rs.next()) {
                    String schema = rs.getString("TABLE_SCHEM");
                    if (schema != null && allowedSchemas.contains(schema.toLowerCase(Locale.ROOT))) {
                        found.add(new String[]{schema, rs.getString("TABLE_NAME"), rs.getString("TABLE_TYPE"), rs.getString("REMARKS")});
                    }
                }
            }
            for (String[] t : found) {
                Set<String> pk = new HashSet<>();
                try (ResultSet rs = md.getPrimaryKeys(null, t[0], t[1])) {
                    while (rs.next()) pk.add(rs.getString("COLUMN_NAME"));
                }
                List<ColumnInfo> cols = new ArrayList<>();
                try (ResultSet rs = md.getColumns(null, t[0], t[1], "%")) {
                    while (rs.next()) {
                        String col = rs.getString("COLUMN_NAME");
                        cols.add(new ColumnInfo(col, typeName(rs), "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE")),
                                pk.contains(col), maskedColumns.contains(col.toLowerCase(Locale.ROOT))));
                    }
                }
                Map<String, ForeignKey> fks = new LinkedHashMap<>();
                try (ResultSet rs = md.getImportedKeys(null, t[0], t[1])) {
                    while (rs.next()) {
                        String col = rs.getString("FKCOLUMN_NAME");
                        fks.put(col, new ForeignKey(col, rs.getString("PKTABLE_SCHEM") + "." + rs.getString("PKTABLE_NAME"),
                                rs.getString("PKCOLUMN_NAME")));
                    }
                }
                out.add(new TableInfo(t[0], t[1], t[2], t[3] == null ? "" : t[3], cols, new ArrayList<>(fks.values())));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Lecture du catalogue impossible : " + e.getMessage(), e);
        }
        out.sort((a, b) -> a.qualifiedName().compareToIgnoreCase(b.qualifiedName()));
        return List.copyOf(out);
    }

    private static String typeName(ResultSet rs) throws SQLException {
        String type = rs.getString("TYPE_NAME");
        int size = rs.getInt("COLUMN_SIZE");
        String t = type == null ? "?" : type.toLowerCase(Locale.ROOT);
        if (t.contains("char") && size > 0 && size < 100_000) return t + "(" + size + ")";
        if (t.equals("numeric") || t.equals("decimal")) return t + "(" + size + "," + rs.getInt("DECIMAL_DIGITS") + ")";
        return t;
    }
}
