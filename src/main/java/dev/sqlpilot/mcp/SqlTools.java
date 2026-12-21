package dev.sqlpilot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.sqlpilot.db.QueryException;
import dev.sqlpilot.db.QueryExecutor;
import dev.sqlpilot.db.QueryResult;
import dev.sqlpilot.db.SchemaCatalog;
import dev.sqlpilot.db.TableInfo;
import dev.sqlpilot.guard.GuardException;
import dev.sqlpilot.util.Json;

import java.util.List;
import java.util.stream.Collectors;

/** Les quatre outils exposés aux clients MCP : explorer le schéma puis interroger en lecture seule. */
public final class SqlTools {

    private final SchemaCatalog catalog;
    private final QueryExecutor executor;

    public SqlTools(SchemaCatalog catalog, QueryExecutor executor) {
        this.catalog = catalog;
        this.executor = executor;
    }

    public List<Tool> all() {
        return List.of(new ListTables(), new DescribeTable(), new SampleRows(), new RunSelect());
    }

    // ---------------------------------------------------------------- outils

    private final class ListTables implements Tool {
        public String name() { return "list_tables"; }

        public String description() {
            return "Liste les tables et vues lisibles de la base (nom qualifié, type, nombre de colonnes). À appeler en premier.";
        }

        public ObjectNode inputSchema() { return Json.obj().put("type", "object"); }

        public String call(JsonNode args) {
            ArrayNode arr = Json.arr();
            for (TableInfo t : catalog.tables()) {
                arr.addObject().put("table", t.qualifiedName()).put("type", t.type())
                        .put("columns", t.columns().size()).put("remarks", t.remarks());
            }
            return Json.write(Json.obj().set("tables", arr));
        }
    }

    private final class DescribeTable implements Tool {
        public String name() { return "describe_table"; }

        public String description() {
            return "Décrit une table : colonnes (type, nullable, clé primaire, masquée), clés étrangères. Argument : table (« schema.table » ou « table »).";
        }

        public ObjectNode inputSchema() { return tableSchema(false); }

        public String call(JsonNode args) throws ToolError {
            return Json.write(findTable(args));
        }
    }

    private final class SampleRows implements Tool {
        public String name() { return "sample_rows"; }

        public String description() {
            return "Renvoie quelques lignes d'une table pour comprendre son contenu (5 par défaut, 20 au plus).";
        }

        public ObjectNode inputSchema() { return tableSchema(true); }

        public String call(JsonNode args) throws ToolError {
            TableInfo t = findTable(args);
            int limit = Math.max(1, Math.min(20, args.path("limit").asInt(5)));
            String sql = "SELECT * FROM " + quote(t.schema()) + "." + quote(t.name());
            return runSql(sql, limit);
        }
    }

    private final class RunSelect implements Tool {
        public String name() { return "run_select"; }

        public String description() {
            return "Exécute UNE requête SELECT (ou WITH … SELECT) en lecture seule. Limites : " + executor.maxRows()
                    + " lignes, délai borné, pas de commentaires, schémas autorisés uniquement. "
                    + "Préfère les agrégations (COUNT, SUM, GROUP BY) aux gros extraits.";
        }

        public ObjectNode inputSchema() {
            ObjectNode s = Json.obj().put("type", "object");
            ObjectNode p = s.putObject("properties");
            p.putObject("sql").put("type", "string").put("description", "Requête SELECT unique, sans commentaires");
            p.putObject("max_rows").put("type", "integer").put("description", "Nombre maximal de lignes (≤ " + executor.maxRows() + ")");
            s.putArray("required").add("sql");
            return s;
        }

        public String call(JsonNode args) throws ToolError {
            String sql = args.path("sql").asText("");
            Integer max = args.has("max_rows") ? args.path("max_rows").asInt() : null;
            return runSql(sql, max);
        }
    }

    // ---------------------------------------------------------------- aide

    private String runSql(String sql, Integer maxRows) throws ToolError {
        try {
            QueryResult r = executor.run(sql, maxRows);
            ObjectNode out = Json.obj();
            out.set("columns", Json.MAPPER.valueToTree(r.columns()));
            out.set("rows", Json.MAPPER.valueToTree(r.rows()));
            out.put("row_count", r.rowCount()).put("truncated", r.truncated()).put("elapsed_ms", r.elapsedMs());
            if (!r.maskedColumns().isEmpty()) out.set("masked_columns", Json.MAPPER.valueToTree(r.maskedColumns()));
            if (r.truncated()) out.put("note", "Résultat tronqué : ajoute un filtre, une agrégation ou une limite plus précise.");
            return Json.write(out);
        } catch (GuardException e) {
            throw new ToolError("garde:" + e.rule(), "Requête refusée (" + e.rule() + ") : " + e.getMessage());
        } catch (QueryException e) {
            throw new ToolError("execution", e.getMessage());
        }
    }

    private TableInfo findTable(JsonNode args) throws ToolError {
        String name = args.path("table").asText("");
        if (name.isBlank()) throw new ToolError("argument", "Paramètre « table » manquant.");
        return catalog.find(name).orElseThrow(() -> new ToolError("table-inconnue", "Table inconnue ou ambiguë : « " + name
                + " ». Tables disponibles : " + catalog.tables().stream().map(TableInfo::qualifiedName).collect(Collectors.joining(", "))));
    }

    private static ObjectNode tableSchema(boolean withLimit) {
        ObjectNode s = Json.obj().put("type", "object");
        ObjectNode p = s.putObject("properties");
        p.putObject("table").put("type", "string").put("description", "Nom de la table, ex. analytics.orders_v");
        if (withLimit) p.putObject("limit").put("type", "integer").put("description", "Nombre de lignes (1 à 20)");
        s.putArray("required").add("table");
        return s;
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
