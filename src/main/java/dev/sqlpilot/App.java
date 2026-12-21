package dev.sqlpilot;

import dev.sqlpilot.mcp.HttpTransport;
import dev.sqlpilot.mcp.StdioTransport;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;

/**
 * Point d'entrée.
 * <pre>
 *   stdio   serveur MCP sur stdin/stdout (Claude Desktop, clients MCP locaux)
 *   http    serveur MCP sur HTTP (POST /mcp), pour Docker et les agents distants
 *   check   vérifie la connexion et affiche les tables lisibles
 * </pre>
 */
public final class App {
    private App() {}

    public static void main(String[] args) throws Exception {
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
        Config cfg = Config.fromEnv();
        String mode = args.length == 0 ? "http" : args[0];
        AppContext ctx = AppContext.fromConfig(cfg);
        switch (mode) {
            case "stdio" -> StdioTransport.serve(ctx.server(), System.in, System.out);
            case "http" -> {
                if (cfg.mcpToken().isEmpty() && !cfg.httpHost().equals("127.0.0.1")) {
                    System.err.println("ATTENTION : MCP_TOKEN est vide alors que le serveur écoute sur " + cfg.httpHost()
                            + ". Définis MCP_TOKEN pour protéger l'accès.");
                }
                int port = new HttpTransport(ctx.server(), cfg, ctx.audit()).start(cfg.httpPort());
                System.err.println("SqlPilot MCP prêt : http://" + cfg.httpHost() + ":" + port + "/mcp");
                new CountDownLatch(1).await();
            }
            case "check" -> {
                var tables = ctx.catalog().tables();
                System.out.println(tables.size() + " table(s) lisible(s) :");
                tables.forEach(t -> System.out.println(" - " + t.qualifiedName() + " (" + t.columns().size() + " colonnes)"));
            }
            default -> {
                System.err.println("Usage : stdio | http | check");
                System.exit(2);
            }
        }
    }
}
