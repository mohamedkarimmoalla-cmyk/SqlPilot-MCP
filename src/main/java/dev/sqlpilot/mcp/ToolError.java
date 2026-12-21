package dev.sqlpilot.mcp;

/** Erreur « métier » d'un outil : renvoyée au modèle comme résultat d'outil (isError), pas comme erreur de protocole. */
public class ToolError extends Exception {
    private static final long serialVersionUID = 1L;
    private final String rule;

    public ToolError(String rule, String message) {
        super(message);
        this.rule = rule;
    }

    public String rule() {
        return rule;
    }
}
