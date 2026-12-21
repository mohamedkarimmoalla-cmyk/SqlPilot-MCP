package dev.sqlpilot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.sqlpilot.audit.AuditLog;
import dev.sqlpilot.db.SchemaCatalog;
import dev.sqlpilot.db.TableInfo;
import dev.sqlpilot.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cœur du serveur MCP (Model Context Protocol, JSON-RPC 2.0) : initialize, ping, tools/list, tools/call,
 * resources/list, resources/read. Indépendant du transport (stdio ou HTTP).
 */
public final class McpServer {

    static final String DEFAULT_PROTOCOL = "2024-11-05";
    static final String SCHEMA_URI = "sqlpilot://schema";

    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final SchemaCatalog catalog;
    private final AuditLog audit;

    public McpServer(java.util.List<Tool> tools, SchemaCatalog catalog, AuditLog audit) {
        tools.forEach(t -> this.tools.put(t.name(), t));
        this.catalog = catalog;
        this.audit = audit;
    }

    /** Traite un message ou un lot ; renvoie null s'il n'y a rien à répondre (notifications). */
    public JsonNode handleMessage(JsonNode message) {
        if (message.isArray()) {
            ArrayNode responses = Json.arr();
            for (JsonNode m : message) {
                ObjectNode r = handle(m);
                if (r != null) responses.add(r);
            }
            return responses.isEmpty() ? null : responses;
        }
        return handle(message);
    }

    public ObjectNode handle(JsonNode req) {
        if (!req.isObject()) return error(null, -32600, "Requête invalide");
        JsonNode id = req.get("id");
        String method = req.path("method").asText("");
        if (id == null || id.isNull()) return null; // notification
        try {
            return switch (method) {
                case "initialize" -> ok(id, initialize(req.path("params")));
                case "ping" -> ok(id, Json.obj());
                case "tools/list" -> ok(id, Json.obj().set("tools", toolList()));
                case "tools/call" -> ok(id, callTool(req.path("params")));
                case "resources/list" -> ok(id, resourceList());
                case "resources/read" -> readResource(id, req.path("params"));
                default -> error(id, -32601, "Méthode inconnue : " + method);
            };
        } catch (RuntimeException e) {
            audit.record("internal_error", Map.of("method", method, "message", String.valueOf(e.getMessage())));
            return error(id, -32603, "Erreur interne");
        }
    }

    private ObjectNode initialize(JsonNode params) {
        ObjectNode r = Json.obj();
        r.put("protocolVersion", params.path("protocolVersion").asText(DEFAULT_PROTOCOL));
        ObjectNode caps = r.putObject("capabilities");
        caps.putObject("tools");
        caps.putObject("resources");
        r.putObject("serverInfo").put("name", "sqlpilot-mcp").put("version", "1.0.0");
        r.put("instructions", "Serveur d'accès SQL en LECTURE SEULE. Commence par list_tables puis describe_table, "
                + "puis interroge avec run_select. Les colonnes sensibles sont masquées et les résultats plafonnés.");
        return r;
    }

    private ArrayNode toolList() {
        ArrayNode arr = Json.arr();
        for (Tool t : tools.values()) {
            ObjectNode o = arr.addObject();
            o.put("name", t.name()).put("description", t.description());
            o.set("inputSchema", t.inputSchema());
        }
        return arr;
    }

    private ObjectNode callTool(JsonNode params) {
        String name = params.path("name").asText("");
        JsonNode args = params.path("arguments").isMissingNode() ? Json.obj() : params.path("arguments");
        Tool tool = tools.get(name);
        long start = System.nanoTime();
        if (tool == null) return result("Outil inconnu : " + name, true);
        try {
            String out = tool.call(args);
            audit.record("tool_ok", Map.of("tool", name, "args", abbreviate(args.toString()), "ms", (System.nanoTime() - start) / 1_000_000));
            return result(out, false);
        } catch (ToolError e) {
            audit.record("tool_refused", Map.of("tool", name, "rule", e.rule(), "args", abbreviate(args.toString())));
            return result(e.getMessage(), true);
        }
    }

    private ObjectNode resourceList() {
        ObjectNode r = Json.obj();
        r.putArray("resources").addObject().put("uri", SCHEMA_URI).put("name", "Schéma de la base")
                .put("description", "Tables, colonnes et clés étrangères lisibles").put("mimeType", "text/markdown");
        return r;
    }

    private ObjectNode readResource(JsonNode id, JsonNode params) {
        String uri = params.path("uri").asText("");
        if (!uri.equals(SCHEMA_URI)) return error(id, -32002, "Ressource inconnue : " + uri);
        ObjectNode r = Json.obj();
        r.putArray("contents").addObject().put("uri", SCHEMA_URI).put("mimeType", "text/markdown").put("text", schemaMarkdown());
        return ok(id, r);
    }

    String schemaMarkdown() {
        StringBuilder sb = new StringBuilder("# Schéma de la base\n");
        for (TableInfo t : catalog.tables()) {
            sb.append("\n## ").append(t.qualifiedName()).append(" (").append(t.type().toLowerCase()).append(")\n");
            if (!t.remarks().isBlank()) sb.append(t.remarks()).append('\n');
            t.columns().forEach(c -> sb.append("- `").append(c.name()).append("` ").append(c.type())
                    .append(c.primaryKey() ? " PK" : "").append(c.nullable() ? "" : " NOT NULL").append(c.masked() ? " (masquée)" : "").append('\n'));
            t.foreignKeys().forEach(f -> sb.append("- FK `").append(f.column()).append("` → ").append(f.refTable()).append('(').append(f.refColumn()).append(")\n"));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- JSON-RPC

    private static ObjectNode result(String text, boolean isError) {
        ObjectNode r = Json.obj();
        r.putArray("content").addObject().put("type", "text").put("text", text);
        r.put("isError", isError);
        return r;
    }

    private static ObjectNode ok(JsonNode id, ObjectNode result) {
        ObjectNode r = Json.obj().put("jsonrpc", "2.0");
        r.set("id", id);
        r.set("result", result);
        return r;
    }

    static ObjectNode error(JsonNode id, int code, String message) {
        ObjectNode r = Json.obj().put("jsonrpc", "2.0");
        if (id == null) r.putNull("id"); else r.set("id", id);
        r.putObject("error").put("code", code).put("message", message);
        return r;
    }

    private static String abbreviate(String s) {
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
