package dev.sqlpilot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.sqlpilot.Config;
import dev.sqlpilot.audit.AuditLog;
import dev.sqlpilot.util.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Transport HTTP « streamable » minimal : POST /mcp avec un message JSON-RPC, réponse JSON.
 * Sécurité : jeton Bearer (comparaison en temps constant), contrôle de l'en-tête Origin (anti DNS-rebinding),
 * corps limité à 1 Mo, écoute sur 127.0.0.1 par défaut. Un thread virtuel (Java 21) traite chaque requête.
 */
public final class HttpTransport {
    private static final int MAX_BODY = 1024 * 1024;

    private final McpServer server;
    private final Config cfg;
    private final AuditLog audit;
    private HttpServer http;

    public HttpTransport(McpServer server, Config cfg, AuditLog audit) {
        this.server = server;
        this.cfg = cfg;
        this.audit = audit;
    }

    public int start(int port) throws IOException {
        http = HttpServer.create(new InetSocketAddress(cfg.httpHost(), port), 0);
        http.createContext("/", this::route);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.start();
        return http.getAddress().getPort();
    }

    public void stop() {
        if (http != null) http.stop(0);
    }

    private void route(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            if (path.equals("/health") && ex.getRequestMethod().equals("GET")) {
                send(ex, 200, Json.write(Map.of("status", "ok")));
            } else if (path.equals("/mcp")) {
                mcp(ex);
            } else {
                send(ex, 404, Json.write(Map.of("error", "not found")));
            }
        } catch (Exception e) {
            audit.record("http_error", Map.of("message", String.valueOf(e.getMessage())));
            send(ex, 500, Json.write(Map.of("error", "internal error")));
        } finally {
            ex.close();
        }
    }

    private void mcp(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("POST")) {
            ex.getResponseHeaders().set("Allow", "POST");
            send(ex, 405, Json.write(Map.of("error", "method not allowed")));
            return;
        }
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null && !cfg.allowedOrigins().contains(origin.toLowerCase())) {
            audit.record("http_denied", Map.of("reason", "origin", "origin", origin));
            send(ex, 403, Json.write(Map.of("error", "origin not allowed")));
            return;
        }
        if (!cfg.mcpToken().isEmpty() && !tokenOk(ex.getRequestHeaders().getFirst("Authorization"))) {
            audit.record("http_denied", Map.of("reason", "token"));
            ex.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            send(ex, 401, Json.write(Map.of("error", "unauthorized")));
            return;
        }
        byte[] body = ex.getRequestBody().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            send(ex, 413, Json.write(Map.of("error", "body too large")));
            return;
        }
        JsonNode response;
        try {
            response = server.handleMessage(Json.read(new String(body, StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException e) {
            response = McpServer.error(null, -32700, "JSON invalide");
        }
        if (response == null) {
            ex.sendResponseHeaders(202, -1);
        } else {
            send(ex, 200, Json.write(response));
        }
    }

    private boolean tokenOk(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        byte[] given = header.substring(7).strip().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(given, cfg.mcpToken().getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int status, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }
}
