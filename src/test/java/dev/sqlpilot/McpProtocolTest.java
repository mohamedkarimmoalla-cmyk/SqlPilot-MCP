package dev.sqlpilot;

import com.fasterxml.jackson.databind.JsonNode;
import dev.sqlpilot.audit.AuditLog;
import dev.sqlpilot.mcp.StdioTransport;
import dev.sqlpilot.util.Json;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpProtocolTest {

    private final AuditLog audit = new AuditLog("", false);
    private final AppContext ctx = new AppContext(TestDb.config(100, 5), TestDb.create(), audit);

    private JsonNode rpc(String json) {
        return ctx.server().handleMessage(Json.read(json));
    }

    private JsonNode callTool(String name, String argsJson) {
        return rpc("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"" + name + "\",\"arguments\":" + argsJson + "}}")
                .path("result");
    }

    @Test
    void initializeNegotiatesVersionAndAdvertisesCapabilities() {
        JsonNode r = rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}");
        assertEquals("2025-03-26", r.path("result").path("protocolVersion").asText());
        assertTrue(r.path("result").path("capabilities").has("tools"));
        assertEquals("sqlpilot-mcp", r.path("result").path("serverInfo").path("name").asText());
        assertEquals(1, r.path("id").asInt());
    }

    @Test
    void notificationsGetNoResponse() {
        assertNull(rpc("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"));
    }

    @Test
    void listsTheFourTools() {
        JsonNode tools = rpc("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").path("result").path("tools");
        assertEquals(4, tools.size());
        for (JsonNode t : tools) {
            assertFalse(t.path("description").asText().isBlank());
            assertEquals("object", t.path("inputSchema").path("type").asText());
        }
        assertEquals("run_select", tools.get(3).path("name").asText());
        assertEquals("sql", tools.get(3).path("inputSchema").path("required").get(0).asText());
    }

    @Test
    void runSelectReturnsStructuredJson() {
        JsonNode res = callTool("run_select", "{\"sql\":\"SELECT COUNT(*) AS n FROM analytics.orders\"}");
        assertFalse(res.path("isError").asBoolean());
        JsonNode body = Json.read(res.path("content").get(0).path("text").asText());
        assertEquals(25, body.path("rows").get(0).get(0).asInt());
        assertEquals(1, body.path("row_count").asInt());
    }

    @Test
    void refusedQueryIsAToolErrorTheModelCanReadAndFix() {
        JsonNode res = callTool("run_select", "{\"sql\":\"DROP TABLE analytics.orders\"}");
        assertTrue(res.path("isError").asBoolean());
        String text = res.path("content").get(0).path("text").asText();
        assertTrue(text.contains("lecture-seule"), text);
        assertTrue(text.contains("SELECT"), text);
    }

    @Test
    void foreignSchemaIsRefusedWithAHint() {
        JsonNode res = callTool("run_select", "{\"sql\":\"SELECT * FROM secret.tokens\"}");
        assertTrue(res.path("isError").asBoolean());
        assertTrue(res.path("content").get(0).path("text").asText().contains("analytics"));
    }

    @Test
    void unknownTableListsAvailableOnes() {
        JsonNode res = callTool("describe_table", "{\"table\":\"nope\"}");
        assertTrue(res.path("isError").asBoolean());
        assertTrue(res.path("content").get(0).path("text").asText().contains("ANALYTICS.ORDERS"));
    }

    @Test
    void describeTableShowsColumnsAndMasking() {
        JsonNode res = callTool("describe_table", "{\"table\":\"customers\"}");
        JsonNode body = Json.read(res.path("content").get(0).path("text").asText());
        assertEquals(4, body.path("columns").size());
        boolean emailMasked = false;
        for (JsonNode c : body.path("columns")) if (c.path("name").asText().equals("EMAIL")) emailMasked = c.path("masked").asBoolean();
        assertTrue(emailMasked);
    }

    @Test
    void schemaResourceIsMarkdown() {
        JsonNode r = rpc("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"resources/read\",\"params\":{\"uri\":\"sqlpilot://schema\"}}");
        String md = r.path("result").path("contents").get(0).path("text").asText();
        assertTrue(md.contains("## ANALYTICS.ORDERS"), md);
        assertTrue(md.contains("FK `CUSTOMER_ID`"), md);
        assertTrue(md.contains("(masquée)"), md);
        assertEquals(-32002, rpc("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"resources/read\",\"params\":{\"uri\":\"x://y\"}}").path("error").path("code").asInt());
    }

    @Test
    void protocolErrors() {
        assertEquals(-32601, rpc("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"nope\"}").path("error").path("code").asInt());
        assertTrue(callTool("inexistant", "{}").path("isError").asBoolean());
        JsonNode batch = rpc("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"},{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"},{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}]");
        assertEquals(2, batch.size());
    }

    @Test
    void auditLogRecordsAcceptedAndRefusedCalls() {
        callTool("run_select", "{\"sql\":\"SELECT 1 FROM analytics.orders\"}");
        callTool("run_select", "{\"sql\":\"DELETE FROM analytics.orders\"}");
        var events = audit.recent();
        assertEquals("tool_ok", events.get(0).get("event"));
        assertEquals("tool_refused", events.get(1).get("event"));
        assertEquals("garde:lecture-seule", events.get(1).get("rule"));
    }

    @Test
    void stdioTransportAnswersLineByLine() throws Exception {
        String in = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}\n"
                + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n"
                + "pas du json\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StdioTransport.serve(ctx.server(), new ByteArrayInputStream(in.getBytes(StandardCharsets.UTF_8)), out);
        String[] lines = out.toString(StandardCharsets.UTF_8).strip().split("\\R");
        assertEquals(3, lines.length);
        assertEquals(-32700, Json.read(lines[1]).path("error").path("code").asInt());
        assertEquals(4, Json.read(lines[2]).path("result").path("tools").size());
    }
}
