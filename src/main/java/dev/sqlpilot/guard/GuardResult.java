package dev.sqlpilot.guard;

import java.util.Set;

/** Requête acceptée : texte à exécuter (sans « ; » final) et tables référencées (pour l'audit). */
public record GuardResult(String sql, Set<String> tables) {
}
