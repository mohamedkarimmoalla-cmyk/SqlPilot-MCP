package dev.sqlpilot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import dev.sqlpilot.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/** Transport stdio : un message JSON-RPC par ligne (utilisé par Claude Desktop et la plupart des clients MCP locaux). */
public final class StdioTransport {
    private StdioTransport() {}

    public static void serve(McpServer server, InputStream in, OutputStream out) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        PrintWriter writer = new PrintWriter(out, true, StandardCharsets.UTF_8);
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isBlank()) continue;
            JsonNode response;
            try {
                response = server.handleMessage(Json.read(line));
            } catch (IllegalArgumentException e) {
                response = McpServer.error(null, -32700, "JSON invalide");
            }
            if (response != null) writer.println(Json.write(response));
        }
    }
}
