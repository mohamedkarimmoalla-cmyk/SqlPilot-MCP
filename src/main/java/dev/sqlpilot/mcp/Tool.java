package dev.sqlpilot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Un outil MCP : nom, description, schéma JSON des arguments et implémentation. */
public interface Tool {
    String name();

    String description();

    ObjectNode inputSchema();

    /** @return le texte du résultat (JSON) ; lève {@link ToolError} pour un refus compréhensible par le modèle */
    String call(JsonNode arguments) throws ToolError;
}
