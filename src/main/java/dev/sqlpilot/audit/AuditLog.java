package dev.sqlpilot.audit;

import dev.sqlpilot.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Journal d'audit en JSON Lines : un événement par appel d'outil (accepté ou refusé, avec la règle violée).
 * Écrit sur stderr (stdout est réservé au protocole MCP en mode stdio) et, en option, dans un fichier.
 * Garde aussi les derniers événements en mémoire (utile pour les tests et le diagnostic).
 */
public final class AuditLog {

    private final Path file;
    private final List<Map<String, Object>> recent = new ArrayList<>();
    private final boolean console;

    public AuditLog(String fileName) {
        this(fileName, true);
    }

    public AuditLog(String fileName, boolean console) {
        this.file = fileName == null || fileName.isBlank() ? null : Path.of(fileName);
        this.console = console;
    }

    public synchronized void record(String event, Map<String, Object> data) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ts", Instant.now().toString());
        entry.put("event", event);
        entry.putAll(data);
        recent.add(entry);
        if (recent.size() > 200) recent.remove(0);
        String line = Json.write(entry);
        if (console) System.err.println(line);
        if (file != null) {
            try {
                Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                System.err.println("{\"event\":\"audit_error\",\"message\":\"" + e.getMessage() + "\"}");
            }
        }
    }

    public synchronized List<Map<String, Object>> recent() {
        return List.copyOf(recent);
    }
}
