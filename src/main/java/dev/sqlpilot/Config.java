package dev.sqlpilot;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Configuration par variables d'environnement. */
public record Config(String dbUrl, String dbUser, String dbPassword, Set<String> allowedSchemas,
                     int maxRows, int queryTimeoutSeconds, int maxConcurrentQueries, Set<String> maskedColumns,
                     String httpHost, int httpPort, String mcpToken, Set<String> allowedOrigins, String auditFile) {

    public static final int HARD_MAX_ROWS = 1000;

    public static Config fromEnv() {
        return from(System.getenv());
    }

    public static Config from(Map<String, String> env) {
        return new Config(
                env.getOrDefault("DB_URL", "jdbc:postgresql://localhost:5432/shop"),
                env.getOrDefault("DB_USER", "mcp_reader"),
                env.getOrDefault("DB_PASSWORD", ""),
                set(env.getOrDefault("ALLOWED_SCHEMAS", "analytics")),
                Math.min(HARD_MAX_ROWS, Integer.parseInt(env.getOrDefault("MAX_ROWS", "200"))),
                Integer.parseInt(env.getOrDefault("QUERY_TIMEOUT_SECONDS", "10")),
                Integer.parseInt(env.getOrDefault("MAX_CONCURRENT_QUERIES", "4")),
                set(env.getOrDefault("MASKED_COLUMNS", "email,phone,telephone,iban,password,password_hash")),
                env.getOrDefault("HTTP_HOST", "127.0.0.1"),
                Integer.parseInt(env.getOrDefault("HTTP_PORT", "8090")),
                env.getOrDefault("MCP_TOKEN", ""),
                set(env.getOrDefault("ALLOWED_ORIGINS", "")),
                env.getOrDefault("AUDIT_FILE", ""));
    }

    private static Set<String> set(String csv) {
        List<String> items = Arrays.stream(csv.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        return items.stream().map(String::toLowerCase).collect(Collectors.toUnmodifiableSet());
    }
}
