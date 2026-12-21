package dev.sqlpilot.guard;

/** Requête refusée par le garde SQL. Le message explique la règle et comment corriger (il est renvoyé au modèle). */
public class GuardException extends Exception {
    private static final long serialVersionUID = 1L;
    private final String rule;

    public GuardException(String rule, String message) {
        super(message);
        this.rule = rule;
    }

    /** Identifiant court de la règle violée (utile pour l'audit et les tests). */
    public String rule() {
        return rule;
    }
}
