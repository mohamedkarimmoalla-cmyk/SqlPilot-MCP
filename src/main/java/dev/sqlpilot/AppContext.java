package dev.sqlpilot;

import dev.sqlpilot.audit.AuditLog;
import dev.sqlpilot.db.Database;
import dev.sqlpilot.db.QueryExecutor;
import dev.sqlpilot.db.SchemaCatalog;
import dev.sqlpilot.guard.SqlGuard;
import dev.sqlpilot.mcp.McpServer;
import dev.sqlpilot.mcp.SqlTools;

/** Assemblage des composants (injection de dépendances « à la main »). */
public final class AppContext {
    private final McpServer server;
    private final SchemaCatalog catalog;
    private final QueryExecutor executor;
    private final AuditLog audit;

    public AppContext(Config cfg, Database db, AuditLog audit) {
        this.audit = audit;
        this.catalog = new SchemaCatalog(db, cfg.allowedSchemas(), cfg.maskedColumns());
        this.executor = new QueryExecutor(db, new SqlGuard(cfg.allowedSchemas()), cfg.maxRows(), cfg.queryTimeoutSeconds(),
                cfg.maxConcurrentQueries(), cfg.maskedColumns());
        this.server = new McpServer(new SqlTools(catalog, executor).all(), catalog, audit);
    }

    public static AppContext fromConfig(Config cfg) {
        return new AppContext(cfg, Database.jdbc(cfg.dbUrl(), cfg.dbUser(), cfg.dbPassword()), new AuditLog(cfg.auditFile()));
    }

    public McpServer server() {
        return server;
    }

    public SchemaCatalog catalog() {
        return catalog;
    }

    public QueryExecutor executor() {
        return executor;
    }

    public AuditLog audit() {
        return audit;
    }
}
