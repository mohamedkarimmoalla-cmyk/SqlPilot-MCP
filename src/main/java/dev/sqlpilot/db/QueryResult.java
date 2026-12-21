package dev.sqlpilot.db;

import java.util.List;

/** Résultat borné d'une requête : colonnes, lignes (au plus maxRows), indicateur de troncature, durée. */
public record QueryResult(List<String> columns, List<List<Object>> rows, boolean truncated, long elapsedMs,
                          List<String> maskedColumns) {
    public int rowCount() {
        return rows.size();
    }
}
