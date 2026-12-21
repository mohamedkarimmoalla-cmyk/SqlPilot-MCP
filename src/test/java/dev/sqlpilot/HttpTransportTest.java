package dev.sqlpilot;

import dev.sqlpilot.audit.AuditLog;
import dev.sqlpilot.mcp.HttpTransport;
import dev.sqlpilot.util.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpTransportTest {
    private HttpTransport transport;
    private String base;
    private final HttpClient http = HttpClient.newHttpClient();
    private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

    @BeforeEach
    void start() throws Exception {
        Config cfg = Config.from(Map.of("ALLOWED_SCHEMAS", "analytics", "MCP_TOKEN", "s3cret", "ALLOWED_ORIGINS", "http://localhost:3000"));
        AuditLog audit = new AuditLog("", false);
        AppContext ctx = new AppContext(cfg, TestDb.create(), audit);
        transport = new HttpTransport(ctx.server(), cfg, audit);
        base = "http://127.0.0.1:" + transport.start(0);
    }

    @AfterEach
    void stop() {
        transport.stop();
    }

    private HttpResponse<String> post(String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/mcp")).POST(HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i + 1 < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void rejectsMissingOrWrongToken() throws Exception {
        assertEquals(401, post(PING).statusCode());
        assertEquals(401, post(PING, "Authorization", "Bearer nope").statusCode());
        assertEquals(401, post(PING, "Authorization", "Basic s3cret").statusCode());
    }

    @Test
    void acceptsValidTokenAndAnswersJsonRpc() throws Exception {
        HttpResponse<String> r = post("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/list\"}", "Authorization", "Bearer s3cret");
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals(4, Json.read(r.body()).path("result").path("tools").size());
    }

    @Test
    void notificationsReturn202() throws Exception {
        assertEquals(202, post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "Authorization", "Bearer s3cret").statusCode());
    }

    @Test
    void blocksForeignOriginsButAllowsListedOnes() throws Exception {
        assertEquals(403, post(PING, "Authorization", "Bearer s3cret", "Origin", "http://evil.example").statusCode());
        assertEquals(200, post(PING, "Authorization", "Bearer s3cret", "Origin", "http://localhost:3000").statusCode());
    }

    @Test
    void invalidJsonGivesParseError() throws Exception {
        HttpResponse<String> r = post("{pas du json", "Authorization", "Bearer s3cret");
        assertEquals(-32700, Json.read(r.body()).path("error").path("code").asInt());
    }

    @Test
    void otherMethodsAndPathsAreRefused() throws Exception {
        HttpResponse<String> get = http.send(HttpRequest.newBuilder(URI.create(base + "/mcp")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, get.statusCode());
        HttpResponse<String> health = http.send(HttpRequest.newBuilder(URI.create(base + "/health")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, health.statusCode());
        HttpResponse<String> nf = http.send(HttpRequest.newBuilder(URI.create(base + "/admin")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, nf.statusCode());
    }

    @Test
    void endToEndQueryOverHttp() throws Exception {
        String call = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"run_select\","
                + "\"arguments\":{\"sql\":\"SELECT city, COUNT(*) AS n FROM analytics.customers GROUP BY city ORDER BY n DESC\"}}}";
        var res = Json.read(post(call, "Authorization", "Bearer s3cret").body()).path("result");
        assertEquals(false, res.path("isError").asBoolean());
        var body = Json.read(res.path("content").get(0).path("text").asText());
        assertEquals("Tunis", body.path("rows").get(0).get(0).asText());
    }
}
